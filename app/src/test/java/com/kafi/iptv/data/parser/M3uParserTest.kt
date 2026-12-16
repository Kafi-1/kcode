package com.kafi.iptv.data.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class M3uParserTest {

    private val sample = """
        #EXTM3U
        #EXTINF:-1 tvg-id="ch1" tvg-name="One" group-title="News" tvg-logo="http://logo",Channel One
        http://host/one.m3u8
        #EXTINF:-1,Channel Two
        http://host/two.ts
    """.trimIndent()

    @Test
    fun parsesChannelsWithAttributes() {
        val channels = M3uParser.parse(sample)
        assertEquals(2, channels.size)

        val first = channels[0]
        assertEquals("Channel One", first.name)
        assertEquals("http://host/one.m3u8", first.streamUrl)
        assertEquals("ch1", first.tvgId)
        assertEquals("News", first.category)
        assertEquals("http://logo", first.logoUrl)

        val second = channels[1]
        assertEquals("Channel Two", second.name)
        assertEquals("http://host/two.ts", second.streamUrl)
    }

    @Test
    fun detectsM3uHeaders() {
        assertTrue(M3uParser.isProbablyM3u(sample))
        assertTrue(M3uParser.isProbablyM3u("#EXTINF:-1,Name\nhttp://x"))
        assertFalse(M3uParser.isProbablyM3u("{\"playlists\":[]}"))
    }

    @Test
    fun emptyInputYieldsNoChannels() {
        assertTrue(M3uParser.parse("").isEmpty())
    }
}
