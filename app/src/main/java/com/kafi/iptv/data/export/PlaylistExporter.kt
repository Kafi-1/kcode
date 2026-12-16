package com.kafi.iptv.data.export

import com.kafi.iptv.data.local.entity.ChannelEntity
import org.json.JSONArray
import org.json.JSONObject

/** Builds M3U and JSON representations of a set of channels for export. */
object PlaylistExporter {

    fun toM3u(channels: List<ChannelEntity>): String {
        val sb = StringBuilder()
        sb.append("#EXTM3U\n")
        for (c in channels) {
            sb.append("#EXTINF:-1")
            c.tvgId?.let { sb.append(" tvg-id=\"").append(it).append('"') }
            c.tvgName?.let { sb.append(" tvg-name=\"").append(it).append('"') }
            c.logoUrl?.let { sb.append(" tvg-logo=\"").append(it).append('"') }
            c.tvgCountry?.let { sb.append(" tvg-country=\"").append(it).append('"') }
            c.tvgLanguage?.let { sb.append(" tvg-language=\"").append(it).append('"') }
            c.channelNumber?.let { sb.append(" tvg-chno=\"").append(it).append('"') }
            c.category?.let { sb.append(" group-title=\"").append(it).append('"') }
            sb.append(',').append(c.name).append('\n')
            c.userAgent?.let { sb.append("#EXTVLCOPT:http-user-agent=").append(it).append('\n') }
            c.referer?.let { sb.append("#EXTVLCOPT:http-referrer=").append(it).append('\n') }
            sb.append(c.streamUrl).append('\n')
        }
        return sb.toString()
    }

    fun toJson(channels: List<ChannelEntity>): String {
        val array = JSONArray()
        for (c in channels) {
            val obj = JSONObject()
            obj.put("name", c.name)
            obj.put("url", c.streamUrl)
            c.logoUrl?.let { obj.put("logo", it) }
            c.category?.let { obj.put("group", it) }
            c.tvgId?.let { obj.put("tvg-id", it) }
            c.tvgName?.let { obj.put("tvg-name", it) }
            array.put(obj)
        }
        return array.toString(2)
    }
}
