package com.kafi.iptv.ui.navigation

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kafi.iptv.R
import com.kafi.iptv.data.model.AccountTier
import com.kafi.iptv.data.model.AutoUpdateMode
import com.kafi.iptv.data.model.PlaylistType
import com.kafi.iptv.data.remote.AppGate
import com.kafi.iptv.ui.update.UpdateRequiredScreen
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.kafi.iptv.data.prefs.AppSettings
import com.kafi.iptv.di.appContainer
import com.kafi.iptv.ui.components.AppLoadingScreen
import com.kafi.iptv.ui.builder.PlaylistBuilderDetailScreen
import com.kafi.iptv.ui.builder.PlaylistBuilderScreen
import com.kafi.iptv.ui.editor.EditorHomeScreen
import com.kafi.iptv.ui.editor.EditorScreen
import com.kafi.iptv.ui.favorites.FavoritesScreen
import com.kafi.iptv.ui.finder.StreamFinderScreen
import com.kafi.iptv.ui.home.HomeScreen
import com.kafi.iptv.ui.player.PlayerScreen
import com.kafi.iptv.ui.playlists.AddPlaylistScreen
import com.kafi.iptv.ui.playlists.ChannelStatusScreen
import com.kafi.iptv.ui.playlists.PlaylistDetailScreen
import com.kafi.iptv.ui.profile.ProfileScreen
import com.kafi.iptv.ui.search.SearchScreen
import com.kafi.iptv.ui.settings.SettingsScreen
import com.kafi.iptv.ui.testing.DirectUrlTesterScreen
import com.kafi.iptv.ui.testing.TestHistoryScreen
import com.kafi.iptv.ui.testing.TesterScreen
import com.kafi.iptv.ui.testing.TestingCenterScreen
import com.kafi.iptv.ui.testing.VerificationGate
import com.kafi.iptv.ui.theme.KafiTheme
import com.kafi.iptv.util.UriIo

/** Small settle window so one edit doesn't fire several backup passes. */
private const val SYNC_DEBOUNCE_MS = 1500L

/** Best-effort playlist name from a content:// or file:// URI. */
private fun importNameFor(context: Context, uri: Uri): String {
    val display = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()
    return (display ?: uri.lastPathSegment?.substringAfterLast('/'))
        ?.substringBeforeLast('.')
        ?.takeIf { it.isNotBlank() }
        ?.take(30)
        ?: "Imported Playlist"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KafiAppRoot() {
    val context = LocalContext.current
    val container = context.appContainer()
    val settings by container.settingsRepository.settings
        .collectAsStateWithLifecycle(initialValue = AppSettings())
    val authUser by container.authRepository.authState
        .collectAsStateWithLifecycle(initialValue = null)
    val gate by container.remoteConfigRepository.state.collectAsStateWithLifecycle()
    val accountTier by container.accountProvider.tier
        .collectAsStateWithLifecycle(initialValue = AccountTier.GUEST)
    val accountIsAdmin by container.accountProvider.isAdmin
        .collectAsStateWithLifecycle(initialValue = false)
    val scope = rememberCoroutineScope()

    // Launch splash: wait for stored settings (so the theme is right on the
    // first real frame) plus a short minimum dwell so the animation is visible.
    // The remote app config is also refreshed here (bounded) so a newly
    // published version blocks the app before the UI ever becomes usable.
    var splashDone by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        runCatching {
            kotlinx.coroutines.withTimeoutOrNull(3000L) {
                container.remoteConfigRepository.refresh()
            }
        }
        runCatching { container.settingsRepository.settings.first() }
        kotlinx.coroutines.delay(900L)
        splashDone = true
    }

    // Re-check the admin's app config whenever the app comes to the foreground,
    // so a freeze/force-update takes effect without a cold start.
    LifecycleResumeEffect(Unit) {
        scope.launch { container.remoteConfigRepository.refresh() }
        onPauseOrDispose { }
    }

    // Live account listener: admin grants (testerAccess/finderAccess, tier
    // approvals) propagate while the user stays on the screen, and a resume
    // refresh covers foreground switches.
    DisposableEffect(authUser?.uid) {
        container.accountProvider.startObserving()
        onDispose { container.accountProvider.stopObserving() }
    }
    LifecycleResumeEffect(authUser?.uid) {
        scope.launch { container.accountProvider.refresh() }
        onPauseOrDispose { }
    }

    KafiTheme(themeMode = settings.themeMode) {
        val blocked = gate as? AppGate.Blocked
        if (blocked != null) {
            // While blocked, keep polling the admin config so the app unlocks by
            // itself as soon as the admin lifts the freeze or the user updates.
            LaunchedEffect(blocked) {
                while (true) {
                    kotlinx.coroutines.delay(15_000)
                    container.remoteConfigRepository.refresh()
                }
            }
            UpdateRequiredScreen(
                message = blocked.message,
                updateUrl = blocked.updateUrl,
                installedVersion = container.remoteConfigRepository.installedVersionName,
                requiredVersion = blocked.requiredVersionName,
                onRecheck = { scope.launch { container.remoteConfigRepository.refresh() } }
            )
            return@KafiTheme
        }
        if (!splashDone) {
            AppLoadingScreen()
            return@KafiTheme
        }

        val navController = rememberNavController()
        val backStackEntry by navController.currentBackStackEntryAsState()
        val currentRoute = backStackEntry?.destination?.route

        // Import an .m3u/.m3u8 file opened from another app (ACTION_VIEW).
        LaunchedEffect(Unit) {
            container.pendingImport.collect { uri ->
                if (uri == null) return@collect
                container.pendingImport.value = null
                val name = importNameFor(context, uri)
                val msg = runCatching {
                    val tier = container.accountProvider.tier.first()
                    if (!tier.canAddPlaylist || container.playlistRepository.playlistCount() >= tier.maxPlaylists) {
                        throw IllegalStateException(context.getString(R.string.playlist_limit_reached))
                    }
                    val content = UriIo.readText(context, uri)
                    val id = container.playlistRepository.importFromContent(
                        name = name,
                        content = content,
                        type = PlaylistType.LOCAL_FILE,
                        source = null,
                        autoUpdateMode = AutoUpdateMode.MANUAL
                    )
                    navController.navigate(Routes.playlistDetail(id))
                    "Imported \"$name\""
                }.getOrElse { "Import failed: ${it.message ?: "unknown error"}" }
                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
            }
        }

        // Auto-sync the signed-in APPROVED user's data to Firestore: once on
        // open/sign-in, then again as soon as playlists, channels or test results
        // change. The short debounce only coalesces bursts (e.g. a bulk import),
        // so a single add lands in Firestore almost immediately. Unapproved
        // tiers stay local-only.
        LaunchedEffect(settings.autoBackup, authUser?.uid, accountTier, accountIsAdmin) {
            val cloudAllowed = accountTier == AccountTier.APPROVED || accountIsAdmin
            if (settings.autoBackup && authUser != null && cloudAllowed) {
                // Don't compete with first-frame rendering: let the home screen
                // settle before the first Firestore backup runs.
                kotlinx.coroutines.delay(1500)
                combine(
                    container.playlistRepository.observePlaylists(),
                    container.playlistRepository.observeChannelChanges(),
                    container.testHistoryStore.history
                ) { _, _, _ -> Unit }
                    .debounce(SYNC_DEBOUNCE_MS)
                    .collectLatest {
                        val history = container.testHistoryStore.history.first()
                        container.playlistSyncRepository.backupAll(history)
                    }
            } else if (authUser != null && !cloudAllowed) {
                container.playlistSyncRepository.noteApprovalRequired(accountTier)
            }
        }

        fun openPlayer(channelId: Long, playlistId: Long) {
            navController.navigate(Routes.player(channelId, playlistId))
        }

        Scaffold(
            bottomBar = {
                if (currentRoute in Routes.topLevelRoutes) KafiBottomBar(navController)
            }
        ) { inner ->
            NavHost(
                navController = navController,
                startDestination = Routes.HOME,
                modifier = Modifier.padding(inner)
            ) {
                composable(Routes.HOME) {
                    HomeScreen(
                        onOpenSearch = { navController.navigate(Routes.SEARCH) },
                        onOpenFavorites = { navController.navigate(Routes.FAVORITES) },
                        onOpenPlaylist = { navController.navigate(Routes.playlistDetail(it)) },
                        onAddPlaylist = { navController.navigate(Routes.ADD_PLAYLIST) },
                        onOpenEditor = { navController.navigate(Routes.editor(it)) },
                        onPlay = ::openPlayer
                    )
                }
                composable(Routes.EDITOR_HOME) {
                    EditorHomeScreen(
                        onAddPlaylist = { navController.navigate(Routes.ADD_PLAYLIST) },
                        onOpenEditor = { navController.navigate(Routes.editor(it)) }
                    )
                }
                composable(Routes.BUILDER) {
                    PlaylistBuilderScreen(
                        onOpenBuilder = { navController.navigate(Routes.builderDetail(it)) }
                    )
                }
                composable(
                    Routes.BUILDER_DETAIL,
                    arguments = listOf(navArgument(Routes.ARG_PLAYLIST_ID) { type = NavType.LongType })
                ) { entry ->
                    val id = entry.arguments?.getLong(Routes.ARG_PLAYLIST_ID) ?: return@composable
                    PlaylistBuilderDetailScreen(
                        playlistId = id,
                        onBack = { navController.popBackStack() }
                    )
                }
                composable(Routes.FAVORITES) {
                    FavoritesScreen(onPlay = ::openPlayer)
                }
                composable(Routes.SETTINGS) {
                    SettingsScreen(
                        onOpenTesting = { navController.navigate(Routes.TESTING) },
                        onOpenProfile = { navController.navigate(Routes.PROFILE) }
                    )
                }
                composable(Routes.PROFILE) {
                    ProfileScreen(onBack = { navController.popBackStack() })
                }
                composable(Routes.TESTING) {
                    TestingCenterScreen(
                        onOpenTester = { navController.navigate(Routes.tester(it)) },
                        onOpenDirect = { navController.navigate(Routes.directTester()) },
                        onOpenFinder = { navController.navigate(Routes.FINDER) },
                        onOpenHistory = { navController.navigate(Routes.TEST_HISTORY) }
                    )
                }
                composable(Routes.TEST_HISTORY) {
                    TestHistoryScreen(onBack = { navController.popBackStack() })
                }
                composable(
                    Routes.TESTER,
                    arguments = listOf(navArgument(Routes.ARG_TESTER_KIND) { type = NavType.StringType })
                ) { entry ->
                    val kind = entry.arguments?.getString(Routes.ARG_TESTER_KIND) ?: return@composable
                    val testerAccess by container.accountProvider.testerAccess.collectAsStateWithLifecycle()
                    val testerRequested by container.accountProvider.testerRequested.collectAsStateWithLifecycle()
                    LaunchedEffect(Unit) { container.accountProvider.refresh() }
                    if (testerAccess) {
                        TesterScreen(
                            kind = kind,
                            onBack = { navController.popBackStack() },
                            onPlayUrl = { navController.navigate(Routes.directTester(it)) }
                        )
                    } else {
                        VerificationGate(
                            finder = false,
                            requested = testerRequested,
                            onBack = { navController.popBackStack() }
                        )
                    }
                }
                composable(
                    Routes.DIRECT_TESTER,
                    arguments = listOf(
                        navArgument(Routes.ARG_URL) {
                            type = NavType.StringType
                            defaultValue = ""
                        }
                    )
                ) { entry ->
                    val testerAccess by container.accountProvider.testerAccess.collectAsStateWithLifecycle()
                    val testerRequested by container.accountProvider.testerRequested.collectAsStateWithLifecycle()
                    LaunchedEffect(Unit) { container.accountProvider.refresh() }
                    if (testerAccess) {
                        DirectUrlTesterScreen(
                            onBack = { navController.popBackStack() },
                            initialUrl = entry.arguments?.getString(Routes.ARG_URL).orEmpty()
                        )
                    } else {
                        VerificationGate(
                            finder = false,
                            requested = testerRequested,
                            onBack = { navController.popBackStack() }
                        )
                    }
                }
                composable(Routes.FINDER) {
                    val finderAccess by container.accountProvider.finderAccess.collectAsStateWithLifecycle()
                    val finderRequested by container.accountProvider.finderRequested.collectAsStateWithLifecycle()
                    LaunchedEffect(Unit) { container.accountProvider.refresh() }
                    if (finderAccess) {
                        StreamFinderScreen(
                            onBack = { navController.popBackStack() },
                            onPlay = { navController.navigate(Routes.directTester(it)) }
                        )
                    } else {
                        VerificationGate(
                            finder = true,
                            requested = finderRequested,
                            onBack = { navController.popBackStack() }
                        )
                    }
                }
                composable(Routes.ADD_PLAYLIST) {
                    AddPlaylistScreen(
                        onBack = { navController.popBackStack() },
                        onCreated = { navController.popBackStack() }
                    )
                }
                composable(Routes.SEARCH) {
                    SearchScreen(
                        onBack = { navController.popBackStack() },
                        onPlay = ::openPlayer
                    )
                }
                composable(
                    Routes.PLAYLIST_DETAIL,
                    arguments = listOf(navArgument(Routes.ARG_PLAYLIST_ID) { type = NavType.LongType })
                ) { entry ->
                    val id = entry.arguments?.getLong(Routes.ARG_PLAYLIST_ID) ?: return@composable
                    PlaylistDetailScreen(
                        playlistId = id,
                        onBack = { navController.popBackStack() },
                        onOpenEditor = { navController.navigate(Routes.editor(it)) },
                        onOpenStatus = { navController.navigate(Routes.channelStatus(it)) },
                        onPlay = ::openPlayer,
                        onDeleted = { navController.popBackStack() }
                    )
                }
                composable(
                    Routes.CHANNEL_STATUS,
                    arguments = listOf(navArgument(Routes.ARG_PLAYLIST_ID) { type = NavType.LongType })
                ) { entry ->
                    val id = entry.arguments?.getLong(Routes.ARG_PLAYLIST_ID) ?: return@composable
                    ChannelStatusScreen(
                        playlistId = id,
                        onBack = { navController.popBackStack() },
                        onPlay = ::openPlayer
                    )
                }
                composable(
                    Routes.EDITOR,
                    arguments = listOf(navArgument(Routes.ARG_PLAYLIST_ID) { type = NavType.LongType })
                ) { entry ->
                    val id = entry.arguments?.getLong(Routes.ARG_PLAYLIST_ID) ?: return@composable
                    EditorScreen(
                        playlistId = id,
                        onBack = { navController.popBackStack() }
                    )
                }
                composable(
                    Routes.PLAYER,
                    arguments = listOf(
                        navArgument(Routes.ARG_CHANNEL_ID) { type = NavType.LongType },
                        navArgument(Routes.ARG_PLAYLIST_ID) {
                            type = NavType.LongType
                            defaultValue = -1L
                        }
                    )
                ) { entry ->
                    val channelId = entry.arguments?.getLong(Routes.ARG_CHANNEL_ID) ?: return@composable
                    val playlistId = entry.arguments?.getLong(Routes.ARG_PLAYLIST_ID) ?: -1L
                    PlayerScreen(
                        channelId = channelId,
                        playlistId = playlistId,
                        onBack = { navController.popBackStack() }
                    )
                }
            }
        }
    }
}
