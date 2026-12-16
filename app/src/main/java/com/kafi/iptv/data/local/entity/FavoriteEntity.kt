package com.kafi.iptv.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "favorites",
    indices = [Index(value = ["stableId"], unique = true)]
)
data class FavoriteEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val stableId: String,
    val channelName: String,
    val logoUrl: String? = null,
    val streamUrl: String,
    val category: String? = null,
    val playlistId: Long,
    val addedAt: Long = System.currentTimeMillis()
)
