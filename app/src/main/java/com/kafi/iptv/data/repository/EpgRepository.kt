package com.kafi.iptv.data.repository

import com.kafi.iptv.data.local.dao.EpgDao
import com.kafi.iptv.data.local.entity.EpgProgramEntity
import com.kafi.iptv.data.remote.HttpClientProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.StringReader
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Best-effort EPG support. Parses XMLTV `<programme>` entries from a URL and
 * stores them. Plain-text XMLTV only (gzip archives are not decompressed here).
 */
class EpgRepository(private val dao: EpgDao) {

    fun observeUpcoming(tvgId: String): Flow<List<EpgProgramEntity>> =
        dao.observeUpcoming(tvgId, System.currentTimeMillis())

    suspend fun currentProgram(tvgId: String): EpgProgramEntity? =
        dao.getCurrent(tvgId, System.currentTimeMillis())

    suspend fun importXmltv(url: String): Int = withContext(Dispatchers.IO) {
        val xml = HttpClientProvider.getString(url)
        val programs = parseXmltv(xml)
        dao.clear()
        programs.chunked(500).forEach { dao.insertAll(it) }
        programs.size
    }

    private fun parseXmltv(xml: String): List<EpgProgramEntity> {
        val result = ArrayList<EpgProgramEntity>()
        val parser = XmlPullParserFactory.newInstance().newPullParser()
        parser.setInput(StringReader(xml))

        var channel: String? = null
        var start = 0L
        var stop = 0L
        var title: String? = null
        var desc: String? = null
        var current: String? = null

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "programme" -> {
                        channel = parser.getAttributeValue(null, "channel")
                        start = parseTime(parser.getAttributeValue(null, "start"))
                        stop = parseTime(parser.getAttributeValue(null, "stop"))
                        title = null
                        desc = null
                    }
                    "title", "desc" -> current = parser.name
                }
                XmlPullParser.TEXT -> {
                    val text = parser.text?.trim().orEmpty()
                    if (text.isNotEmpty()) when (current) {
                        "title" -> title = text
                        "desc" -> desc = text
                    }
                }
                XmlPullParser.END_TAG -> when (parser.name) {
                    "title", "desc" -> current = null
                    "programme" -> {
                        val ch = channel
                        if (ch != null && start > 0 && stop > 0) {
                            result.add(
                                EpgProgramEntity(
                                    channelTvgId = ch,
                                    title = title ?: "",
                                    description = desc,
                                    startTime = start,
                                    endTime = stop
                                )
                            )
                        }
                    }
                }
            }
            event = parser.next()
        }
        return result
    }

    private fun parseTime(raw: String?): Long {
        if (raw.isNullOrBlank()) return 0L
        return runCatching {
            val hasOffset = raw.trim().contains(' ')
            val format = if (hasOffset) {
                SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US)
            } else {
                SimpleDateFormat("yyyyMMddHHmmss", Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }
            }
            format.parse(raw.trim())?.time ?: 0L
        }.getOrDefault(0L)
    }
}
