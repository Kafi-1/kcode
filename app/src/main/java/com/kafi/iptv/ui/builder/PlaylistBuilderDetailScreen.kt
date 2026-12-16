package com.kafi.iptv.ui.builder

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.kafi.iptv.R
import com.kafi.iptv.data.local.entity.ChannelEntity
import com.kafi.iptv.di.AppContainer
import com.kafi.iptv.di.appContainer
import com.kafi.iptv.ui.components.ChannelListItem
import com.kafi.iptv.ui.components.EmptyState
import com.kafi.iptv.util.UriIo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class PlaylistBuilderDetailViewModel(container: AppContainer, private val playlistId: Long) : ViewModel() {
    private val repo = container.playlistRepository

    val playlist = repo.observePlaylist(playlistId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val channels = repo.observeChannels(playlistId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val playlists = repo.observePlaylists()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val message = MutableStateFlow<String?>(null)
    val busy = MutableStateFlow(false)

    fun addChannel(name: String, url: String, logo: String?, category: String?) = viewModelScope.launch {
        val finalName = name.ifBlank { url.substringAfterLast('/').ifBlank { "Stream" } }
        repo.addChannel(playlistId, finalName, url, logo, category, null, null)
    }

    fun delete(id: Long) = viewModelScope.launch { repo.deleteChannels(listOf(id)) }

    fun copyFrom(sourceId: Long) = viewModelScope.launch {
        busy.value = true
        runCatching {
            val ids = repo.getPlayableChannels(sourceId).map { it.id }
            repo.copyChannelsInto(playlistId, ids)
            ids.size
        }.onSuccess { message.value = "Copied $it channels" }
            .onFailure { message.value = "Copy failed: ${it.message}" }
        busy.value = false
    }

    fun fetchM3u(url: String) = runFetch { repo.appendFromUrl(playlistId, url) }

    fun fetchXtream(server: String, user: String, pass: String, vod: Boolean) =
        runFetch { repo.appendFromXtream(playlistId, server, user, pass, vod) }

    fun fetchMac(portal: String, mac: String) = runFetch { repo.appendFromMacPortal(playlistId, portal, mac) }

    private fun runFetch(block: suspend () -> Int) = viewModelScope.launch {
        busy.value = true
        runCatching { block() }
            .onSuccess { message.value = "Added $it channels" }
            .onFailure { message.value = "Fetch failed: ${it.message}" }
        busy.value = false
    }

    fun export(context: Context, uri: Uri) = viewModelScope.launch {
        runCatching { UriIo.writeText(context, uri, repo.exportM3u(playlistId)) }
            .onSuccess { message.value = "Exported M3U" }
            .onFailure { message.value = "Export failed: ${it.message}" }
    }

    fun clearMessage() { message.value = null }
}

private enum class FetchMode { M3U, XTREAM, MAC }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistBuilderDetailScreen(playlistId: Long, onBack: () -> Unit) {
    val container = LocalContext.current.appContainer()
    val context = LocalContext.current
    val vm: PlaylistBuilderDetailViewModel = viewModel(
        factory = viewModelFactory { initializer { PlaylistBuilderDetailViewModel(container, playlistId) } }
    )
    val playlist by vm.playlist.collectAsStateWithLifecycle()
    val channels by vm.channels.collectAsStateWithLifecycle()
    val playlists by vm.playlists.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }

    var menuOpen by remember { mutableStateOf(false) }
    var showAdd by remember { mutableStateOf(false) }
    var showCopy by remember { mutableStateOf(false) }
    var showFetch by remember { mutableStateOf(false) }

    val exportM3u = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("audio/x-mpegurl")) { uri ->
        if (uri != null) vm.export(context, uri)
    }

    LaunchedEffect(message) {
        message?.let { snackbar.showSnackbar(it); vm.clearMessage() }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(playlist?.name ?: "", fontWeight = FontWeight.Bold, maxLines = 1) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                },
                actions = {
                    IconButton(onClick = { menuOpen = true }) { Icon(Icons.Filled.MoreVert, "Options") }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.builder_download_m3u)) },
                            leadingIcon = { Icon(Icons.Filled.Download, null) },
                            onClick = {
                                menuOpen = false
                                exportM3u.launch("${playlist?.name ?: "playlist"}.m3u")
                            }
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { showAdd = true }) {
                Icon(Icons.Filled.Add, stringResource(R.string.add_channel))
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(onClick = { showCopy = true }, enabled = !busy) {
                    Icon(Icons.Filled.ContentCopy, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(6.dp))
                    Text(stringResource(R.string.builder_copy_from))
                }
                OutlinedButton(onClick = { showFetch = true }, enabled = !busy) {
                    Icon(Icons.Filled.CloudDownload, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(6.dp))
                    Text(stringResource(R.string.builder_fetch))
                }
                if (busy) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                }
            }

            if (channels.isEmpty()) {
                EmptyState(
                    title = stringResource(R.string.empty_generic),
                    subtitle = stringResource(R.string.builder_empty_detail),
                    actionLabel = stringResource(R.string.add_channel),
                    onAction = { showAdd = true }
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        top = 8.dp,
                        bottom = 88.dp,
                        start = 16.dp,
                        end = 16.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(channels, key = { it.id }) { channel ->
                        ChannelListItem(
                            name = channel.name,
                            subtitle = channel.category,
                            logoUrl = channel.logoUrl,
                            onClick = {},
                            trailing = {
                                IconButton(onClick = { vm.delete(channel.id) }) {
                                    Icon(Icons.Filled.Delete, stringResource(R.string.delete))
                                }
                            }
                        )
                    }
                }
            }
        }
    }

    if (showAdd) {
        ChannelDialog(
            onDismiss = { showAdd = false },
            onSave = { name, url, logo, category ->
                vm.addChannel(name, url, logo, category)
                showAdd = false
            }
        )
    }
    if (showCopy) {
        CopyDialog(
            playlists = playlists.filter { it.id != playlistId },
            onDismiss = { showCopy = false },
            onCopy = { sourceId -> vm.copyFrom(sourceId); showCopy = false }
        )
    }
    if (showFetch) {
        FetchDialog(
            onDismiss = { showFetch = false },
            onM3u = { url -> vm.fetchM3u(url) },
            onXtream = { s, u, p, vod -> vm.fetchXtream(s, u, p, vod) },
            onMac = { portal, mac -> vm.fetchMac(portal, mac) }
        )
    }
}

@Composable
private fun ChannelDialog(
    onDismiss: () -> Unit,
    onSave: (name: String, url: String, logo: String?, category: String?) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var logo by remember { mutableStateOf("") }
    var category by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.add_channel)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Field(url, { url = it }, stringResource(R.string.stream_url))
                Field(name, { name = it }, stringResource(R.string.channel_name))
                Field(logo, { logo = it }, stringResource(R.string.logo_url))
                Field(category, { category = it }, stringResource(R.string.category))
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (url.isNotBlank()) {
                        onSave(name.trim(), url.trim(), logo.ifBlank { null }, category.ifBlank { null })
                    }
                }
            ) { Text(stringResource(R.string.save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        }
    )
}

@Composable
private fun CopyDialog(
    playlists: List<com.kafi.iptv.data.local.entity.PlaylistEntity>,
    onDismiss: () -> Unit,
    onCopy: (Long) -> Unit
) {
    var selected by remember { mutableStateOf<Long?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.builder_copy_from)) },
        text = {
            if (playlists.isEmpty()) {
                Text(stringResource(R.string.builder_no_source))
            } else {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    playlists.forEach { p ->
                        FilterChip(
                            selected = selected == p.id,
                            onClick = { selected = p.id },
                            label = { Text(p.name) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.primary,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimary
                            )
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { selected?.let(onCopy) }, enabled = selected != null) {
                Text(stringResource(R.string.builder_copy_action))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        }
    )
}

@Composable
private fun FetchDialog(
    onDismiss: () -> Unit,
    onM3u: (String) -> Unit,
    onXtream: (String, String, String, Boolean) -> Unit,
    onMac: (String, String) -> Unit
) {
    var mode by remember { mutableStateOf(FetchMode.M3U) }
    var url by remember { mutableStateOf("") }
    var server by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var portal by remember { mutableStateOf("") }
    var mac by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.builder_fetch)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FetchMode.entries.forEach { m ->
                        FilterChip(
                            selected = mode == m,
                            onClick = { mode = m },
                            label = { Text(m.name) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.primary,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimary
                            )
                        )
                    }
                }
                when (mode) {
                    FetchMode.M3U -> Field(url, { url = it }, stringResource(R.string.m3u_or_json_url))
                    FetchMode.XTREAM -> {
                        Field(server, { server = it }, stringResource(R.string.server_url))
                        Field(user, { user = it }, stringResource(R.string.username))
                        Field(pass, { pass = it }, stringResource(R.string.password))
                    }
                    FetchMode.MAC -> {
                        Field(portal, { portal = it }, stringResource(R.string.portal_url))
                        Field(mac, { mac = it }, stringResource(R.string.mac_address))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                when (mode) {
                    FetchMode.M3U -> if (url.isNotBlank()) { onM3u(url.trim()); onDismiss() }
                    FetchMode.XTREAM -> if (server.isNotBlank()) { onXtream(server.trim(), user.trim(), pass, true); onDismiss() }
                    FetchMode.MAC -> if (portal.isNotBlank() && mac.isNotBlank()) { onMac(portal.trim(), mac.trim()); onDismiss() }
                }
            }) { Text(stringResource(R.string.run_test)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        }
    )
}

@Composable
private fun Field(value: String, onValueChange: (String) -> Unit, label: String) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
}