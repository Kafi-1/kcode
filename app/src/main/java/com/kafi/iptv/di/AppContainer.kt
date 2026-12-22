package com.kafi.iptv.di

import android.content.Context
import android.net.Uri
import com.kafi.iptv.KafiApp
import com.kafi.iptv.data.local.KafiDatabase
import com.kafi.iptv.data.prefs.SettingsRepository
import com.kafi.iptv.data.repository.EpgRepository
import com.kafi.iptv.data.repository.FavoriteRepository
import com.kafi.iptv.data.repository.HistoryRepository
import com.kafi.iptv.data.account.FirestoreAccountProvider
import com.kafi.iptv.data.auth.AuthRepository
import com.kafi.iptv.data.prefs.TestHistoryStore
import com.kafi.iptv.data.remote.RemoteConfigRepository
import com.kafi.iptv.data.repository.PlaylistRepository
import com.kafi.iptv.data.security.CredentialVault
import com.kafi.iptv.data.sync.PlaylistSyncRepository
import kotlinx.coroutines.flow.MutableStateFlow

/** Simple manual dependency container. Created once in [KafiApp]. */
class AppContainer(context: Context) {

    val appContext: Context = context.applicationContext
    private val database = KafiDatabase.get(appContext)

    val credentialVault = CredentialVault(appContext)
    val authRepository = AuthRepository(appContext)
    val accountProvider = FirestoreAccountProvider()
    val remoteConfigRepository = RemoteConfigRepository(appContext)
    val testHistoryStore = TestHistoryStore(appContext)

    val playlistRepository =
        PlaylistRepository(database.playlistDao(), database.channelDao(), credentialVault)
    val playlistSyncRepository = PlaylistSyncRepository(playlistRepository, accountProvider)
    val favoriteRepository = FavoriteRepository(database.favoriteDao())
    val historyRepository = HistoryRepository(database.historyDao())
    val epgRepository = EpgRepository(database.epgDao())
    val settingsRepository = SettingsRepository(appContext)

    /** A playlist file handed to the app via ACTION_VIEW; consumed by the nav host. */
    val pendingImport = MutableStateFlow<Uri?>(null)
}

/** Convenience accessor from any Context. */
fun Context.appContainer(): AppContainer =
    (applicationContext as KafiApp).container
