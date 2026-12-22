package com.kafi.iptv.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.kafi.iptv.data.local.entity.PlaylistEntity
import com.kafi.iptv.data.model.AutoUpdateMode
import com.kafi.iptv.di.appContainer

/**
 * Refreshes enabled playlists whose auto-update cadence has elapsed. Runs as a
 * periodic background job (see [AutoUpdateScheduler]) and also on-demand for a
 * single playlist or for "on app open" playlists.
 */
class AutoUpdateWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val repo = applicationContext.appContainer().playlistRepository
        val singleId = inputData.getLong(KEY_ID, -1L)
        val onOpenOnly = inputData.getBoolean(KEY_ON_OPEN, false)
        val refreshAll = inputData.getBoolean(KEY_ALL, false)
        return try {
            when {
                singleId > 0L -> runCatching { repo.refresh(singleId) }
                refreshAll -> repo.allPlaylists()
                    .filter { it.enabled && it.type.isRemote }
                    .forEach { runCatching { repo.refresh(it.id) } }
                onOpenOnly -> repo.allPlaylists()
                    .filter { it.enabled && it.type.isRemote && it.autoUpdateMode == AutoUpdateMode.ON_OPEN }
                    .forEach { runCatching { repo.refresh(it.id) } }
                else -> {
                    val now = System.currentTimeMillis()
                    repo.allPlaylists()
                        .filter { it.enabled && isDue(it, now) }
                        .forEach { runCatching { repo.refresh(it.id) } }
                }
            }
            Result.success()
        } catch (e: Exception) {
            Result.retry()
        }
    }

    private fun isDue(p: PlaylistEntity, now: Long): Boolean {
        val elapsed = now - p.lastUpdated
        return when (p.autoUpdateMode) {
            AutoUpdateMode.MIN_5 -> elapsed >= 5 * 60_000L
            AutoUpdateMode.MIN_30 -> elapsed >= 30 * 60_000L
            AutoUpdateMode.DAILY -> elapsed >= 24 * 60 * 60_000L
            AutoUpdateMode.ON_OPEN, AutoUpdateMode.MANUAL -> false
        }
    }

    companion object {
        const val KEY_ID = "playlist_id"
        const val KEY_ON_OPEN = "on_open"
        const val KEY_ALL = "refresh_all"
    }
}
