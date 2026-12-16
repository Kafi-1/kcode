package com.kafi.iptv.util

import org.junit.Assert.assertEquals
import org.junit.Test

class StableIdsTest {

    @Test
    fun prefersTvgId() {
        assertEquals("tvg:espn.hd", StableIds.compute("ESPN.HD", "http://x/1", "ESPN"))
    }

    @Test
    fun fallsBackToUrl() {
        assertEquals("url:http://x/1", StableIds.compute(null, "http://x/1", "ESPN"))
    }

    @Test
    fun fallsBackToName() {
        assertEquals("name:espn", StableIds.compute(null, null, "ESPN"))
    }
}
