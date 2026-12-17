package com.kafi.iptv.data.remote

import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/**
 * Scans a host for open IPTV-relevant TCP ports. This is a plain reachability
 * check (does the port accept a connection?) used to help the user find the
 * right server/port — no protocol probing, no credentials.
 */
object PortChecker {

    /** Ports commonly used by Xtream / Stalker / generic IPTV servers. */
    val commonPorts: List<Int> = listOf(
        80, 443, 8080, 8443, 8000, 8081, 8880,
        2095, 2082, 2086, 2087, 25461, 25462,
        3000, 8008, 18000, 2052, 2053
    )

    data class PortResult(val port: Int, val open: Boolean, val ms: Long?)

    /** Probes every [ports] entry on the host parsed from [hostOrUrl], in parallel. */
    suspend fun scan(
        hostOrUrl: String,
        ports: List<Int> = commonPorts,
        timeoutMs: Int = 1500
    ): List<PortResult> = withContext(Dispatchers.IO) {
        val host = hostOf(hostOrUrl) ?: return@withContext emptyList()
        coroutineScope {
            ports.map { port -> async { check(host, port, timeoutMs) } }.awaitAll()
        }
    }

    private suspend fun check(host: String, port: Int, timeoutMs: Int): PortResult =
        withContext(Dispatchers.IO) {
            val start = System.nanoTime()
            try {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress(host, port), timeoutMs)
                    PortResult(port, true, (System.nanoTime() - start) / 1_000_000)
                }
            } catch (e: Exception) {
                PortResult(port, false, null)
            }
        }

    /** Extracts a bare host from a URL, `host:port`, or a plain host. */
    fun hostOf(input: String): String? {
        val raw = input.trim()
        if (raw.isEmpty()) return null
        if (raw.startsWith("http://", true) || raw.startsWith("https://", true)) {
            val uri = runCatching { URI(raw) }.getOrNull() ?: return null
            return uri.host?.takeIf { it.isNotBlank() }
        }
        val withoutPath = raw.substringBefore('/')
        val host = withoutPath.substringBeforeLast(':', withoutPath)
        return host.takeIf { it.isNotBlank() }
    }
}
