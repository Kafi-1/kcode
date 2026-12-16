package com.kafi.iptv.data.model

/**
 * Trust tier of the signed-in account. The tier ultimately comes from the
 * backend (Phase 5, Firestore); this local definition is the single source of
 * truth for playlist limits so a swap to server data is a one-line change.
 */
enum class AccountTier(val maxPlaylists: Int) {
    GUEST(5),
    PENDING(5),
    APPROVED(Int.MAX_VALUE),
    SUSPENDED(0);

    val canAddPlaylist: Boolean
        get() = maxPlaylists != 0

    companion object {
        fun fromName(value: String?): AccountTier =
            entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: GUEST
    }
}