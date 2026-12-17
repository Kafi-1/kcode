package com.kafi.iptv.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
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
    fun play(
        url: String,
        userAgent: String? = null,
        referer: String? = null,
        mimeType: String? = null
    ) {
        httpDataSourceFactory.setUserAgent(userAgent ?: DEFAULT_USER_AGENT)
        val headers = buildMap {
            referer?.takeIf { it.isNotBlank() }?.let { put("Referer", it) }
        }
        httpDataSourceFactory.setDefaultRequestProperties(headers)

        val item = MediaItem.Builder()
            .setUri(url)
            .apply { mimeType?.takeIf { it.isNotBlank() }?.let { setMimeType(it) } }
            .build()
        player.setMediaItem(item)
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

/**
 * Best-effort stream type from a URL, so playback can be forced even when the
 * URL has no recognizable file extension. [mimeType] is null for unknown, which
 * lets Media3 infer the source from the response.
 */
enum class StreamKind(val label: String, val mimeType: String?) {
    HLS("HLS (.m3u8)", MimeTypes.APPLICATION_M3U8),
    DASH("DASH (.mpd)", MimeTypes.APPLICATION_MPD),
    MP4("MP4 (video)", MimeTypes.VIDEO_MP4),
    TS("MPEG-TS (.ts)", MimeTypes.VIDEO_MP2T),
    MP3("MP3 / audio", MimeTypes.AUDIO_MPEG),
    UNKNOWN("Unknown", null);

    companion object {
        fun detect(url: String): StreamKind {
            val path = url.substringBefore('?').substringBefore('#').lowercase()
            return when {
                path.endsWith(".m3u8") || path.endsWith(".m3u") -> HLS
                path.endsWith(".mpd") -> DASH
                path.endsWith(".mp4") || path.endsWith(".m4v") || path.endsWith(".mov") -> MP4
                path.endsWith(".ts") -> TS
                path.endsWith(".mp3") || path.endsWith(".m4a") ||
                    path.endsWith(".aac") || path.endsWith(".ogg") -> MP3
                else -> UNKNOWN
            }
        }
    }
}
