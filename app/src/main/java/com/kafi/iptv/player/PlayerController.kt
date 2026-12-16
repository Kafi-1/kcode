package com.kafi.iptv.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.kafi.iptv.data.remote.HttpClientProvider

/**
 * Wraps a single [ExoPlayer] configured with an OkHttp data source so per-channel
 * HTTP headers (User-Agent, Referer) can be applied. Handles HLS, HTTP(S) and
 * MPEG-TS via Media3's default extractors.
 */
@OptIn(UnstableApi::class)
class PlayerController(context: Context) {

    private val httpDataSourceFactory = OkHttpDataSource.Factory(HttpClientProvider.client)
        .setUserAgent(DEFAULT_USER_AGENT)

    private val dataSourceFactory = DefaultDataSource.Factory(context, httpDataSourceFactory)

    val player: ExoPlayer = ExoPlayer.Builder(context)
        .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
        .setHandleAudioBecomingNoisy(true)
        .build()
        .apply { playWhenReady = true }

    /** Loads and starts a channel, applying optional per-channel headers. */
    fun play(url: String, userAgent: String? = null, referer: String? = null) {
        httpDataSourceFactory.setUserAgent(userAgent ?: DEFAULT_USER_AGENT)
        val headers = buildMap {
            referer?.takeIf { it.isNotBlank() }?.let { put("Referer", it) }
        }
        httpDataSourceFactory.setDefaultRequestProperties(headers)

        player.setMediaItem(MediaItem.fromUri(url))
        player.prepare()
        player.playWhenReady = true
    }

    /** Re-prepares the current media item after an error. */
    fun retry() {
        player.prepare()
        player.playWhenReady = true
    }

    fun play() { player.play() }
    fun pause() { player.pause() }
    fun release() = player.release()

    companion object {
        const val DEFAULT_USER_AGENT =
            "KafiIPTV/1.0 (Android) ExoPlayerLib"
    }
}
