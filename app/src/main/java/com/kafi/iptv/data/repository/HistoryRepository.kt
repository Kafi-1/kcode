package com.kafi.iptv.data.repository

import com.kafi.iptv.data.local.dao.HistoryDao
import com.kafi.iptv.data.local.entity.ChannelEntity
import com.kafi.iptv.data.local.entity.WatchHistoryEntity
import kotlinx.coroutines.flow.Flow

class HistoryRepository(private val dao: HistoryDao) {

    fun observeRecent(limit: Int = 20): Flow<List<WatchHistoryEntity>> =
        dao.observeRecent(limit)

    suspend fun record(channel: ChannelEntity, maxEntries: Int = 100) {
        dao.upsert(
            WatchHistoryEntity(
                stableId = channel.stableId,
                channelName = channel.name,
                logoUrl = channel.logoUrl,
                streamUrl = channel.streamUrl,
                category = channel.category,
                playlistId = channel.playlistId,
                lastWatched = System.currentTimeMillis()
            )
        )
        dao.trimTo(maxEntries)
    }

    suspend fun clear() = dao.clear()
}
