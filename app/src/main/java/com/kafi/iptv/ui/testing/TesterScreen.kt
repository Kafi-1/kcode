package com.kafi.iptv.ui.testing

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kafi.iptv.R
import com.kafi.iptv.data.model.AccountInfo
import com.kafi.iptv.data.model.PlaylistType
import com.kafi.iptv.data.model.TestReport
import com.kafi.iptv.data.remote.MacPortalClient
import com.kafi.iptv.data.remote.NetworkDiagnostics
import com.kafi.iptv.data.remote.XtreamClient
import com.kafi.iptv.di.appContainer
import com.kafi.iptv.ui.components.ChannelListItem
import com.kafi.iptv.ui.components.SectionHeader
import com.kafi.iptv.util.UriIo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/** One playable entry discovered by the Xtream / MAC tester. */
private data class TestItem(
    val name: String,
    val url: String,
    val logo: String?,
    val category: String?,
    /** Stalker command that still needs create_link resolution (MAC only). */
    val cmd: String? = null,
    val resolveType: String = "itv"
)

private enum class TestCategoryType(val label: String, val icon: ImageVector) {
    CHANNELS("Channels", Icons.Filled.LiveTv),
    VOD("VOD", Icons.Filled.Movie),
    SERIES("Series", Icons.Filled.VideoLibrary)
}

@Composable
fun TesterScreen(kind: String, onBack: () -> Unit, onPlayUrl: (String) -> Unit = {}) {
    val meta = TesterKind.entries.firstOrNull { it.kind == kind }
    val title = meta?.title ?: "Tester"
    when (kind) {
        TesterKind.XTREAM.kind, TesterKind.MAC.kind ->
            PortalTesterScreen(kind, title, onBack, onPlayUrl)
        TesterKind.M3U.kind, TesterKind.HLS.kind, TesterKind.DASH.kind, TesterKind.TS.kind,
        TesterKind.MP4.kind, TesterKind.MP3.kind ->
            DirectStreamTesterScreen(title, onBack, onPlayUrl)
        else -> SimpleTesterScreen(kind, title, onBack)
    }
}

// ---- Xtream / MAC portal tester -----------------------------------------

@Composable
private fun PortalTesterScreen(
    kind: String,
    title: String,
    onBack: () -> Unit,
    onPlayUrl: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    val isXtream = kind == TesterKind.XTREAM.kind

    var server by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var portal by remember { mutableStateOf("") }
    var mac by remember { mutableStateOf("") }

    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var info by remember { mutableStateOf<AccountInfo?>(null) }
    var items by remember { mutableStateOf<Map<TestCategoryType, List<TestItem>>>(emptyMap()) }
    var checked by remember { mutableStateOf<Set<TestCategoryType>>(emptySet()) }
    var openType by remember { mutableStateOf<TestCategoryType?>(null) }
    var showSelected by remember { mutableStateOf(false) }

    fun login() {
        if (busy) return
        busy = true
        status = "Connecting…"
        error = null
        info = null
        items = emptyMap()
        checked = emptySet()
        openType = null
        showSelected = false
        scope.launch {
            try {
                if (isXtream) {
                    val s = server.trim()
                    val u = username.trim()
                    val p = password
                    status = "Loading account…"
                    val account = XtreamClient.fetchAccountInfo(s, u, p)
                    info = account
                    status = "Loading live channels…"
                    val live = runCatching { XtreamClient.fetchLiveChannels(s, u, p) }.getOrDefault(emptyList())
                    status = "Loading VOD…"
                    val vod = runCatching { XtreamClient.fetchVodChannels(s, u, p) }.getOrDefault(emptyList())
                    status = "Loading series…"
                    val series = runCatching { XtreamClient.fetchSeriesContent(s, u, p, maxSeries = 40) }.getOrNull()
                    items = mapOf(
                        TestCategoryType.CHANNELS to live.map {
                            TestItem(it.name, it.streamUrl, it.logoUrl, it.category)
                        },
                        TestCategoryType.VOD to vod.map {
                            TestItem(it.name, it.streamUrl, it.logoUrl, it.category)
                        },
                        TestCategoryType.SERIES to (series?.episodes ?: emptyList()).map {
                            TestItem(it.name, it.streamUrl, it.logoUrl, it.category)
                        }
                    )
                } else {
                    val portalIn = portal.trim()
                    val macIn = mac.trim()
                    status = "Connecting to portal…"
                    val account = MacPortalClient.fetchAccountInfo(portalIn, macIn)
                    info = account
                    status = "Loading live channels…"
                    val loaded = java.util.concurrent.ConcurrentHashMap<String, Int>()
                    val sections = MacPortalClient.fetchAllSections(portalIn, macIn) { section, count ->
                        loaded[section.label] = count
                        scope.launch {
                            status = loaded.entries.joinToString(" · ") { "${it.key}: ${it.value}" }
                        }
                    }
                    fun convert(section: MacPortalClient.Section): List<TestItem> =
                        sections[section]?.channels.orEmpty().map { ch ->
                            val cmd = ch.extraAttrs["cmd"].orEmpty().removePrefix("ffmpeg ").trim()
                            val direct = cmd.startsWith("http", true) && !cmd.contains("localhost", true)
                            TestItem(
                                name = ch.name,
                                url = if (direct) cmd else ch.streamUrl,
                                logo = ch.logoUrl,
                                category = ch.category,
                                cmd = if (direct || cmd.isBlank()) null else cmd,
                                resolveType = section.type
                            )
                        }
                    items = mapOf(
                        TestCategoryType.CHANNELS to convert(MacPortalClient.Section.LIVE),
                        TestCategoryType.VOD to convert(MacPortalClient.Section.VOD),
                        TestCategoryType.SERIES to convert(MacPortalClient.Section.SERIES)
                    )
                }
            } catch (t: Throwable) {
                error = t.message ?: "Login failed"
            }
            status = ""
            busy = false
        }
    }

    val activeType = openType
    if (activeType != null || showSelected) {
        val list = if (showSelected) checked.flatMap { items[it].orEmpty() }
        else items[activeType!!].orEmpty()
        CategoryItemsView(
            title = if (showSelected) "Selected categories" else activeType!!.label,
            items = list,
            macPortal = if (isXtream) null else portal.trim(),
            macAddr = if (isXtream) null else mac.trim(),
            onBack = { openType = null; showSelected = false },
            onPlayUrl = onPlayUrl
        )
        return
    }

    TesterScaffold(title, onBack) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Spacer(Modifier.height(4.dp))
            if (isXtream) {
                TesterField(server, { server = it }, stringResource(R.string.server_url), KeyboardType.Uri)
                TesterField(username, { username = it }, stringResource(R.string.username))
                TesterField(password, { password = it }, stringResource(R.string.password), KeyboardType.Password, true)
            } else {
                TesterField(portal, { portal = it }, stringResource(R.string.portal_url), KeyboardType.Uri)
                TesterField(mac, { mac = it }, stringResource(R.string.mac_address))
            }

            Button(
                onClick = { login() },
                enabled = !busy && if (isXtream) server.isNotBlank() else portal.isNotBlank() && mac.isNotBlank(),
                modifier = Modifier.fillMaxWidth().height(52.dp),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
            ) {
                if (busy) {
                    CircularProgressIndicator(modifier = Modifier.size(22.dp), color = MaterialTheme.colorScheme.onPrimary)
                } else {
                    Text("Login & Load", fontWeight = FontWeight.Bold)
                }
            }

            if (busy && status.isNotBlank()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = MaterialTheme.colorScheme.primary,
                        strokeWidth = 2.dp
                    )
                    Text(
                        status,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            error?.let { err ->
                Text(err, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }

            info?.let { AccountInfoCard(it) }

            if (info != null) {
                SectionHeader("Category type")
                TestCategoryType.entries.forEach { type ->
                    val list = items[type].orEmpty()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainer)
                            .clickable { openType = type }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = type in checked,
                            onCheckedChange = { on ->
                                checked = if (on) checked + type else checked - type
                            }
                        )
                        Icon(type.icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
                        Spacer(Modifier.size(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(type.label, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                            Text(
                                "${list.size} items",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Icon(Icons.Filled.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.size(8.dp))
                    }
                }
                if (checked.isNotEmpty()) {
                    Button(
                        onClick = { showSelected = true },
                        enabled = checked.any { items[it].orEmpty().isNotEmpty() },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                    ) {
                        Text("Open selected categories (${checked.size})")
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun AccountInfoCard(info: AccountInfo) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.08f))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text("Account info", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
        InfoRow("Provider", info.provider)
        InfoRow("Status", buildString {
            append(info.status ?: "Unknown")
            if (info.isTrial) append(" (Trial)")
        })
        InfoRow("Created", info.createdAtEpochSec?.let { formatDate(it) } ?: "—")
        InfoRow("Expires", if (info.isUnlimited) "Unlimited" else info.expiresAtEpochSec?.let { formatDate(it) } ?: "—")
        InfoRow("Days left", if (info.isUnlimited) "∞" else info.remainingDays?.let { "$it days" } ?: "—")
        info.maxConnections?.let { InfoRow("Max connections", it.toString()) }
        info.activeConnections?.let { InfoRow("Active connections", it.toString()) }
        if (info.allowedFormats.isNotEmpty()) InfoRow("Formats", info.allowedFormats.joinToString())
        info.timezone?.let { InfoRow("Timezone", it) }
        info.extra.forEach { (k, v) ->
            if (k != "endpoint") {
                val shown = v.toLongOrNull()?.takeIf { it > 1_000_000_000 }?.let { formatDate(it) } ?: v
                InfoRow(k.replace('_', ' ').replaceFirstChar { it.uppercase() }, shown)
            }
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth()) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        Text(
            value,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

private fun formatDate(epochSec: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(epochSec * 1000))

private data class ExportEntry(
    val name: String,
    val url: String,
    val logo: String?,
    val category: String?
)

private fun m3uAttr(value: String): String =
    value.replace('"', '\'').replace('\n', ' ').replace('\r', ' ').trim()

private fun buildTestM3u(entries: List<ExportEntry>): String {
    val sb = StringBuilder("#EXTM3U\n")
    for (e in entries) {
        sb.append("#EXTINF:-1")
        sb.append(" tvg-name=\"").append(m3uAttr(e.name)).append('"')
        e.logo?.takeIf { it.isNotBlank() }?.let { sb.append(" tvg-logo=\"").append(m3uAttr(it)).append('"') }
        e.category?.takeIf { it.isNotBlank() }?.let { sb.append(" group-title=\"").append(m3uAttr(it)).append('"') }
        sb.append(',').append(e.name.replace('\n', ' ').replace('\r', ' ').trim()).append('\n')
        sb.append(e.url.trim()).append('\n')
    }
    return sb.toString()
}

/** Resolves MAC stream commands with bounded concurrency, then builds M3U rows. */
private suspend fun resolveForExport(
    items: List<TestItem>,
    macPortal: String?,
    macAddr: String?,
    onProgress: (Int, Int) -> Unit
): List<ExportEntry> = coroutineScope {
    val semaphore = Semaphore(8)
    val done = AtomicInteger(0)
    val total = items.size
    items.map { item ->
        async(Dispatchers.IO) {
            val url = if (item.cmd.isNullOrBlank()) {
                item.url
            } else {
                val resolved = semaphore.withPermit {
                    runCatching {
                        MacPortalClient.resolveStream(macPortal.orEmpty(), macAddr.orEmpty(), item.cmd, item.resolveType)
                    }.getOrNull()
                }
                resolved?.takeIf { it.isNotBlank() } ?: item.url
            }
            val n = done.incrementAndGet()
            withContext(Dispatchers.Main) { onProgress(n, total) }
            ExportEntry(item.name, url, item.logo, item.category)
        }
    }.awaitAll().filter { it.url.isNotBlank() }
}

@Composable
private fun CategoryItemsView(
    title: String,
    items: List<TestItem>,
    macPortal: String?,
    macAddr: String?,
    onBack: () -> Unit,
    onPlayUrl: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    var genre by remember { mutableStateOf<String?>(null) }
    var resolving by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var selected by remember(items) { mutableStateOf<Set<TestItem>>(emptySet()) }
    var exporting by remember { mutableStateOf(false) }
    var exportProgress by remember { mutableStateOf("") }
    var pendingExport by remember { mutableStateOf<List<TestItem>?>(null) }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("audio/x-mpegurl")
    ) { uri ->
        val toWrite = pendingExport
        pendingExport = null
        if (uri == null || toWrite == null) return@rememberLauncherForActivityResult
        scope.launch {
            exporting = true
            message = null
            notice = null
            exportProgress = "Preparing 0/${toWrite.size}"
            try {
                val entries = resolveForExport(toWrite, macPortal, macAddr) { done, total ->
                    exportProgress = "Preparing $done/$total"
                }
                UriIo.writeText(context, uri, buildTestM3u(entries))
                notice = "Exported ${entries.size} channel${if (entries.size == 1) "" else "s"} to M3U"
            } catch (t: Throwable) {
                message = "Export failed: ${t.message ?: "unknown error"}"
            } finally {
                exporting = false
                exportProgress = ""
            }
        }
    }

    fun startExport(list: List<TestItem>) {
        if (list.isEmpty() || exporting) return
        pendingExport = list
        val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
        exportLauncher.launch("tester_$stamp.m3u")
    }

    val genres = remember(items) {
        items.mapNotNull { it.category?.takeIf { c -> c.isNotBlank() } }.distinct().sorted()
    }
    val filtered = remember(items, query, genre) {
        val q = query.trim().lowercase()
        items.filter { item ->
            (genre == null || item.category == genre) &&
                (q.isEmpty() || item.name.lowercase().contains(q))
        }
    }
    val allShownSelected = filtered.isNotEmpty() && filtered.all { it in selected }

    fun runItem(item: TestItem, then: (String) -> Unit) {
        if (item.cmd.isNullOrBlank()) {
            if (item.url.isNotBlank()) then(item.url) else message = "No stream link for this item"
            return
        }
        if (resolving != null) return
        val key = item.cmd
        resolving = key
        message = null
        scope.launch {
            val resolved = runCatching {
                MacPortalClient.resolveStream(macPortal.orEmpty(), macAddr.orEmpty(), item.cmd, item.resolveType)
            }.getOrNull()
            resolving = null
            if (resolved.isNullOrBlank()) message = "Could not resolve stream link"
            else then(resolved)
        }
    }

    TesterScaffold(title, onBack) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 24.dp,
                start = 16.dp,
                end = 16.dp
            ),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item(key = "search") {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text(stringResource(R.string.search)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                        cursorColor = MaterialTheme.colorScheme.primary
                    )
                )
            }
            if (genres.size > 1) {
                item(key = "genres") {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = genre == null,
                            onClick = { genre = null },
                            label = { Text("All (${items.size})") },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.primary,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                                containerColor = MaterialTheme.colorScheme.surfaceVariant
                            )
                        )
                        genres.forEach { g ->
                            FilterChip(
                                selected = genre == g,
                                onClick = { genre = if (genre == g) null else g },
                                label = { Text(g) },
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
            item(key = "export") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            onClick = {
                                selected = if (allShownSelected) selected - filtered.toSet()
                                else selected + filtered.toSet()
                            },
                            enabled = filtered.isNotEmpty() && !exporting,
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                        ) {
                            Text(
                                if (allShownSelected) "Clear shown" else "Select all (${filtered.size})",
                                maxLines = 1
                            )
                        }
                        if (selected.isNotEmpty()) {
                            TextButton(
                                onClick = { selected = emptySet() },
                                enabled = !exporting,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                            ) { Text("Clear all") }
                        }
                    }
                    Button(
                        onClick = { startExport(selected.toList()) },
                        enabled = selected.isNotEmpty() && !exporting,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                    ) {
                        if (exporting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                color = MaterialTheme.colorScheme.onPrimary,
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(Icons.Filled.Download, null, modifier = Modifier.size(18.dp))
                        }
                        Spacer(Modifier.size(6.dp))
                        Text(
                            if (exporting) exportProgress.ifBlank { "Exporting…" }
                            else "Export M3U (${selected.size} selected)",
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                    }
                    OutlinedButton(
                        onClick = { startExport(filtered) },
                        enabled = filtered.isNotEmpty() && !exporting,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Export shown (${filtered.size})")
                    }
                    if (exporting) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                color = MaterialTheme.colorScheme.primary,
                                strokeWidth = 2.dp
                            )
                            Text(
                                exportProgress.ifBlank { "Exporting…" },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }
            notice?.let { msg ->
                item(key = "notice") {
                    Text(msg, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
                }
            }
            message?.let { msg ->
                item(key = "message") {
                    Text(msg, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
            item(key = "count") {
                Text(
                    "${filtered.size} items" + if (selected.isNotEmpty()) " · ${selected.size} selected" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            itemsIndexed(
                filtered,
                key = { idx, item -> "$idx|${item.url}|${item.cmd}" }
            ) { _, item ->
                val key = item.cmd ?: item.url
                val isSelected = item in selected
                ChannelListItem(
                    name = item.name,
                    subtitle = item.category,
                    logoUrl = item.logo,
                    onClick = {
                        selected = if (isSelected) selected - item else selected + item
                    },
                    leading = {
                        Checkbox(
                            checked = isSelected,
                            onCheckedChange = { on ->
                                selected = if (on) selected + item else selected - item
                            }
                        )
                    },
                    trailing = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (resolving != null && resolving == key) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    color = MaterialTheme.colorScheme.primary,
                                    strokeWidth = 2.dp
                                )
                            } else {
                                IconButton(onClick = {
                                    runItem(item) { url ->
                                        clipboard.setText(AnnotatedString(url))
                                        message = "Copied: ${NetworkDiagnostics.redact(url)}"
                                    }
                                }) {
                                    Icon(Icons.Filled.ContentCopy, "Copy", tint = MaterialTheme.colorScheme.primary)
                                }
                                IconButton(onClick = { runItem(item) { onPlayUrl(it) } }) {
                                    Icon(Icons.Filled.PlayArrow, "Play", tint = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                    }
                )
            }
        }
    }
}

// ---- direct stream testers (m3u/m3u8/mp3/mp4/ts) -----------------------

@Composable
private fun DirectStreamTesterScreen(
    title: String,
    onBack: () -> Unit,
    onPlayUrl: (String) -> Unit
) {
    var url by remember { mutableStateOf("") }
    TesterScaffold(title, onBack) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Spacer(Modifier.height(4.dp))
            TesterField(url, { url = it }, "Stream URL", KeyboardType.Uri)
            Text(
                "Direct play — no status check. Tap Play to open the stream in the player.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall
            )
            Button(
                onClick = { onPlayUrl(url.trim()) },
                enabled = url.isNotBlank(),
                modifier = Modifier.fillMaxWidth().height(52.dp),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
            ) {
                Icon(Icons.Filled.PlayArrow, null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.size(6.dp))
                Text(stringResource(R.string.play), fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

// ---- port / login / playlist testers (report based) ---------------------

@Composable
private fun SimpleTesterScreen(kind: String, title: String, onBack: () -> Unit) {
    val container = LocalContext.current.appContainer()
    val repo = container.playlistRepository
    val scope = rememberCoroutineScope()

    var server by remember { mutableStateOf("") }
    var selectedPlaylistId by remember { mutableStateOf<Long?>(null) }
    var busy by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf<TestReport?>(null) }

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
        scope.launch {
            val result = when (kind) {
                TesterKind.PORT.kind -> NetworkDiagnostics.testPorts(server.trim())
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

    TesterScaffold(title, onBack) { padding ->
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
                TesterKind.PORT.kind -> {
                    TesterField(server, { server = it }, stringResource(R.string.server_host), KeyboardType.Uri)
                    Text(
                        stringResource(R.string.tester_port_hint),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall
                    )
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

            Spacer(Modifier.height(24.dp))
        }
    }
}

// ---- shared -------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TesterScaffold(
    title: String,
    onBack: () -> Unit,
    content: @Composable (PaddingValues) -> Unit
) {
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
        },
        content = content
    )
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
