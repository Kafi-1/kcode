package com.kafi.iptv.data.account

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.kafi.iptv.data.model.AccountTier
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.tasks.await

/**
 * Reads the account trust tier from `accounts/{uid}` in Firestore. The tier is
 * authoritative on the server; the client only mirrors it to enforce UI limits.
 * All network access is guarded so a placeholder Firebase config degrades to
 * the GUEST tier instead of crashing.
 */
class FirestoreAccountProvider : AccountProvider {

    private val _tier = MutableStateFlow(AccountTier.GUEST)
    override val tier: StateFlow<AccountTier> = _tier.asStateFlow()

    override suspend fun refresh() {
        val uid = runCatching { FirebaseAuth.getInstance().currentUser?.uid }.getOrNull()
        if (uid.isNullOrBlank()) {
            _tier.value = AccountTier.GUEST
            return
        }
        runCatching {
            val snap = FirebaseFirestore.getInstance()
                .collection(COLLECTION)
                .document(uid)
                .get()
                .await()
            _tier.value = AccountTier.fromName(snap.getString("tier"))
        }
    }

    /** Creates the account document on first sign-in (anonymous → GUEST, else PENDING). */
    suspend fun ensureAccount(uid: String, anonymous: Boolean) {
        runCatching {
            val ref = FirebaseFirestore.getInstance().collection(COLLECTION).document(uid)
            val snap = ref.get().await()
            if (!snap.exists()) {
                ref.set(
                    mapOf(
                        "tier" to if (anonymous) AccountTier.GUEST.name else AccountTier.PENDING.name,
                        "createdAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            }
            refresh()
        }
    }

    private companion object {
        const val COLLECTION = "accounts"
    }
}