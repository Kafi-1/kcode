package com.kafi.iptv.data.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IndexPlaylistParserTest {

    @Test
    fun picksDashManifestLinks() {
        val html = """
            <a href="https://cdn.example.com/live/ch1/manifest.mpd?token=abc">Channel 1</a>
            <a href="https://cdn.example.com/live/ch2/index.m3u8">Channel 2</a>
        """.trimIndent()
        val urls = IndexPlaylistParser.parse(html).map { it.streamUrl }
        assertTrue(urls.contains("https://cdn.example.com/live/ch1/manifest.mpd?token=abc"))
        assertTrue(urls.contains("https://cdn.example.com/live/ch2/index.m3u8"))
        assertEquals(2, urls.size)
    }
}
