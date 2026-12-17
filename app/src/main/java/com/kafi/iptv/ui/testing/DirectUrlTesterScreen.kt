package com.kafi.iptv.ui.testing

import android.app.Activity
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import com.kafi.iptv.R
import com.kafi.iptv.data.model.TestReport
import com.kafi.iptv.data.remote.NetworkDiagnostics
import com.kafi.iptv.di.appContainer
import com.kafi.iptv.player.PlayerController
import com.kafi.iptv.player.StreamKind
import com.kafi.iptv.ui.player.PlayerOverlay
import kotlinx.coroutines.launch

@OptIn(UnstableApi::class)
@androidx.compose.material3.ExperimentalMaterial3Api
@Composable
fun DirectUrlTesterScreen(onBack: () -> Unit, initialUrl: String = "") {
    val context = LocalContext.current
    val container = context.appContainer()
    val scope = rememberCoroutineScope()
    val view = LocalView.current

    var url by remember { mutableStateOf(initialUrl) }
    var report by remember { mutableStateOf<TestReport?>(null) }
    var diagnosing by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf(false) }
    var buffering by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var trackInfo by remember { mutableStateOf("—") }
    var kindLabel by remember { mutableStateOf("—") }
    var fullscreen by remember { mutableStateOf(false) }

    var queueText by remember { mutableStateOf("") }
    var queue by remember { mutableStateOf<List<String>>(emptyList()) }
    var queueIndex by remember { mutableStateOf(0) }

    val controller = remember { PlayerController(context) }

    fun summarizeTracks(tracks: Tracks): String {
        val types = linkedSetOf<String>()
        for (g in tracks.groups) {
            for (i in 0 until g.length) {
                if (!g.isTrackSupported(i)) continue
                types.add(
                    when (g.mediaTrackGroup.type) {
                        C.TRACK_TYPE_VIDEO -> "Video"
                        C.TRACK_TYPE_AUDIO -> "Audio"
                        C.TRACK_TYPE_TEXT -> "Subtitles"
                        else -> "Other"
                    }
                )
            }
        }
        return if (types.isEmpty()) "None yet" else types.joinToString()
    }

    DisposableEffect(Unit) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == Player.STATE_BUFFERING
            }
            override fun onTracksChanged(tracks: Tracks) {
                trackInfo = summarizeTracks(tracks)
            }
            override fun onPlayerError(error: PlaybackException) {
                errorText = "Playback error (code ${error.errorCode}): ${error.message ?: "unknown"}"
            }
        }
        controller.player.addListener(listener)
        onDispose {
            controller.player.removeListener(listener)
            controller.release()
        }
    }

    // Immersive mode while fullscreen.
    DisposableEffect(fullscreen) {
        val activity = view.context as? Activity
        val wc = activity?.let { WindowCompat.getInsetsController(it.window, view) }
        if (fullscreen) wc?.hide(WindowInsetsCompat.Type.systemBars())
        else wc?.show(WindowInsetsCompat.Type.systemBars())
        onDispose { wc?.show(WindowInsetsCompat.Type.systemBars()) }
    }

    fun diagnose() {
        if (diagnosing || url.isBlank()) return
        diagnosing = true
        scope.launch {
            val r = NetworkDiagnostics.testDirectUrl(url.trim())
            report = r
            container.testHistoryStore.add(r)
            diagnosing = false
        }
    }

    fun play() {
        if (url.isBlank()) return
        errorText = null
        trackInfo = "Loading…"
        val kind = StreamKind.detect(url.trim())
        kindLabel = kind.label
        controller.play(url.trim(), mimeType = kind.mimeType)
    }

    fun loadQueue() {
        val parsed = queueText.lineSequence().map { it.trim() }.filter { it.isNotBlank() }.toList()
        queue = parsed
        if (parsed.isEmpty()) return
        queueIndex = 0
        url = parsed[0]
        play()
    }

    fun playIndex(index: Int) {
        if (index !in queue.indices) return
        queueIndex = index
        url = queue[index]
        play()
    }

    // Auto-start when opened with a pre-filled URL (e.g. from the Stream Finder).
    LaunchedEffect(Unit) {
        if (url.isNotBlank()) play()
    }

    if (fullscreen) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        player = controller.player
                        useController = false
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                    }
                }
            )
            PlayerOverlay(
                player = controller.player,
                isFullscreen = true,
                onToggleFullscreen = { fullscreen = false },
                onBack = { fullscreen = false },
                title = kindLabel,
                onPrevious = if (queue.isNotEmpty()) ({ playIndex(queueIndex - 1) }) else null,
                onNext = if (queue.isNotEmpty()) ({ playIndex(queueIndex + 1) }) else null
            )
            if (buffering) {
                CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center).size(36.dp),
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    } else {
        Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.direct_url_tester), fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .background(Color.Black)
            ) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            player = controller.player
                            useController = false
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                        }
                    }
                )
                PlayerOverlay(
                    player = controller.player,
                    isFullscreen = false,
                    onToggleFullscreen = { fullscreen = true },
                    onBack = onBack,
                    title = kindLabel,
                    onPrevious = if (queue.isNotEmpty()) ({ playIndex(queueIndex - 1) }) else null,
                    onNext = if (queue.isNotEmpty()) ({ playIndex(queueIndex + 1) }) else null
                )
                if (buffering) {
                    CircularProgressIndicator(
                        modifier = Modifier.align(Alignment.Center).size(36.dp),
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            OutlinedTextField(
                value = url,
                onValueChange = { url = it },
                label = { Text(stringResource(R.string.stream_url)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth(),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = MaterialTheme.colorScheme.primary,
                    unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                    cursorColor = MaterialTheme.colorScheme.primary
                )
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { play() },
                    enabled = url.isNotBlank(),
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                ) {
                    Icon(Icons.Filled.PlayArrow, null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.size(6.dp))
                    Text(stringResource(R.string.play))
                }
                OutlinedButton(
                    onClick = { diagnose() },
                    enabled = !diagnosing && url.isNotBlank(),
                    modifier = Modifier.weight(1f)
                ) {
                    if (diagnosing) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), color = MaterialTheme.colorScheme.primary, strokeWidth = 2.dp)
                    } else {
                        Text(stringResource(R.string.check_status))
                    }
                }
            }

            errorText?.let { err ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceContainer)
                        .padding(12.dp)
                ) {
                    Text(err, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = { play() }, modifier = Modifier.padding(top = 8.dp)) {
                        Icon(Icons.Filled.Refresh, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.size(6.dp))
                        Text(stringResource(R.string.retry))
                    }
                }
            }

            Text(
                stringResource(R.string.stream_type) + ": " + kindLabel + "  •  " +
                    stringResource(R.string.tracks) + ": " + trackInfo,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            OutlinedTextField(
                value = queueText,
                onValueChange = { queueText = it },
                label = { Text(stringResource(R.string.url_queue)) },
                placeholder = { Text(stringResource(R.string.url_queue_hint)) },
                minLines = 3,
                maxLines = 6,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth(),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = MaterialTheme.colorScheme.primary,
                    unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                    cursorColor = MaterialTheme.colorScheme.primary
                )
            )
            Button(
                onClick = { loadQueue() },
                enabled = queueText.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
            ) {
                Icon(Icons.Filled.PlayArrow, null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.size(6.dp))
                Text(stringResource(R.string.load_queue))
            }
            if (queue.isNotEmpty()) {
                Text(
                    stringResource(R.string.queue_position, queueIndex + 1, queue.size),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { playIndex(queueIndex - 1) },
                        enabled = queueIndex > 0,
                        modifier = Modifier.weight(1f)
                    ) { Text(stringResource(R.string.previous_channel)) }
                    OutlinedButton(
                        onClick = { playIndex(queueIndex + 1) },
                        enabled = queueIndex < queue.size - 1,
                        modifier = Modifier.weight(1f)
                    ) { Text(stringResource(R.string.next_channel)) }
                }
            }

            report?.let { ReportCard(it) }
            Spacer(Modifier.height(24.dp))
        }
    }
    }
}