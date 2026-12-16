package com.kafi.iptv.data.local

import androidx.room.TypeConverter
import com.kafi.iptv.data.model.AutoUpdateMode
import com.kafi.iptv.data.model.PlaylistType

class Converters {
    @TypeConverter
    fun fromPlaylistType(type: PlaylistType): String = type.name

    @TypeConverter
    fun toPlaylistType(value: String): PlaylistType = PlaylistType.fromName(value)

    @TypeConverter
    fun fromAutoUpdateMode(mode: AutoUpdateMode): String = mode.name

    @TypeConverter
    fun toAutoUpdateMode(value: String): AutoUpdateMode = AutoUpdateMode.fromName(value)
}
