package com.kafi.iptv.ui.editor

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import com.kafi.iptv.ui.components.BusyAnimationDialog
import com.kafi.iptv.ui.components.ChannelListItem
import com.kafi.iptv.ui.components.EmptyState
import com.kafi.iptv.util.UriIo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class EditorViewModel(container: AppContainer, val playlistId: Long) : ViewModel() {
    private val repo = container.playlistRepository

    val playlist = repo.observePlaylist(playlistId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val channels = repo.observeChannels(playlistId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val categories = repo.observeCategories(playlistId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val message = MutableStateFlow<String?>(null)
    val exporting = MutableStateFlow<String?>(null)

    val query = MutableStateFlow("")
    val categoryFilter = MutableStateFlow<String?>(null)

    val visibleChannels = combine(channels, query, categoryFilter) { list, q, cat ->
        list.filter {
            (q.isBlank() || it.name.contains(q, true) || it.streamUrl.contains(q, true)) &&
                (cat == null || it.category == cat)
        }
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun addChannel(name: String, url: String, logo: String?, category: String?, tvgId: String?, tvgName: String?) =
        viewModelScope.launch {
            repo.addChannel(playlistId, name, url, logo, category, tvgId, tvgName)
        }

    fun updateChannel(channel: ChannelEntity) = viewModelScope.launch { repo.updateChannel(channel) }
    fun duplicate(channel: ChannelEntity) = viewModelScope.launch { repo.duplicateChannel(channel) }
    fun delete(ids: List<Long>) = viewModelScope.launch { repo.deleteChannels(ids) }
    fun setHidden(ids: List<Long>, hidden: Boolean) = viewModelScope.launch { repo.setHidden(ids, hidden) }
    fun setCategory(ids: List<Long>, category: String) = viewModelScope.launch { repo.setCategory(ids, category) }

    fun export(context: android.content.Context, uri: android.net.Uri, json: Boolean, ids: List<Long>?) =
        viewModelScope.launch {
            exporting.value = when {
                ids != null -> "Saving ${ids.size} selected channels…"
                json -> "Building JSON playlist…"
                else -> "Building M3U playlist…"
            }
            try {
                runCatching {
                    val content = when {
                        ids != null -> repo.exportSelectedM3u(ids)
                        json -> repo.exportJson(playlistId)
                        else -> repo.exportM3u(playlistId)
                    }
                    UriIo.writeText(context, uri, content)
                }.onSuccess { message.value = "Exported" }
                    .onFailure { message.value = "Export failed: ${it.message}" }
            } finally {
                exporting.value = null
            }
        }

    fun clearMessage() { message.value = null }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(
    playlistId: Long,
    onBack: () -> Unit
) {
    val container = LocalContext.current.appContainer()
    val context = LocalContext.current
    val vm: EditorViewModel = viewModel(
        factory = viewModelFactory { initializer { EditorViewModel(container, playlistId) } }
    )
    val playlist by vm.playlist.collectAsStateWithLifecycle()
    val channels by vm.channels.collectAsStateWithLifecycle()
    val categories by vm.categories.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val exporting by vm.exporting.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }

    val query by vm.query.collectAsStateWithLifecycle()
    val categoryFilter by vm.categoryFilter.collectAsStateWithLifecycle()
    val visibleChannels by vm.visibleChannels.collectAsStateWithLifecycle()
    var selection by remember { mutableStateOf(setOf<Long>()) }
    val selectionMode = selection.isNotEmpty()
    var editing by remember { mutableStateOf<ChannelEntity?>(null) }
    var showAdd by remember { mutableStateOf(false) }
    var showCategory by remember { mutableStateOf(false) }
    var topMenu by remember { mutableStateOf(false) }

    val exportM3u = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("audio/x-mpegurl")) { uri ->
        if (uri != null) {
            val ids = if (selection.isNotEmpty()) selection.toList() else null
            vm.export(context, uri, json = false, ids = ids)
        }
    }
    val exportJson = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) vm.export(context, uri, json = true, ids = null)
    }

    LaunchedEffect(message) {
        message?.let { snackbar.showSnackbar(it); vm.clearMessage() }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        if (selectionMode) "${selection.size} selected" else (playlist?.name ?: ""),
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                },
                navigationIcon = {
                    IconButton(onClick = { if (selectionMode) selection = emptySet() else onBack() }) {
                        Icon(
                            if (selectionMode) Icons.Filled.Close else Icons.AutoMirrored.Filled.ArrowBack,
                            "Back"
                        )
                    }
                },
                actions = {
                    if (selectionMode) {
                        IconButton(onClick = { selection = visibleChannels.map { it.id }.toSet() }) {
                            Icon(Icons.Filled.DoneAll, stringResource(R.string.select_all))
                        }
                        IconButton(onClick = { showCategory = true }) {
                            Icon(Icons.Filled.Edit, stringResource(R.string.category))
                        }
                        IconButton(onClick = {
                            vm.setHidden(selection.toList(), true); selection = emptySet()
                        }) {
                            Icon(Icons.Filled.VisibilityOff, "Hide")
                        }
                        IconButton(onClick = {
                            vm.delete(selection.toList()); selection = emptySet()
                        }) {
                            Icon(Icons.Filled.Delete, stringResource(R.string.delete_selected))
                        }
                    } else {
                        Box {
                            IconButton(onClick = { topMenu = true }) {
                                Icon(Icons.Filled.MoreVert, "Options")
                            }
                            DropdownMenu(expanded = topMenu, onDismissRequest = { topMenu = false }) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.export_m3u)) },
                                    onClick = { topMenu = false; exportM3u.launch("${playlist?.name ?: "playlist"}.m3u") }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.export_json)) },
                                    onClick = { topMenu = false; exportJson.launch("${playlist?.name ?: "playlist"}.json") }
                                )
                            }
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
            )
        },
        floatingActionButton = {
            if (!selectionMode) {
                FloatingActionButton(onClick = { showAdd = true }) {
                    Icon(Icons.Filled.Add, stringResource(R.string.add_channel))
                }
            }
        }
    ) { padding ->
        if (channels.isEmpty()) {
            EmptyState(
                title = stringResource(R.string.empty_generic),
                subtitle = stringResource(R.string.add_channel),
                actionLabel = stringResource(R.string.add_channel),
                onAction = { showAdd = true },
                modifier = Modifier.padding(padding)
            )
        } else {
            Column(modifier = Modifier.fillMaxSize().padding(padding)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { vm.query.value = it },
                    placeholder = { Text(stringResource(R.string.search_channels)) },
                    leadingIcon = { Icon(Icons.Filled.Search, null) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                )
                if (categories.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = categoryFilter == null,
                            onClick = { vm.categoryFilter.value = null },
                            label = { Text(stringResource(R.string.select_all)) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.primary,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimary
                            )
                        )
                        categories.forEach { cat ->
                            FilterChip(
                                selected = categoryFilter == cat,
                                onClick = { vm.categoryFilter.value = if (categoryFilter == cat) null else cat },
                                label = { Text(cat) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = MaterialTheme.colorScheme.primary,
                                    selectedLabelColor = MaterialTheme.colorScheme.onPrimary
                                )
                            )
                        }
                    }
                }
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 88.dp, start = 16.dp, end = 16.dp, top = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(visibleChannels, key = { it.id }) { channel ->
                        EditorRow(
                            channel = channel,
                            selected = channel.id in selection,
                            selectionMode = selectionMode,
                            onToggleSelect = {
                                selection = if (channel.id in selection) selection - channel.id else selection + channel.id
                            },
                            onEdit = { editing = channel },
                            onDuplicate = { vm.duplicate(channel) },
                            onToggleHidden = { vm.setHidden(listOf(channel.id), !channel.hidden) },
                            onDelete = { vm.delete(listOf(channel.id)) }
                        )
                    }
                }
            }
        }
    }

    if (showAdd) {
        ChannelEditorDialog(
            title = stringResource(R.string.add_channel),
            initial = null,
            onDismiss = { showAdd = false },
            onSave = { name, url, logo, cat, tvgId, tvgName ->
                vm.addChannel(name, url, logo, cat, tvgId, tvgName)
                showAdd = false
            }
        )
    }

    editing?.let { channel ->
        ChannelEditorDialog(
            title = stringResource(R.string.edit),
            initial = channel,
            onDismiss = { editing = null },
            onSave = { name, url, logo, cat, tvgId, tvgName ->
                vm.updateChannel(
                    channel.copy(
                        name = name, streamUrl = url, logoUrl = logo,
                        category = cat, tvgId = tvgId, tvgName = tvgName
                    )
                )
                editing = null
            }
        )
    }

    if (showCategory) {
        var categoryText by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showCategory = false },
            title = { Text(stringResource(R.string.category)) },
            text = {
                OutlinedTextField(
                    value = categoryText,
                    onValueChange = { categoryText = it },
                    label = { Text(stringResource(R.string.category)) },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    if (categoryText.isNotBlank()) vm.setCategory(selection.toList(), categoryText.trim())
                    selection = emptySet()
                    showCategory = false
                }) { Text(stringResource(R.string.save)) }
            },
            dismissButton = {
                TextButton(onClick = { showCategory = false }) { Text(stringResource(R.string.cancel)) }
            }
        )
    }

    BusyAnimationDialog(
        visible = exporting != null,
        title = "Exporting playlist",
        message = exporting
    )
}

@Composable
private fun EditorRow(
    channel: ChannelEntity,
    selected: Boolean,
    selectionMode: Boolean,
    onToggleSelect: () -> Unit,
    onEdit: () -> Unit,
    onDuplicate: () -> Unit,
    onToggleHidden: () -> Unit,
    onDelete: () -> Unit
) {
    var menu by remember { mutableStateOf(false) }
    ChannelListItem(
        name = channel.name + if (channel.hidden) "  (hidden)" else "",
        subtitle = channel.category,
        logoUrl = channel.logoUrl,
        onClick = { if (selectionMode) onToggleSelect() else onEdit() },
        trailing = {
            if (selectionMode) {
                Checkbox(checked = selected, onCheckedChange = { onToggleSelect() })
            } else {
                Box {
                    IconButton(onClick = { menu = true }) {
                        Icon(Icons.Filled.MoreVert, "Options")
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.edit)) },
                            leadingIcon = { Icon(Icons.Filled.Edit, null) },
                            onClick = { menu = false; onEdit() }
                        )
                        DropdownMenuItem(
                            text = { Text("Duplicate") },
                            leadingIcon = { Icon(Icons.Filled.ContentCopy, null) },
                            onClick = { menu = false; onDuplicate() }
                        )
                        DropdownMenuItem(
                            text = { Text(if (channel.hidden) "Show" else "Hide") },
                            leadingIcon = {
                                Icon(if (channel.hidden) Icons.Filled.Visibility else Icons.Filled.VisibilityOff, null)
                            },
                            onClick = { menu = false; onToggleHidden() }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.delete)) },
                            leadingIcon = { Icon(Icons.Filled.Delete, null) },
                            onClick = { menu = false; onDelete() }
                        )
                    }
                }
            }
        }
    )
}

@Composable
private fun ChannelEditorDialog(
    title: String,
    initial: ChannelEntity?,
    onDismiss: () -> Unit,
    onSave: (name: String, url: String, logo: String?, category: String?, tvgId: String?, tvgName: String?) -> Unit
) {
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var url by remember { mutableStateOf(initial?.streamUrl ?: "") }
    var logo by remember { mutableStateOf(initial?.logoUrl ?: "") }
    var category by remember { mutableStateOf(initial?.category ?: "") }
    var tvgId by remember { mutableStateOf(initial?.tvgId ?: "") }
    var tvgName by remember { mutableStateOf(initial?.tvgName ?: "") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DialogField(name, { name = it }, stringResource(R.string.channel_name))
                DialogField(url, { url = it }, stringResource(R.string.stream_url))
                DialogField(logo, { logo = it }, stringResource(R.string.logo_url))
                DialogField(category, { category = it }, stringResource(R.string.category))
                DialogField(tvgId, { tvgId = it }, stringResource(R.string.tvg_id))
                DialogField(tvgName, { tvgName = it }, stringResource(R.string.tvg_name))
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (name.isNotBlank() && url.isNotBlank()) {
                        onSave(
                            name.trim(), url.trim(),
                            logo.ifBlank { null }, category.ifBlank { null },
                            tvgId.ifBlank { null }, tvgName.ifBlank { null }
                        )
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
private fun DialogField(value: String, onValueChange: (String) -> Unit, label: String) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
}
