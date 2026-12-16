package com.kafi.iptv.data.model

import org.junit.Assert.assertEquals
import org.junit.Test

class AutoUpdateModeTest {

    @Test
    fun fromName_matchesKnownModes() {
        assertEquals(AutoUpdateMode.MIN_5, AutoUpdateMode.fromName("MIN_5"))
        assertEquals(AutoUpdateMode.MIN_30, AutoUpdateMode.fromName("MIN_30"))
        assertEquals(AutoUpdateMode.DAILY, AutoUpdateMode.fromName("DAILY"))
        assertEquals(AutoUpdateMode.ON_OPEN, AutoUpdateMode.fromName("ON_OPEN"))
        assertEquals(AutoUpdateMode.MANUAL, AutoUpdateMode.fromName("MANUAL"))
    }

    @Test
    fun fromName_defaultsToManual() {
        assertEquals(AutoUpdateMode.MANUAL, AutoUpdateMode.fromName(null))
        assertEquals(AutoUpdateMode.MANUAL, AutoUpdateMode.fromName("bogus"))
    }
}
