package com.kafi.iptv.data.remote

import java.net.URI
import java.net.URLDecoder
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request

/**
 * Best-effort finder for video streams on a web page. Two modes:
 *  - [scanHtml]: scans HTML / player config JSON / script output for media URLs.
 *  - the live WebView interception in the UI (captures requests the page makes,
 *    including XHR/fetch URLs injected through a JS hook).
 *
 * It only surfaces openly-served links (m3u8/mpd/mp4/ts/...). It does not bypass
 * DRM, decrypt segments or circumvent access controls.
 */
object StreamFinder {

    data class FoundStream(
        val url: String,
        val kind: String,
        val source: String,
        /** Request headers captured from the page (Referer, Cookie, UA...). */
        val headers: Map<String, String> = emptyMap()
    )

    data class PageScan(val finalUrl: String, val html: String, val streams: List<FoundStream>)

    /**
     * Resolved structure of an HLS/DASH URL. [variants] are child URLs (HLS
     * variants or DASH BaseURLs), [segments] are media segments (HLS) or segment
     * template lines (DASH), and [notes] are human-readable labels.
     */
    data class StreamInfo(
        val url: String,
        val isMaster: Boolean,
        val variants: List<String> = emptyList(),
        val segments: List<String> = emptyList(),
        val format: String = "HLS",
        val notes: List<String> = emptyList()
    )

    /** Wide category used by the finder menu: MP4, HLS (m3u8/m3u/mpd/ts) or VTT. */
    fun categoryOf(kind: String): String = when (kind) {
        "MP4", "M4V", "MOV" -> "MP4"
        "VTT" -> "VTT"
        else -> "HLS" // HLS/DASH/TS and anything streamy
    }

    private const val UA =
        "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"

    private const val EXT_GROUP =
        "(?:m3u8|m3u|mpd|mp4|m4v|mov|ts|mp3|m4a|aac|mkv|webm|flv)"

    private val MEDIA_EXT = Regex(
        "https?://[^\\s\"'<>()\\\\]+?\\.$EXT_GROUP(?:\\?[^\\s\"'<>()\\\\]*)?",
        RegexOption.IGNORE_CASE
    )

    private val PROTO_REL_EXT = Regex(
        "(?<![\\w:/])//[^\\s\"'<>()\\\\]+?\\.$EXT_GROUP(?:\\?[^\\s\"'<>()\\\\]*)?",
        RegexOption.IGNORE_CASE
    )

    private val RELATIVE_EXT = Regex(
        "[\"'(=]\\s*([^\\s\"'<>()\\\\]+\\.$EXT_GROUP(?:\\?[^\\s\"'<>()\\\\]*)?)",
        RegexOption.IGNORE_CASE
    )

    private val ENCODED_PARAM = Regex(
        "[?&](?:url|src|file|link|stream|source|path|playlist)=(https?%3A%2F%2F[^&\"'<>\\s]+)",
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
            path.endsWith(".vtt") -> "VTT"
            else -> null
        }
    }

    /** Loose guess for extensionless URLs reported by page scripts. */
    fun guessKind(url: String): String? {
        kindOf(url)?.let { return it }
        val lower = url.lowercase()
        return when {
            lower.contains("m3u8") || lower.contains("mpegurl") -> "HLS"
            lower.contains(".mpd") || lower.contains("dash+xml") ||
                (lower.contains("manifest") && lower.contains("dash")) ||
                lower.contains("/dash/") || lower.contains("type=dash") -> "DASH"
            lower.contains("m3u") || lower.contains(".hls") || lower.contains("type=hls") -> "HLS"
            lower.contains("type=mp4") -> "MP4"
            else -> null
        }
    }

    /**
     * Fetches an HLS or DASH URL and reports its structure: master vs media for
     * HLS (variant / segment URLs resolved to absolute), BaseURLs, representation
     * labels and segment templates for DASH. Returns null when unreadable or not
     * a playlist/manifest.
     */
    suspend fun inspect(url: String, headers: Map<String, String> = emptyMap()): StreamInfo? =
        withContext(Dispatchers.IO) {
            runCatching {
                val reqHeaders = HashMap(headers)
                if (reqHeaders["User-Agent"].isNullOrBlank()) reqHeaders["User-Agent"] = UA
                val text = HttpClientProvider.getString(url, reqHeaders)
                val lower = text.lowercase()
                val path = url.substringBefore('?').substringBefore('#').lowercase()
                val isDash = path.endsWith(".mpd") || lower.contains("<mpd") ||
                    lower.contains("application/dash+xml")
                if (isDash) return@runCatching inspectDash(url, text)
                val playlistLike = path.endsWith(".m3u8") || path.endsWith(".m3u") ||
                    lower.contains("#extm3u") || lower.contains("#ext-x-")
                if (!playlistLike) return@runCatching null
                val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
                val isMaster = lower.contains("#ext-x-stream-inf")
                if (isMaster) {
                    val variants = lines.filter { !it.startsWith("#") }.map { absolute(it, url) }
                    StreamInfo(url, isMaster = true, variants = variants, format = "HLS")
                } else {
                    val segments = lines.filter { !it.startsWith("#") }.map { absolute(it, url) }
                    StreamInfo(url, isMaster = false, segments = segments, format = "HLS")
                }
            }.getOrNull()
        }

    private fun inspectDash(url: String, text: String): StreamInfo {
        val baseUrls = Regex("<BaseURL[^>]*>([^<]+)</BaseURL>", RegexOption.IGNORE_CASE)
            .findAll(text)
            .map { absolute(it.groupValues[1].trim(), url) }
            .filter { it.startsWith("http", true) }
            .toList()
        val reps = Regex("<Representation\\b[^>]*>", RegexOption.IGNORE_CASE)
            .findAll(text)
            .map { match ->
                val tag = match.value
                buildList {
                    attr(tag, "id")?.takeIf { it.isNotBlank() }?.let { add("id=$it") }
                    val w = attr(tag, "width")
                    val h = attr(tag, "height")
                    if (w != null && h != null) add("${w}x$h") else h?.let { add("${it}p") }
                    attr(tag, "bandwidth")?.toLongOrNull()?.let {
                        add(String.format(Locale.US, "%.1f Mbps", it / 1_000_000.0))
                    }
                    attr(tag, "codecs")?.takeIf { it.isNotBlank() }?.let { add(it) }
                    attr(tag, "mimeType")?.takeIf { it.isNotBlank() }?.let { add(it) }
                }.joinToString(" · ")
            }
            .filter { it.isNotBlank() }
            .toList()
        val templates = Regex("<SegmentTemplate\\b[^>]*>", RegexOption.IGNORE_CASE)
            .findAll(text)
            .map { match ->
                val tag = match.value
                listOfNotNull(
                    attr(tag, "media")?.let { "media: $it" },
                    attr(tag, "initialization")?.let { "init: $it" },
                    attr(tag, "duration")?.let { "duration: $it" },
                    attr(tag, "startNumber")?.let { "startNumber: $it" }
                ).joinToString(" | ")
            }
            .filter { it.isNotBlank() }
            .toList()
        return StreamInfo(
            url = url,
            isMaster = reps.size > 1 || baseUrls.isNotEmpty(),
            variants = baseUrls,
            segments = templates,
            format = "DASH",
            notes = reps
        )
    }

    private fun attr(tag: String?, name: String): String? = tag?.let {
        Regex("\\b$name\\s*=\\s*[\"']([^\"']*)[\"']", RegexOption.IGNORE_CASE)
            .find(it)?.groupValues?.getOrNull(1)
    }

    /** Quick reachability probe used by the batch "check" action. */
    suspend fun probe(url: String, headers: Map<String, String> = emptyMap()): Boolean =
        withContext(Dispatchers.IO) {
            runCatching {
                val builder = Request.Builder().url(url)
                val ua = headers["User-Agent"]?.takeIf { it.isNotBlank() } ?: UA
                builder.header("User-Agent", ua)
                headers.forEach { (k, v) ->
                    if (!k.equals("User-Agent", ignoreCase = true) && v.isNotBlank()) builder.header(k, v)
                }
                HttpClientProvider.client.newCall(builder.build()).execute().use { r ->
                    r.isSuccessful || r.code == 206 || r.code == 405
                }
            }.getOrDefault(false)
        }

    /** Regex-scans HTML or a player config for media URLs. */
    fun scanHtml(html: String, baseUrl: String? = null): List<FoundStream> {
        val normalized = html
            .replace("\\/", "/")
            .replace("\\u002F", "/")
            .replace("\\u002f", "/")
            .replace("&amp;", "&")
        val out = LinkedHashMap<String, FoundStream>()
        fun add(rawUrl: String, source: String) {
            val cleaned = rawUrl.trim().trimEnd('.', ',', ';', '\\', '\'', '"')
            if (cleaned.length < 6 || cleaned.length > 2048) return
            val url = absolute(cleaned, baseUrl)
            if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return
            val kind = kindOf(url) ?: guessKind(url) ?: return
            out.putIfAbsent(url, FoundStream(url, kind, source))
        }
        for (m in MEDIA_EXT.findAll(normalized)) add(m.value, "page")
        val scheme = baseUrl?.substringBefore("://")?.takeIf { it.startsWith("http", true) } ?: "https"
        for (m in PROTO_REL_EXT.findAll(normalized)) add("$scheme:${m.value}", "page")
        for (m in RELATIVE_EXT.findAll(normalized)) {
            val candidate = m.groupValues[1]
            if (candidate.startsWith("http", true) || candidate.startsWith("//")) continue
            add(candidate, "page")
        }
        for (m in ENCODED_PARAM.findAll(normalized)) {
            val decoded = runCatching { URLDecoder.decode(m.groupValues[1], "UTF-8") }.getOrNull() ?: continue
            add(decoded, "param")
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
