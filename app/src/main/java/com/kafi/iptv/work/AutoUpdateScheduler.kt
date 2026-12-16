package com.kafi.iptv.work

import android.content.Context
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

/**
 * Schedules the auto-update jobs. WorkManager's minimum periodic interval is
 * 15 minutes, so the 5-minute cadence is refreshed on each 15-minute tick
 * (best-effort; Android does not allow shorter periodic work).
 */
object AutoUpdateScheduler {

    private const val PERIODIC_NAME = "kafi_auto_update_periodic"
    private const val ON_OPEN_NAME = "kafi_auto_update_on_open"

    private val network = Constraints.Builder()
        .setRequiredNetworkType(NetworkType.CONNECTED)
        .build()

    /** Ensures the periodic background refresh is registered exactly once. */
    fun schedulePeriodic(context: Context) {
        val request = PeriodicWorkRequestBuilder<AutoUpdateWorker>(15, TimeUnit.MINUTES)
            .setConstraints(network)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            PERIODIC_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request
        )
    }

    /** Refreshes "on app open" playlists shortly after the app starts. */
    fun refreshOnOpen(context: Context) {
        val request = OneTimeWorkRequestBuilder<AutoUpdateWorker>()
            .setConstraints(network)
            .setInputData(Data.Builder().putBoolean(AutoUpdateWorker.KEY_ON_OPEN, true).build())
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            ON_OPEN_NAME,
            ExistingWorkPolicy.REPLACE,
            request
        )
    }

    /** Immediately refreshes all enabled remote playlists. */
    fun refreshAllNow(context: Context) {
        val request = OneTimeWorkRequestBuilder<AutoUpdateWorker>()
            .setConstraints(network)
            .setInputData(Data.Builder().putBoolean(AutoUpdateWorker.KEY_ALL, true).build())
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            "kafi_auto_update_all",
            ExistingWorkPolicy.REPLACE,
            request
        )
    }

    /** Immediately refreshes a single playlist (used by "refresh now"). */
    fun refreshNow(context: Context, playlistId: Long) {
        val request = OneTimeWorkRequestBuilder<AutoUpdateWorker>()
            .setConstraints(network)
            .setInputData(Data.Builder().putLong(AutoUpdateWorker.KEY_ID, playlistId).build())
            .build()
        WorkManager.getInstance(context).enqueue(request)
    }
}
