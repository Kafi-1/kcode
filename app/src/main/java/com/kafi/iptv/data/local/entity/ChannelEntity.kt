package com.kafi.iptv.data.local.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.kafi.iptv.data.model.ContentType

@Entity(
    tableName = "channels",
    foreignKeys = [
        ForeignKey(
            entity = PlaylistEntity::class,
            parentColumns = ["id"],
            childColumns = ["playlistId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index("playlistId"),
        Index("name"),
        Index("category"),
        Index("tvgId"),
        Index("stableId")
    ]
)
data class ChannelEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val playlistId: Long,
    val name: String,
    val streamUrl: String,
    val logoUrl: String? = null,
    val category: String? = null,
    val tvgId: String? = null,
    val tvgName: String? = null,
    val tvgCountry: String? = null,
    val tvgLanguage: String? = null,
    val channelNumber: String? = null,
    val userAgent: String? = null,
    val referer: String? = null,
    val resolution: String? = null,
    val enabled: Boolean = true,
    val hidden: Boolean = false,
    val position: Int = 0,
    /** Serialized extra #EXTINF attributes we do not model explicitly. */
    val extraAttrs: String? = null,
    /** Stable identity used to preserve favorites/history across refreshes. */
    val stableId: String,
    /** [ContentType.LIVE], [ContentType.VOD] or [ContentType.SERIES]. */
    val contentType: String = ContentType.LIVE
)
