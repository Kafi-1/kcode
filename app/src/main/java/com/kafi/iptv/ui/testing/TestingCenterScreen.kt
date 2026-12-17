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
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.SettingsEthernet
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.TravelExplore
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kafi.iptv.R
import com.kafi.iptv.di.appContainer
import com.kafi.iptv.ui.components.SectionHeader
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
    XTREAM("XTREAM", "Xtream Codes Tester", "Server + login → account & channels", Icons.Filled.Cloud),
    MAC("MAC", "MAC Portal Tester", "Portal URL + MAC handshake", Icons.Filled.Router),
    PORT("PORT", "Server Port Tester", "Scan common IPTV server ports", Icons.Filled.SettingsEthernet),
    FINDER("FINDER", "Stream Finder", "Capture video streams from a web page", Icons.Filled.TravelExplore, finder = true),
    M3U("M3U", "M3U / M3U8 Tester", "Fetch and parse a playlist URL", Icons.AutoMirrored.Filled.PlaylistPlay),
    HLS("HLS", "HLS Stream Tester", "Validate an .m3u8 stream", Icons.Filled.PlayCircle),
    TS("TS", "MPEG-TS Tester", "Validate a .ts live stream", Icons.Filled.Movie),
    MP4("MP4", "MP4 Stream Tester", "Validate a direct video URL", Icons.Filled.Videocam),
    MP3("MP3", "MP3 Stream Tester", "Validate a direct .mp3 audio URL", Icons.Filled.MusicNote),
    URL("URL", "Direct Stream URL Tester", "Play & diagnose any stream", Icons.Filled.Link, direct = true),
    LOGIN("LOGIN", "Login & Account Tester", "Auth state and account tier", Icons.Filled.AccountCircle),
    PLAYLIST("PLAYLIST", "Playlist Connection Tester", "Test a saved playlist", Icons.Filled.Storage)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TestingCenterScreen(
    onBack: (() -> Unit)? = null,
    onOpenTester: (kind: String) -> Unit,
    onOpenDirect: () -> Unit,
    onOpenFinder: () -> Unit = {}
) {
    val container = LocalContext.current.appContainer()
    val history by container.testHistoryStore.history.collectAsStateWithLifecycle(emptyList())
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val copied = stringResource(R.string.copied)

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
            items(TesterKind.entries.toList(), key = { it.kind }) { tester ->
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
                    Icon(tester.icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(26.dp))
                    Spacer(Modifier.size(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(tester.title, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                        Text(tester.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }

            if (history.isNotEmpty()) {
                item { SectionHeader(stringResource(R.string.test_history)) }
                items(history.take(20)) { report ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainer)
                            .clickable { clipboard.setText(AnnotatedString(report.toClipboardText())) }
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(report.title, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                (if (report.success) "SUCCESS" else "FAILED") +
                                    (report.responseTimeMs?.let { " • $it ms" } ?: ""),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (report.success) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                            )
                        }
                        Text(copied, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                item {
                    TextButton(onClick = { scope.launch { container.testHistoryStore.clear() } }) {
                        Text(stringResource(R.string.clear_history), color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    }
}