package com.kafi.iptv.util

/**
 * Computes a stable identity for a channel so that favorites, edits and watch
 * history survive playlist refreshes. Prefers tvg-id, then falls back to the
 * stream URL, then a normalized name.
 */
object StableIds {
    fun compute(tvgId: String?, streamUrl: String?, name: String): String {
        val tvg = tvgId?.trim().orEmpty()
        if (tvg.isNotEmpty()) return "tvg:${tvg.lowercase()}"
        val url = streamUrl?.trim().orEmpty()
        if (url.isNotEmpty()) return "url:${url.lowercase()}"
        return "name:${name.trim().lowercase()}"
    }
}
