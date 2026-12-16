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
 * specific: some portals work fully, others need different headers or refuse
 * non-STB clients. We never claim universal compatibility.
 *
 * The user supplies a portal base such as `http://host:port/c/` and a MAC
 * address. No credentials are logged.
 */
object MacPortalClient {

    private const val MAX_RESOLVE = 400
    private const val MAG_UA =
        "Mozilla/5.0 (QtEmbedded; U; Linux; C) AppleWebKit/533.3 (KHTML, like Gecko) MAG200 stbapp ver: 2 rev: 250 Safari/533.3"

    data class Session(val base: String, val mac: String, val token: String)

    suspend fun fetchChannels(base: String, mac: String, maxChannels: Int = 2000): List<ParsedChannel> =
        withContext(Dispatchers.IO) {
            val norm = normalize(base)
            val session = handshake(norm, mac) ?: return@withContext emptyList()

            val genres = fetchGenres(norm, session).ifEmpty { listOf("*" to "All") }
            val out = ArrayList<ParsedChannel>()
            var resolved = 0

            for ((genreId, genreTitle) in genres) {
                var page = 1
                while (out.size < maxChannels) {
                    val items = orderedList(norm, session, genreId, page) ?: break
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
                            resolveLink(norm, session, cmd) ?: cmd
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
                                extraAttrs = mapOf("portal" to norm, "mac" to mac, "cmd" to cmd)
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

    suspend fun fetchAccountInfo(base: String, mac: String): AccountInfo = withContext(Dispatchers.IO) {
        val norm = normalize(base)
        val session = handshake(norm, mac)
            ?: error("Handshake failed — check portal URL and MAC")
        val profile = getProfile(norm, session)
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
                profile.optString("name").takeIf { it.isNotBlank() }?.let { put("name", it) }
                profile.optString("portal_url").takeIf { it.isNotBlank() }?.let { put("portal", it) }
            }
        )
    }

    /** Resolves a Stalker command into a real playable URL (best effort). */
    suspend fun resolveStream(base: String, mac: String, cmd: String): String? {
        if (cmd.startsWith("http", true)) return cmd
        val norm = normalize(base)
        val session = handshake(norm, mac) ?: return null
        return resolveLink(norm, session, cmd)
    }

    // ---- protocol steps --------------------------------------------------

    private suspend fun handshake(base: String, mac: String): Session? = runCatching {
        val url = "${loadUrl(base)}?type=stb&action=handshake&token=&JsHttpRequest=1-xml"
        val json = JSONObject(HttpClientProvider.getString(url, baseHeaders(mac)))
        val token = json.optJSONObject("js")?.optString("token").orEmpty()
            .ifBlank { json.optString("token") }
        if (token.isBlank()) null else Session(base, mac, token)
    }.getOrNull()

    private suspend fun fetchGenres(base: String, session: Session): List<Pair<String, String>> =
        runCatching {
            val url = "${loadUrl(base)}?type=itv&action=get_genres&JsHttpRequest=1-xml"
            val json = JSONObject(HttpClientProvider.getString(url, authHeaders(session)))
            val arr = json.optJSONObject("js")?.let { jsArrayOrWrapped(it) } ?: jsArrayOrWrapped(json)
            (0 until arr.length()).mapNotNull { i ->
                val g = arr.optJSONObject(i) ?: return@mapNotNull null
                val id = g.opt("id")?.toString() ?: return@mapNotNull null
                id to g.optString("title").ifBlank { g.optString("name") }.ifBlank { "Uncategorized" }
            }
        }.getOrDefault(emptyList())

    private suspend fun orderedList(
        base: String,
        session: Session,
        genre: String,
        page: Int
    ): JSONArray? = runCatching {
        val url = "${loadUrl(base)}?type=itv&action=get_ordered_list&genre=$genre&p=$page&JsHttpRequest=1-xml"
        val json = JSONObject(HttpClientProvider.getString(url, authHeaders(session)))
        json.optJSONObject("js")?.optJSONArray("data") ?: json.optJSONArray("data")
    }.getOrNull()

    private suspend fun resolveLink(base: String, session: Session, cmd: String): String? = runCatching {
        val encoded = java.net.URLEncoder.encode(cmd, "UTF-8")
        val url = "${portalUrl(base)}?type=itv&action=create_link&cmd=$encoded&series=&forced_storage=&disable_ad=0&download=0&JsHttpRequest=1-xml"
        val json = JSONObject(HttpClientProvider.getString(url, authHeaders(session)))
        val js = json.optJSONObject("js")
        val raw = js?.optString("cmd").orEmpty()
            .ifBlank { js?.optString("StreamingURL").orEmpty() }
            .ifBlank { json.optString("cmd") }
        raw.removePrefix("ffmpeg ").trim().takeIf { it.startsWith("http", true) }
    }.getOrNull()

    private suspend fun getProfile(base: String, session: Session): JSONObject? = runCatching {
        val url = "${loadUrl(base)}?type=stb&action=get_profile&JsHttpRequest=1-xml"
        val json = JSONObject(HttpClientProvider.getString(url, authHeaders(session)))
        json.optJSONObject("js") ?: json
    }.getOrNull()

    // ---- helpers ---------------------------------------------------------

    private fun jsArrayOrWrapped(obj: JSONObject): JSONArray =
        obj.optJSONArray("js") ?: obj.optJSONArray("data") ?: JSONArray()

    private fun normalize(url: String): String {
        var s = url.trim()
        if (!s.startsWith("http://", true) && !s.startsWith("https://", true)) s = "http://$s"
        return if (s.endsWith("/")) s else "$s/"
    }

    private fun loadUrl(base: String) = "${base}server/load.php"
    private fun portalUrl(base: String) = "${base}portal.php"

    private fun baseHeaders(mac: String): Map<String, String> = mapOf(
        "User-Agent" to MAG_UA,
        "X-User-Agent" to "Model: MAG250; Link: WiFi",
        "Cookie" to "mac=$mac; stb_lang=en; timezone=Europe/London",
        "Accept" to "*/*"
    )

    private fun authHeaders(session: Session): Map<String, String> =
        baseHeaders(session.mac) + ("Authorization" to "Bearer ${session.token}")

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