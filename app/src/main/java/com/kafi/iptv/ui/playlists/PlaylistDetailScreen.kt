package com.kafi.iptv.ui.playlists

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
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
import com.kafi.iptv.data.model.AutoUpdateMode
import com.kafi.iptv.di.AppContainer
import com.kafi.iptv.di.appContainer
import com.kafi.iptv.ui.components.ChannelGridItem
import com.kafi.iptv.ui.components.EmptyState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class PlaylistDetailViewModel(container: AppContainer, val playlistId: Long) : ViewModel() {
    private val repo = container.playlistRepository

    val playlist = repo.observePlaylist(playlistId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val channels = repo.observeChannels(playlistId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val categories = repo.observeCategories(playlistId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val statuses = MutableStateFlow<Map<Long, Boolean>>(emptyMap())
    val checking = MutableStateFlow(false)
    val checkedCount = MutableStateFlow(0)
    val totalCount = MutableStateFlow(0)
    private var checkJob: Job? = null

    // Filters live here and the list is filtered off the main thread, so large
    // playlists don't jank while scrolling or typing.
    val selectedCategory = MutableStateFlow<String?>(null)
    val query = MutableStateFlow("")
    val statusFilter = MutableStateFlow("all")

    private val filterStatuses = combine(statusFilter, statuses) { sf, st ->
        if (sf == "all") emptyMap<Long, Boolean>() else st
    }.distinctUntilChanged()

    val visible = combine(channels, selectedCategory, query, statusFilter, filterStatuses) { list, cat, q, sf, st ->
        list.filter { ch ->
            !ch.hidden &&
                (cat == null || ch.category == cat) &&
                (q.isBlank() ||
                    ch.name.contains(q, true) ||
                    ch.category?.contains(q, true) == true) &&
                when (sf) {
                    "live" -> st[ch.id] == true
                    "down" -> st[ch.id] == false
                    else -> true
                }
        }
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Probes channels 20 at a time and streams live/down results as they arrive. */
    fun checkStatuses() {
        val items = channels.value.filter { !it.hidden }
        if (checking.value || items.isEmpty()) return
        statuses.value = emptyMap()
        checkedCount.value = 0
        totalCount.value = items.size
        checking.value = true
        checkJob = viewModelScope.launch {
            try {
                repo.probeStatuses(items, concurrency = 20) { partial ->
                    statuses.value = partial
                    checkedCount.value = partial.size
                }
            } finally {
                checking.value = false
                checkJob = null
            }
        }
    }

    fun cancelCheck() {
        checkJob?.cancel()
        checkJob = null
        checking.value = false
    }

    fun deletePlaylist(onDone: () -> Unit) = viewModelScope.launch {
        repo.deletePlaylist(playlistId)
        onDone()
    }

    fun refresh() = viewModelScope.launch {
        runCatching { repo.refresh(playlistId) }
    }

    fun setActive() = viewModelScope.launch { repo.setActive(playlistId) }

    fun setAutoUpdate(mode: AutoUpdateMode) = viewModelScope.launch {
        repo.setAutoUpdateMode(playlistId, mode)
    }

    fun updateMeta(
        name: String,
        source: String?,
        username: String?,
        password: String?,
        mac: String?
    ) = viewModelScope.launch {
        playlist.value?.let { repo.updatePlaylist(it, name, source, username, password, mac) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistDetailScreen(
    playlistId: Long,
    onBack: () -> Unit,
    onOpenEditor: (Long) -> Unit,
    onOpenStatus: (Long) -> Unit,
    onPlay: (channelId: Long, playlistId: Long) -> Unit,
    onDeleted: () -> Unit
) {
    val container = LocalContext.current.appContainer()
    val vm: PlaylistDetailViewModel = viewModel(
        factory = viewModelFactory { initializer { PlaylistDetailViewModel(container, playlistId) } }
    )
    val playlist by vm.playlist.collectAsStateWithLifecycle()
    val channels by vm.channels.collectAsStateWithLifecycle()
    val categories by vm.categories.collectAsStateWithLifecycle()
    val statuses by vm.statuses.collectAsStateWithLifecycle()
    val checking by vm.checking.collectAsStateWithLifecycle()
    val checkedCount by vm.checkedCount.collectAsStateWithLifecycle()
    val totalCount by vm.totalCount.collectAsStateWithLifecycle()

    val gridState = rememberLazyGridState()
    val selectedCategory by vm.selectedCategory.collectAsStateWithLifecycle()
    val query by vm.query.collectAsStateWithLifecycle()
    val statusFilter by vm.statusFilter.collectAsStateWithLifecycle()
    val visible by vm.visible.collectAsStateWithLifecycle()
    var searchActive by rememberSaveable { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var showManage by remember { mutableStateOf(false) }
    var showAutoUpdate by remember { mutableStateOf(false) }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.delete_playlist)) },
            text = { Text(stringResource(R.string.delete_playlist_confirm)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    vm.deletePlaylist(onDeleted)
                }) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }

    if (showAutoUpdate) {
        playlist?.let { p ->
            AutoUpdateDialog(
                current = p.autoUpdateMode,
                onDismiss = { showAutoUpdate = false },
                onSelect = { vm.setAutoUpdate(it) }
            )
        }
    }
    if (showManage) {
        playlist?.let { p ->
            ManagePlaylistDialog(
                playlist = p,
                onDismiss = { showManage = false },
                onConfirm = { name, source, username, password, mac ->
                    vm.updateMeta(name, source, username, password, mac)
                }
            )
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(playlist?.name ?: "", fontWeight = FontWeight.Bold, maxLines = 1) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                    }
                },
                actions = {
                    IconButton(onClick = { searchActive = !searchActive; if (!searchActive) vm.query.value = "" }) {
                        Icon(
                            if (searchActive) Icons.Filled.Close else Icons.Filled.Search,
                            stringResource(R.string.search)
                        )
                    }
                    if (checking) {
                        Text(
                            "$checkedCount/$totalCount",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(end = 4.dp)
                        )
                        IconButton(onClick = { vm.cancelCheck() }) {
                            Icon(Icons.Filled.Close, stringResource(R.string.stop_check))
                        }
                    } else {
                        IconButton(onClick = { vm.checkStatuses() }) {
                            Icon(Icons.Filled.NetworkCheck, stringResource(R.string.check_status))
                        }
                    }
                    IconButton(onClick = { menuOpen = true }) {
                        Icon(Icons.Filled.MoreVert, "Options")
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.refresh_now)) },
                            onClick = { menuOpen = false; vm.refresh() }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.check_all_status)) },
                            leadingIcon = { Icon(Icons.Filled.NetworkCheck, null) },
                            onClick = { menuOpen = false; onOpenStatus(playlistId) }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.auto_update)) },
                            onClick = { menuOpen = false; showAutoUpdate = true }
                        )
                        if (playlist?.isActive != true) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.set_active)) },
                                onClick = { menuOpen = false; vm.setActive() }
                            )
                        }
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.edit_playlist)) },
                            onClick = { menuOpen = false; showManage = true }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.edit)) },
                            leadingIcon = { Icon(Icons.Filled.Edit, null) },
                            onClick = { menuOpen = false; onOpenEditor(playlistId) }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.delete_playlist)) },
                            leadingIcon = { Icon(Icons.Filled.Delete, null) },
                            onClick = { menuOpen = false; confirmDelete = true }
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = padding.calculateTopPadding())
        ) {
            playlist?.let { p ->
                val updatedText = if (p.lastUpdated <= 0L) stringResource(R.string.never)
                else java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US)
                    .format(java.util.Date(p.lastUpdated))
                Text(
                    text = stringResource(R.string.last_updated) + ": " + updatedText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
                )
            }

            if (searchActive) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { vm.query.value = it },
                    placeholder = { Text(stringResource(R.string.search_channels)) },
                    leadingIcon = { Icon(Icons.Filled.Search, null) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                        cursorColor = MaterialTheme.colorScheme.primary
                    )
                )
            }

            if (channels.isEmpty()) {
                EmptyState(
                    title = stringResource(R.string.empty_generic),
                    subtitle = stringResource(R.string.add_channel)
                )
                return@Column
            }

            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 150.dp),
                state = gridState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    top = 4.dp,
                    bottom = padding.calculateBottomPadding() + 88.dp,
                    start = 12.dp,
                    end = 12.dp
                ),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (categories.isNotEmpty() && !searchActive) {
                    item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
                        CategoryFilterRow(
                            categories = categories,
                            selected = selectedCategory,
                            onSelect = { vm.selectedCategory.value = it }
                        )
                    }
                }
                if (statuses.isNotEmpty()) {
                    item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
                        StatusFilterRow(
                            statusFilter = statusFilter,
                            liveCount = remember(statuses) { statuses.count { it.value } },
                            downCount = remember(statuses) { statuses.count { !it.value } },
                            onSelect = { vm.statusFilter.value = it }
                        )
                    }
                }
                gridItems(visible, key = { it.id }) { channel ->
                    ChannelGridItem(
                        name = channel.name,
                        category = channel.category,
                        logoUrl = channel.logoUrl,
                        onClick = { onPlay(channel.id, playlistId) },
                        status = statuses[channel.id]
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CategoryFilterRow(
    categories: List<String>,
    selected: String?,
    onSelect: (String?) -> Unit
) {
    LazyRow(
        contentPadding = PaddingValues(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item {
            FilterChip(
                selected = selected == null,
                onClick = { onSelect(null) },
                label = { Text("All") },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.primary,
                    selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                )
            )
        }
        items(categories, key = { it }) { cat ->
            FilterChip(
                selected = selected == cat,
                onClick = { onSelect(cat) },
                label = { Text(cat, maxLines = 1) },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.primary,
                    selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                )
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StatusFilterRow(
    statusFilter: String,
    liveCount: Int,
    downCount: Int,
    onSelect: (String) -> Unit
) {
    val filters = listOf(
        "all" to stringResource(R.string.filter_all),
        "live" to stringResource(R.string.live_count, liveCount),
        "down" to stringResource(R.string.down_count, downCount)
    )
    LazyRow(
        contentPadding = PaddingValues(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        filters.forEach { (key, label) ->
            item(key = key) {
                FilterChip(
                    selected = statusFilter == key,
                    onClick = { onSelect(key) },
                    label = { Text(label) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primary,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                        containerColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                )
            }
        }
    }
}
