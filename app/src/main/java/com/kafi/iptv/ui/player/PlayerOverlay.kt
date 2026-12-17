package com.kafi.iptv.ui.player

import android.app.Activity
import android.content.Context
import android.media.AudioManager
import android.view.View
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import com.kafi.iptv.R
import kotlin.math.abs
import kotlinx.coroutines.delay

/**
 * MX-Player-style control + gesture layer drawn over a video surface.
 *
 * Gestures: horizontal drag seeks (±120s across the width), vertical drag on the
 * left half adjusts screen brightness, on the right half adjusts media volume.
 * A single tap toggles the control bar, a double-tap seeks ∓10s. Buttons provide
 * play/pause, ±10s, previous/next channel and fullscreen.
 */
@Composable
fun PlayerOverlay(
    player: Player,
    isFullscreen: Boolean,
    onToggleFullscreen: () -> Unit,
    modifier: Modifier = Modifier,
    title: String? = null,
    onBack: (() -> Unit)? = null,
    onPrevious: (() -> Unit)? = null,
    onNext: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val view = LocalView.current
    val audio = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val maxVol = remember { audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1) }

    var controlsVisible by remember { mutableStateOf(true) }
    var hud by remember { mutableStateOf<String?>(null) }
    var isPlaying by remember { mutableStateOf(player.isPlaying) }
    var duration by remember { mutableStateOf(player.duration) }
    var position by remember { mutableStateOf(player.currentPosition) }

    var volume by remember { mutableStateOf(audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat()) }
    var brightness by remember { mutableStateOf(currentBrightness(view)) }

    var dragAxis by remember { mutableStateOf(0) } // 0 = undecided, 1 = horizontal, 2 = vertical
    var leftSide by remember { mutableStateOf(true) }
    var seekAccum by remember { mutableStateOf(0f) }
    var seekStart by remember { mutableStateOf(0L) }

    fun showHud(text: String) { hud = text }

    LaunchedEffect(hud) {
        if (hud != null) { delay(900); hud = null }
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) { isPlaying = playing }
            override fun onPlaybackStateChanged(state: Int) { duration = player.duration }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }

    // Poll position while the bar is visible (live streams report a moving window).
    LaunchedEffect(controlsVisible, duration) {
        while (controlsVisible && duration > 0) {
            position = player.currentPosition
            delay(500)
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        // Gesture capture layer (below the controls, above the video surface).
        // Both detectors live on one node so taps and drags don't shadow each other.
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { controlsVisible = !controlsVisible },
                        onDoubleTap = { offset ->
                            val delta = if (offset.x < size.width / 2f) -10_000L else 10_000L
                            runCatching { player.seekTo((player.currentPosition + delta).coerceAtLeast(0L)) }
                            showHud(if (delta < 0) "−10s" else "+10s")
                        }
                    )
                }
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDragStart = { offset ->
                            dragAxis = 0
                            leftSide = offset.x < size.width / 2f
                            seekAccum = 0f
                            seekStart = player.currentPosition
                        },
                        onDrag = { change, delta ->
                            change.consume()
                            if (dragAxis == 0) {
                                dragAxis = if (abs(delta.x) > abs(delta.y)) 1 else 2
                            }
                            val w = size.width.toFloat().coerceAtLeast(1f)
                            val h = size.height.toFloat().coerceAtLeast(1f)
                            if (dragAxis == 1) {
                                seekAccum += delta.x
                                val secs = (seekAccum / w * 120f).toInt()
                                if (duration > 0) {
                                    runCatching {
                                        player.seekTo((seekStart + secs * 1000L).coerceIn(0L, duration))
                                    }
                                }
                                showHud((if (secs >= 0) "+" else "−") + abs(secs) + "s")
                            } else if (leftSide) {
                                brightness = (brightness - delta.y / h).coerceIn(0.01f, 1f)
                                setBrightness(view, brightness)
                                showHud("Brightness " + (brightness * 100).toInt() + "%")
                            } else {
                                volume = (volume - delta.y / h * maxVol).coerceIn(0f, maxVol.toFloat())
                                audio.setStreamVolume(AudioManager.STREAM_MUSIC, volume.toInt(), 0)
                                showHud("Volume " + (volume / maxVol * 100).toInt() + "%")
                            }
                        },
                        onDragEnd = { dragAxis = 0 },
                        onDragCancel = { dragAxis = 0 }
                    )
                }
        )

        hud?.let { text ->
            Text(
                text = text,
                color = Color.White,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .align(Alignment.Center)
                    .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 20.dp, vertical = 10.dp)
            )
        }

        AnimatedVisibility(
            visible = controlsVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.35f))
            ) {
                // Top row: back, title, fullscreen.
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (onBack != null) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White)
                        }
                    }
                    Text(
                        text = title.orEmpty(),
                        color = Color.White,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = onToggleFullscreen) {
                        Icon(
                            if (isFullscreen) Icons.Filled.FullscreenExit else Icons.Filled.Fullscreen,
                            stringResource(R.string.fullscreen),
                            tint = Color.White
                        )
                    }
                }

                // Center row: transport controls.
                Row(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (onPrevious != null) {
                        IconButton(onClick = onPrevious) {
                            Icon(Icons.Filled.SkipPrevious, stringResource(R.string.previous_channel), tint = Color.White, modifier = Modifier.size(30.dp))
                        }
                    }
                    IconButton(onClick = {
                        runCatching { player.seekTo((player.currentPosition - 10_000L).coerceAtLeast(0L)) }
                        showHud("−10s")
                    }) {
                        Icon(Icons.Filled.Replay10, "Back 10s", tint = Color.White, modifier = Modifier.size(34.dp))
                    }
                    IconButton(onClick = { if (isPlaying) player.pause() else player.play() }) {
                        Icon(
                            if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            stringResource(R.string.play),
                            tint = Color.White,
                            modifier = Modifier.size(48.dp)
                        )
                    }
                    IconButton(onClick = {
                        runCatching { player.seekTo((player.currentPosition + 10_000L).coerceAtMost(if (duration > 0) duration else Long.MAX_VALUE)) }
                        showHud("+10s")
                    }) {
                        Icon(Icons.Filled.Forward10, "Forward 10s", tint = Color.White, modifier = Modifier.size(34.dp))
                    }
                    if (onNext != null) {
                        IconButton(onClick = onNext) {
                            Icon(Icons.Filled.SkipNext, stringResource(R.string.next_channel), tint = Color.White, modifier = Modifier.size(30.dp))
                        }
                    }
                }

                // Bottom: seek bar for on-demand media.
                if (duration > 0) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.BottomCenter)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(fmt(position), color = Color.White, style = MaterialTheme.typography.labelSmall)
                        Slider(
                            value = (position.toFloat() / duration.toFloat()).coerceIn(0f, 1f),
                            onValueChange = { f ->
                                position = (f * duration).toLong()
                                runCatching { player.seekTo(position) }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 8.dp)
                        )
                        Text(fmt(duration), color = Color.White, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}

private fun fmt(ms: Long): String {
    if (ms <= 0) return "0:00"
    val totalSec = ms / 1000
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

private fun currentBrightness(view: View): Float {
    val act = view.context as? Activity ?: return 0.5f
    val b = act.window.attributes.screenBrightness
    return if (b < 0f) 0.5f else b
}

private fun setBrightness(view: View, value: Float) {
    val act = view.context as? Activity ?: return
    val lp = act.window.attributes
    lp.screenBrightness = value.coerceIn(0.01f, 1f)
    act.window.attributes = lp
}
