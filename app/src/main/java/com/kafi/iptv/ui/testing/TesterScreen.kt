package com.kafi.iptv.ui.testing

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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kafi.iptv.R
import com.kafi.iptv.data.model.PlaylistType
import com.kafi.iptv.data.model.TestReport
import com.kafi.iptv.data.remote.MacPortalClient
import com.kafi.iptv.data.remote.NetworkDiagnostics
import com.kafi.iptv.data.remote.XtreamClient
import com.kafi.iptv.di.appContainer
import com.kafi.iptv.ui.components.ChannelListItem
import com.kafi.iptv.ui.components.SectionHeader
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth

/** A playable channel discovered by the Xtream / MAC testers. */
private data class TestChannel(val name: String, val url: String, val logo: String?, val category: String?)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TesterScreen(kind: String, onBack: () -> Unit, onPlayUrl: (String) -> Unit = {}) {
    val container = LocalContext.current.appContainer()
    val repo = container.playlistRepository
    val scope = rememberCoroutineScope()

    val meta = TesterKind.entries.firstOrNull { it.kind == kind }
    val title = meta?.title ?: "Tester"

    var server by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var portal by remember { mutableStateOf("") }
    var mac by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var selectedPlaylistId by remember { mutableStateOf<Long?>(null) }

    var busy by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf<TestReport?>(null) }
    var channels by remember { mutableStateOf<List<TestChannel>>(emptyList()) }

    val playlists by repo.observePlaylists().collectAsStateWithLifecycle(emptyList())

    suspend fun testLogin(tier: String): TestReport = runCatching {
        val app = FirebaseApp.getInstance()
        val user = FirebaseAuth.getInstance().currentUser
        TestReport(
            title = "Login & Account Tester",
            success = true,
            lines = listOf(
                "Firebase project: ${app.options.projectId}",
                "Firebase app id: ${app.options.applicationId}",
                "Signed in: ${user != null}",
                "Anonymous: ${user?.isAnonymous ?: false}",
                "UID: ${user?.uid ?: "—"}",
                "Email: ${user?.email ?: "—"}",
                "Account tier: $tier"
            )
        )
    }.getOrElse {
        TestReport(
            title = "Login & Account Tester",
            success = false,
            lines = listOf(
                "Firebase not initialized: ${it.message ?: "unknown"}",
                "Add a real app/google-services.json to enable auth."
            )
        )
    }

    suspend fun testPlaylist(): TestReport {
        val id = selectedPlaylistId ?: return TestReport(
            title = "Playlist Connection Tester", success = false,
            lines = listOf("Select a playlist first")
        )
        val p = playlists.firstOrNull { it.id == id } ?: return TestReport(
            title = "Playlist Connection Tester", success = false, lines = listOf("Playlist not found")
        )
        return when (p.type) {
            PlaylistType.URL, PlaylistType.JSON -> NetworkDiagnostics.testM3u(p.source.orEmpty())
            PlaylistType.INDEX -> NetworkDiagnostics.testDirectUrl(p.source.orEmpty())
            PlaylistType.XTREAM -> NetworkDiagnostics.testXtream(
                p.source.orEmpty(), p.username.orEmpty(), repo.passwordFor(p)
            )
            PlaylistType.MAC_PORTAL -> NetworkDiagnostics.testMacPortal(
                p.source.orEmpty(), repo.macFor(p.id).orEmpty()
            )
            else -> TestReport(
                title = "Playlist Connection Tester", success = false,
                lines = listOf("${p.type.name} playlists have no remote source to test")
            )
        }
    }

    fun runTest() {
        if (busy) return
        busy = true
        report = null
        channels = emptyList()
        scope.launch {
            val result = when (kind) {
                TesterKind.XTREAM.kind -> {
                    val r = NetworkDiagnostics.testXtream(server.trim(), username.trim(), password)
                    channels = runCatching {
                        XtreamClient.fetchLiveChannels(server.trim(), username.trim(), password)
                    }.getOrDefault(emptyList()).map {
                        TestChannel(it.name, it.streamUrl, it.logoUrl, it.category)
                    }
                    r
                }
                TesterKind.MAC.kind -> {
                    val r = NetworkDiagnostics.testMacPortal(portal.trim(), mac.trim())
                    channels = runCatching {
                        MacPortalClient.fetchChannels(portal.trim(), mac.trim())
                    }.getOrDefault(emptyList()).map {
                        TestChannel(it.name, it.streamUrl, it.logoUrl, it.category)
                    }
                    r
                }
                TesterKind.PORT.kind -> NetworkDiagnostics.testPorts(server.trim())
                TesterKind.M3U.kind -> NetworkDiagnostics.testM3u(url.trim())
                TesterKind.HLS.kind -> NetworkDiagnostics.testHls(url.trim())
                TesterKind.TS.kind -> NetworkDiagnostics.testMpegTs(url.trim())
                TesterKind.MP4.kind -> NetworkDiagnostics.testMp4(url.trim())
                TesterKind.MP3.kind -> NetworkDiagnostics.testMp3(url.trim())
                TesterKind.LOGIN.kind -> testLogin(container.accountProvider.tier.first().name)
                TesterKind.PLAYLIST.kind -> testPlaylist()
                else -> null
            }
            result?.let {
                report = it
                container.testHistoryStore.add(it)
            }
            busy = false
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(title, fontWeight = FontWeight.Bold, maxLines = 1) },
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
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Spacer(Modifier.height(4.dp))

            when (kind) {
                TesterKind.XTREAM.kind -> {
                    TesterField(server, { server = it }, stringResource(R.string.server_url), KeyboardType.Uri)
                    TesterField(username, { username = it }, stringResource(R.string.username))
                    TesterField(password, { password = it }, stringResource(R.string.password), KeyboardType.Password, true)
                }
                TesterKind.MAC.kind -> {
                    TesterField(portal, { portal = it }, stringResource(R.string.portal_url), KeyboardType.Uri)
                    TesterField(mac, { mac = it }, stringResource(R.string.mac_address))
                }
                TesterKind.PORT.kind -> {
                    TesterField(server, { server = it }, stringResource(R.string.server_host), KeyboardType.Uri)
                    Text(
                        stringResource(R.string.tester_port_hint),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                TesterKind.M3U.kind, TesterKind.HLS.kind, TesterKind.TS.kind, TesterKind.MP4.kind, TesterKind.MP3.kind -> {
                    TesterField(url, { url = it }, "Stream URL", KeyboardType.Uri)
                }
                TesterKind.LOGIN.kind -> {
                    Text(
                        stringResource(R.string.tester_login_hint),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                TesterKind.PLAYLIST.kind -> {
                    if (playlists.isEmpty()) {
                        Text(
                            stringResource(R.string.no_playlists_desc),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            playlists.forEach { p ->
                                FilterChip(
                                    selected = selectedPlaylistId == p.id,
                                    onClick = { selectedPlaylistId = p.id },
                                    label = { Text(p.name) },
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
            }

            Button(
                onClick = { runTest() },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().height(52.dp),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
            ) {
                if (busy) {
                    CircularProgressIndicator(modifier = Modifier.size(22.dp), color = MaterialTheme.colorScheme.onPrimary)
                } else {
                    Text(stringResource(R.string.run_test), fontWeight = FontWeight.Bold)
                }
            }

            report?.let { ReportCard(it) }

            if (channels.isNotEmpty()) {
                SectionHeader("Channels (${channels.size})")
                channels.take(500).forEach { ch ->
                    ChannelListItem(
                        name = ch.name,
                        subtitle = ch.category,
                        logoUrl = ch.logo,
                        onClick = { onPlayUrl(ch.url) }
                    )
                    Spacer(Modifier.height(6.dp))
                }
                if (channels.size > 500) {
                    Text(
                        "… +${channels.size - 500} more channels",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(Modifier.height(24.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TesterField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    keyboardType: KeyboardType = KeyboardType.Text,
    isPassword: Boolean = false
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = true,
        visualTransformation = if (isPassword) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        modifier = Modifier.fillMaxWidth(),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = MaterialTheme.colorScheme.primary,
            unfocusedBorderColor = MaterialTheme.colorScheme.outline,
            cursorColor = MaterialTheme.colorScheme.primary
        )
    )
}