package com.kafi.iptv

import android.app.Application
import android.content.pm.ApplicationInfo
import androidx.work.Configuration
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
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

class KafiApp : Application(), Configuration.Provider, ImageLoaderFactory {

    lateinit var container: AppContainer
        private set

    // IPTV logo hosts often send no-cache headers; ignoring them lets the disk
    // cache actually work so scrolling a big channel grid doesn't re-download
    // every logo.
    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .respectCacheHeaders(false)
        .memoryCache { MemoryCache.Builder(this).maxSizePercent(0.25).build() }
        .diskCache {
            DiskCache.Builder()
                .directory(cacheDir.resolve("image_cache"))
                .maxSizeBytes(64L * 1024 * 1024)
                .build()
        }
        .build()

    // WorkManager's startup initializer is disabled in the manifest (see
    // AndroidManifest.xml). Implementing Configuration.Provider makes
    // WorkManager.getInstance() lazily initialize on first use instead of
    // throwing IllegalStateException.
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().build()

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)

        // Everything below runs off the main thread so the first frame paints
        // immediately: Firebase/App Check, WorkManager and the initial Firestore
        // work were all stalling cold start before.
        appScope.launch { initAppCheck() }

        // One-time: move any legacy plaintext provider passwords into the vault.
        appScope.launch { runCatching { container.playlistRepository.migrateLegacySecretsIfNeeded() } }

        // Fetch the admin app config ASAP so a forced update blocks the UI even on
        // a cold start; also re-checked on every foreground resume.
        appScope.launch { container.remoteConfigRepository.refresh() }

        // Background playlist auto-update: register the periodic job and run the
        // "on app open" refresh once per launch. Skipped when the cached config
        // already forces an update, so a frozen app stays idle.
        appScope.launch {
            if (container.remoteConfigRepository.isBlockedNow()) return@launch
            runCatching {
                AutoUpdateScheduler.schedulePeriodic(this@KafiApp)
                AutoUpdateScheduler.refreshOnOpen(this@KafiApp)
            }
        }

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