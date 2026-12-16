package com.kafi.iptv.data.remote

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RedactTest {

    @Test
    fun hidesCredentialsAndStreamSegments() {
        val url = "http://user:pass@host:8080/live/abc/def/1.ts"
        val redacted = NetworkDiagnostics.redact(url)

        assertTrue(redacted.contains("***@"))
        assertTrue(redacted.contains("/live/***/***/"))
        assertFalse(redacted.contains("user:pass"))
        assertFalse(redacted.contains("/abc/def/"))
    }

    @Test
    fun truncatesVeryLongUrls() {
        val long = "http://host/" + "a".repeat(500)
        assertTrue(NetworkDiagnostics.redact(long).length <= 161)
    }
}
