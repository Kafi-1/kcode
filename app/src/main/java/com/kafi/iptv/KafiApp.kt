package com.kafi.iptv

import android.app.Application
import android.content.pm.ApplicationInfo
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory
import com.google.firebase.appcheck.playintegrity.PlayIntegrityAppCheckProviderFactory
import com.kafi.iptv.di.AppContainer
import com.kafi.iptv.work.AutoUpdateScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

class KafiApp : Application() {

    lateinit var container: AppContainer
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        initAppCheck()

        // One-time: move any legacy plaintext provider passwords into the vault.
        appScope.launch { container.playlistRepository.migrateLegacySecretsIfNeeded() }

        // Background playlist auto-update: register the periodic job and run the
        // "on app open" refresh once per launch.
        AutoUpdateScheduler.schedulePeriodic(this)
        AutoUpdateScheduler.refreshOnOpen(this)

        // Keep the account tier in sync with auth: create the account doc on
        // first sign-in and refresh the tier whenever auth state changes.
        appScope.launch {
            container.authRepository.authState.collect { user ->
                if (user != null) {
                    container.accountProvider.ensureAccount(user.isAnonymous, user.email, user.displayName)
                } else {
                    container.accountProvider.refresh()
                }
            }
        }
    }

    /** Play Integrity in release builds, Debug provider in debug builds. */
    private fun initAppCheck() {
        runCatching {
            val debuggable = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
            val factory = if (debuggable) {
                DebugAppCheckProviderFactory.getInstance()
            } else {
                PlayIntegrityAppCheckProviderFactory.getInstance()
            }
            FirebaseAppCheck.getInstance().installAppCheckProviderFactory(factory)
        }
    }
}