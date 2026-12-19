package com.kafi.iptv.data.remote

import com.kafi.iptv.data.model.AccountInfo
import com.kafi.iptv.data.model.ParsedChannel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * Xtream Codes API client: live TV, VOD (movies), series, categories and account
 * information. Credentials are never logged. Tolerant of missing fields.
 */
object XtreamClient {

    suspend fun fetchLiveChannels(
        serverUrl: String,
        username: String,
        password: String
    ): List<ParsedChannel> = fetchStreams(
        serverUrl, username, password,
        categoriesAction = "get_live_categories",
        streamsAction = "get_live_streams",
        urlFor = { base, id, _ -> "$base/live/$username/$password/$id.m3u8" }
    )

    suspend fun fetchVodChannels(
        serverUrl: String,
        username: String,
        password: String
    ): List<ParsedChannel> = fetchStreams(
        serverUrl, username, password,
        categoriesAction = "get_vod_categories",
        streamsAction = "get_vod_streams",
        urlFor = { base, id, ext -> "$base/movie/$username/$password/$id.${ext ?: "mp4"}" }
    )

    /** Series catalog: total series count plus expanded episode channels. */
    data class SeriesContent(val seriesCount: Int, val episodes: List<ParsedChannel>)

    /**
     * Fetches series, expanding up to [maxSeries] series into episode channels
     * (each episode needs a per-series API call). Bounded to avoid hammering the
     * provider. Returns an empty list when the provider has no series.
     */
    suspend fun fetchSeriesChannels(
        serverUrl: String,
        username: String,
        password: String,
        maxSeries: Int = 40
    ): List<ParsedChannel> = fetchSeriesContent(serverUrl, username, password, maxSeries).episodes

    suspend fun fetchSeriesContent(
        serverUrl: String,
        username: String,
        password: String,
        maxSeries: Int = 40
    ): SeriesContent = withContext(Dispatchers.IO) {
        runCatching {
            val base = normalizeServer(serverUrl)
            val api = apiBase(base, username, password)
            val categories = runCatching {
                parseCategories(HttpClientProvider.getString("$api&action=get_series_categories"))
            }.getOrDefault(emptyMap())

            val seriesJson = runCatching {
                HttpClientProvider.getString("$api&action=get_series")
            }.getOrNull() ?: return@runCatching SeriesContent(0, emptyList())
            val series = JSONArray(seriesJson)

            val out = ArrayList<ParsedChannel>()
            val limit = minOf(series.length(), maxSeries)
            for (i in 0 until limit) {
                val s = series.optJSONObject(i) ?: continue
                val seriesId = s.opt("series_id")?.toString()?.takeIf { it.isNotBlank() } ?: continue
                val seriesName = s.optString("name").ifBlank { "Series $seriesId" }
                val cover = s.optString("cover").ifBlank { null }
                val category = categories[s.opt("category_id")?.toString()]

                val info = runCatching {
                    HttpClientProvider.getString("$api&action=get_series_info&series_id=$seriesId")
                }.getOrNull() ?: continue
                val episodes = JSONObject(info).optJSONObject("episodes") ?: continue
                for (seasonKey in episodes.keys()) {
                    val season = episodes.optJSONArray(seasonKey) ?: continue
                    for (e in 0 until season.length()) {
                        val ep = season.optJSONObject(e) ?: continue
                        val epId = ep.opt("id")?.toString()?.takeIf { it.isNotBlank() } ?: continue
                        val ext = ep.optString("container_extension").ifBlank { "mp4" }
                        val title = buildString {
                            append(seriesName)
                            ep.optString("title").takeIf { it.isNotBlank() }?.let { append(" — ").append(it) }
                            ep.opt("episode_num")?.toString()?.takeIf { it.isNotBlank() }?.let { append(" (S").append(seasonKey).append("E").append(it).append(")") }
                        }
                        out.add(
                            ParsedChannel(
                                name = title,
                                streamUrl = "$base/series/$username/$password/$epId.$ext",
                                logoUrl = ep.optString("movie_image").ifBlank { cover },
                                category = category,
                                tvgName = title,
                                extraAttrs = mapOf("contentType" to "SERIES")
                            )
                        )
                    }
                }
            }
            SeriesContent(series.length(), out)
        }.getOrDefault(SeriesContent(0, emptyList()))
    }

    /** Account info from the base `player_api.php` call (no `action`). */
    suspend fun fetchAccountInfo(
        serverUrl: String,
        username: String,
        password: String
    ): AccountInfo = withContext(Dispatchers.IO) {
        val base = normalizeServer(serverUrl)
        val api = apiBase(base, username, password)
        val json = JSONObject(HttpClientProvider.getString(api))
        val user = json.optJSONObject("user_info")
            ?: throw java.io.IOException("Invalid Xtream response: missing user_info")
        val server = json.optJSONObject("server_info") ?: JSONObject()

        val isTrial = user.opt("is_trial").asBool()
        val rawStatus = user.optString("status").ifBlank { if (isTrial) "Trial" else null }
        val formats = user.optJSONArray("allowed_output_formats")
            ?.let { arr -> (0 until arr.length()).mapNotNull { arr.optString(it).ifBlank { null } } }
            ?: emptyList()

        AccountInfo(
            provider = "Xtream Codes",
            status = rawStatus,
            isTrial = isTrial,
            accountId = user.optString("username").ifBlank { username },
            createdAtEpochSec = user.optString("created_at").toEpochSec(),
            expiresAtEpochSec = user.optString("exp_date").toEpochSec(),
            maxConnections = user.opt("max_connections").asIntOrNull(),
            activeConnections = user.opt("active_cons").asIntOrNull(),
            allowedFormats = formats,
            timezone = server.optString("timezone").ifBlank { null },
            extra = buildMap {
                user.optString("message").takeIf { it.isNotBlank() }?.let { put("message", it) }
                server.optString("server_protocol").takeIf { it.isNotBlank() }?.let { put("protocol", it) }
                server.optString("url").takeIf { it.isNotBlank() }?.let { put("server", it) }
            }
        )
    }

    // ---- internals -------------------------------------------------------

    private suspend fun fetchStreams(
        serverUrl: String,
        username: String,
        password: String,
        categoriesAction: String,
        streamsAction: String,
        urlFor: (base: String, id: String, ext: String?) -> String
    ): List<ParsedChannel> = withContext(Dispatchers.IO) {
        val base = normalizeServer(serverUrl)
        val api = apiBase(base, username, password)

        val categories = runCatching {
            parseCategories(HttpClientProvider.getString("$api&action=$categoriesAction"))
        }.getOrDefault(emptyMap())

        val streamsJson = HttpClientProvider.getString("$api&action=$streamsAction")
        val streams = JSONArray(streamsJson)

        val contentType = if (streamsAction.contains("vod")) "VOD" else "LIVE"
        val channels = ArrayList<ParsedChannel>(streams.length())
        for (i in 0 until streams.length()) {
            val obj = streams.optJSONObject(i) ?: continue
            val streamId = obj.opt("stream_id")?.toString()?.takeIf { it.isNotBlank() } ?: continue
            val name = obj.optString("name").ifBlank { "Channel $streamId" }
            val categoryId = obj.opt("category_id")?.toString()
            channels.add(
                ParsedChannel(
                    name = name,
                    streamUrl = urlFor(base, streamId, obj.optString("container_extension").ifBlank { null }),
                    logoUrl = obj.optString("stream_icon").ifBlank { null },
                    category = categories[categoryId],
                    tvgId = obj.optString("epg_channel_id").ifBlank { null },
                    tvgName = name,
                    channelNumber = obj.opt("num")?.toString(),
                    extraAttrs = mapOf("contentType" to contentType)
                )
            )
        }
        channels
    }

    private fun parseCategories(json: String): Map<String, String> {
        val array = JSONArray(json)
        val map = HashMap<String, String>(array.length())
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val id = obj.opt("category_id")?.toString() ?: continue
            map[id] = obj.optString("category_name").ifBlank { "Uncategorized" }
        }
        return map
    }

    private fun apiBase(base: String, username: String, password: String): String {
        val user = URLEncoder.encode(username, "UTF-8")
        val pass = URLEncoder.encode(password, "UTF-8")
        return "$base/player_api.php?username=$user&password=$pass"
    }

    private fun normalizeServer(url: String): String {
        var s = url.trim().trimEnd('/')
        if (!s.startsWith("http://", true) && !s.startsWith("https://", true)) {
            s = "http://$s"
        }
        return s
    }

    private fun String.toEpochSec(): Long? =
        toLongOrNull()?.takeIf { it > 0 }

    private fun Any?.asBool(): Boolean = when (this) {
        is Boolean -> this
        is Number -> this.toInt() != 0
        is String -> this == "1" || equals("true", true)
        else -> false
    }

    private fun Any?.asIntOrNull(): Int? = when (this) {
        is Number -> this.toInt()
        is String -> this.trim().toIntOrNull()
        else -> null
    }
}