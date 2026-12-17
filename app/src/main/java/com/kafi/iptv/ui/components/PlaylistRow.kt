package com.kafi.iptv.ui.components

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kafi.iptv.R
import com.kafi.iptv.data.local.entity.PlaylistEntity
import com.kafi.iptv.data.model.AutoUpdateMode
import com.kafi.iptv.ui.playlists.AutoUpdateDialog
import com.kafi.iptv.ui.playlists.autoUpdateLabel

/** Rich, manageable playlist row shared by Home and Builder lists. */
@Composable
fun PlaylistRow(
    playlist: PlaylistEntity,
    onClick: () -> Unit,
    onRefresh: () -> Unit,
    onEdit: () -> Unit,
    onRename: () -> Unit,
    onManage: () -> Unit,
    onSetActive: () -> Unit,
    onAutoUpdate: (AutoUpdateMode) -> Unit,
    onDelete: () -> Unit,
    onToggleEnabled: () -> Unit,
    modifier: Modifier = Modifier
) {
    var menuOpen by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var showAutoUpdate by remember { mutableStateOf(false) }
    val updated = if (playlist.lastUpdated > 0) {
        DateUtils.getRelativeTimeSpanString(playlist.lastUpdated).toString()
    } else {
        stringResource(R.string.never)
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.delete_playlist)) },
            text = { Text(stringResource(R.string.delete_playlist_confirm)) },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; onDelete() }) {
                    Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }
    if (showAutoUpdate) {
        AutoUpdateDialog(
            current = playlist.autoUpdateMode,
            onDismiss = { showAutoUpdate = false },
            onSelect = onAutoUpdate
        )
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .clickable(onClick = onClick)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    playlist.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (playlist.isActive) {
                    Text(
                        "  •  " + stringResource(R.string.active_playlist),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                "${playlist.channelCount} channels • ${friendlyType(playlist)} • $updated",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                stringResource(R.string.auto_update) + ": " + autoUpdateLabel(playlist.autoUpdateMode),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (!playlist.enabled) {
                Text(
                    "Disabled",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
        Box {
            IconButton(onClick = { menuOpen = true }) {
                Icon(Icons.Filled.MoreVert, contentDescription = "Options")
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.refresh_now)) },
                    leadingIcon = { Icon(Icons.Filled.Refresh, null) },
                    onClick = { menuOpen = false; onRefresh() }
                )
                if (!playlist.isActive) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.set_active)) },
                        onClick = { menuOpen = false; onSetActive() }
                    )
                }
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.auto_update)) },
                    onClick = { menuOpen = false; showAutoUpdate = true }
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.rename)) },
                    onClick = { menuOpen = false; onRename() }
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.playlist_details)) },
                    leadingIcon = { Icon(Icons.Filled.Info, null) },
                    onClick = { menuOpen = false; onManage() }
                )
                DropdownMenuItem(
                    text = { Text("Edit channels") },
                    leadingIcon = { Icon(Icons.Filled.Edit, null) },
                    onClick = { menuOpen = false; onEdit() }
                )
                DropdownMenuItem(
                    text = { Text(if (playlist.enabled) "Disable" else "Enable") },
                    onClick = { menuOpen = false; onToggleEnabled() }
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.delete)) },
                    leadingIcon = { Icon(Icons.Filled.Delete, null) },
                    onClick = { menuOpen = false; confirmDelete = true }
                )
            }
        }
    }
}

private fun friendlyType(p: PlaylistEntity): String =
    p.type.name.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }