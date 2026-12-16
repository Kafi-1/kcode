package com.kafi.iptv.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.kafi.iptv.data.model.AutoUpdateMode
import com.kafi.iptv.data.model.PlaylistType

@Entity(tableName = "playlists")
data class PlaylistEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val name: String,
    val type: PlaylistType,
    /** URL, file URI or Xtream server URL depending on [type]. Null for CUSTOM. */
    val source: String? = null,
    val username: String? = null,
    val password: String? = null,
    val epgUrl: String? = null,
    val enabled: Boolean = true,
    val channelCount: Int = 0,
    val lastUpdated: Long = 0L,
    val autoUpdateMode: AutoUpdateMode = AutoUpdateMode.MANUAL,
    val isActive: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
)
