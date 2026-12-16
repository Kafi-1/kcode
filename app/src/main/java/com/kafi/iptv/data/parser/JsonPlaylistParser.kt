package com.kafi.iptv.data.parser

import com.kafi.iptv.data.model.ParsedChannel
import org.json.JSONArray
import org.json.JSONObject

/**
 * Parses a JSON playlist. Accepts either a top-level array of channel objects or
 * an object containing a "channels"/"streams" array. Field names are matched
 * loosely so common export formats work. Bad entries are skipped.
 */
object JsonPlaylistParser {

    fun parse(content: String): List<ParsedChannel> {
        val trimmed = content.trim()
        val array: JSONArray = when {
            trimmed.startsWith("[") -> JSONArray(trimmed)
            trimmed.startsWith("{") -> {
                val obj = JSONObject(trimmed)
                obj.optJSONArray("channels")
                    ?: obj.optJSONArray("streams")
                    ?: obj.optJSONArray("items")
                    ?: JSONArray()
            }
            else -> JSONArray()
        }

        val result = ArrayList<ParsedChannel>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val url = item.firstString("url", "stream", "streamUrl", "stream_url", "link")
            if (url.isNullOrBlank()) continue
            val name = item.firstString("name", "title", "channel", "tvg-name", "tvgName")
                ?: url.substringAfterLast('/')
            result.add(
                ParsedChannel(
                    name = name,
                    streamUrl = url,
                    logoUrl = item.firstString("logo", "tvg-logo", "tvgLogo", "logoUrl", "icon"),
                    category = item.firstString("group", "category", "group-title", "groupTitle"),
                    tvgId = item.firstString("tvg-id", "tvgId", "epg_channel_id"),
                    tvgName = item.firstString("tvg-name", "tvgName"),
                    tvgCountry = item.firstString("tvg-country", "country"),
                    tvgLanguage = item.firstString("tvg-language", "language")
                )
            )
        }
        return result
    }

    private fun JSONObject.firstString(vararg keys: String): String? {
        for (key in keys) {
            if (has(key)) {
                val value = optString(key, "").trim()
                if (value.isNotEmpty() && value != "null") return value
            }
        }
        return null
    }
}
