package com.kafi.iptv.ui.profile

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.kafi.iptv.R
import com.kafi.iptv.data.auth.AuthUser
import com.kafi.iptv.data.model.AccountTier
import com.kafi.iptv.di.AppContainer
import com.kafi.iptv.di.appContainer
import com.kafi.iptv.ui.components.AppFooter
import com.kafi.iptv.ui.components.BusyAnimationDialog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class ProfileViewModel(private val container: AppContainer) : ViewModel() {

    private val auth = container.authRepository

    val configured: Boolean = auth.isConfigured
    val tier = container.accountProvider.tier
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AccountTier.GUEST)
    val authState = auth.authState
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), auth.currentUser)
    val playlistCount = container.playlistRepository.observePlaylists()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val message = MutableStateFlow<String?>(null)
    val busy = MutableStateFlow(false)
    val busyAction = MutableStateFlow<String?>(null)

    fun signInAnonymously() = doAuth { auth.signInAnonymously() }
    fun signInWithEmail(email: String, password: String) = doAuth { auth.signInWithEmail(email, password) }
    fun register(email: String, password: String, name: String) =
        doAuth { auth.registerWithEmail(email, password, name) }
    fun reset(email: String) = doAuthUnit { auth.sendPasswordReset(email) }
    fun link(email: String, password: String, name: String) =
        doAuth { auth.linkEmail(email, password, name) }

    fun updateName(name: String) = viewModelScope.launch {
        auth.updateDisplayName(name)
            .onSuccess {
                container.accountProvider.updateName(it.displayName)
                message.value = "Name updated"
            }
            .onFailure { message.value = it.message ?: "Couldn't update name" }
    }
    fun signInWithGoogleToken(token: String) = doAuth { auth.signInWithGoogleIdToken(token) }

    fun handleGoogleResult(result: Result<String>) {
        result.onSuccess { token -> signInWithGoogleToken(token) }
            .onFailure { message.value = it.message ?: "Google sign-in failed" }
    }

    fun showError(m: String) { message.value = m }

    fun signOut() {
        auth.signOut()
        message.value = "Signed out"
    }

    fun refreshTier() = viewModelScope.launch {
        container.accountProvider.refresh()
        message.value = "Tier refreshed"
    }

    fun backup() = viewModelScope.launch {
        busy.value = true
        busyAction.value = "Backing up playlists to cloud…"
        try {
            container.playlistSyncRepository.backupPlaylists()
                .onSuccess { message.value = "Backed up $it playlists" }
                .onFailure { message.value = it.message ?: "Backup failed" }
        } finally {
            busyAction.value = null
            busy.value = false
        }
    }

    fun clearMessage() { message.value = null }

    private fun doAuth(block: suspend () -> Result<AuthUser>) = viewModelScope.launch {
        busy.value = true
        busyAction.value = "Signing in…"
        try {
            block()
                .onSuccess { message.value = "Signed in" }
                .onFailure { message.value = it.message ?: "Auth failed" }
        } finally {
            busyAction.value = null
            busy.value = false
        }
    }

    private fun doAuthUnit(block: suspend () -> Result<Unit>) = viewModelScope.launch {
        busyAction.value = "Sending reset email…"
        try {
            block()
                .onSuccess { message.value = "Reset email sent" }
                .onFailure { message.value = it.message ?: "Failed" }
        } finally {
            busyAction.value = null
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val container = context.appContainer()
    val vm: ProfileViewModel = viewModel(
        factory = viewModelFactory { initializer { ProfileViewModel(container) } }
    )
    val user by vm.authState.collectAsStateWithLifecycle()
    val tier by vm.tier.collectAsStateWithLifecycle()
    val playlists by vm.playlistCount.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val busyAction by vm.busyAction.collectAsStateWithLifecycle()
    val messageFlow by vm.message.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }

    val googleClient = remember { container.authRepository.googleSignInClient(context) }
    val googleLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        vm.handleGoogleResult(container.authRepository.googleIdTokenFromResult(result.data))
    }

    var showEmail by remember { mutableStateOf(false) }
    var linkMode by remember { mutableStateOf(false) }
    var registerMode by remember { mutableStateOf(false) }
    var showName by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }

    LaunchedEffect(messageFlow) {
        messageFlow?.let { snackbar.showSnackbar(it); vm.clearMessage() }
    }

    if (showEmail) {
        val creating = registerMode || linkMode
        AlertDialog(
            onDismissRequest = { showEmail = false },
            title = {
                Text(
                    when {
                        linkMode -> stringResource(R.string.link_account)
                        registerMode -> "Create account"
                        else -> stringResource(R.string.sign_in)
                    }
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (!linkMode) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = !registerMode,
                                onClick = { registerMode = false },
                                label = { Text(stringResource(R.string.sign_in)) }
                            )
                            FilterChip(
                                selected = registerMode,
                                onClick = { registerMode = true },
                                label = { Text("Create account") }
                            )
                        }
                    }
                    if (creating) {
                        OutlinedTextField(
                            value = name, onValueChange = { name = it },
                            label = { Text("Name") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                            colors = fieldColors()
                        )
                    }
                    OutlinedTextField(
                        value = email, onValueChange = { email = it },
                        label = { Text(stringResource(R.string.email_hint)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        colors = fieldColors()
                    )
                    OutlinedTextField(
                        value = password, onValueChange = { password = it },
                        label = { Text(stringResource(R.string.password_hint)) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                        colors = fieldColors()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                showEmail = false
                                when {
                                    linkMode -> vm.link(email, password, name)
                                    registerMode -> vm.register(email, password, name)
                                    else -> vm.signInWithEmail(email, password)
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                        ) {
                            Text(
                                when {
                                    linkMode -> stringResource(R.string.link_account)
                                    registerMode -> "Create account"
                                    else -> stringResource(R.string.sign_in)
                                }
                            )
                        }
                    }
                    TextButton(onClick = { showEmail = false; vm.reset(email) }) {
                        Text(stringResource(R.string.forgot_password), color = MaterialTheme.colorScheme.primary)
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { showEmail = false }) { Text(stringResource(R.string.cancel)) } }
        )
    }

    if (showName) {
        var draft by remember(user?.uid) { mutableStateOf(user?.displayName ?: "") }
        AlertDialog(
            onDismissRequest = { showName = false },
            title = { Text("Your name") },
            text = {
                OutlinedTextField(
                    value = draft, onValueChange = { draft = it },
                    label = { Text("Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = fieldColors()
                )
            },
            confirmButton = {
                Button(
                    onClick = { showName = false; vm.updateName(draft) },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                ) { Text(stringResource(R.string.save)) }
            },
            dismissButton = {
                TextButton(onClick = { showName = false }) { Text(stringResource(R.string.cancel)) }
            }
        )
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.profile), fontWeight = FontWeight.Bold) },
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
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            InfoCard {
                Text(stringResource(R.string.auth_status), color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.SemiBold)
                val status = when {
                    user == null -> stringResource(R.string.not_signed_in)
                    user?.isAnonymous == true -> stringResource(R.string.signed_in_anonymous)
                    else -> stringResource(R.string.signed_in_as, user?.email ?: user?.uid ?: "")
                }
                InfoLine(stringResource(R.string.auth_status), status)
                if (user != null) {
                    InfoLine("Name", user?.displayName?.takeIf { it.isNotBlank() } ?: "—")
                    TextButton(
                        onClick = { showName = true },
                        contentPadding = PaddingValues(0.dp)
                    ) { Text(if (user?.displayName.isNullOrBlank()) "Add your name" else "Edit name") }
                }
                user?.uid?.let { InfoLine(stringResource(R.string.uid), it) }
                user?.email?.let { InfoLine(stringResource(R.string.email), it) }
                if (!vm.configured) {
                    Text(
                        stringResource(R.string.cloud_offline_info),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (user == null) {
                        Button(
                            onClick = { vm.signInAnonymously() },
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                        ) { Text(stringResource(R.string.continue_as_guest)) }
                        Button(
                            onClick = { linkMode = false; showEmail = true },
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                        ) { Text(stringResource(R.string.sign_in)) }
                    } else if (user?.isAnonymous == true) {
                        Button(
                            onClick = { linkMode = true; showEmail = true },
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                        ) { Text(stringResource(R.string.link_account)) }
                        OutlinedButton(
                            onClick = { linkMode = false; showEmail = true },
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth()
                        ) { Text(stringResource(R.string.sign_in)) }
                    }
                    OutlinedButton(
                        onClick = {
                            if (googleClient == null) {
                                vm.showError(
                                    "Google sign-in isn't configured: add a Web OAuth client + this app's SHA-1 in Firebase Console, then regenerate google-services.json."
                                )
                            } else {
                                googleLauncher.launch(googleClient.signInIntent)
                            }
                        },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(stringResource(R.string.sign_in_with_google)) }
                    if (user != null) {
                        OutlinedButton(
                            onClick = { vm.signOut() },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text(stringResource(R.string.sign_out)) }
                    }
                }

            InfoCard {
                InfoLine(stringResource(R.string.account_tier), tier.name)
                val limit = if (tier.maxPlaylists == Int.MAX_VALUE) stringResource(R.string.unlimited)
                else tier.maxPlaylists.toString()
                InfoLine(stringResource(R.string.playlist_limit, limit), stringResource(R.string.playlists_used, playlists.size))
                Spacer(Modifier.height(4.dp))
                OutlinedButton(onClick = { vm.refreshTier() }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.refresh_tier))
                }
                OutlinedButton(
                    onClick = { vm.backup() },
                    enabled = !busy && user != null,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (busy && busyAction?.startsWith("Backing") == true) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.size(8.dp))
                        Text("Backing up…")
                    } else {
                        Text(stringResource(R.string.backup_playlists))
                    }
                }
            }

            AppFooter()
        }
    }

    BusyAnimationDialog(
        visible = busyAction != null,
        title = busyAction.orEmpty(),
        message = "Please wait — this can take a few seconds"
    )
}

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = MaterialTheme.colorScheme.primary,
    unfocusedBorderColor = MaterialTheme.colorScheme.outline,
    cursorColor = MaterialTheme.colorScheme.primary
)

@Composable
private fun InfoCard(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        content = content
    )
}

@Composable
private fun InfoLine(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth()) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Text(
            value,
            color = MaterialTheme.colorScheme.onSurface,
            fontFamily = FontFamily.Monospace,
            style = MaterialTheme.typography.bodySmall
        )
    }
}