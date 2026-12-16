package com.kafi.iptv.data.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountTierTest {

    @Test
    fun guest_isLimitedToFive() {
        assertEquals(5, AccountTier.GUEST.maxPlaylists)
        assertTrue(AccountTier.GUEST.canAddPlaylist)
    }

    @Test
    fun pending_isLimitedToFive() {
        assertEquals(5, AccountTier.PENDING.maxPlaylists)
        assertTrue(AccountTier.PENDING.canAddPlaylist)
    }

    @Test
    fun approved_isUnlimited() {
        assertEquals(Int.MAX_VALUE, AccountTier.APPROVED.maxPlaylists)
        assertTrue(AccountTier.APPROVED.canAddPlaylist)
    }

    @Test
    fun suspended_cannotAdd() {
        assertEquals(0, AccountTier.SUSPENDED.maxPlaylists)
        assertFalse(AccountTier.SUSPENDED.canAddPlaylist)
    }

    @Test
    fun fromName_isCaseInsensitive_andDefaultsToGuest() {
        assertEquals(AccountTier.APPROVED, AccountTier.fromName("approved"))
        assertEquals(AccountTier.SUSPENDED, AccountTier.fromName("SUSPENDED"))
        assertEquals(AccountTier.GUEST, AccountTier.fromName(null))
        assertEquals(AccountTier.GUEST, AccountTier.fromName("nonsense"))
    }
}
