package com.kafi.iptv.ui.settings

import android.content.Intent
import android.net.Uri
import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Login
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.SupportAgent
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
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
import com.kafi.iptv.ui.components.AppFooter
import coil.imageLoader
import com.kafi.iptv.R
import com.kafi.iptv.data.auth.AuthUser
import com.kafi.iptv.data.model.AccountTier
import com.kafi.iptv.data.prefs.AppSettings
import com.kafi.iptv.data.prefs.ThemeMode
import com.kafi.iptv.di.AppContainer
import com.kafi.iptv.di.appContainer
import com.kafi.iptv.ui.components.BusyAnimationDialog
import com.kafi.iptv.ui.components.SectionHeader
import com.kafi.iptv.work.AutoUpdateScheduler
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.Date

private const val DEVELOPER_URL = "https://kafi.dev.bd"
private const val WEBSITE_URL = "https://kcode.xyz.ci"
private const val SUPPORT_EMAIL = "support@kcode.app"

class SettingsViewModel(container: AppContainer) : ViewModel() {
    private val settingsRepo = container.settingsRepository
    private val historyRepo = container.historyRepository
    private val epgRepo = container.epgRepository
    private val authRepo = container.authRepository
    private val accountProvider = container.accountProvider
    private val syncRepo = container.playlistSyncRepository
    private val testStore = container.testHistoryStore

    val settings = settingsRepo.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AppSettings())
    val user = authRepo.authState
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), authRepo.currentUser)
    val tier = accountProvider.tier
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AccountTier.GUEST)
    val isAdmin = accountProvider.isAdmin
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    val cloudError = authRepo.cloudError
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val syncError = syncRepo.lastSyncError
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val accountError = accountProvider.lastError
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val lastSyncAt = syncRepo.lastSyncAt
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val busy = MutableStateFlow(false)
    val busyAction = MutableStateFlow<String?>(null)
    val message = MutableStateFlow<String?>(null)

    fun setTheme(mode: ThemeMode) = viewModelScope.launch { settingsRepo.setThemeMode(mode) }
    fun setGrid(v: Boolean) = viewModelScope.launch { settingsRepo.setGridView(v) }
    fun setAutoPlay(v: Boolean) = viewModelScope.launch { settingsRepo.setAutoPlay(v) }
    fun setHardware(v: Boolean) = viewModelScope.launch { settingsRepo.setHardwareDecoder(v) }
    fun setReconnect(v: Boolean) = viewModelScope.launch { settingsRepo.setAutoReconnect(v) }
    fun setRemember(v: Boolean) = viewModelScope.launch { settingsRepo.setRememberLastChannel(v) }
    fun setAutoBackup(v: Boolean) = viewModelScope.launch { settingsRepo.setAutoBackup(v) }

    fun signInGuest() = viewModelScope.launch {
        authRepo.signInAnonymously()
            .onSuccess { message.value = "Signed in as guest" }
            .onFailure { message.value = "Sign-in failed: ${it.message}" }
    }

    fun signOut() {
        authRepo.signOut()
        message.value = "Signed out"
    }

    fun verifyAccount() = viewModelScope.launch {
        busy.value = true
        busyAction.value = "Checking account tier…"
        try {
            runCatching { accountProvider.refresh() }
            message.value = "Account tier: ${accountProvider.tier.first().name}"
        } finally {
            busyAction.value = null
            busy.value = false
        }
    }

    fun backupNow() = viewModelScope.launch {
        busy.value = true
        busyAction.value = "Backing up playlists…"
        try {
            val history = testStore.history.first()
            syncRepo.backupAll(history)
                .onSuccess { message.value = "Backup complete ($it playlists)" }
                .onFailure { message.value = "Backup failed: ${it.message}" }
        } finally {
            busyAction.value = null
            busy.value = false
        }
    }

    fun restore() = viewModelScope.launch {
        busy.value = true
        busyAction.value = "Restoring playlists from cloud…"
        try {
            syncRepo.restoreAll()
                .onSuccess { message.value = "Restored $it playlists" }
                .onFailure {
                    message.value = if (it.message?.contains("Approval", true) == true) {
                        "Approval required — pending admin approval"
                    } else {
                        "Restore failed: ${it.message}"
                    }
                }
        } finally {
            busyAction.value = null
            busy.value = false
        }
    }

    fun clearHistory() = viewModelScope.launch {
        historyRepo.clear()
        message.value = "History cleared"
    }

    fun importEpg(url: String) = viewModelScope.launch {
        if (url.isBlank()) return@launch
        runCatching { epgRepo.importXmltv(url.trim()) }
            .onSuccess { message.value = "EPG imported: $it programs" }
            .onFailure { message.value = "EPG failed: ${it.message}" }
    }

    fun clearMessage() { message.value = null }
    fun notify(msg: String) { message.value = msg }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onOpenTesting: () -> Unit = {},
    onOpenProfile: () -> Unit = {}
) {
    val container = LocalContext.current.appContainer()
    val context = LocalContext.current
    val vm: SettingsViewModel = viewModel(
        factory = viewModelFactory { initializer { SettingsViewModel(container) } }
    )
    val settings by vm.settings.collectAsStateWithLifecycle()
    val user by vm.user.collectAsStateWithLifecycle()
    val tier by vm.tier.collectAsStateWithLifecycle()
    val isAdmin by vm.isAdmin.collectAsStateWithLifecycle()
    val cloudError by vm.cloudError.collectAsStateWithLifecycle()
    val syncError by vm.syncError.collectAsStateWithLifecycle()
    val accountError by vm.accountError.collectAsStateWithLifecycle()
    val lastSyncAt by vm.lastSyncAt.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val busyAction by vm.busyAction.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var epgUrl by remember { mutableStateOf("") }

    LaunchedEffect(message) {
        message?.let { snackbar.showSnackbar(it); vm.clearMessage() }
    }

    val version = remember {
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull() ?: "1.0"
    }

    fun openUrl(url: String) {
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }
    }

    val cloudProblem = cloudError ?: syncError ?: accountError

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.nav_settings), fontWeight = FontWeight.Bold) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = padding.calculateTopPadding(),
                bottom = padding.calculateBottomPadding() + 24.dp
            ),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            // ---- Account ---------------------------------------------------
            item { SectionHeader(stringResource(R.string.account)) }
            item {
                AccountCard(
                    user = user,
                    tier = tier,
                    isAdmin = isAdmin,
                    cloudProblem = cloudProblem,
                    lastSyncAt = lastSyncAt,
                    busy = busy,
                    onSignIn = onOpenProfile,
                    onSignGuest = { vm.signInGuest() },
                    onSignOut = { vm.signOut() },
                    onRefreshTier = { vm.verifyAccount() }
                )
            }
            item {
                SettingsRow(
                    icon = Icons.Filled.AccountCircle,
                    title = stringResource(R.string.profile),
                    subtitle = stringResource(R.string.profile_desc),
                    onClick = onOpenProfile
                )
            }

            // ---- Backup & sync --------------------------------------------
            item { SectionHeader("Backup & sync") }
            item { SettingSwitch(stringResource(R.string.auto_backup), settings.autoBackup, vm::setAutoBackup) }
            item {
                Column(
                    Modifier.padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { vm.backupNow() },
                        enabled = !busy && user != null,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (busy && busyAction?.startsWith("Backing") == true) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.primary
                            )
                        } else {
                            Icon(Icons.Filled.CloudUpload, null, modifier = Modifier.size(18.dp))
                        }
                        Spacer(Modifier.size(6.dp))
                        Text(stringResource(R.string.backup_now))
                    }
                    OutlinedButton(
                        onClick = { vm.restore() },
                        enabled = !busy && user != null,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (busy && busyAction?.startsWith("Restoring") == true) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.primary
                            )
                        } else {
                            Icon(Icons.Filled.CloudDownload, null, modifier = Modifier.size(18.dp))
                        }
                        Spacer(Modifier.size(6.dp))
                        Text(stringResource(R.string.restore_cloud))
                    }
                    Text(
                        stringResource(R.string.approval_required),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }

            // ---- Appearance ------------------------------------------------
            item { SectionHeader(stringResource(R.string.settings_appearance)) }
            item {
                Column(Modifier.padding(horizontal = 16.dp)) {
                    Text(stringResource(R.string.theme_mode), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ThemeMode.entries.forEach { mode ->
                            FilterChip(
                                selected = settings.themeMode == mode,
                                onClick = { vm.setTheme(mode) },
                                label = { Text(mode.name.lowercase().replaceFirstChar { it.uppercase() }) },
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
            item { SettingSwitch(stringResource(R.string.grid_view), settings.gridView, vm::setGrid) }

            // ---- Player ----------------------------------------------------
            item { SectionHeader(stringResource(R.string.settings_player)) }
            item { SettingSwitch(stringResource(R.string.auto_play), settings.autoPlay, vm::setAutoPlay) }
            item { SettingSwitch(stringResource(R.string.hardware_decoder), settings.hardwareDecoder, vm::setHardware) }
            item { SettingSwitch(stringResource(R.string.auto_reconnect), settings.autoReconnect, vm::setReconnect) }
            item { SettingSwitch(stringResource(R.string.remember_last_channel), settings.rememberLastChannel, vm::setRemember) }

            // ---- Playlists & EPG -------------------------------------------
            item { SectionHeader(stringResource(R.string.settings_playlist)) }
            item {
                val refreshMsg = stringResource(R.string.refresh_scheduled)
                Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    OutlinedButton(
                        onClick = {
                            runCatching { AutoUpdateScheduler.refreshAllNow(context) }
                                .onSuccess { vm.notify(refreshMsg) }
                                .onFailure { vm.notify("Refresh failed: ${it.message}") }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.refresh_all_playlists))
                    }
                    Text(
                        stringResource(R.string.refresh_scheduled),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
            item {
                Column(Modifier.padding(horizontal = 16.dp)) {
                    OutlinedTextField(
                        value = epgUrl,
                        onValueChange = { epgUrl = it },
                        label = { Text("XMLTV URL") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = MaterialTheme.colorScheme.primary,
                            unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                            cursorColor = MaterialTheme.colorScheme.primary
                        )
                    )
                    TextButton(onClick = { vm.importEpg(epgUrl) }) {
                        Text("Import EPG", color = MaterialTheme.colorScheme.primary)
                    }
                }
            }

            // ---- Storage ---------------------------------------------------
            item { SectionHeader(stringResource(R.string.settings_storage)) }
            item {
                Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { vm.clearHistory() }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.clear_history))
                    }
                    OutlinedButton(
                        onClick = {
                            context.imageLoader.memoryCache?.clear()
                            context.imageLoader.diskCache?.clear()
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.clear_cache))
                    }
                }
            }

            // ---- Support ---------------------------------------------------
            item { SectionHeader(stringResource(R.string.settings_support)) }
            item {
                SettingsRow(
                    icon = Icons.Filled.SupportAgent,
                    title = stringResource(R.string.settings_support),
                    subtitle = SUPPORT_EMAIL,
                    onClick = { openUrl("mailto:$SUPPORT_EMAIL") }
                )
            }

            // ---- Developer tools -------------------------------------------
            item { SectionHeader(stringResource(R.string.dev_tools)) }
            item {
                SettingsRow(
                    icon = Icons.Filled.Science,
                    title = stringResource(R.string.testing_center),
                    subtitle = stringResource(R.string.testing_center_desc),
                    onClick = onOpenTesting
                )
            }

            // ---- About -----------------------------------------------------
            item { SectionHeader(stringResource(R.string.settings_about)) }
            item {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(stringResource(R.string.app_version), color = MaterialTheme.colorScheme.onSurface)
                    Text(version, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            item {
                SettingsRow(
                    icon = Icons.Filled.Code,
                    title = "Developer",
                    subtitle = "Kafi.dev.bd",
                    onClick = { openUrl(DEVELOPER_URL) }
                )
            }
            item {
                SettingsRow(
                    icon = Icons.Filled.Public,
                    title = "Website",
                    subtitle = "kcode.xyz.ci",
                    onClick = { openUrl(WEBSITE_URL) }
                )
            }
            item {
                SettingsRow(
                    icon = Icons.Filled.Description,
                    title = "Terms & Conditions",
                    subtitle = "kcode.xyz.ci",
                    onClick = { openUrl(WEBSITE_URL) }
                )
            }
            item(key = "footer") { AppFooter(Modifier.padding(top = 8.dp)) }
        }
    }

    BusyAnimationDialog(
        visible = busyAction != null,
        title = busyAction.orEmpty(),
        message = "Please wait — this can take a few seconds"
    )
}

@Composable
private fun AccountCard(
    user: AuthUser?,
    tier: AccountTier,
    isAdmin: Boolean,
    cloudProblem: String?,
    lastSyncAt: Long?,
    busy: Boolean,
    onSignIn: () -> Unit,
    onSignGuest: () -> Unit,
    onSignOut: () -> Unit,
    onRefreshTier: () -> Unit
) {
    val context = LocalContext.current
    val displayName = user?.displayName?.takeIf { it.isNotBlank() }
        ?: user?.email?.substringBefore('@')
        ?: if (user?.isAnonymous == true) "Guest" else "Not signed in"
    val subtitle = when {
        user == null -> "Sign in to back up and sync"
        user.isAnonymous -> "Guest account"
        else -> user.email ?: ""
    }
    val dotColor = when {
        user == null -> MaterialTheme.colorScheme.outline
        cloudProblem != null -> MaterialTheme.colorScheme.error
        else -> Color(0xFF2E7D32)
    }
    val cloudAllowed = tier == AccountTier.APPROVED || isAdmin
    val syncText = when {
        user == null -> "Cloud sync: off"
        cloudProblem != null -> cloudProblem
        !cloudAllowed -> "Cloud sync: waiting for admin approval (${tier.name})"
        lastSyncAt != null ->
            "Cloud sync: saved " + DateFormat.getTimeFormat(context).format(Date(lastSyncAt))
        else -> "Cloud sync: active"
    }

    Column(
        modifier = Modifier
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    displayName.trim().firstOrNull()?.uppercase() ?: "?",
                    color = MaterialTheme.colorScheme.onPrimary,
                    fontWeight = FontWeight.Bold
                )
            }
            Spacer(Modifier.size(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    displayName,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    subtitle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall
                )
            }
            TierChip(tier)
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Spacer(Modifier.size(8.dp))
            Text(
                syncText,
                color = if (cloudProblem != null) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (user == null) {
                Button(
                    onClick = onSignIn,
                    enabled = !busy,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Filled.Login, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(6.dp))
                    Text(stringResource(R.string.sign_in))
                }
                OutlinedButton(
                    onClick = onSignGuest,
                    enabled = !busy,
                    modifier = Modifier.weight(1f)
                ) { Text(stringResource(R.string.continue_as_guest)) }
            } else {
                if (user.isAnonymous) {
                    Button(
                        onClick = onSignIn,
                        enabled = !busy,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Filled.Login, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.size(6.dp))
                        Text(stringResource(R.string.sign_in))
                    }
                }
                OutlinedButton(
                    onClick = onSignOut,
                    enabled = !busy,
                    modifier = Modifier.weight(1f)
                ) { Text(stringResource(R.string.sign_out)) }
            }
        }

        TextButton(
            onClick = onRefreshTier,
            enabled = !busy && user != null,
            contentPadding = PaddingValues(0.dp)
        ) {
            Text("Refresh tier", color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun TierChip(tier: AccountTier) {
    val color = when (tier) {
        AccountTier.APPROVED -> Color(0xFF2E7D32)
        AccountTier.PENDING -> Color(0xFFE65100)
        AccountTier.SUSPENDED -> MaterialTheme.colorScheme.error
        AccountTier.GUEST -> MaterialTheme.colorScheme.outline
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.15f))
            .padding(horizontal = 10.dp, vertical = 4.dp)
    ) {
        Text(
            tier.name,
            color = color,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun SettingsRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .clickable(onClick = onClick)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(26.dp))
        Spacer(Modifier.size(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
            if (subtitle.isNotBlank()) {
                Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun SettingSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, color = MaterialTheme.colorScheme.onSurface)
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
