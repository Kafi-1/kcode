package com.kafi.iptv.data.repository

import com.kafi.iptv.data.local.dao.FavoriteDao
import com.kafi.iptv.data.local.entity.ChannelEntity
import com.kafi.iptv.data.local.entity.FavoriteEntity
import kotlinx.coroutines.flow.Flow

class FavoriteRepository(private val dao: FavoriteDao) {

    fun observeAll(): Flow<List<FavoriteEntity>> = dao.observeAll()
    fun observeStableIds(): Flow<List<String>> = dao.observeStableIds()
    fun observeIsFavorite(stableId: String): Flow<Boolean> = dao.observeIsFavorite(stableId)

    suspend fun add(channel: ChannelEntity) {
        dao.add(
            FavoriteEntity(
                stableId = channel.stableId,
                channelName = channel.name,
                logoUrl = channel.logoUrl,
                streamUrl = channel.streamUrl,
                category = channel.category,
                playlistId = channel.playlistId
            )
        )
    }

    suspend fun remove(stableId: String) = dao.removeByStableId(stableId)

    suspend fun toggle(channel: ChannelEntity, currentlyFavorite: Boolean) {
        if (currentlyFavorite) remove(channel.stableId) else add(channel)
    }
}
