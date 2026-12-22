package com.kafi.iptv.ui.player

import android.app.Activity
import android.content.Intent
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import com.kafi.iptv.R
import com.kafi.iptv.data.local.entity.ChannelEntity
import com.kafi.iptv.data.prefs.AppSettings
import com.kafi.iptv.data.remote.MacPortalClient
import com.kafi.iptv.di.AppContainer
import com.kafi.iptv.di.appContainer
import com.kafi.iptv.player.PlayerController
import com.kafi.iptv.player.sniffMimeType
import com.kafi.iptv.ui.components.ChannelListItem
import com.kafi.iptv.ui.components.ErrorState
import com.kafi.iptv.ui.components.SectionHeader
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.json.JSONObject

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerViewModel(
    container: AppContainer,
    private val channelId: Long,
    private val playlistId: Long
) : ViewModel() {

    private val repo = container.playlistRepository
    private val favoriteRepo = container.favoriteRepository
    private val historyRepo = container.historyRepository
    private val settingsRepo = container.settingsRepository

    @Volatile
    private var currentSettings = AppSettings()

    val controller = PlayerController(container.appContext)

    private val current = MutableStateFlow<ChannelEntity?>(null)
    val channel = current

    val playbackError = MutableStateFlow(false)
    val position = MutableStateFlow(0)
    val alternatives = MutableStateFlow<List<ChannelEntity>>(emptyList())

    private var siblings: List<ChannelEntity> = emptyList()
    private var playJob: Job? = null
    private var reconnectJob: Job? = null
    private var reconnectAttempts = 0

    val isFavorite = current
        .flatMapLatest { c -> if (c == null) flowOf(false) else favoriteRepo.observeIsFavorite(c.stableId) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val suggested = current
        .flatMapLatest { c -> flowOf(siblings.filter { it.id != c?.id }.take(20)) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    init {
        viewModelScope.launch {
            settingsRepo.settings.collect { s ->
                currentSettings = s
                controller.forceSoftwareDecoding = !s.hardwareDecoder
            }
        }
        controller.player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                val s = currentSettings
                if (s.autoReconnect && reconnectAttempts < MAX_RECONNECT_ATTEMPTS) {
                    reconnectAttempts++
                    reconnectJob?.cancel()
                    reconnectJob = viewModelScope.launch {
                        delay(RECONNECT_DELAY_MS)
                        controller.retry(startPlaying = currentSettings.autoPlay)
                    }
                    return
                }
                playbackError.value = true
                val c = current.value ?: return
                viewModelScope.launch {
                    alternatives.value = runCatching { repo.findAlternatives(c) }.getOrDefault(emptyList())
                }
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) {
                    reconnectAttempts = 0
                    reconnectJob?.cancel()
                    alternatives.value = emptyList()
                }
                if (state == Player.STATE_READY || state == Player.STATE_BUFFERING) playbackError.value = false
            }
        })
        viewModelScope.launch {
            val ch = repo.getChannel(channelId)
            siblings = when {
                ch == null -> emptyList()
                playlistId > 0 -> repo.getPlayableChannels(playlistId)
                    .let { if (it.any { c -> c.id == channelId }) it else listOf(ch) + it }
                else -> listOf(ch)
            }
            val start = siblings.indexOfFirst { it.id == channelId }.coerceAtLeast(0)
            playAt(start)
        }
    }

    fun playChannel(id: Long) {
        val idx = siblings.indexOfFirst { it.id == id }
        if (idx >= 0) playAt(idx)
    }

    /** Plays the same channel sourced from another playlist. */
    fun playAlternative(ch: ChannelEntity) {
        if (siblings.none { it.id == ch.id }) siblings = siblings + ch
        playChannel(ch.id)
    }

    fun next() {
        if (siblings.isEmpty()) return
        playAt((position.value + 1).coerceAtMost(siblings.lastIndex))
    }

    fun previous() {
        if (siblings.isEmpty()) return
        playAt((position.value - 1).coerceAtLeast(0))
    }

    fun retry() {
        playbackError.value = false
        reconnectAttempts = 0
        playAt(position.value)
    }

    fun toggleFavorite() {
        val c = current.value ?: return
        viewModelScope.launch { favoriteRepo.toggle(c, isFavorite.value) }
    }

    private fun playAt(index: Int) {
        val c = siblings.getOrNull(index) ?: return
        position.value = index
        playbackError.value = false
        alternatives.value = emptyList()
        reconnectAttempts = 0
        reconnectJob?.cancel()
        current.value = c
        playJob?.cancel()
        playJob = viewModelScope.launch {
            val s = settingsRepo.settings.first()
            val url = resolvePlayableUrl(c)
            val mime = sniffMimeType(url, c.userAgent, c.referer)
            controller.play(url, c.userAgent, c.referer, mime, startPlaying = s.autoPlay)
            if (s.rememberLastChannel) historyRepo.record(c, maxEntries = s.historyLimit)
        }
    }

    /**
     * MAC portal channels keep a Stalker `cmd` (e.g. `http://localhost/ch/123_`)
     * until create_link resolves it. Resolve lazily here when the stored URL is
     * still a local command, so playback works even if import-time resolution
     * failed or the link expired.
     */
    private suspend fun resolvePlayableUrl(c: ChannelEntity): String {
        val url = c.streamUrl
        val unresolved = url.contains("localhost", ignoreCase = true) ||
            url.startsWith("ffrt", ignoreCase = true) ||
            url.startsWith("ffmpeg", ignoreCase = true)
        if (!unresolved) return url
        val attrs = runCatching { JSONObject(c.extraAttrs.orEmpty()) }.getOrNull() ?: return url
        val portal = attrs.optString("portal")
        val mac = attrs.optString("mac")
        val cmd = attrs.optString("cmd").ifBlank { url }
        if (portal.isBlank() || mac.isBlank()) return url
        val type = when (c.contentType.uppercase()) {
            "VOD" -> "vod"
            "SERIES" -> "series"
            else -> "itv"
        }
        return runCatching { MacPortalClient.resolveStream(portal, mac, cmd, type) }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: url
    }

    override fun onCleared() {
        reconnectJob?.cancel()
        controller.release()
    }

    private companion object {
        const val MAX_RECONNECT_ATTEMPTS = 3
        const val RECONNECT_DELAY_MS = 1500L
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerScreen(
    channelId: Long,
    playlistId: Long,
    onBack: () -> Unit
) {
    val container = LocalContext.current.appContainer()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val view = LocalView.current
    val vm: PlayerViewModel = viewModel(
        factory = viewModelFactory { initializer { PlayerViewModel(container, channelId, playlistId) } }
    )
    val channel by vm.channel.collectAsStateWithLifecycle()
    val isFavorite by vm.isFavorite.collectAsStateWithLifecycle()
    val error by vm.playbackError.collectAsStateWithLifecycle()
    val suggested by vm.suggested.collectAsStateWithLifecycle()
    val alternatives by vm.alternatives.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }

    var fullscreen by remember { mutableStateOf(false) }

    val copiedMsg = stringResource(R.string.link_copied)
    var pendingCopy by remember { mutableStateOf(false) }
    LaunchedEffect(pendingCopy) {
        if (pendingCopy) { snackbar.showSnackbar(copiedMsg); pendingCopy = false }
    }

    DisposableEffect(fullscreen) {
        val activity = view.context as? Activity
        val wc = activity?.let { WindowCompat.getInsetsController(it.window, view) }
        if (fullscreen) wc?.hide(WindowInsetsCompat.Type.systemBars())
        else wc?.show(WindowInsetsCompat.Type.systemBars())
        onDispose { wc?.show(WindowInsetsCompat.Type.systemBars()) }
    }

    if (fullscreen) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
        ) {
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        player = vm.controller.player
                        useController = false
                    }
                },
                modifier = Modifier.fillMaxSize()
            )
            PlayerOverlay(
                player = vm.controller.player,
                isFullscreen = true,
                onToggleFullscreen = { fullscreen = false },
                onBack = { fullscreen = false },
                title = channel?.name,
                onPrevious = { vm.previous() },
                onNext = { vm.next() }
            )
            if (error) {
                ErrorState(
                    message = stringResource(R.string.unable_to_play),
                    onRetry = { vm.retry() },
                    onPrevious = { vm.previous() },
                    onNext = { vm.next() },
                    modifier = Modifier.background(Color.Black.copy(alpha = 0.8f))
                )
            }
        }
    } else {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            snackbarHost = { SnackbarHost(snackbar) }
        ) { padding ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            ) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(16f / 9f)
                            .background(Color.Black)
                    ) {
                        AndroidView(
                            factory = { ctx ->
                                PlayerView(ctx).apply {
                                    player = vm.controller.player
                                    useController = false
                                }
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                        PlayerOverlay(
                            player = vm.controller.player,
                            isFullscreen = false,
                            onToggleFullscreen = { fullscreen = true },
                            onBack = onBack,
                            title = channel?.name,
                            onPrevious = { vm.previous() },
                            onNext = { vm.next() }
                        )
                        if (error) {
                            ErrorState(
                                message = stringResource(R.string.unable_to_play),
                                onRetry = { vm.retry() },
                                onPrevious = { vm.previous() },
                                onNext = { vm.next() },
                                modifier = Modifier.background(Color.Black.copy(alpha = 0.8f))
                            )
                        }
                    }
                }

                item {
                    Column(Modifier.padding(16.dp)) {
                        Text(
                            channel?.name ?: "",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        if (!channel?.category.isNullOrBlank()) {
                            Text(
                                channel!!.category!!.uppercase(),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Spacer(Modifier.height(12.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(onClick = { vm.previous() }) {
                                Icon(Icons.Filled.SkipPrevious, stringResource(R.string.previous_channel))
                            }
                            IconButton(onClick = { vm.next() }) {
                                Icon(Icons.Filled.SkipNext, stringResource(R.string.next_channel))
                            }
                            IconButton(onClick = { vm.toggleFavorite() }) {
                                Icon(
                                    if (isFavorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                                    stringResource(R.string.favorite),
                                    tint = if (isFavorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                )
                            }
                            IconButton(onClick = {
                                channel?.streamUrl?.let { url ->
                                    clipboard.setText(AnnotatedString(url))
                                    pendingCopy = true
                                }
                            }) {
                                Icon(Icons.Filled.ContentCopy, stringResource(R.string.copy_link))
                            }
                            IconButton(onClick = {
                                channel?.let { c ->
                                    val send = Intent(Intent.ACTION_SEND).apply {
                                        type = "text/plain"
                                        putExtra(Intent.EXTRA_SUBJECT, c.name)
                                        putExtra(Intent.EXTRA_TEXT, c.streamUrl)
                                    }
                                    context.startActivity(Intent.createChooser(send, c.name))
                                }
                            }) {
                                Icon(Icons.Filled.Share, stringResource(R.string.share))
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        channel?.let { c ->
                            Text(
                                stringResource(R.string.stream_url),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                c.streamUrl,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                if (error && alternatives.isNotEmpty()) {
                    item { SectionHeader(stringResource(R.string.try_another_source)) }
                    items(alternatives, key = { "alt-${it.id}" }) { alt ->
                        ChannelListItem(
                            name = alt.name,
                            subtitle = alt.category,
                            logoUrl = alt.logoUrl,
                            onClick = { vm.playAlternative(alt) },
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                        )
                    }
                }

                if (suggested.isNotEmpty()) {
                    item { SectionHeader(stringResource(R.string.suggested)) }
                    items(suggested, key = { it.id }) { c ->
                        ChannelListItem(
                            name = c.name,
                            subtitle = c.category,
                            logoUrl = c.logoUrl,
                            onClick = { vm.playChannel(c.id) },
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                        )
                    }
                }
            }
        }
    }
}