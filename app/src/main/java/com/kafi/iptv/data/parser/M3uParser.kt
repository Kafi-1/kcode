package com.kafi.iptv.data.parser

import com.kafi.iptv.data.model.ParsedChannel

/**
 * Tolerant M3U/M3U8 parser. Malformed lines are skipped rather than crashing the
 * whole import. Runs synchronously; callers should invoke it off the main thread.
 */
object M3uParser {

    private val ATTR_REGEX = Regex("([A-Za-z0-9_-]+)=\"([^\"]*)\"")

    private val KNOWN_ATTRS = setOf(
        "tvg-id", "tvg-name", "tvg-logo", "group-title",
        "tvg-language", "tvg-country", "tvg-chno"
    )

    fun isProbablyM3u(content: String): Boolean {
        // Scan a generous prefix, not just the very start: many playlists begin
        // with comment/credit lines before the first #EXTM3U or #EXTINF.
        val head = content.take(8192)
        return head.contains("#EXTM3U", ignoreCase = true) ||
            head.contains("#EXTINF", ignoreCase = true)
    }

    fun parse(content: String, onProgress: ((Int) -> Unit)? = null): List<ParsedChannel> {
        val text = content.removePrefix("\uFEFF")
        val result = ArrayList<ParsedChannel>(256)

        var pendingName: String? = null
        var attrs: Map<String, String> = emptyMap()
        var userAgent: String? = null
        var referer: String? = null
        var group: String? = null
        var count = 0

        fun reset() {
            pendingName = null
            attrs = emptyMap()
            userAgent = null
            referer = null
            group = null
        }

        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue

            when {
                line.startsWith("#EXTM3U", true) -> Unit

                line.startsWith("#EXTINF", true) -> {
                    val info = line.substringAfter(':', "")
                    val commaIdx = firstUnquotedComma(info)
                    val meta = if (commaIdx >= 0) info.substring(0, commaIdx) else info
                    val name = if (commaIdx >= 0) info.substring(commaIdx + 1).trim() else ""
                    attrs = ATTR_REGEX.findAll(meta)
                        .associate { it.groupValues[1].lowercase() to it.groupValues[2] }
                    pendingName = name.ifBlank { attrs["tvg-name"].orEmpty() }.ifBlank { "Unknown" }
                }

                line.startsWith("#EXTGRP", true) ->
                    group = line.substringAfter(':', "").trim().ifBlank { null }

                line.startsWith("#EXTVLCOPT", true) -> {
                    val opt = line.substringAfter(':', "")
                    val key = opt.substringBefore('=').trim().lowercase()
                    val value = opt.substringAfter('=', "").trim()
                    when (key) {
                        "http-user-agent" -> userAgent = value
                        "http-referrer", "http-referer" -> referer = value
                    }
                }

                line.startsWith("#") -> Unit

                else -> {
                    val url = line
                    val name = pendingName
                    if (name != null) {
                        val extra = attrs.filterKeys { it !in KNOWN_ATTRS }
                        result.add(
                            ParsedChannel(
                                name = name,
                                streamUrl = url,
                                logoUrl = attrs["tvg-logo"]?.ifBlank { null },
                                category = (attrs["group-title"] ?: group)?.ifBlank { null },
                                tvgId = attrs["tvg-id"]?.ifBlank { null },
                                tvgName = attrs["tvg-name"]?.ifBlank { null },
                                tvgCountry = attrs["tvg-country"]?.ifBlank { null },
                                tvgLanguage = attrs["tvg-language"]?.ifBlank { null },
                                channelNumber = attrs["tvg-chno"]?.ifBlank { null },
                                userAgent = userAgent,
                                referer = referer,
                                extraAttrs = extra
                            )
                        )
                        count++
                        if (count % 200 == 0) onProgress?.invoke(count)
                    } else if (url.startsWith("http", true)) {
                        result.add(
                            ParsedChannel(
                                name = url.substringAfterLast('/').ifBlank { "Channel" },
                                streamUrl = url,
                                category = group,
                                userAgent = userAgent,
                                referer = referer
                            )
                        )
                        count++
                    }
                    reset()
                }
            }
        }

        onProgress?.invoke(count)
        return result
    }

    private fun firstUnquotedComma(s: String): Int {
        var inQuotes = false
        for (i in s.indices) {
            when (s[i]) {
                '"' -> inQuotes = !inQuotes
                ',' -> if (!inQuotes) return i
            }
        }
        return -1
    }
}
