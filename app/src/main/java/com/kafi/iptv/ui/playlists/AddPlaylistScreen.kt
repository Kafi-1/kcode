package com.kafi.iptv.ui.playlists

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.kafi.iptv.R
import com.kafi.iptv.data.model.AutoUpdateMode
import com.kafi.iptv.data.model.PlaylistType
import com.kafi.iptv.di.AppContainer
import com.kafi.iptv.di.appContainer
import com.kafi.iptv.ui.components.BusyAnimationDialog
import com.kafi.iptv.util.UriIo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** The import formats offered as tabs. */
private enum class FormatTab { XTREAM, MAC_PORTAL, M3U, JSON, INDEX, LOCAL_FILE, CUSTOM }

class AddPlaylistViewModel(private val container: AppContainer) : ViewModel() {
    private val repo = container.playlistRepository
    private val account = container.accountProvider

    val busy = MutableStateFlow(false)
    val error = MutableStateFlow<String?>(null)
    val progress = MutableStateFlow(0)

    private suspend fun withinLimit(): Boolean {
        val tier = account.tier.first()
        return repo.playlistCount() < tier.maxPlaylists && tier.canAddPlaylist
    }

    fun importM3u(name: String, url: String, mode: AutoUpdateMode, onDone: (Long) -> Unit) =
        runImport(onDone) { repo.importFromUrl(name.ifBlank { "Playlist" }, url.trim(), mode, onProgress = { progress.value = it }) }

    fun importJson(name: String, url: String, mode: AutoUpdateMode, onDone: (Long) -> Unit) =
        runImport(onDone) { repo.importFromJsonUrl(name.ifBlank { "JSON Playlist" }, url.trim(), mode, onProgress = { progress.value = it }) }

    fun importIndex(name: String, url: String, mode: AutoUpdateMode, onDone: (Long) -> Unit) =
        runImport(onDone) { repo.importFromIndexUrl(name.ifBlank { "Index" }, url.trim(), mode, onProgress = { progress.value = it }) }

    fun importXtream(
        name: String,
        server: String,
        username: String,
        password: String,
        includeVod: Boolean,
        includeSeries: Boolean,
        mode: AutoUpdateMode,
        onDone: (Long) -> Unit
    ) = runImport(onDone) {
        repo.importFromXtream(
            name.ifBlank { "Xtream" }, server.trim(), username.trim(), password,
            includeVod, includeSeries, mode, onProgress = { progress.value = it }
        )
    }

    fun importMac(
        name: String,
        portal: String,
        mac: String,
        mode: AutoUpdateMode,
        onDone: (Long) -> Unit
    ) = runImport(onDone) {
        repo.importFromMacPortal(name.ifBlank { "MAC Portal" }, portal.trim(), mac.trim(), mode, onProgress = { progress.value = it })
    }

    fun importLocalContent(
        name: String,
        content: String,
        mode: AutoUpdateMode,
        onDone: (Long) -> Unit
    ) = runImport(onDone) {
        repo.importFromContent(name.ifBlank { "Local Playlist" }, content, PlaylistType.LOCAL_FILE, null, mode, onProgress = { progress.value = it })
    }

    fun createCustom(name: String, onDone: (Long) -> Unit) = runImport(onDone) {
        repo.createCustomPlaylist(name.ifBlank { "Custom Playlist" })
    }

    fun readFileThen(context: android.content.Context, uri: android.net.Uri, block: (String) -> Unit) =
        viewModelScope.launch {
            error.value = null
            runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { UriIo.readText(context, uri) } }
                .onSuccess { block(it) }
                .onFailure { error.value = "Read failed: ${it.message}" }
        }

    private fun runImport(onDone: (Long) -> Unit, action: suspend () -> Long) = viewModelScope.launch {
        busy.value = true
        error.value = null
        progress.value = 0
        try {
            if (!withinLimit()) {
                error.value = container.appContext.getString(R.string.playlist_limit_reached)
                return@launch
            }
            val id = action()
            onDone(id)
        } catch (t: Throwable) {
            error.value = t.message ?: "Import failed"
        } finally {
            busy.value = false
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddPlaylistScreen(
    onBack: () -> Unit,
    onCreated: (Long) -> Unit
) {
    val container = LocalContext.current.appContainer()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val vm: AddPlaylistViewModel = viewModel(
        factory = viewModelFactory { initializer { AddPlaylistViewModel(container) } }
    )
    val busy by vm.busy.collectAsState()
    val error by vm.error.collectAsState()
    val progress by vm.progress.collectAsState()

    var tab by remember { mutableStateOf(FormatTab.XTREAM) }
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var server by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var portal by remember { mutableStateOf("") }
    var mac by remember { mutableStateOf("") }
    var includeVod by remember { mutableStateOf(true) }
    var includeSeries by remember { mutableStateOf(false) }
    var autoUpdate by remember { mutableStateOf(AutoUpdateMode.MANUAL) }

    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            vm.readFileThen(context, uri) { content ->
                vm.importLocalContent(name, content, autoUpdate, onCreated)
            }
        }
    }

    val remoteTab = tab != FormatTab.LOCAL_FILE && tab != FormatTab.CUSTOM
    val canSubmit = !busy && when (tab) {
        FormatTab.XTREAM -> server.isNotBlank()
        FormatTab.MAC_PORTAL -> portal.isNotBlank() && mac.isNotBlank()
        FormatTab.M3U, FormatTab.JSON, FormatTab.INDEX -> url.isNotBlank()
        FormatTab.LOCAL_FILE, FormatTab.CUSTOM -> true
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.add_new_playlist), fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                    }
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
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Spacer(Modifier.height(4.dp))

            // Format tabs
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FormatTab.entries.forEach { t ->
                    FilterChip(
                        selected = tab == t,
                        onClick = { tab = t },
                        label = { Text(stringResource(tabLabel(t))) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primary,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                            containerColor = MaterialTheme.colorScheme.surfaceVariant
                        )
                    )
                }
            }

            if (busy) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(
                    if (progress > 0) stringResource(R.string.importing_progress, progress)
                    else stringResource(R.string.importing),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            KafiField(
                value = name,
                onValueChange = { if (it.length <= 30) name = it },
                label = stringResource(R.string.playlist_name),
                trailing = {
                    Text("${name.length}/30", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                }
            )

            when (tab) {
                FormatTab.XTREAM -> {
                    KafiField(server, { server = it }, stringResource(R.string.server_url), keyboardType = KeyboardType.Uri)
                    KafiField(username, { username = it }, stringResource(R.string.username))
                    KafiField(
                        password, { password = it }, stringResource(R.string.password),
                        keyboardType = KeyboardType.Password, isPassword = true,
                        showPassword = showPassword, onTogglePassword = { showPassword = !showPassword }
                    )
                    SwitchRow(stringResource(R.string.include_vod), includeVod) { includeVod = it }
                    SwitchRow(stringResource(R.string.include_series), includeSeries) { includeSeries = it }
                }

                FormatTab.MAC_PORTAL -> {
                    KafiField(portal, { portal = it }, stringResource(R.string.portal_url), keyboardType = KeyboardType.Uri)
                    KafiField(mac, { mac = it }, stringResource(R.string.mac_address))
                }

                FormatTab.M3U, FormatTab.JSON, FormatTab.INDEX -> {
                    KafiField(
                        value = url,
                        onValueChange = { url = it },
                        label = when (tab) {
                            FormatTab.JSON -> stringResource(R.string.m3u_or_json_url)
                            FormatTab.INDEX -> stringResource(R.string.type_index)
                            else -> stringResource(R.string.m3u_or_json_url)
                        },
                        keyboardType = KeyboardType.Uri,
                        trailing = {
                            TextButton(onClick = {
                                clipboard.getText()?.text?.let { url = it.trim() }
                            }) {
                                Icon(Icons.Filled.ContentPaste, null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.size(4.dp))
                                Text(stringResource(R.string.paste))
                            }
                        }
                    )
                }

                FormatTab.LOCAL_FILE -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainer)
                            .clickable(enabled = !busy) { filePicker.launch("*/*") }
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Filled.FolderOpen, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
                        Spacer(Modifier.size(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                stringResource(R.string.import_local_file),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                stringResource(R.string.import_local_file_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                FormatTab.CUSTOM -> Unit
            }

            if (remoteTab) {
                Text(stringResource(R.string.auto_update), color = MaterialTheme.colorScheme.onSurfaceVariant)
                AutoUpdateSelector(selected = autoUpdate, onSelect = { autoUpdate = it })
            }

            if (error != null) {
                Text(error!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }

            if (tab == FormatTab.CUSTOM) {
                Button(
                    onClick = { vm.createCustom(name, onCreated) },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                ) {
                    if (busy) ProgressDot() else Text(stringResource(R.string.create), fontWeight = FontWeight.Bold)
                }
            } else if (tab != FormatTab.LOCAL_FILE) {
                Button(
                    onClick = {
                        when (tab) {
                            FormatTab.XTREAM -> vm.importXtream(name, server, username, password, includeVod, includeSeries, autoUpdate, onCreated)
                            FormatTab.MAC_PORTAL -> vm.importMac(name, portal, mac, autoUpdate, onCreated)
                            FormatTab.M3U -> vm.importM3u(name, url, autoUpdate, onCreated)
                            FormatTab.JSON -> vm.importJson(name, url, autoUpdate, onCreated)
                            FormatTab.INDEX -> vm.importIndex(name, url, autoUpdate, onCreated)
                            else -> Unit
                        }
                    },
                    enabled = canSubmit,
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                ) {
                    if (busy) ProgressDot() else Text(stringResource(R.string.import_playlist), fontWeight = FontWeight.Bold)
                }
            }

            Spacer(Modifier.height(24.dp))
        }
    }

    BusyAnimationDialog(
        visible = busy,
        title = stringResource(R.string.importing),
        message = if (progress > 0) {
            stringResource(R.string.importing_progress, progress)
        } else {
            "Please wait — fetching playlist data…"
        }
    )
}

@Composable
private fun ProgressDot() {
    CircularProgressIndicator(modifier = Modifier.size(22.dp), color = MaterialTheme.colorScheme.onPrimary)
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = MaterialTheme.colorScheme.primary,
                checkedTrackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)
            )
        )
    }
}

private fun tabLabel(tab: FormatTab): Int = when (tab) {
    FormatTab.XTREAM -> R.string.type_xtream
    FormatTab.MAC_PORTAL -> R.string.type_mac
    FormatTab.M3U -> R.string.type_m3u
    FormatTab.JSON -> R.string.type_json
    FormatTab.INDEX -> R.string.type_index
    FormatTab.LOCAL_FILE -> R.string.type_local
    FormatTab.CUSTOM -> R.string.type_custom
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun KafiField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    keyboardType: KeyboardType = KeyboardType.Text,
    isPassword: Boolean = false,
    showPassword: Boolean = false,
    onTogglePassword: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = true,
        visualTransformation = if (isPassword && !showPassword) PasswordVisualTransformation()
        else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        trailingIcon = {
            if (isPassword && onTogglePassword != null) {
                TextButton(onClick = onTogglePassword) {
                    Text(
                        stringResource(if (showPassword) R.string.hide_password else R.string.show_password),
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            } else {
                trailing?.invoke()
            }
        },
        modifier = Modifier.fillMaxWidth(),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = MaterialTheme.colorScheme.primary,
            unfocusedBorderColor = MaterialTheme.colorScheme.outline,
            focusedLabelColor = MaterialTheme.colorScheme.primary,
            cursorColor = MaterialTheme.colorScheme.primary
        )
    )
}
