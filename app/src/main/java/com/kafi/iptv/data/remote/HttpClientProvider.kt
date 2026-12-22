package com.kafi.iptv.data.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Shared OkHttp client and small helpers for text downloads. */
object HttpClientProvider {

    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            // OkHttp's default of 5 per host serializes the portal's parallel
            // page fetches, which are the bulk of a MAC-portal import.
            .dispatcher(okhttp3.Dispatcher().apply { maxRequestsPerHost = 16 })
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    /** Shorter-timeout client used for quick live/down reachability probes. */
    private val probeClient: OkHttpClient by lazy {
        client.newBuilder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .callTimeout(8, TimeUnit.SECONDS)
            .build()
    }

    data class TextResponse(val body: String, val headers: okhttp3.Headers)

    suspend fun getString(url: String, headers: Map<String, String> = emptyMap()): String =
        get(url, headers).body

    /** Upper bound for downloaded playlist/config bodies (32 MB). */
    private const val MAX_TEXT_BYTES = 32L * 1024 * 1024

    suspend fun get(url: String, headers: Map<String, String> = emptyMap()): TextResponse =
        withContext(Dispatchers.IO) {
            val builder = Request.Builder().url(url)
            headers.forEach { (k, v) -> builder.addHeader(k, v) }
            client.newCall(builder.build()).execute().use { response ->
                if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                val body = response.body
                val text = if (body == null) "" else {
                    if (body.contentLength() > MAX_TEXT_BYTES) {
                        throw IOException("Response too large (limit 32 MB)")
                    }
                    val source = body.source()
                    source.request(MAX_TEXT_BYTES + 1)
                    if (source.buffer.size > MAX_TEXT_BYTES) {
                        throw IOException("Response too large (limit 32 MB)")
                    }
                    source.buffer.readString(Charsets.UTF_8)
                }
                TextResponse(text, response.headers)
            }
        }

    /**
     * Lightweight reachability probe: requests a single byte and returns true when
     * the server responds without a client/server error. Never throws.
     */
    suspend fun isReachable(
        url: String,
        userAgent: String? = null,
        referer: String? = null
    ): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val builder = Request.Builder().url(url).header("Range", "bytes=0-0")
            userAgent?.takeIf { it.isNotBlank() }?.let { builder.header("User-Agent", it) }
            referer?.takeIf { it.isNotBlank() }?.let { builder.header("Referer", it) }
            probeClient.newCall(builder.get().build()).execute().use { r ->
                r.isSuccessful || r.code == 206 || r.code == 416 || r.code == 405
            }
        }.getOrDefault(false)
    }
}
