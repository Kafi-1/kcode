package com.kafi.iptv.data.parser

import com.kafi.iptv.data.model.ParsedChannel

/**
 * Parses an "index" / directory listing into playable items. Handles:
 *  - JSON indexes (delegates to [JsonPlaylistParser]).
 *  - Plain lists of direct media URLs (one per line).
 *  - HTML/plain listings containing direct media links.
 *
 * Crawling is bounded: links are matched by media extension and the result is
 * capped, so a hostile or huge directory cannot exhaust memory. No recursion is
 * performed.
 */
object IndexPlaylistParser {

    private val MEDIA_EXT = Regex(
        "https?://[^\\s\"'<>()]+\\.(?:m3u8|m3u|mpd|ts|mp4|m4v|mkv|avi|mov|webm)(?:\\?[^\\s\"'<>()]*)?",
        RegexOption.IGNORE_CASE
    )

    private const val MAX_ITEMS = 2000

    fun parse(content: String, baseUrl: String? = null): List<ParsedChannel> {
        val trimmed = content.trimStart()
        // JSON index → reuse the flexible JSON parser.
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            val fromJson = runCatching { JsonPlaylistParser.parse(content) }.getOrDefault(emptyList())
            if (fromJson.isNotEmpty()) return fromJson
        }

        val seen = LinkedHashSet<String>()
        val result = ArrayList<ParsedChannel>()

        for (match in MEDIA_EXT.findAll(content)) {
            val url = match.value.trimEnd('.', ',', ';')
            if (url.length > 2048) continue
            if (!seen.add(url)) continue
            result.add(
                ParsedChannel(
                    name = url.substringAfterLast('/').substringBefore('?').ifBlank { "Stream" },
                    streamUrl = url
                )
            )
            if (result.size >= MAX_ITEMS) break
        }

        // Fall back to single-line URL lists (no extension match required).
        if (result.isEmpty()) {
            for (line in content.lineSequence()) {
                val candidate = line.trim()
                if (!candidate.startsWith("http", true)) continue
                if (candidate.length > 2048) continue
                if (!seen.add(candidate)) continue
                result.add(
                    ParsedChannel(
                        name = candidate.substringAfterLast('/').substringBefore('?').ifBlank { "Stream" },
                        streamUrl = candidate
                    )
                )
                if (result.size >= MAX_ITEMS) break
            }
        }

        return result
    }
}