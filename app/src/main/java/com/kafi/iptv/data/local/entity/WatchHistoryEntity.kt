package com.kafi.iptv.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "watch_history",
    indices = [
        Index(value = ["stableId"], unique = true),
        Index("lastWatched")
    ]
)
data class WatchHistoryEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val stableId: String,
    val channelName: String,
    val logoUrl: String? = null,
    val streamUrl: String,
    val category: String? = null,
    val playlistId: Long,
    val lastWatched: Long = System.currentTimeMillis()
)
