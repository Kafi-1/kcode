package com.kafi.iptv.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.kafi.iptv.data.remote.HttpClientProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request

/**
 * Wraps a single [ExoPlayer] configured with an OkHttp data source so per-channel
 * HTTP headers (User-Agent, Referer) can be applied. Handles HLS, DASH/MPD,
 * HTTP(S) and MPEG-TS via Media3's default extractors.
 */
@OptIn(UnstableApi::class)
class PlayerController(context: Context) {

    /** When true, decoder selection is restricted to software-only codecs. */
    @Volatile
    var forceSoftwareDecoding: Boolean = false

    // The selector reads the volatile flag on every query, so toggling the
    // setting takes effect on the next prepare() without rebuilding the player.
    private val mediaCodecSelector = object : MediaCodecSelector {
        override fun getDecoderInfos(
            mimeType: String,
            requiresSecureDecoder: Boolean,
            requiresTunnel: Boolean
        ): List<MediaCodecInfo> {
            val all = MediaCodecSelector.DEFAULT.getDecoderInfos(
                mimeType, requiresSecureDecoder, requiresTunnel
            )
            if (!forceSoftwareDecoding) return all
            return all.filter { it.softwareOnly }.ifEmpty { all }
        }
    }

    private val renderersFactory = DefaultRenderersFactory(context)
        .setMediaCodecSelector(mediaCodecSelector)

    private val httpDataSourceFactory = OkHttpDataSource.Factory(HttpClientProvider.client)
        .setUserAgent(DEFAULT_USER_AGENT)

    private val dataSourceFactory = DefaultDataSource.Factory(context, httpDataSourceFactory)

    val player: ExoPlayer = ExoPlayer.Builder(context, renderersFactory)
        .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
        .setHandleAudioBecomingNoisy(true)
        .build()
        .apply { playWhenReady = true }

    /** Loads a channel, applying optional per-channel headers. */
    fun play(
        url: String,
        userAgent: String? = null,
        referer: String? = null,
        mimeType: String? = null,
        startPlaying: Boolean = true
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
        player.playWhenReady = startPlaying
    }

    /** Re-prepares the current media item after an error. */
    fun retry(startPlaying: Boolean = true) {
        player.prepare()
        player.playWhenReady = startPlaying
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

        fun labelFor(mimeType: String?): String = when (mimeType) {
            MimeTypes.APPLICATION_M3U8 -> HLS.label
            MimeTypes.APPLICATION_MPD -> DASH.label
            MimeTypes.VIDEO_MP4 -> MP4.label
            MimeTypes.VIDEO_MP2T -> TS.label
            MimeTypes.AUDIO_MPEG -> MP3.label
            else -> UNKNOWN.label
        }
    }
}

/**
 * Resolves the MIME type to hand to Media3: extension first, then a small range
 * request to sniff the response (needed for extensionless / tokenized MPD, HLS
 * and TS URLs). Returns null when nothing recognizable is found, letting Media3
 * decide from the response itself.
 */
suspend fun sniffMimeType(
    url: String,
    userAgent: String? = null,
    referer: String? = null
): String? {
    val byExt = StreamKind.detect(url)
    if (byExt != StreamKind.UNKNOWN) return byExt.mimeType
    return withContext(Dispatchers.IO) {
        runCatching {
            val builder = Request.Builder().url(url)
                .header("Range", "bytes=0-4095")
                .header(
                    "User-Agent",
                    userAgent?.takeIf { it.isNotBlank() } ?: PlayerController.DEFAULT_USER_AGENT
                )
            referer?.takeIf { it.isNotBlank() }?.let { builder.header("Referer", it) }
            HttpClientProvider.client.newCall(builder.build()).execute().use { resp ->
                if (!resp.isSuccessful && resp.code != 206) return@runCatching null
                val contentType = resp.header("Content-Type").orEmpty().lowercase()
                val bytes = resp.body?.source()?.let { src ->
                    runCatching { src.readByteArray(4096) }.getOrDefault(ByteArray(0))
                } ?: ByteArray(0)
                val head = String(bytes, Charsets.UTF_8)
                    .trimStart('\uFEFF', '\u0000', ' ', '\n', '\r', '\t')
                    .take(1024)
                when {
                    contentType.contains("dash") || head.contains("<MPD", ignoreCase = true) ->
                        MimeTypes.APPLICATION_MPD
                    contentType.contains("mpegurl") || head.startsWith("#EXTM3U", ignoreCase = true) ||
                        head.contains("#EXT-X-") -> MimeTypes.APPLICATION_M3U8
                    contentType.contains("mp2t") -> MimeTypes.VIDEO_MP2T
                    contentType.startsWith("video/mp4") -> MimeTypes.VIDEO_MP4
                    else -> null
                }
            }
        }.getOrNull()
    }
}
