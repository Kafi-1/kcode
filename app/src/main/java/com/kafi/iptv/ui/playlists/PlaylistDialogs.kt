package com.kafi.iptv.ui.playlists

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.kafi.iptv.R
import com.kafi.iptv.data.local.entity.PlaylistEntity
import com.kafi.iptv.data.model.AutoUpdateMode
import com.kafi.iptv.data.model.PlaylistType
import com.kafi.iptv.di.appContainer

@Composable
fun autoUpdateLabel(mode: AutoUpdateMode): String = when (mode) {
    AutoUpdateMode.MIN_5 -> stringResource(R.string.auto_5m)
    AutoUpdateMode.MIN_30 -> stringResource(R.string.auto_30m)
    AutoUpdateMode.DAILY -> stringResource(R.string.auto_daily)
    AutoUpdateMode.MANUAL -> stringResource(R.string.auto_manual)
    AutoUpdateMode.ON_OPEN -> stringResource(R.string.auto_on_open)
}

/** Horizontal picker of [AutoUpdateMode] options. */
@Composable
fun AutoUpdateSelector(
    selected: AutoUpdateMode,
    onSelect: (AutoUpdateMode) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        AutoUpdateMode.entries.forEach { mode ->
            FilterChip(
                selected = selected == mode,
                onClick = { onSelect(mode) },
                label = { Text(autoUpdateLabel(mode)) },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.primary,
                    selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                )
            )
        }
    }
}

@Composable
fun RenamePlaylistDialog(
    currentName: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var name by remember { mutableStateOf(currentName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.rename_playlist)) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { if (it.length <= 40) name = it },
                singleLine = true,
                label = { Text(stringResource(R.string.playlist_name)) },
                modifier = Modifier.fillMaxWidth(),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = MaterialTheme.colorScheme.primary,
                    unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                    cursorColor = MaterialTheme.colorScheme.primary
                )
            )
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(name.trim()); onDismiss() },
                enabled = name.isNotBlank()
            ) { Text(stringResource(R.string.save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        }
    )
}

@Composable
fun AutoUpdateDialog(
    current: AutoUpdateMode,
    onDismiss: () -> Unit,
    onSelect: (AutoUpdateMode) -> Unit
) {
    var selected by remember { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.auto_update)) },
        text = {
            Column {
                AutoUpdateSelector(selected = selected, onSelect = { selected = it })
                Spacer(Modifier.height(8.dp))
                Text(
                    text = autoUpdateLabel(selected),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSelect(selected); onDismiss() }) {
                Text(stringResource(R.string.save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        }
    )
}

/**
 * Edits a playlist's name plus the fields relevant to its type (server/portal
 * URL, username, password, portal MAC). Credentials live in the encrypted
 * vault, so they are loaded here to prefill the password/MAC fields; leaving a
 * field blank keeps the stored value.
 */
@Composable
fun ManagePlaylistDialog(
    playlist: PlaylistEntity,
    onDismiss: () -> Unit,
    onConfirm: (name: String, source: String?, username: String?, password: String?, mac: String?) -> Unit
) {
    val container = LocalContext.current.appContainer()
    val secrets by produceState<Pair<String, String>?>(initialValue = null, playlist.id) {
        value = runCatching {
            container.playlistRepository.passwordFor(playlist) to
                container.playlistRepository.macFor(playlist.id).orEmpty()
        }.getOrDefault("" to "")
    }
    val loaded = secrets ?: return

    var name by remember(playlist.id) { mutableStateOf(playlist.name) }
    var source by remember(playlist.id) { mutableStateOf(playlist.source.orEmpty()) }
    var username by remember(playlist.id) { mutableStateOf(playlist.username.orEmpty()) }
    var password by remember(playlist.id) { mutableStateOf(loaded.first) }
    var mac by remember(playlist.id) { mutableStateOf(loaded.second) }
    var showPassword by remember(playlist.id) { mutableStateOf(false) }

    val needsSource = playlist.type in setOf(
        PlaylistType.URL, PlaylistType.JSON, PlaylistType.INDEX,
        PlaylistType.XTREAM, PlaylistType.MAC_PORTAL
    )
    val needsUser = playlist.type == PlaylistType.XTREAM
    val needsPass = playlist.type == PlaylistType.XTREAM
    val needsMac = playlist.type == PlaylistType.MAC_PORTAL

    val sourceLabel = when (playlist.type) {
        PlaylistType.XTREAM -> stringResource(R.string.server_url)
        PlaylistType.MAC_PORTAL -> stringResource(R.string.portal_url)
        else -> stringResource(R.string.m3u_or_json_url)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.edit_playlist)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { if (it.length <= 40) name = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.playlist_name)) },
                    modifier = Modifier.fillMaxWidth(),
                    colors = fieldColors()
                )
                if (needsSource) {
                    OutlinedTextField(
                        value = source,
                        onValueChange = { source = it },
                        singleLine = true,
                        label = { Text(sourceLabel) },
                        modifier = Modifier.fillMaxWidth(),
                        colors = fieldColors()
                    )
                }
                if (needsUser) {
                    OutlinedTextField(
                        value = username,
                        onValueChange = { username = it },
                        singleLine = true,
                        label = { Text(stringResource(R.string.username)) },
                        modifier = Modifier.fillMaxWidth(),
                        colors = fieldColors()
                    )
                }
                if (needsPass) {
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        singleLine = true,
                        label = { Text(stringResource(R.string.password)) },
                        visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            TextButton(onClick = { showPassword = !showPassword }) {
                                Text(
                                    stringResource(if (showPassword) R.string.hide_password else R.string.show_password),
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = fieldColors()
                    )
                }
                if (needsMac) {
                    OutlinedTextField(
                        value = mac,
                        onValueChange = { mac = it },
                        singleLine = true,
                        label = { Text("MAC address") },
                        placeholder = { Text("00:1A:79:00:00:00") },
                        modifier = Modifier.fillMaxWidth(),
                        colors = fieldColors()
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onConfirm(
                        name.trim().ifBlank { playlist.name },
                        source.takeIf { needsSource }?.trim()?.ifBlank { null } ?: playlist.source,
                        username.takeIf { needsUser }?.trim(),
                        password.takeIf { needsPass }?.takeIf { it.isNotEmpty() },
                        mac.takeIf { needsMac }?.trim()?.takeIf { it.isNotEmpty() }
                    )
                    onDismiss()
                }
            ) { Text(stringResource(R.string.save_changes)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        }
    )
}

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = MaterialTheme.colorScheme.primary,
    unfocusedBorderColor = MaterialTheme.colorScheme.outline,
    cursorColor = MaterialTheme.colorScheme.primary
)
