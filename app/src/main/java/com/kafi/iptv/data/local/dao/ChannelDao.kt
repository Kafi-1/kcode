package com.kafi.iptv.data.local.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.kafi.iptv.data.local.entity.ChannelEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ChannelDao {

    @Query("SELECT * FROM channels WHERE playlistId = :playlistId ORDER BY position, name")
    fun observeForPlaylist(playlistId: Long): Flow<List<ChannelEntity>>

    /** Re-emits on any channel insert/update/delete; drives the cloud auto-sync. */
    @Query("SELECT COUNT(*) FROM channels")
    fun observeTotalCount(): Flow<Int>

    @Query("SELECT * FROM channels WHERE playlistId = :playlistId ORDER BY position, name")
    suspend fun getForPlaylist(playlistId: Long): List<ChannelEntity>

    @Query("SELECT * FROM channels WHERE playlistId = :playlistId AND enabled = 1 AND hidden = 0 ORDER BY position, name")
    suspend fun getPlayableForPlaylist(playlistId: Long): List<ChannelEntity>

    @Query("SELECT * FROM channels WHERE id = :id")
    fun observeById(id: Long): Flow<ChannelEntity?>

    @Query("SELECT * FROM channels WHERE id = :id")
    suspend fun getById(id: Long): ChannelEntity?

    @Query("SELECT * FROM channels WHERE stableId = :stableId LIMIT 1")
    suspend fun getByStableId(stableId: String): ChannelEntity?

    @Query("SELECT * FROM channels WHERE playlistId = :playlistId AND stableId = :stableId LIMIT 1")
    suspend fun getByStableIdInPlaylist(playlistId: Long, stableId: String): ChannelEntity?

    @Query("SELECT * FROM channels WHERE id IN (:ids)")
    suspend fun getByIds(ids: List<Long>): List<ChannelEntity>

    @Query(
        "SELECT * FROM channels WHERE id != :excludeId AND enabled = 1 AND hidden = 0 AND (" +
            "(:tvgId != '' AND tvgId = :tvgId) OR " +
            "name = :name COLLATE NOCASE) " +
            "ORDER BY playlistId LIMIT 20"
    )
    suspend fun findAlternatives(name: String, tvgId: String, excludeId: Long): List<ChannelEntity>

    @Query(
        "SELECT * FROM channels WHERE " +
            "(:playlistId IS NULL OR playlistId = :playlistId) AND (" +
            "name LIKE '%' || :query || '%' OR " +
            "category LIKE '%' || :query || '%' OR " +
            "tvgId LIKE '%' || :query || '%') " +
            "ORDER BY name LIMIT 500"
    )
    fun search(query: String, playlistId: Long?): Flow<List<ChannelEntity>>

    @Query("SELECT DISTINCT category FROM channels WHERE playlistId = :playlistId AND category IS NOT NULL AND category != '' ORDER BY category")
    fun observeCategories(playlistId: Long): Flow<List<String>>

    @Query("SELECT COUNT(*) FROM channels WHERE playlistId = :playlistId")
    suspend fun countForPlaylist(playlistId: Long): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(channel: ChannelEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(channels: List<ChannelEntity>)

    @Update
    suspend fun update(channel: ChannelEntity)

    @Delete
    suspend fun delete(channel: ChannelEntity)

    @Query("DELETE FROM channels WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<Long>)

    @Query("DELETE FROM channels WHERE playlistId = :playlistId")
    suspend fun deleteForPlaylist(playlistId: Long)

    @Query("UPDATE channels SET category = :category WHERE id IN (:ids)")
    suspend fun setCategoryForIds(ids: List<Long>, category: String)

    @Query("UPDATE channels SET hidden = :hidden WHERE id IN (:ids)")
    suspend fun setHiddenForIds(ids: List<Long>, hidden: Boolean)

    @Query("UPDATE channels SET enabled = :enabled WHERE id IN (:ids)")
    suspend fun setEnabledForIds(ids: List<Long>, enabled: Boolean)
}
