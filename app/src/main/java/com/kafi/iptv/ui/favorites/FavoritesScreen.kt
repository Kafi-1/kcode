package com.kafi.iptv.ui.favorites

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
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
import com.kafi.iptv.di.AppContainer
import com.kafi.iptv.di.appContainer
import com.kafi.iptv.ui.components.AppFooter
import com.kafi.iptv.ui.components.ChannelGridItem
import com.kafi.iptv.ui.components.EmptyState
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class FavoritesViewModel(private val container: AppContainer) : ViewModel() {
    private val repo = container.playlistRepository
    val favorites = container.favoriteRepository.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun resolveAndPlay(stableId: String, playlistId: Long, onPlay: (Long, Long) -> Unit) = viewModelScope.launch {
        repo.findChannelByStableId(stableId, playlistId)?.let { onPlay(it.id, it.playlistId) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FavoritesScreen(
    onPlay: (channelId: Long, playlistId: Long) -> Unit
) {
    val container = LocalContext.current.appContainer()
    val vm: FavoritesViewModel = viewModel(
        factory = viewModelFactory { initializer { FavoritesViewModel(container) } }
    )
    val favorites by vm.favorites.collectAsStateWithLifecycle()

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.nav_favorites), fontWeight = FontWeight.Bold) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
            )
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (favorites.isEmpty()) {
                EmptyState(
                    title = stringResource(R.string.empty_generic),
                    subtitle = stringResource(R.string.no_playlists_desc),
                    icon = Icons.Outlined.FavoriteBorder,
                    modifier = Modifier.weight(1f)
                )
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 150.dp),
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(
                        top = 4.dp,
                        bottom = 12.dp,
                        start = 12.dp,
                        end = 12.dp
                    ),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(favorites, key = { it.id }) { fav ->
                        ChannelGridItem(
                            name = fav.channelName,
                            category = fav.category,
                            logoUrl = fav.logoUrl,
                            onClick = { vm.resolveAndPlay(fav.stableId, fav.playlistId, onPlay) }
                        )
                    }
                }
            }
            AppFooter()
        }
    }
}
