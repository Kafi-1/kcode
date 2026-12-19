package com.kafi.iptv.data.remote

import com.kafi.iptv.data.model.AccountInfo
import com.kafi.iptv.data.model.ParsedChannel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale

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

    private const val RESOLVE_CONCURRENCY = 12
    private const val MAG_UA =
        "Mozilla/5.0 (QtEmbedded; U; Linux; C) AppleWebKit/533.3 (KHTML, like Gecko) MAG200 stbapp ver: 2 rev: 250 Safari/533.3"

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
        val cookies: String = ""
    )

    /** Accepts `00:1A:79:..`, `00-1a-79-..` or `001A79..` and returns `AA:BB:CC:DD:EE:FF`. */
    fun normalizeMac(mac: String): String {
        val cleaned = mac.trim().uppercase().replace('-', ':').replace(' ', ':')
        val hex = cleaned.replace(":", "").filter { it in '0'..'9' || it in 'A'..'F' }
        return if (hex.length == 12) hex.chunked(2).joinToString(":") else cleaned
    }

    suspend fun fetchChannels(input: String, mac: String, maxChannels: Int = 2000): List<ParsedChannel> =
        withContext(Dispatchers.IO) {
            val session = handshake(input, normalizeMac(mac))
                ?: error("Failed to handshake with Stalker portal — check portal URL, MAC authorization and network reachability")
            val content = fetchSectionInternal(session, Section.LIVE, maxChannels)
            resolveAll(session, Section.LIVE, content.channels)
        }

    /** Fetches live, VOD and series for the tester using one handshake. */
    suspend fun fetchAllSections(
        input: String,
        mac: String,
        maxPerSection: Int = 3000
    ): Map<Section, SectionContent> = withContext(Dispatchers.IO) {
        val session = handshake(input, normalizeMac(mac))
            ?: error("Failed to handshake with Stalker portal — check portal URL, MAC authorization and network reachability")
        Section.entries.associateWith { section ->
            runCatching { fetchSectionInternal(session, section, maxPerSection) }
                .getOrDefault(SectionContent(emptyList(), emptyList()))
        }
    }

    suspend fun fetchAccountInfo(input: String, mac: String): AccountInfo = withContext(Dispatchers.IO) {
        val session = handshake(input, normalizeMac(mac))
            ?: error("Failed to handshake with Stalker portal — check portal URL, MAC authorization and network reachability")
        val profile = getProfile(session) ?: error("Profile request failed")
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

    private suspend fun handshake(input: String, mac: String): Session? {
        for (endpoint in candidateLoadUrls(input)) {
            handshakeAt(endpoint, mac)?.let { return it }
        }
        return null
    }

    private suspend fun handshakeAt(endpoint: String, mac: String): Session? = runCatching {
        val url = "$endpoint?type=stb&action=handshake&token=&JsHttpRequest=1-xml"
        val resp = HttpClientProvider.get(url, baseHeaders(mac, endpoint))
        val json = JSONObject(resp.body)
        val token = json.optJSONObject("js")?.optString("token").orEmpty().ifBlank { json.optString("token") }
        if (token.isBlank()) return@runCatching null
        val cookies = resp.headers.values("Set-Cookie")
            .mapNotNull { it.substringBefore(';').trim().takeIf { c -> c.contains('=') } }
            .distinct()
            .joinToString("; ")
        Session(endpoint, mac, token, cookies)
    }.getOrNull()

    private suspend fun fetchSectionInternal(session: Session, section: Section, maxItems: Int): SectionContent {
        val categories = fetchCategories(session, section).ifEmpty { listOf("*" to "All") }
        val out = ArrayList<ParsedChannel>()
        val seen = HashSet<String>()
        val contentType = when (section) {
            Section.LIVE -> "LIVE"
            Section.VOD -> "VOD"
            Section.SERIES -> "SERIES"
        }

        for ((categoryId, categoryTitle) in categories) {
            var page = 1
            while (out.size < maxItems) {
                val items = orderedList(session, section, categoryId, page) ?: break
                if (items.length() == 0) break
                for (idx in 0 until items.length()) {
                    val item = items.optJSONObject(idx) ?: continue
                    val rawCmd = item.optString("cmd")
                    val id = item.opt("id")?.toString().orEmpty()
                    if (rawCmd.isBlank() && id.isBlank()) continue
                    val cmd = cleanCmd(rawCmd).ifBlank {
                        if (id.isNotBlank()) "http://localhost/ch/${id}_" else ""
                    }
                    val key = if (cmd.isNotBlank()) cmd else "id:$id"
                    if (!seen.add(key)) continue
                    val name = item.optString("name").ifBlank { item.optString("title") }.ifBlank { "Channel" }
                    val logo = item.optString("logo").ifBlank { item.optString("favicon") }
                        .ifBlank { item.optString("screenshot_uri") }.ifBlank { null }
                    val number = item.opt("number")?.toString()
                    out.add(
                        ParsedChannel(
                            name = name,
                            streamUrl = cmd,
                            logoUrl = logo,
                            category = categoryTitle,
                            channelNumber = number,
                            tvgName = name,
                            extraAttrs = mapOf(
                                "portal" to session.endpoint,
                                "mac" to session.mac,
                                "cmd" to cmd,
                                "contentType" to contentType
                            )
                        )
                    )
                    if (out.size >= maxItems) break
                }
                page++
                if (page > 200) break
            }
        }
        return SectionContent(categories, out)
    }

    private suspend fun fetchCategories(session: Session, section: Section): List<Pair<String, String>> =
        runCatching {
            val action = if (section == Section.LIVE) "get_genres" else "get_categories"
            val url = "${session.endpoint}?type=${section.type}&action=$action&JsHttpRequest=1-xml"
            val json = JSONObject(HttpClientProvider.getString(url, authHeaders(session)))
            val arr = json.optJSONObject("js")?.let { jsArrayOrWrapped(it) } ?: jsArrayOrWrapped(json)
            (0 until arr.length()).mapNotNull { i ->
                val g = arr.optJSONObject(i) ?: return@mapNotNull null
                val id = g.opt("id")?.toString() ?: g.opt("category_id")?.toString() ?: return@mapNotNull null
                val title = g.optString("title").ifBlank { g.optString("name") }
                    .ifBlank { g.optString("category_name") }.ifBlank { "Uncategorized" }
                id to title
            }
        }.getOrDefault(emptyList())

    private suspend fun orderedList(
        session: Session,
        section: Section,
        categoryId: String,
        page: Int
    ): JSONArray? = runCatching {
        val categoryParam = if (section == Section.LIVE) "genre" else "category"
        val sort = if (section == Section.LIVE) "number" else "added"
        val url = "${session.endpoint}?type=${section.type}&action=get_ordered_list&$categoryParam=$categoryId&p=$page" +
            "&sortby=$sort&fav=0&hd=0&not_ended=0&JsHttpRequest=1-xml"
        val json = JSONObject(HttpClientProvider.getString(url, authHeaders(session)))
        val jsObj = json.optJSONObject("js")
        jsObj?.optJSONArray("data")
            ?: json.optJSONArray("data")
            ?: jsObj?.let { jsArrayOrWrapped(it) }
            ?: json.optJSONArray("js")
    }.getOrNull()

    private suspend fun resolveLink(session: Session, section: Section, cmd: String): String? {
        val cleaned = cleanCmd(cmd)
        val endpoints = linkedSetOf(session.endpoint).apply { addAll(siblingEndpoints(session.endpoint)) }
        for (endpoint in endpoints) {
            val result = runCatching {
                val url = "$endpoint?type=${section.type}&action=create_link&cmd=${URLEncoder.encode(cleaned, "UTF-8")}" +
                    "&series=&forced_storage=0&disable_ad=0&download=0&JsHttpRequest=1-xml"
                val json = JSONObject(HttpClientProvider.getString(url, authHeaders(session)))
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

    private suspend fun resolveAll(
        session: Session,
        section: Section,
        channels: List<ParsedChannel>
    ): List<ParsedChannel> {
        if (channels.isEmpty()) return channels
        val gate = Semaphore(RESOLVE_CONCURRENCY)
        return coroutineScope {
            channels.map { ch ->
                async(Dispatchers.IO) {
                    val cmd = cleanCmd(ch.extraAttrs["cmd"].orEmpty())
                    val resolved = when {
                        cmd.isBlank() -> ch.streamUrl
                        cmd.startsWith("http", true) && !cmd.contains("localhost", true) -> cmd
                        else -> gate.withPermit { resolveLink(session, section, cmd) } ?: ch.streamUrl
                    }
                    if (resolved == ch.streamUrl) ch else ch.copy(streamUrl = resolved)
                }
            }.awaitAll()
        }
    }

    private suspend fun getProfile(session: Session): JSONObject? = runCatching {
        val url = "${session.endpoint}?type=stb&action=get_profile&hd=1&token=${session.token}&JsHttpRequest=1-xml"
        val json = JSONObject(HttpClientProvider.getString(url, authHeaders(session)))
        json.optJSONObject("js") ?: json
    }.getOrNull()

    private suspend fun getMainInfo(session: Session): JSONObject? = runCatching {
        val url = "${session.endpoint}?type=account_info&action=get_main_info&JsHttpRequest=1-xml"
        val json = JSONObject(HttpClientProvider.getString(url, authHeaders(session)))
        json.optJSONObject("js") ?: json
    }.getOrNull()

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
            "${u.scheme ?: "http"}://${u.authority}/"
        } ?: endpoint

    private fun cleanCmd(cmd: String): String = cmd.trim().removePrefix("ffmpeg ").trim()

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
