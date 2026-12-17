package com.kafi.iptv.data.remote

import com.kafi.iptv.data.model.AccountInfo
import com.kafi.iptv.data.model.ParsedChannel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Best-effort MAG / Stalker portal client (handshake → token → profile →
 * genres → ordered list → create_link). The Stalker protocol is provider
 * specific, so the handshake is attempted across the endpoint paths real portals
 * commonly expose (`/c/`, `/server/load.php`, `/stalker_portal/server/load.php`,
 * `/load.php`) and the first one that returns a token is reused for the rest of
 * the session. We never claim universal compatibility.
 *
 * The user supplies a portal base such as `http://host:port/c/` (or just
 * `http://host:port`) and a MAC address. No credentials are logged.
 */
object MacPortalClient {

    private const val MAX_RESOLVE = 400
    private const val MAG_UA =
        "Mozilla/5.0 (QtEmbedded; U; Linux; C) AppleWebKit/533.3 (KHTML, like Gecko) MAG200 stbapp ver: 2 rev: 250 Safari/533.3"

    /** [endpoint] is the exact `load.php` URL that answered the handshake. */
    data class Session(val endpoint: String, val mac: String, val token: String)

    suspend fun fetchChannels(input: String, mac: String, maxChannels: Int = 2000): List<ParsedChannel> =
        withContext(Dispatchers.IO) {
            val session = handshake(input, mac) ?: return@withContext emptyList()

            val genres = fetchGenres(session).ifEmpty { listOf("*" to "All") }
            val out = ArrayList<ParsedChannel>()
            var resolved = 0

            for ((genreId, genreTitle) in genres) {
                var page = 1
                while (out.size < maxChannels) {
                    val items = orderedList(session, genreId, page) ?: break
                    if (items.length() == 0) break
                    for (idx in 0 until items.length()) {
                        val item = items.optJSONObject(idx) ?: continue
                        val cmd = item.optString("cmd")
                        if (cmd.isBlank()) continue
                        val name = item.optString("name").ifBlank { "Channel" }
                        val logo = item.optString("logo").ifBlank { item.optString("favicon") }.ifBlank { null }
                        val number = item.opt("number")?.toString()

                        val streamUrl = if (cmd.startsWith("http", true)) {
                            cmd
                        } else if (resolved < MAX_RESOLVE) {
                            resolved++
                            resolveLink(session, cmd) ?: cmd
                        } else {
                            cmd
                        }
                        out.add(
                            ParsedChannel(
                                name = name,
                                streamUrl = streamUrl,
                                logoUrl = logo,
                                category = genreTitle,
                                channelNumber = number,
                                tvgName = name,
                                extraAttrs = mapOf("portal" to session.endpoint, "mac" to mac, "cmd" to cmd)
                            )
                        )
                        if (out.size >= maxChannels) break
                    }
                    page++
                    if (page > 200) break
                }
            }
            out
        }

    suspend fun fetchAccountInfo(input: String, mac: String): AccountInfo = withContext(Dispatchers.IO) {
        val session = handshake(input, mac)
            ?: error("Failed to handshake with Stalker portal across tested endpoints — check portal URL, MAC authorization and network reachability")
        val profile = getProfile(session)
            ?: error("Profile request failed")

        val expiry = profile.optString("phone").ifBlank { profile.optString("expire_billing_date") }.toEpochSec()
        AccountInfo(
            provider = "MAC Portal",
            status = if (profile.optBoolean("blocked", false)) "Blocked" else "Active",
            accountId = mac,
            createdAtEpochSec = profile.optString("created").toEpochSec(),
            expiresAtEpochSec = expiry,
            maxConnections = profile.opt("max_connections").asIntOrNull(),
            activeConnections = null,
            allowedFormats = emptyList(),
            timezone = profile.optString("timezone").ifBlank { null },
            extra = buildMap {
                put("endpoint", session.endpoint)
                profile.optString("name").takeIf { it.isNotBlank() }?.let { put("name", it) }
                profile.optString("portal_url").takeIf { it.isNotBlank() }?.let { put("portal", it) }
            }
        )
    }

    /** Resolves a Stalker command into a real playable URL (best effort). */
    suspend fun resolveStream(input: String, mac: String, cmd: String): String? {
        if (cmd.startsWith("http", true)) return cmd
        val session = handshake(input, mac) ?: return null
        return resolveLink(session, cmd)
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
        val json = JSONObject(HttpClientProvider.getString(url, baseHeaders(mac)))
        val token = json.optJSONObject("js")?.optString("token").orEmpty().ifBlank { json.optString("token") }
        if (token.isBlank()) null else Session(endpoint, mac, token)
    }.getOrNull()

    private suspend fun fetchGenres(session: Session): List<Pair<String, String>> =
        runCatching {
            val url = "${session.endpoint}?type=itv&action=get_genres&JsHttpRequest=1-xml"
            val json = JSONObject(HttpClientProvider.getString(url, authHeaders(session)))
            val arr = json.optJSONObject("js")?.let { jsArrayOrWrapped(it) } ?: jsArrayOrWrapped(json)
            (0 until arr.length()).mapNotNull { i ->
                val g = arr.optJSONObject(i) ?: return@mapNotNull null
                val id = g.opt("id")?.toString() ?: return@mapNotNull null
                id to g.optString("title").ifBlank { g.optString("name") }.ifBlank { "Uncategorized" }
            }
        }.getOrDefault(emptyList())

    private suspend fun orderedList(session: Session, genre: String, page: Int): JSONArray? =
        runCatching {
            val url = "${session.endpoint}?type=itv&action=get_ordered_list&genre=$genre&p=$page" +
                "&series=&forced_storage=0&disable_ad=0&JsHttpRequest=1-xml"
            val json = JSONObject(HttpClientProvider.getString(url, authHeaders(session)))
            json.optJSONObject("js")?.optJSONArray("data") ?: json.optJSONArray("data")
        }.getOrNull()

    private suspend fun resolveLink(session: Session, cmd: String): String? = runCatching {
        val encoded = java.net.URLEncoder.encode(cmd, "UTF-8")
        val url = "${portalUrlFrom(session.endpoint)}?type=itv&action=create_link&cmd=$encoded" +
            "&series=&forced_storage=0&disable_ad=0&download=0&JsHttpRequest=1-xml"
        val json = JSONObject(HttpClientProvider.getString(url, authHeaders(session)))
        val js = json.optJSONObject("js")
        val raw = js?.optString("cmd").orEmpty()
            .ifBlank { js?.optString("StreamingURL").orEmpty() }
            .ifBlank { json.optString("cmd") }
        raw.removePrefix("ffmpeg ").trim().takeIf { it.startsWith("http", true) }
    }.getOrNull()

    private suspend fun getProfile(session: Session): JSONObject? = runCatching {
        val url = "${session.endpoint}?type=stb&action=get_profile&token=${session.token}&JsHttpRequest=1-xml"
        val json = JSONObject(HttpClientProvider.getString(url, authHeaders(session)))
        json.optJSONObject("js") ?: json
    }.getOrNull()

    // ---- endpoint discovery ---------------------------------------------

    /**
     * Builds the ordered list of `load.php` endpoints to try. Real portals live
     * either at the origin root or under a path segment (`/c/`), and some nest
     * it under `server/` or `stalker_portal/server/`.
     */
    internal fun candidateLoadUrls(input: String): List<String> {
        val raw = input.trim()
        if (raw.isEmpty()) return emptyList()
        val withScheme = if (raw.startsWith("http://", true) || raw.startsWith("https://", true)) raw else "http://$raw"
        val uri = runCatching { java.net.URI(withScheme) }.getOrNull() ?: return emptyList()
        val scheme = uri.scheme ?: "http"
        val authority = uri.authority ?: return emptyList()
        val origin = "$scheme://$authority"
        val basePath = uri.path.orEmpty().trim('/')

        val paths = LinkedHashSet<String>()
        if (basePath.endsWith("load.php")) {
            paths.add("/$basePath")
        } else {
            if (basePath.isNotEmpty()) {
                paths.add("/$basePath/load.php")
                paths.add("/$basePath/server/load.php")
            }
            paths.add("/server/load.php")
            paths.add("/stalker_portal/server/load.php")
            paths.add("/c/load.php")
            paths.add("/load.php")
        }
        return paths.map { origin + it }
    }

    /** Sibling `portal.php` next to the handshake `load.php` (used for create_link). */
    private fun portalUrlFrom(loadEndpoint: String): String =
        loadEndpoint.replace(Regex("/load\\.php$"), "/portal.php")

    // ---- helpers ---------------------------------------------------------

    private fun jsArrayOrWrapped(obj: JSONObject): JSONArray =
        obj.optJSONArray("js") ?: obj.optJSONArray("data") ?: JSONArray()

    private fun baseHeaders(mac: String): Map<String, String> = mapOf(
        "User-Agent" to MAG_UA,
        "X-User-Agent" to "Model: MAG250; Link: Ethernet",
        "Cookie" to "mac=$mac; stb_lang=en; timezone=GMT",
        "Accept" to "*/*"
    )

    private fun authHeaders(session: Session): Map<String, String> = mapOf(
        "User-Agent" to MAG_UA,
        "X-User-Agent" to "Model: MAG250; Link: Ethernet",
        "Cookie" to "mac=${session.mac}; stb_lang=en; timezone=GMT; token=${session.token}",
        "Authorization" to "Bearer ${session.token}",
        "Accept" to "*/*"
    )

    private fun String.toEpochSec(): Long? {
        val v = toLongOrNull() ?: return null
        return if (v > 0) v else null
    }

    private fun Any?.asIntOrNull(): Int? = when (this) {
        is Number -> this.toInt()
        is String -> this.trim().toIntOrNull()
        else -> null
    }
}
