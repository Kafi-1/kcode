package com.kafi.iptv.data.account

import com.kafi.iptv.data.model.AccountTier
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Source of the signed-in account's trust tier. Phase 5 replaces the local
 * implementation with one backed by Firestore/auth; the rest of the app only
 * depends on this interface.
 */
interface AccountProvider {
    val tier: Flow<AccountTier>
    suspend fun refresh() {}
}

/** Default tier used until Firebase auth is wired (Phase 5). */
class LocalAccountProvider : AccountProvider {
    private val _tier = MutableStateFlow(AccountTier.GUEST)
    override val tier: StateFlow<AccountTier> = _tier.asStateFlow()
}