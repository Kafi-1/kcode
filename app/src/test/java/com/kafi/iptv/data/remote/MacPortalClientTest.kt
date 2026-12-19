package com.kafi.iptv.data.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MacPortalClientTest {

    @Test
    fun normalizeMacAcceptsCommonFormats() {
        assertEquals("00:1A:79:AA:BB:CC", MacPortalClient.normalizeMac("00:1a:79:aa:bb:cc"))
        assertEquals("00:1A:79:AA:BB:CC", MacPortalClient.normalizeMac("00-1A-79-AA-BB-CC"))
        assertEquals("00:1A:79:AA:BB:CC", MacPortalClient.normalizeMac("001A79AABBCC"))
    }

    @Test
    fun candidateUrlsCoverLoadAndPortalPhp() {
        val urls = MacPortalClient.candidateLoadUrls("http://host:8080/c/")
        assertTrue(urls.contains("http://host:8080/c/load.php"))
        assertTrue(urls.contains("http://host:8080/c/portal.php"))
        assertTrue(urls.contains("http://host:8080/portal.php"))
    }

    @Test
    fun explicitEndpointIsTriedFirstWithSiblingFallback() {
        val urls = MacPortalClient.candidateLoadUrls("http://host:8080/c/portal.php")
        assertEquals("http://host:8080/c/portal.php", urls.first())
        assertTrue(urls.contains("http://host:8080/c/load.php"))
    }
}
