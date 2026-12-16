package com.kafi.iptv.data.model

/** Where a playlist's channels come from. */
enum class PlaylistType {
    /** Picked from device storage (.m3u/.m3u8/.json). */
    LOCAL_FILE,
    /** Remote M3U/M3U8 URL. */
    URL,
    /** Remote JSON playlist URL. */
    JSON,
    /** Xtream Codes API. */
    XTREAM,
    /** MAC / Stalker portal. */
    MAC_PORTAL,
    /** Directory / index URL. */
    INDEX,
    /** Empty user-built playlist. */
    CUSTOM;

    /** True when channels are fetched over the network. */
    val isRemote: Boolean
        get() = this == URL || this == JSON || this == XTREAM ||
            this == MAC_PORTAL || this == INDEX

    companion object {
        fun fromName(value: String?): PlaylistType =
            entries.firstOrNull { it.name == value } ?: URL
    }
}
