package com.kafi.iptv.data.remote

import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request

/**
 * Best-effort finder for video streams on a web page. Two modes:
 *  - [scanHtml]: regex-scans HTML / player config JSON for media URLs.
 *  - the live WebView interception in the UI (captures requests the page makes).
 *
 * It only surfaces openly-served links (m3u8/mpd/mp4/ts/...). It does not bypass
 * DRM, decrypt segments or circumvent access controls.
 */
object StreamFinder {

    data class FoundStream(val url: String, val kind: String, val source: String)

    data class PageScan(val finalUrl: String, val html: String, val streams: List<FoundStream>)

    private const val UA =
        "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"

    private val MEDIA_EXT = Regex(
        "https?://[^\\s\"'<>()\\\\]+?\\.(?:m3u8|m3u|mpd|mp4|m4v|mov|ts|mp3|m4a|aac|mkv|webm|flv)(?:\\?[^\\s\"'<>()\\\\]*)?",
        RegexOption.IGNORE_CASE
    )

    /** Classifies a URL as a stream kind, or null when it is not media-like. */
    fun kindOf(url: String): String? {
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        return when {
            path.endsWith(".m3u8") || path.endsWith(".m3u") -> "HLS"
            path.endsWith(".mpd") -> "DASH"
            path.endsWith(".mp4") || path.endsWith(".m4v") || path.endsWith(".mov") -> "MP4"
            path.endsWith(".ts") -> "MPEG-TS"
            path.endsWith(".mp3") || path.endsWith(".m4a") || path.endsWith(".aac") -> "MP3"
            path.endsWith(".mkv") -> "MKV"
            path.endsWith(".webm") -> "WebM"
            path.endsWith(".flv") -> "FLV"
            else -> null
        }
    }

    /** Regex-scans HTML or a player config for media URLs. */
    fun scanHtml(html: String, baseUrl: String? = null): List<FoundStream> {
        val normalized = html
            .replace("\\/", "/")
            .replace("\\u002F", "/")
            .replace("\\u002f", "/")
        val out = LinkedHashMap<String, FoundStream>()
        for (match in MEDIA_EXT.findAll(normalized)) {
            val raw = match.value.trimEnd('.', ',', ';', '\\', '\'', '"')
            if (raw.length > 2048) continue
            val url = absolute(raw, baseUrl)
            out.putIfAbsent(url, FoundStream(url, kindOf(url) ?: "Stream", "page"))
        }
        return out.values.toList()
    }

    /** Fetches a page and returns its HTML plus any media URLs found in it. */
    suspend fun fetchPage(url: String): PageScan = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url).header("User-Agent", UA).build()
        HttpClientProvider.client.newCall(request).execute().use { response ->
            val html = if (response.isSuccessful) response.body?.string().orEmpty() else ""
            val finalUrl = response.request.url.toString()
            PageScan(finalUrl, html, scanHtml(html, finalUrl))
        }
    }

    private fun absolute(url: String, base: String?): String {
        if (base.isNullOrBlank()) return url
        return runCatching { URI(base).resolve(url).toString() }.getOrDefault(url)
    }
}
