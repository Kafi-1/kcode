package com.kafi.iptv.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.kafi.iptv.data.local.entity.WatchHistoryEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface HistoryDao {

    @Query("SELECT * FROM watch_history ORDER BY lastWatched DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<WatchHistoryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(history: WatchHistoryEntity)

    @Query("DELETE FROM watch_history")
    suspend fun clear()

    /** Keep only the most recent [limit] entries. */
    @Query(
        "DELETE FROM watch_history WHERE id NOT IN " +
            "(SELECT id FROM watch_history ORDER BY lastWatched DESC LIMIT :limit)"
    )
    suspend fun trimTo(limit: Int)
}
