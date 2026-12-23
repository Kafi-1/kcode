package com.kafi.iptv.ui.playlists

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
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
import com.kafi.iptv.ui.components.ChannelListItem
import com.kafi.iptv.ui.components.SectionHeader
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

private val LiveColor = Color(0xFF3DDC84)
private val DownColor = Color(0xFFE5484D)

class ChannelStatusViewModel(container: AppContainer, private val playlistId: Long) : ViewModel() {
    private val repo = container.playlistRepository

    val channels = repo.observeChannels(playlistId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val statuses = MutableStateFlow<Map<Long, Boolean>>(emptyMap())
    val checking = MutableStateFlow(false)
    val checkedCount = MutableStateFlow(0)
    val totalCount = MutableStateFlow(0)
    val hasRun = MutableStateFlow(false)
    private var checkJob: Job? = null

    val live = combine(channels, statuses) { list, st -> list.filter { st[it.id] == true } }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val down = combine(channels, statuses) { list, st -> list.filter { st[it.id] == false } }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val unknown = combine(channels, statuses) { list, st -> list.filter { st[it.id] == null } }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun startCheck(items: List<ChannelEntity>) {
        if (checking.value || items.isEmpty()) return
        hasRun.value = true
        statuses.value = emptyMap()
        checkedCount.value = 0
        totalCount.value = items.size
        checking.value = true
        checkJob = viewModelScope.launch {
            try {
                repo.probeStatuses(items, concurrency = 20) { partial ->
                    statuses.value = partial
                    checkedCount.value = partial.size
                }
            } finally {
                checking.value = false
                checkJob = null
            }
        }
    }

    fun cancel() {
        checkJob?.cancel()
        checkJob = null
        checking.value = false
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChannelStatusScreen(
    playlistId: Long,
    onBack: () -> Unit,
    onPlay: (channelId: Long, playlistId: Long) -> Unit
) {
    val container = LocalContext.current.appContainer()
    val vm: ChannelStatusViewModel = viewModel(
        factory = viewModelFactory { initializer { ChannelStatusViewModel(container, playlistId) } }
    )
    val channels by vm.channels.collectAsStateWithLifecycle()
    val statuses by vm.statuses.collectAsStateWithLifecycle()
    val checking by vm.checking.collectAsStateWithLifecycle()
    val checkedCount by vm.checkedCount.collectAsStateWithLifecycle()
    val totalCount by vm.totalCount.collectAsStateWithLifecycle()
    val hasRun by vm.hasRun.collectAsStateWithLifecycle()

    val checkable = remember(channels) { channels.filter { !it.hidden } }
    val live by vm.live.collectAsStateWithLifecycle()
    val down by vm.down.collectAsStateWithLifecycle()
    val unknown by vm.unknown.collectAsStateWithLifecycle()

    // Kick off a check automatically once the channel list arrives.
    LaunchedEffect(checkable) {
        if (checkable.isNotEmpty() && !hasRun && !checking) vm.startCheck(checkable)
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.channel_status), fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                },
                actions = {
                    if (checking) {
                        Text(
                            "$checkedCount/$totalCount",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(end = 4.dp)
                        )
                        IconButton(onClick = { vm.cancel() }) {
                            Icon(Icons.Filled.Close, stringResource(R.string.stop_check))
                        }
                    } else {
                        IconButton(onClick = { vm.startCheck(checkable) }, enabled = checkable.isNotEmpty()) {
                            Icon(Icons.Filled.NetworkCheck, stringResource(R.string.recheck))
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = padding.calculateTopPadding()),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 8.dp,
                bottom = padding.calculateBottomPadding() + 24.dp
            ),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            item { SummaryRow(live.size, down.size, unknown.size) }

            if (!hasRun && channels.isNotEmpty()) {
                item {
                    Button(
                        onClick = { vm.startCheck(checkable) },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                    ) { Text(stringResource(R.string.start_check)) }
                }
            }

            if (channels.isEmpty()) {
                item {
                    Text(
                        stringResource(R.string.no_playlists_desc),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (live.isNotEmpty()) {
                item { SectionHeader(stringResource(R.string.live_count, live.size)) }
                items(live, key = { "live-${it.id}" }) { StatusRow(it, true) { onPlay(it.id, playlistId) } }
            }
            if (down.isNotEmpty()) {
                item { SectionHeader(stringResource(R.string.down_count, down.size)) }
                items(down, key = { "down-${it.id}" }) { StatusRow(it, false) { onPlay(it.id, playlistId) } }
            }
            if (unknown.isNotEmpty()) {
                item { SectionHeader(stringResource(R.string.status_unknown) + " (" + unknown.size + ")") }
                items(unknown, key = { "unk-${it.id}" }) { StatusRow(it, null) { onPlay(it.id, playlistId) } }
            }
        }
    }
}

@Composable
private fun SummaryRow(live: Int, down: Int, unknown: Int) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(14.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        SummaryPill(stringResource(R.string.live_count, live), LiveColor)
        SummaryPill(stringResource(R.string.down_count, down), DownColor)
        if (unknown > 0) {
            SummaryPill(stringResource(R.string.status_unknown) + ": $unknown", MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SummaryPill(text: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(9.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(6.dp))
        Text(text, style = MaterialTheme.typography.labelLarge, color = color, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun StatusRow(channel: ChannelEntity, status: Boolean?, onClick: () -> Unit) {
    ChannelListItem(
        name = channel.name,
        subtitle = channel.category,
        logoUrl = channel.logoUrl,
        onClick = onClick,
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (status == null) {
                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                } else {
                    Box(
                        Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(if (status) LiveColor else DownColor)
                    )
                }
                Spacer(Modifier.width(6.dp))
                Text(
                    if (status == null) "…" else if (status) "Live" else "Down",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (status == null) MaterialTheme.colorScheme.onSurfaceVariant
                    else if (status) LiveColor else DownColor
                )
            }
        }
    )
}