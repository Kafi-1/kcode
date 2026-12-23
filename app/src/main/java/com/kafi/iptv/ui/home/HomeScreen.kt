package com.kafi.iptv.ui.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.kafi.iptv.R
import com.kafi.iptv.data.local.entity.FavoriteEntity
import com.kafi.iptv.data.local.entity.PlaylistEntity
import com.kafi.iptv.data.local.entity.WatchHistoryEntity
import com.kafi.iptv.data.model.AutoUpdateMode
import com.kafi.iptv.di.AppContainer
import com.kafi.iptv.di.appContainer
import com.kafi.iptv.ui.components.AppFooter
import com.kafi.iptv.ui.components.ChannelLogo
import com.kafi.iptv.ui.components.EmptyState
import com.kafi.iptv.ui.components.PlaylistRow
import com.kafi.iptv.ui.components.SectionHeader
import com.kafi.iptv.ui.playlists.ManagePlaylistDialog
import com.kafi.iptv.ui.playlists.RenamePlaylistDialog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class HomeViewModel(container: AppContainer) : ViewModel() {
    private val repo = container.playlistRepository

    val playlists = repo.observePlaylists()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val favorites = container.favoriteRepository.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val history = container.historyRepository.observeRecent(15)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val message = MutableStateFlow<String?>(null)

    fun refresh(id: Long) = viewModelScope.launch {
        runCatching { repo.refresh(id) }
            .onSuccess { message.value = "Added ${it.added} • Updated ${it.updated} • Removed ${it.removed}" }
            .onFailure { message.value = "Refresh failed: ${it.message}" }
    }

    fun delete(id: Long) = viewModelScope.launch { repo.deletePlaylist(id) }

    fun setActive(id: Long) = viewModelScope.launch { repo.setActive(id) }

    fun rename(playlist: PlaylistEntity, name: String) = viewModelScope.launch {
        repo.renamePlaylist(playlist, name)
    }

    fun updateMeta(
        playlist: PlaylistEntity,
        name: String,
        source: String?,
        username: String?,
        password: String?,
        mac: String?
    ) = viewModelScope.launch {
        repo.updatePlaylist(playlist, name, source, username, password, mac)
    }

    fun setAutoUpdate(id: Long, mode: AutoUpdateMode) = viewModelScope.launch {
        repo.setAutoUpdateMode(id, mode)
    }

    fun toggleEnabled(p: PlaylistEntity) = viewModelScope.launch {
        repo.setPlaylistEnabled(p.id, !p.enabled)
    }

    fun clearMessage() { message.value = null }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    onOpenSearch: () -> Unit,
    onOpenFavorites: () -> Unit,
    onOpenPlaylist: (Long) -> Unit,
    onAddPlaylist: () -> Unit,
    onOpenEditor: (Long) -> Unit,
    onPlay: (channelId: Long, playlistId: Long) -> Unit
) {
    val container = LocalContext.current.appContainer()
    val vm: HomeViewModel = viewModel(
        factory = viewModelFactory { initializer { HomeViewModel(container) } }
    )
    val scope = rememberCoroutineScope()

    val playlists by vm.playlists.collectAsStateWithLifecycle()
    val favorites by vm.favorites.collectAsStateWithLifecycle()
    val history by vm.history.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }

    var renameTarget by remember { mutableStateOf<PlaylistEntity?>(null) }
    var manageTarget by remember { mutableStateOf<PlaylistEntity?>(null) }

    renameTarget?.let { p ->
        RenamePlaylistDialog(
            currentName = p.name,
            onDismiss = { renameTarget = null },
            onConfirm = { vm.rename(p, it); renameTarget = null }
        )
    }
    manageTarget?.let { p ->
        ManagePlaylistDialog(
            playlist = p,
            onDismiss = { manageTarget = null },
            onConfirm = { name, source, username, password, mac ->
                vm.updateMeta(p, name, source, username, password, mac)
                manageTarget = null
            }
        )
    }

    LaunchedEffect(message) {
        message?.let { snackbar.showSnackbar(it); vm.clearMessage() }
    }

    fun playByStableId(stableId: String, playlistId: Long? = null) {
        scope.launch {
            container.playlistRepository.findChannelByStableId(stableId, playlistId)?.let {
                onPlay(it.id, it.playlistId)
            }
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        stringResource(R.string.app_name),
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                },
                actions = {
                    IconButton(onClick = onOpenSearch) {
                        Icon(Icons.Filled.Search, stringResource(R.string.search_hint))
                    }
                    IconButton(onClick = onOpenFavorites) {
                        Icon(Icons.Filled.Favorite, stringResource(R.string.nav_favorites))
                    }
                    IconButton(onClick = onAddPlaylist) {
                        Icon(Icons.Filled.Add, stringResource(R.string.add_playlist))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.primary
                )
            )
        }
    ) { padding ->
        if (playlists.isEmpty() && favorites.isEmpty() && history.isEmpty()) {
            Column(Modifier.fillMaxSize().padding(padding)) {
                EmptyState(
                    title = stringResource(R.string.no_playlists),
                    subtitle = stringResource(R.string.no_playlists_desc),
                    actionLabel = stringResource(R.string.add_playlist),
                    onAction = onAddPlaylist,
                    modifier = Modifier.weight(1f)
                )
                AppFooter()
            }
            return@Scaffold
        }

        LazyColumn(
            contentPadding = PaddingValues(
                top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 24.dp
            ),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (history.isNotEmpty()) {
                item { SectionHeader(stringResource(R.string.continue_watching)) }
                item { HistoryRow(history) { playByStableId(it.stableId, it.playlistId) } }
            }
            if (favorites.isNotEmpty()) {
                item { SectionHeader(stringResource(R.string.favorites)) }
                item { FavoriteRow(favorites) { playByStableId(it.stableId, it.playlistId) } }
            }
            item { SectionHeader(stringResource(R.string.live_tv)) }
            items(playlists, key = { it.id }) { playlist ->
                PlaylistRow(
                    playlist = playlist,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    onClick = { onOpenPlaylist(playlist.id) },
                    onRefresh = { vm.refresh(playlist.id) },
                    onEdit = { onOpenEditor(playlist.id) },
                    onRename = { renameTarget = playlist },
                    onManage = { manageTarget = playlist },
                    onSetActive = { vm.setActive(playlist.id) },
                    onAutoUpdate = { vm.setAutoUpdate(playlist.id, it) },
                    onDelete = { vm.delete(playlist.id) },
                    onToggleEnabled = { vm.toggleEnabled(playlist) }
                )
            }
            item(key = "footer") { AppFooter(Modifier.padding(top = 8.dp)) }
        }
    }
}

@Composable
private fun HistoryRow(items: List<WatchHistoryEntity>, onClick: (WatchHistoryEntity) -> Unit) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        items(items, key = { it.id }) { item ->
            ChannelChip(item.channelName, item.logoUrl) { onClick(item) }
        }
    }
}

@Composable
private fun FavoriteRow(items: List<FavoriteEntity>, onClick: (FavoriteEntity) -> Unit) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        items(items, key = { it.id }) { item ->
            ChannelChip(item.channelName, item.logoUrl) { onClick(item) }
        }
    }
}

@Composable
private fun ChannelChip(name: String, logoUrl: String?, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .width(84.dp)
            .clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        ChannelLogo(logoUrl, name, Modifier.size(72.dp), CircleShape)
        Spacer(Modifier.height(6.dp))
        Text(
            name,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
    }
}