package com.kafi.iptv.data.remote

import com.kafi.iptv.data.model.TestReport
import com.kafi.iptv.data.parser.M3uParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * Real network/validation for the Testing Center. Every result reflects an
 * actual request — nothing is fabricated. HTTP success is reported separately
 * from "playable", which only the media player can confirm.
 */
object NetworkDiagnostics {

    enum class ErrorType { NONE, HTTP, DNS, SSL, TIMEOUT, NETWORK, UNKNOWN }

    data class Probe(
        val ok: Boolean,
        val code: Int?,
        val ms: Long,
        val contentType: String?,
        val error: ErrorType,
        val message: String,
        val body: String?
    )

    suspend fun probe(
        url: String,
        headers: Map<String, String> = emptyMap(),
        readBody: Boolean = true,
        rangeLimit: Boolean = true
    ): Probe = withContext(Dispatchers.IO) {
        val start = System.nanoTime()
        try {
            val builder = Request.Builder().url(url)
            headers.forEach { (k, v) -> builder.addHeader(k, v) }
            if (rangeLimit) builder.header("Range", "bytes=0-65535")
            HttpClientProvider.client.newCall(builder.get().build()).execute().use { r ->
                val ms = (System.nanoTime() - start) / 1_000_000
                val body = if (readBody) runCatching { r.body?.string() }.getOrNull() else null
                Probe(
                    ok = r.isSuccessful || r.code == 206,
                    code = r.code,
                    ms = ms,
                    contentType = r.header("Content-Type"),
                    error = if (r.isSuccessful || r.code == 206) ErrorType.NONE else ErrorType.HTTP,
                    message = "HTTP ${r.code} ${r.message}",
                    body = body
                )
            }
        } catch (e: UnknownHostException) {
            fail(start, ErrorType.DNS, "DNS failure: host not found")
        } catch (e: SocketTimeoutException) {
            fail(start, ErrorType.TIMEOUT, "Connection timed out")
        } catch (e: SSLException) {
            fail(start, ErrorType.SSL, "SSL error: ${e.message}")
        } catch (e: IOException) {
            val msg = e.message.orEmpty()
            val type = if (msg.contains("SSL", true) || msg.contains("certificate", true)) ErrorType.SSL else ErrorType.NETWORK
            fail(start, type, "Network error: $msg")
        } catch (e: Exception) {
            fail(start, ErrorType.UNKNOWN, e.message ?: "Unknown error")
        }
    }

    private fun fail(start: Long, type: ErrorType, message: String): Probe =
        Probe(false, null, (System.nanoTime() - start) / 1_000_000, null, type, message, null)

    // ---- stream-type testers --------------------------------------------

    suspend fun testDirectUrl(url: String): TestReport {
        val p = probe(url)
        val detected = detectFormat(url, p)
        return TestReport(
            title = "Direct Stream URL",
            success = p.ok,
            responseTimeMs = p.ms,
            lines = buildList {
                add("URL: ${redact(url)}")
                add("Connection: ${if (p.ok) "OK" else p.error.name}")
                p.code?.let { add("HTTP status: $it") }
                add("Response time: ${p.ms} ms")
                add("Content-Type: ${p.contentType ?: "n/a"}")
                add("Detected format: $detected")
                add("Playback: verify in the player below")
            }
        )
    }

    suspend fun testHls(url: String): TestReport = streamReport(url, "HLS (.m3u8)", "mpegurl", "#EXTM3U")

    suspend fun testMpegTs(url: String): TestReport = streamReport(url, "MPEG-TS (.ts)", "mp2t", null)

    suspend fun testMp4(url: String): TestReport = streamReport(url, "MP4", "mp4", "ftyp")

    suspend fun testMp3(url: String): TestReport {
        val p = probe(url)
        val isId3 = p.body?.startsWith("ID3") == true
        val isFrame = p.body?.length?.let { it >= 2 && p.body!![0].code == 0xFF && (p.body!![1].code and 0xE0) == 0xE0 } == true
        val looksRight = p.contentType?.contains("mpeg", true) == true ||
            p.contentType?.contains("audio", true) == true || isId3 || isFrame
        return TestReport(
            title = "MP3 Stream Tester",
            success = p.ok,
            responseTimeMs = p.ms,
            lines = buildList {
                add("URL: ${redact(url)}")
                p.code?.let { add("HTTP status: $it ${if (p.ok) "(OK)" else ""}") }
                add("Response time: ${p.ms} ms")
                add("Content-Type: ${p.contentType ?: "n/a"}")
                add("Matches MP3: ${if (looksRight) "yes" else "not detected"}")
                add("ID3 tag: ${if (isId3) "found" else "not found"}")
                add("Frame sync: ${if (isFrame) "found" else "not found"}")
            }
        )
    }

    private suspend fun streamReport(url: String, label: String, typeHint: String, magic: String?): TestReport {
        val p = probe(url)
        val looksRight = p.contentType?.contains(typeHint, true) == true ||
            (magic != null && p.body?.contains(magic, true) == true)
        return TestReport(
            title = "$label Tester",
            success = p.ok,
            responseTimeMs = p.ms,
            lines = buildList {
                add("URL: ${redact(url)}")
                p.code?.let { add("HTTP status: $it ${if (p.ok) "(OK)" else ""}") }
                add("Response time: ${p.ms} ms")
                add("Content-Type: ${p.contentType ?: "n/a"}")
                add("Matches $label: ${if (looksRight) "yes" else "not detected"}")
                if (magic != null) add("Signature: ${if (p.body?.contains(magic, true) == true) "found" else "not found"}")
            }
        )
    }

    suspend fun testM3u(url: String, headers: Map<String, String> = emptyMap()): TestReport {
        val p = probe(url, headers, readBody = true, rangeLimit = false)
        val channels = p.body?.let { runCatching { M3uParser.parse(it) }.getOrNull() }
        val isM3u = p.body?.trimStart()?.startsWith("#EXTM3U", true) == true || p.body?.contains("#EXTINF", true) == true
        return TestReport(
            title = "M3U / M3U8 Tester",
            success = p.ok && (channels?.isNotEmpty() == true),
            responseTimeMs = p.ms,
            lines = buildList {
                add("URL: ${redact(url)}")
                p.code?.let { add("HTTP status: $it") }
                add("Response time: ${p.ms} ms")
                add("Valid M3U header: ${if (isM3u) "yes" else "no"}")
                add("Channels parsed: ${channels?.size ?: 0}")
                channels?.take(5)?.forEach { add(" • ${it.name}") }
            }
        )
    }

    suspend fun testXtream(server: String, username: String, password: String): TestReport {
        val start = System.nanoTime()
        return runCatching {
            val info = XtreamClient.fetchAccountInfo(server, username, password)
            val categories = runCatching {
                XtreamClient.fetchLiveChannels(server, username, password).size
            }.getOrDefault(0)
            TestReport(
                title = "Xtream Codes Tester",
                success = info.status?.contains("Active", true) == true || info.status?.contains("Trial", true) == true,
                responseTimeMs = (System.nanoTime() - start) / 1_000_000,
                lines = accountLines(info) + "Live channels: $categories"
            )
        }.getOrElse {
            TestReport(
                title = "Xtream Codes Tester",
                success = false,
                responseTimeMs = (System.nanoTime() - start) / 1_000_000,
                lines = listOf("Server: ${redact(server)}", "Error: ${it.message ?: "failed"}")
            )
        }
    }

    suspend fun testMacPortal(portal: String, mac: String): TestReport {
        val start = System.nanoTime()
        return runCatching {
            val info = MacPortalClient.fetchAccountInfo(portal, mac)
            TestReport(
                title = "MAC Portal Tester",
                success = true,
                responseTimeMs = (System.nanoTime() - start) / 1_000_000,
                lines = accountLines(info)
            )
        }.getOrElse {
            TestReport(
                title = "MAC Portal Tester",
                success = false,
                responseTimeMs = (System.nanoTime() - start) / 1_000_000,
                lines = listOf("Portal: ${redact(portal)}", "MAC: ${redact(mac)}", "Error: ${it.message ?: "failed"}")
            )
        }
    }

    suspend fun testPorts(input: String): TestReport {
        val start = System.nanoTime()
        val host = PortChecker.hostOf(input)
        if (host == null) {
            return TestReport(
                title = "Server Port Tester",
                success = false,
                responseTimeMs = (System.nanoTime() - start) / 1_000_000,
                lines = listOf("Invalid host or URL: ${redact(input)}")
            )
        }
        val results = PortChecker.scan(input)
        val open = results.filter { it.open }
        return TestReport(
            title = "Server Port Tester",
            success = open.isNotEmpty(),
            responseTimeMs = (System.nanoTime() - start) / 1_000_000,
            lines = buildList {
                add("Host: $host")
                add("Scanned: ${results.size} ports")
                add("Open: ${if (open.isEmpty()) "none" else open.joinToString { it.port.toString() }}")
                results.forEach {
                    add(" • ${it.port}: ${if (it.open) "open (${it.ms} ms)" else "closed / timeout"}")
                }
            }
        )
    }

    fun accountLines(info: com.kafi.iptv.data.model.AccountInfo): List<String> = buildList {
        add("Provider: ${info.provider}")
        info.accountId?.let { add("Account: $it") }
        add("Status: ${info.status ?: "Unknown"}")
        add("Trial: ${if (info.isTrial) "yes" else "no"}")
        info.createdAtEpochSec?.let { add("Created: ${formatDate(it)}") }
        if (info.isUnlimited) add("Expiry: Unlimited") else info.expiresAtEpochSec?.let {
            add("Expiry: ${formatDate(it)} (${info.remainingDays ?: 0} days left)")
        }
        info.maxConnections?.let { add("Max connections: $it") }
        info.activeConnections?.let { add("Active connections: $it") }
        if (info.allowedFormats.isNotEmpty()) add("Formats: ${info.allowedFormats.joinToString()}")
        info.timezone?.let { add("Timezone: $it") }
        info.extra.forEach { (k, v) -> add("$k: $v") }
    }

    // ---- helpers ---------------------------------------------------------

    private fun detectFormat(url: String, p: Probe): String {
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        val ct = p.contentType?.lowercase().orEmpty()
        val body = p.body?.take(64)?.trimStart().orEmpty()
        return when {
            path.endsWith(".mpd") || ct.contains("dash") || ct.contains("mpd") -> "DASH (.mpd)"
            path.endsWith(".m3u8") || ct.contains("mpegurl") || body.startsWith("#EXTM3U") -> "HLS (.m3u8)"
            path.endsWith(".mp3") || ct.contains("audio/mpeg") || ct.contains("audio/mp3") || body.startsWith("ID3") -> "MP3 (audio)"
            path.endsWith(".mp4") || ct.contains("mp4") || body.contains("ftyp") -> "MP4 (video)"
            path.endsWith(".ts") || ct.contains("mp2t") -> "MPEG-TS (.ts)"
            ct.contains("video") -> "Video"
            ct.contains("audio") -> "Audio"
            else -> "Unknown"
        }
    }

    /** Hides user:pass in URLs before showing/copying diagnostics. */
    fun redact(url: String): String {
        val noCreds = Regex("(https?://)[^/@\\s]+@").replace(url) { m ->
            m.groupValues[1] + "***@"
        }
        val noSeg = Regex("/(live|movie|series)/[^/]+/[^/]+/").replace(noCreds) { m ->
            "/" + m.groupValues[1] + "/***/***/"
        }
        return if (noSeg.length > 160) noSeg.take(160) + "…" else noSeg
    }

    private fun formatDate(epochSec: Long): String {
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US)
        return fmt.format(java.util.Date(epochSec * 1000))
    }
}