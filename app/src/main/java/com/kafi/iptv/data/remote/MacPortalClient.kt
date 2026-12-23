package com.kafi.iptv.data.remote

import com.kafi.iptv.data.model.AccountInfo
import com.kafi.iptv.data.model.ParsedChannel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * Best-effort MAG / Stalker portal client (handshake → token → profile →
 * categories → ordered list → create_link). The Stalker protocol is provider
 * specific, so the handshake is attempted across the endpoint paths real portals
 * commonly expose (`load.php` and `portal.php` under the root, `/c/`, `/server/`
 * and `/stalker_portal/server/`) and the first one that returns a token is reused
 * for the rest of the session. We never claim universal compatibility.
 *
 * The user supplies a portal base such as `http://host:port/c/` (or just
 * `http://host:port`) and a MAC address. No credentials are logged.
 */
object MacPortalClient {

    private const val MAG_UA =
        "Mozilla/5.0 (QtEmbedded; U; Linux; C) AppleWebKit/533.3 (KHTML, like Gecko) MAG200 stbapp ver: 2 rev: 250 Safari/533.3"

    /** Parallel in-flight list requests; portals choke well above this. */
    private const val PAGE_CONCURRENCY = 12

    /** Pages awaited per batch within a category. */
    private const val PAGE_FETCH_CHUNK = 64

    /** Safety cap against portals that never return an empty page. */
    private const val MAX_PAGES = 500

    /** Stalker content sections. `type` is the query parameter value. */
    enum class Section(val type: String, val label: String) {
        LIVE("itv", "Channels"),
        VOD("vod", "VOD"),
        SERIES("series", "Series")
    }

    data class SectionContent(
        val categories: List<Pair<String, String>>,
        val channels: List<ParsedChannel>
    )

    /** [endpoint] is the exact load/portal.php URL that answered the handshake. */
    data class Session(
        val endpoint: String,
        val mac: String,
        val token: String,
        val cookies: String = "",
        val profile: JSONObject? = null
    )

    /** Last endpoint that handshook successfully for a portal+MAC input. */
    private val endpointCache = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** Accepts `00:1A:79:..`, `00-1a-79-..` or `001A79..` and returns `AA:BB:CC:DD:EE:FF`. */
    fun normalizeMac(mac: String): String {
        val cleaned = mac.trim().uppercase().replace('-', ':').replace(' ', ':')
        val hex = cleaned.replace(":", "").filter { it in '0'..'9' || it in 'A'..'F' }
        return if (hex.length == 12) hex.chunked(2).joinToString(":") else cleaned
    }

    /**
     * Lists live channels. Stream URLs stay as Stalker `cmd` values (e.g.
     * `http://localhost/ch/123_`); create_link runs lazily at play time, which
     * keeps large imports fast and avoids storing links that expire.
     *
     * [onProgress] is called with the number of raw channel rows fetched so far.
     */
    suspend fun fetchChannels(
        input: String,
        mac: String,
        maxChannels: Int = 5000,
        onProgress: ((Int) -> Unit)? = null
    ): List<ParsedChannel> =
        withContext(Dispatchers.IO) {
            val session = handshake(input, normalizeMac(mac))
                ?: error("Failed to handshake with Stalker portal — check portal URL, MAC authorization and network reachability")
            fetchSectionInternal(session, Section.LIVE, maxChannels, onProgress).channels
        }

    /** Fetches live, VOD and series for the tester using one handshake. */
    suspend fun fetchAllSections(
        input: String,
        mac: String,
        maxPerSection: Int = 5000,
        onProgress: ((Section, Int) -> Unit)? = null
    ): Map<Section, SectionContent> = withContext(Dispatchers.IO) {
        val session = handshake(input, normalizeMac(mac))
            ?: error("Failed to handshake with Stalker portal — check portal URL, MAC authorization and network reachability")
        val result = LinkedHashMap<Section, SectionContent>()
        for (section in Section.entries) {
            result[section] = runCatching {
                fetchSectionInternal(session, section, maxPerSection) { count ->
                    onProgress?.invoke(section, count)
                }
            }.getOrDefault(SectionContent(emptyList(), emptyList()))
        }
        result
    }

    suspend fun fetchAccountInfo(input: String, mac: String): AccountInfo = withContext(Dispatchers.IO) {
        val session = handshake(input, normalizeMac(mac))
            ?: error("Failed to handshake with Stalker portal — check portal URL, MAC authorization and network reachability")
        val profile = session.profile ?: getProfile(session) ?: error("Profile request failed")
        val mainInfo = getMainInfo(session)

        fun field(key: String): String =
            profile.optString(key).ifBlank { mainInfo?.optString(key).orEmpty() }

        val expiry = field("phone").ifBlank { field("expire_billing_date") }.ifBlank { field("end_date") }.toEpochSec()
        val created = field("created").ifBlank { field("start_date") }.toEpochSec()
        val lastActive = field("last_active").ifBlank { field("last_watch") }.ifBlank { field("last_login") }

        AccountInfo(
            provider = "MAC Portal",
            status = when {
                profile.optBoolean("blocked", false) -> "Blocked"
                else -> field("status").ifBlank { "Active" }
            },
            accountId = normalizeMac(mac),
            createdAtEpochSec = created,
            expiresAtEpochSec = expiry,
            maxConnections = profile.opt("max_connections").asIntOrNull(),
            activeConnections = null,
            allowedFormats = emptyList(),
            timezone = profile.optString("timezone").ifBlank { null },
            extra = buildMap {
                put("endpoint", session.endpoint)
                field("name").takeIf { it.isNotBlank() }?.let { put("name", it) }
                field("portal_url").takeIf { it.isNotBlank() }?.let { put("portal", it) }
                if (lastActive.isNotBlank()) put("last_active", lastActive)
            }
        )
    }

    /** Resolves a Stalker command into a real playable URL (best effort). */
    suspend fun resolveStream(
        input: String,
        mac: String,
        cmd: String,
        type: String = "itv"
    ): String? {
        val cleaned = cleanCmd(cmd)
        if (cleaned.isBlank()) return null
        if (cleaned.startsWith("http", true) && !cleaned.contains("localhost", true)) return cleaned
        val session = handshake(input, normalizeMac(mac)) ?: return null
        val section = Section.entries.firstOrNull { it.type == type } ?: Section.LIVE
        return resolveLink(session, section, cleaned)
    }

    // ---- protocol steps --------------------------------------------------

    private fun cacheKey(input: String, mac: String): String =
        input.trim().trimEnd('/').lowercase() + "|" + mac

    /**
     * Handshake races every candidate endpoint concurrently with the short
     * handshake timeout; a portal that lives under a non-default path used to
     * cost 30s per wrong candidate (minutes total) before failing. The winning
     * endpoint is cached so follow-up calls hit it first.
     */
    private suspend fun handshake(input: String, mac: String): Session? {
        val candidates = candidateLoadUrls(input)
        if (candidates.isEmpty()) return null
        val key = cacheKey(input, mac)
        endpointCache[key]?.takeIf { it in candidates }?.let { cached ->
            handshakeAt(cached, mac)?.let { return it }
            endpointCache.remove(key)
        }
        return coroutineScope {
            val channel = Channel<Session?>(Channel.UNLIMITED)
            val jobs = candidates.map { endpoint ->
                launch {
                    val session = runCatching { handshakeAt(endpoint, mac) }.getOrNull()
                    channel.trySend(session)
                }
            }
            var found: Session? = null
            for (i in candidates.indices) {
                val session = channel.receive()
                if (session != null) {
                    found = session
                    endpointCache[key] = session.endpoint
                    break
                }
            }
            jobs.forEach { it.cancel() }
            channel.close()
            found
        }
    }

    private suspend fun handshakeAt(endpoint: String, mac: String): Session? = runCatching {
        val url = "$endpoint?type=stb&action=handshake&token=&prehash=false&JsHttpRequest=1-xml"
        val resp = HttpClientProvider.getQuick(url, baseHeaders(mac, endpoint))
        val json = parseJson(resp.body) ?: return@runCatching null
        val js = json.optJSONObject("js")
        val token = js?.optString("token").orEmpty()
            .ifBlank { json.optString("token") }
            .ifBlank { js?.optString("auth").orEmpty() }
        if (token.isBlank() || token == "null") return@runCatching null
        val cookies = resp.headers.values("Set-Cookie")
            .mapNotNull { it.substringBefore(';').trim().takeIf { c -> c.contains('=') } }
            .distinct()
            .joinToString("; ")
        val base = Session(endpoint, mac, token, cookies)
        // Real MAG clients always authorize the token via get_profile before
        // listing anything. Portals that skip this reject the later requests.
        base.copy(profile = authorize(base))
    }.getOrNull()

    /** Calls get_profile to bind the handshake token to the MAC session. */
    private suspend fun authorize(session: Session): JSONObject? = runCatching {
        val url = "${session.endpoint}?type=stb&action=get_profile&hd=1&token=${session.token}&JsHttpRequest=1-xml"
        val json = parseJson(HttpClientProvider.getQuick(url, authHeaders(session)).body) ?: return@runCatching null
        json.optJSONObject("js") ?: json
    }.getOrNull()

    private suspend fun fetchSectionInternal(
        session: Session,
        section: Section,
        maxItems: Int,
        onProgress: ((Int) -> Unit)? = null
    ): SectionContent {
        val fetched = fetchCategories(session, section)
        // Most portals expose a "*" (ALL) pseudo-genre that repeats every
        // channel; prefer the named genres so each channel keeps its category.
        val categories = fetched.filter { it.first != "*" }.ifEmpty {
            fetched.ifEmpty { listOf("*" to "All") }
        }
        val contentType = when (section) {
            Section.LIVE -> "LIVE"
            Section.VOD -> "VOD"
            Section.SERIES -> "SERIES"
        }
        val semaphore = Semaphore(PAGE_CONCURRENCY)
        val rowsFetched = AtomicInteger(0)
        val groups = collectCategories(session, section, categories, contentType, semaphore, rowsFetched, onProgress)
        var out = mergeChannels(groups, maxItems)
        // Named genres can all be empty while `*` is populated; retry once.
        if (out.isEmpty() && categories.none { it.first == "*" } && fetched.any { it.first == "*" }) {
            val fallback = collectCategories(
                session, section, listOf("*" to "All"), contentType, semaphore, rowsFetched, onProgress
            )
            out = mergeChannels(fallback, maxItems)
        }
        return SectionContent(categories, out)
    }

    private suspend fun collectCategories(
        session: Session,
        section: Section,
        categories: List<Pair<String, String>>,
        contentType: String,
        semaphore: Semaphore,
        rowsFetched: AtomicInteger,
        onProgress: ((Int) -> Unit)?
    ): List<List<ParsedChannel>> = coroutineScope {
        categories.map { (categoryId, categoryTitle) ->
            async {
                val channels = ArrayList<ParsedChannel>()
                for (items in orderedPages(session, section, categoryId, semaphore)) {
                    for (idx in 0 until items.length()) {
                        val item = items.optJSONObject(idx) ?: continue
                        parseItem(item, categoryTitle, session, contentType)?.let { channels.add(it) }
                    }
                    onProgress?.invoke(rowsFetched.addAndGet(items.length()))
                }
                channels
            }
        }.awaitAll()
    }

    private fun mergeChannels(
        groups: List<List<ParsedChannel>>,
        maxItems: Int
    ): List<ParsedChannel> {
        val out = ArrayList<ParsedChannel>()
        val seen = HashSet<String>()
        for (group in groups) {
            for (channel in group) {
                if (out.size >= maxItems) return out
                if (seen.add(channel.streamUrl)) out.add(channel)
            }
        }
        return out
    }

    private fun parseItem(
        item: JSONObject,
        categoryTitle: String,
        session: Session,
        contentType: String
    ): ParsedChannel? {
        val rawCmd = item.optString("cmd")
        val id = item.opt("id")?.toString().orEmpty()
        if (rawCmd.isBlank() && id.isBlank()) return null
        val cmd = cleanCmd(rawCmd).ifBlank {
            if (id.isNotBlank()) "http://localhost/ch/${id}_" else ""
        }
        val name = item.optString("name").ifBlank { item.optString("title") }.ifBlank { "Channel" }
        val rawLogo = item.optString("logo").ifBlank { item.optString("favicon") }
            .ifBlank { item.optString("screenshot_uri") }
        val logo = resolveLogo(rawLogo, session)
        return ParsedChannel(
            name = name,
            streamUrl = cmd,
            logoUrl = logo,
            category = categoryTitle,
            channelNumber = item.opt("number")?.toString(),
            tvgName = name,
            extraAttrs = mapOf(
                "portal" to session.endpoint,
                "mac" to session.mac,
                "cmd" to cmd,
                "contentType" to contentType
            )
        )
    }

    /** Stalker portals often return relative logo paths; resolve them to the portal origin. */
    private fun resolveLogo(raw: String?, session: Session): String? {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty()) return null
        if (value.startsWith("http://", true) || value.startsWith("https://", true)) return value
        val uri = runCatching { java.net.URI(session.endpoint) }.getOrNull() ?: return value
        val scheme = uri.scheme ?: "http"
        val authority = uri.authority ?: return value
        val origin = "$scheme://$authority"
        return when {
            value.startsWith("//") -> "$scheme:$value"
            value.startsWith("/") -> origin + value
            else -> "$origin/$value"
        }
    }

    private suspend fun fetchCategories(session: Session, section: Section): List<Pair<String, String>> =
        runCatching {
            val action = if (section == Section.LIVE) "get_genres" else "get_categories"
            val url = "${session.endpoint}?type=${section.type}&action=$action&token=${session.token}&JsHttpRequest=1-xml"
            val json = parseJson(HttpClientProvider.getQuick(url, authHeaders(session)).body) ?: return@runCatching emptyList()
            val arr = json.optJSONObject("js")?.let { jsArrayOrWrapped(it) } ?: jsArrayOrWrapped(json)
            (0 until arr.length()).mapNotNull { i ->
                val g = arr.optJSONObject(i) ?: return@mapNotNull null
                val id = g.opt("id")?.toString() ?: g.opt("category_id")?.toString() ?: return@mapNotNull null
                val title = g.optString("title").ifBlank { g.optString("name") }
                    .ifBlank { g.optString("category_name") }.ifBlank { "Uncategorized" }
                id to title
            }
        }.getOrDefault(emptyList())

    private data class PageResult(val items: JSONArray, val totalItems: Int, val maxPageItems: Int)

    /**
     * Fetches every page of one category. The portal serves 14 rows per page
     * at ~2.5s each, so sequential paging of a large list takes minutes; pages
     * are fetched concurrently with a shared permit pool instead. `total_items`
     * / `max_page_items` from page 1 bound the page count; portals that omit
     * them fall back to walking pages until an empty one.
     */
    private suspend fun orderedPages(
        session: Session,
        section: Section,
        categoryId: String,
        semaphore: Semaphore
    ): List<JSONArray> = coroutineScope {
        val first = semaphore.withPermit { orderedPageWithRetry(session, section, categoryId, 1) }
            ?: return@coroutineScope emptyList()
        val pages = ArrayList<JSONArray>().apply { add(first.items) }
        val total = first.totalItems
        val perPage = first.maxPageItems
        if (total > 0 && perPage > 0) {
            val lastPage = ((total + perPage - 1) / perPage).coerceIn(1, MAX_PAGES)
            var start = 2
            while (start <= lastPage) {
                val end = minOf(lastPage, start + PAGE_FETCH_CHUNK - 1)
                val batch = (start..end).map { page ->
                    async { semaphore.withPermit { orderedPageWithRetry(session, section, categoryId, page)?.items } }
                }.awaitAll()
                batch.filterNotNull().forEach { pages.add(it) }
                start = end + 1
            }
        } else {
            var page = 2
            while (page <= MAX_PAGES) {
                val items = semaphore.withPermit { orderedPageWithRetry(session, section, categoryId, page) }?.items
                if (items == null || items.length() == 0) break
                pages.add(items)
                page++
            }
        }
        pages
    }

    private suspend fun orderedPageWithRetry(
        session: Session,
        section: Section,
        categoryId: String,
        page: Int
    ): PageResult? = orderedPage(session, section, categoryId, page)
        ?: orderedPage(session, section, categoryId, page)

    private suspend fun orderedPage(
        session: Session,
        section: Section,
        categoryId: String,
        page: Int
    ): PageResult? = runCatching {
        val categoryParam = if (section == Section.LIVE) "genre" else "category"
        val sort = if (section == Section.LIVE) "number" else "added"
        val url = "${session.endpoint}?type=${section.type}&action=get_ordered_list&$categoryParam=$categoryId&p=$page" +
            "&token=${session.token}&sortby=$sort&fav=0&hd=0&not_ended=0&JsHttpRequest=1-xml"
        val json = parseJson(HttpClientProvider.getString(url, authHeaders(session))) ?: return@runCatching null
        val jsObj = json.optJSONObject("js")
        val arr = jsObj?.optJSONArray("data")
            ?: json.optJSONArray("data")
            ?: jsObj?.let { jsArrayOrWrapped(it) }
            ?: json.optJSONArray("js")
            ?: return@runCatching null
        val meta = jsObj ?: json
        PageResult(
            items = arr,
            totalItems = meta.opt("total_items").asIntOrNull() ?: 0,
            maxPageItems = meta.opt("max_page_items").asIntOrNull() ?: arr.length().coerceAtLeast(1)
        )
    }.getOrNull()

    private suspend fun resolveLink(session: Session, section: Section, cmd: String): String? {
        val cleaned = cleanCmd(cmd)
        val endpoints = linkedSetOf(session.endpoint).apply { addAll(siblingEndpoints(session.endpoint)) }
        for (endpoint in endpoints) {
            val result = runCatching {
                val url = "$endpoint?type=${section.type}&action=create_link&cmd=${URLEncoder.encode(cleaned, "UTF-8")}" +
                    "&series=&forced_storage=0&disable_ad=0&download=0&token=${session.token}&JsHttpRequest=1-xml"
                val json = parseJson(HttpClientProvider.getQuick(url, authHeaders(session)).body) ?: return@runCatching null
                val js = json.optJSONObject("js")
                val raw = js?.optString("cmd").orEmpty()
                    .ifBlank { js?.optString("StreamingURL").orEmpty() }
                    .ifBlank { js?.optString("url").orEmpty() }
                    .ifBlank { json.optString("cmd") }
                val resolved = cleanCmd(raw)
                resolved.takeIf { it.startsWith("http", true) }
            }.getOrNull()
            if (result != null) return result
        }
        return null
    }

    private suspend fun getProfile(session: Session): JSONObject? = runCatching {
        val url = "${session.endpoint}?type=stb&action=get_profile&hd=1&token=${session.token}&JsHttpRequest=1-xml"
        val json = parseJson(HttpClientProvider.getQuick(url, authHeaders(session)).body) ?: return@runCatching null
        json.optJSONObject("js") ?: json
    }.getOrNull()

    private suspend fun getMainInfo(session: Session): JSONObject? = runCatching {
        val url = "${session.endpoint}?type=account_info&action=get_main_info&token=${session.token}&JsHttpRequest=1-xml"
        val json = parseJson(HttpClientProvider.getQuick(url, authHeaders(session)).body) ?: return@runCatching null
        json.optJSONObject("js") ?: json
    }.getOrNull()

    /** Parses a Stalker response tolerantly (BOM, leading junk, trailing bytes). */
    private fun parseJson(body: String): JSONObject? {
        val trimmed = body.trim().removePrefix("\uFEFF")
        val start = trimmed.indexOf('{')
        if (start < 0) return null
        val end = trimmed.lastIndexOf('}')
        val slice = if (end > start) trimmed.substring(start, end + 1) else trimmed.substring(start)
        return runCatching { JSONObject(slice) }.getOrNull()
    }

    // ---- endpoint discovery ---------------------------------------------

    /**
     * Builds the ordered list of `load.php` / `portal.php` endpoints to try. Real
     * portals live at the origin root or under a path segment (`/c/`), and some
     * nest it under `server/` or `stalker_portal/server/`.
     */
    internal fun candidateLoadUrls(input: String): List<String> {
        val raw = input.trim().substringBefore('?').substringBefore('#')
        if (raw.isEmpty()) return emptyList()
        val withScheme = if (raw.startsWith("http://", true) || raw.startsWith("https://", true)) raw else "http://$raw"
        val uri = runCatching { java.net.URI(withScheme) }.getOrNull() ?: return emptyList()
        val scheme = uri.scheme ?: "http"
        val authority = uri.authority ?: return emptyList()
        val origin = "$scheme://$authority"
        val basePath = uri.path.orEmpty().trim('/')
        val files = listOf("load.php", "portal.php")

        val paths = LinkedHashSet<String>()
        if (basePath.endsWith("load.php") || basePath.endsWith("portal.php")) {
            paths.add("/$basePath")
            val dir = basePath.substringBeforeLast('/', "")
            val sibling = if (basePath.endsWith("load.php")) "portal.php" else "load.php"
            paths.add(if (dir.isEmpty()) "/$sibling" else "/$dir/$sibling")
        } else {
            val dirs = LinkedHashSet<String>()
            if (basePath.isNotEmpty()) dirs.add(basePath)
            dirs.add("")
            dirs.add("c")
            if (basePath.isNotEmpty()) dirs.add("$basePath/server")
            dirs.add("server")
            dirs.add("stalker_portal/server")
            for (d in dirs) {
                for (f in files) {
                    paths.add(if (d.isEmpty()) "/$f" else "/$d/$f")
                }
            }
        }
        return paths.map { origin + it }
    }

    private fun siblingEndpoints(endpoint: String): List<String> {
        val path = endpoint.substringBefore('?')
        return when {
            path.endsWith("/load.php") -> listOf(path.removeSuffix("/load.php") + "/portal.php")
            path.endsWith("/portal.php") -> listOf(path.removeSuffix("/portal.php") + "/load.php")
            else -> emptyList()
        }
    }

    // ---- helpers ---------------------------------------------------------

    private fun jsArrayOrWrapped(obj: JSONObject): JSONArray =
        obj.optJSONArray("js") ?: obj.optJSONArray("data") ?: JSONArray()

    private fun baseHeaders(mac: String, endpoint: String): Map<String, String> = mapOf(
        "User-Agent" to MAG_UA,
        "X-User-Agent" to "Model: MAG250; Link: Ethernet",
        "Cookie" to "mac=$mac; stb_lang=en; timezone=GMT",
        "Referer" to refererOf(endpoint),
        "Accept" to "*/*"
    )

    private fun authHeaders(session: Session): Map<String, String> {
        val cookie = buildString {
            append("mac=${session.mac}; stb_lang=en; timezone=GMT; token=${session.token}")
            if (session.cookies.isNotBlank()) append("; ").append(session.cookies)
        }
        return mapOf(
            "User-Agent" to MAG_UA,
            "X-User-Agent" to "Model: MAG250; Link: Ethernet",
            "Cookie" to cookie,
            "Referer" to refererOf(session.endpoint),
            "Authorization" to "Bearer ${session.token}",
            "Accept" to "*/*"
        )
    }

    private fun refererOf(endpoint: String): String =
        runCatching { java.net.URI(endpoint) }.getOrNull()?.let { u ->
            val path = u.path.orEmpty()
            val dir = path.substringBeforeLast('/', "").let { if (it.isEmpty()) "/" else "$it/" }
            "${u.scheme ?: "http"}://${u.authority}$dir"
        } ?: endpoint

    private fun cleanCmd(cmd: String): String {
        var value = cmd.trim()
        for (prefix in listOf("ffmpeg ", "ffrt3 ", "ffrt2 ", "ffrt ", "auto ", "mpv ")) {
            if (value.startsWith(prefix, ignoreCase = true)) {
                value = value.substring(prefix.length).trim()
                break
            }
        }
        return value
    }

    private fun String.toEpochSec(): Long? {
        val v = trim()
        if (v.isEmpty()) return null
        toLongOrNull()?.let { return if (it > 0) it else null }
        return runCatching {
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).parse(v)?.time?.div(1000)
        }.getOrNull()?.takeIf { it > 0 }
    }

    private fun Any?.asIntOrNull(): Int? = when (this) {
        is Number -> this.toInt()
        is String -> this.trim().toIntOrNull()
        else -> null
    }
}
