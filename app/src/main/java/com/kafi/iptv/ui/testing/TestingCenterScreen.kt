package com.kafi.iptv.ui.testing

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.SettingsEthernet
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.TravelExplore
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kafi.iptv.R
import com.kafi.iptv.di.appContainer
import kotlinx.coroutines.launch

/** The nine testers offered by the Testing Center. */
enum class TesterKind(
    val kind: String,
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
    val direct: Boolean = false,
    val finder: Boolean = false
) {
    XTREAM("XTREAM", "Xtream Codes Tester", "Login → account info, channels, VOD & series", Icons.Filled.Cloud),
    MAC("MAC", "MAC Portal Tester", "Portal URL + MAC login → account & media", Icons.Filled.Router),
    PORT("PORT", "Server Port Tester", "Scan common IPTV server ports", Icons.Filled.SettingsEthernet),
    FINDER("FINDER", "Stream Finder", "Capture video streams from a web page", Icons.Filled.TravelExplore, finder = true),
    M3U("M3U", "M3U / M3U8 Tester", "Play an M3U / M3U8 URL directly", Icons.AutoMirrored.Filled.PlaylistPlay),
    HLS("HLS", "HLS Stream Tester", "Play an .m3u8 stream directly", Icons.Filled.PlayCircle),
    DASH("DASH", "DASH Stream Tester", "Play an .mpd (DASH) stream directly", Icons.Filled.PlayCircle),
    TS("TS", "MPEG-TS Tester", "Play a .ts live stream directly", Icons.Filled.Movie),
    MP4("MP4", "MP4 Stream Tester", "Play an MP4 video URL directly", Icons.Filled.Videocam),
    MP3("MP3", "MP3 Stream Tester", "Play an MP3 audio URL directly", Icons.Filled.MusicNote),
    URL("URL", "Direct Stream URL Tester", "Play any stream URL directly", Icons.Filled.Link, direct = true),
    LOGIN("LOGIN", "Login & Account Tester", "Auth state and account tier", Icons.Filled.AccountCircle),
    PLAYLIST("PLAYLIST", "Playlist Connection Tester", "Test a saved playlist", Icons.Filled.Storage)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TestingCenterScreen(
    onBack: (() -> Unit)? = null,
    onOpenTester: (kind: String) -> Unit,
    onOpenDirect: () -> Unit,
    onOpenFinder: () -> Unit = {},
    onOpenHistory: () -> Unit = {}
) {
    val container = LocalContext.current.appContainer()
    val provider = container.accountProvider
    val testerAccess by provider.testerAccess.collectAsStateWithLifecycle()
    val finderAccess by provider.finderAccess.collectAsStateWithLifecycle()
    val testerRequested by provider.testerRequested.collectAsStateWithLifecycle()
    val finderRequested by provider.finderRequested.collectAsStateWithLifecycle()
    val canRequest = container.authRepository.cloudUid != null
    val scope = rememberCoroutineScope()
    var requestBusy by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) { provider.refresh() }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.testing_center), fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                    }
                },
                actions = {
                    IconButton(onClick = onOpenHistory) {
                        Icon(Icons.Filled.History, stringResource(R.string.test_history))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 24.dp,
                start = 16.dp,
                end = 16.dp
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (!testerAccess) {
                item(key = "verify_request") {
                    VerifyRequestCard(
                        title = "Verification required",
                        description = "All testing tools are locked. Send a request — an admin will approve your account.",
                        requested = testerRequested,
                        canRequest = canRequest,
                        busy = requestBusy,
                        onRequest = {
                            requestBusy = true
                            feedback = null
                            scope.launch {
                                provider.requestAccess(false)
                                    .onSuccess { feedback = "Request sent — waiting for admin approval." }
                                    .onFailure { feedback = it.message ?: "Request failed" }
                                provider.refresh()
                                requestBusy = false
                            }
                        }
                    )
                }
            }
            items(TesterKind.entries.toList(), key = { it.kind }) { tester ->
                val locked = if (tester.finder) !finderAccess else !testerAccess
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainer)
                        .clickable {
                            when {
                                tester.direct -> onOpenDirect()
                                tester.finder -> onOpenFinder()
                                else -> onOpenTester(tester.kind)
                            }
                        }
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        tester.icon,
                        null,
                        tint = if (locked) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(26.dp)
                    )
                    Spacer(Modifier.size(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(tester.title, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                        Text(
                            if (locked) {
                                if (tester.finder && finderRequested && !finderAccess) "Verification pending approval"
                                else "Verification required"
                            } else {
                                tester.subtitle
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (locked) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (locked) {
                        Icon(
                            Icons.Filled.Lock,
                            null,
                            tint = MaterialTheme.colorScheme.outline,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
            if (feedback != null) {
                item(key = "verify_feedback") {
                    Text(
                        feedback.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}

@Composable
private fun VerifyRequestCard(
    title: String,
    description: String,
    requested: Boolean,
    canRequest: Boolean,
    busy: Boolean,
    onRequest: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.08f))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            Icons.Filled.Lock,
            null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(28.dp)
        )
        Text(title, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
        Text(
            description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        when {
            !canRequest -> Text(
                "Sign in with an email account to request verification.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline,
                textAlign = TextAlign.Center
            )
            requested -> Text(
                "Request sent — waiting for admin approval.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary
            )
            else -> Button(onClick = onRequest, enabled = !busy) {
                Text(if (busy) "Sending…" else "Request verification")
            }
        }
    }
}
