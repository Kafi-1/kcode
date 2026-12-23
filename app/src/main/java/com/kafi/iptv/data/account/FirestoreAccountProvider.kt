package com.kafi.iptv.data.account

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.ListenerRegistration
import com.kafi.iptv.data.model.AccountTier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.util.concurrent.atomic.AtomicInteger

/**
 * Reads the account trust tier from `accounts/{uid}` in Firestore. The tier is
 * authoritative on the server; the client only mirrors it to enforce UI limits.
 * All network access is guarded so a placeholder Firebase config degrades to
 * the GUEST tier instead of crashing.
 */
class FirestoreAccountProvider : AccountProvider {

    private val _tier = MutableStateFlow(AccountTier.GUEST)
    override val tier: StateFlow<AccountTier> = _tier.asStateFlow()

    private val _isAdmin = MutableStateFlow(false)
    override val isAdmin: StateFlow<Boolean> = _isAdmin.asStateFlow()

    // Verification is granted separately for the Testing Center and for the
    // Stream Finder. Requests are recorded on the account doc for the panel.
    private val _testerAccess = MutableStateFlow(false)
    val testerAccess: StateFlow<Boolean> = _testerAccess.asStateFlow()
    private val _finderAccess = MutableStateFlow(false)
    val finderAccess: StateFlow<Boolean> = _finderAccess.asStateFlow()
    private val _testerRequested = MutableStateFlow(false)
    val testerRequested: StateFlow<Boolean> = _testerRequested.asStateFlow()
    private val _finderRequested = MutableStateFlow(false)
    val finderRequested: StateFlow<Boolean> = _finderRequested.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private var registration: ListenerRegistration? = null
    private val observeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val observeGeneration = AtomicInteger(0)

    private fun applySnapshot(snap: DocumentSnapshot) {
        _tier.value = AccountTier.fromName(snap.getString("tier"))
        _testerAccess.value = snap.getBoolean("testerAccess") == true
        _finderAccess.value = snap.getBoolean("finderAccess") == true
        _testerRequested.value = snap.getTimestamp("testerRequestedAt") != null
        _finderRequested.value = snap.getTimestamp("finderRequestedAt") != null
    }

    /**
     * Real-time listener on the signed-in user's account doc. Admin approvals
     * (tier change, testerAccess/finderAccess grants) land in the UI as soon as
     * Firestore pushes them — the user does not need to leave and re-enter the
     * gated screen.
     */
    fun startObserving() {
        stopObserving()
        val generation = observeGeneration.incrementAndGet()
        observeScope.launch {
            val uid = runCatching { FirebaseAuth.getInstance().currentUser?.uid }.getOrNull()
            if (uid.isNullOrBlank()) return@launch
            val reg = runCatching {
                FirebaseFirestore.getInstance()
                    .collection(COLLECTION)
                    .document(uid)
                    .addSnapshotListener { snap, err ->
                        if (err == null && snap != null && snap.exists()) applySnapshot(snap)
                    }
            }.getOrNull() ?: return@launch
            if (observeGeneration.get() != generation) {
                runCatching { reg.remove() }
            } else {
                registration = reg
            }
        }
    }

    fun stopObserving() {
        observeGeneration.incrementAndGet()
        registration?.remove()
        registration = null
    }

    override suspend fun refresh() {
        val user = runCatching { FirebaseAuth.getInstance().currentUser }.getOrNull()
        val uid = user?.uid
        if (uid.isNullOrBlank()) {
            _tier.value = AccountTier.GUEST
            _isAdmin.value = false
            _testerAccess.value = false
            _finderAccess.value = false
            _testerRequested.value = false
            _finderRequested.value = false
            return
        }
        _isAdmin.value = checkAdmin(user)
        runCatching {
            val snap = FirebaseFirestore.getInstance()
                .collection(COLLECTION)
                .document(uid)
                .get()
                .await()
            if (snap.exists()) applySnapshot(snap)
        }.onFailure { err ->
            _lastError.value = when ((err as? FirebaseFirestoreException)?.code) {
                FirebaseFirestoreException.Code.PERMISSION_DENIED ->
                    "Cloud access denied — check Firestore rules and App Check registration"
                FirebaseFirestoreException.Code.UNAVAILABLE ->
                    "Cloud unreachable — check your internet connection"
                else -> err.message ?: "Account sync failed"
            }
        }.onSuccess { _lastError.value = null }
    }

    /** Mirrors the Firestore rule's admin check: allowlisted email or admin claims. */
    private suspend fun checkAdmin(user: com.google.firebase.auth.FirebaseUser?): Boolean {
        if (user == null) return false
        if (user.email.equals(ADMIN_EMAIL, ignoreCase = true)) return true
        return runCatching {
            val token = user.getIdToken(false).await()
            token.claims?.let { it["admin"] == true || it["role"] == "admin" } ?: false
        }.getOrDefault(false)
    }

    /**
     * Records the user's verification request on their account doc. The rules
     * only let an owner add these timestamps — the grants stay admin-only.
     * If sign-in bootstrap has not created the account doc yet, create it
     * first (owner create allows only GUEST/PENDING + profile fields) so the
     * timestamp update never fails with NOT_FOUND.
     */
    suspend fun requestAccess(finder: Boolean): Result<Unit> {
        val user = runCatching { FirebaseAuth.getInstance().currentUser }.getOrNull()
        val uid = user?.uid
        if (uid.isNullOrBlank()) {
            return Result.failure(IllegalStateException("Sign in with an email account to request verification."))
        }
        val field = if (finder) "finderRequestedAt" else "testerRequestedAt"
        return runCatching {
            val ref = FirebaseFirestore.getInstance().collection(COLLECTION).document(uid)
            if (!ref.get().await().exists()) {
                // A concurrent ensureAccount() may create the same doc between
                // our get() and set(); the loser hits a rule error, which is
                // harmless because the update below is what matters.
                runCatching {
                    ref.set(
                        mapOf(
                            "tier" to if (user.isAnonymous) AccountTier.GUEST.name else AccountTier.PENDING.name,
                            "email" to user.email,
                            "name" to user.displayName,
                            "createdAt" to FieldValue.serverTimestamp(),
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    ).await()
                }
            }
            ref.update(
                mapOf(
                    field to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            if (finder) {
                _finderRequested.value = true
            } else {
                _testerRequested.value = true
            }
        }.recoverCatching { err ->
            throw IllegalStateException(
                when ((err as? FirebaseFirestoreException)?.code) {
                    FirebaseFirestoreException.Code.PERMISSION_DENIED ->
                        "Request blocked by Firestore rules. Publish the latest rules and try again."
                    FirebaseFirestoreException.Code.NOT_FOUND ->
                        "Account profile missing. Sign out, sign in again, then retry."
                    else -> err.message ?: "Request failed. Check your connection and try again."
                }
            )
        }
    }

    /**
     * Creates the account document on first sign-in (anonymous → GUEST, else
     * PENDING) and refreshes the tier. Keyed by the Firebase uid — the local
     * offline account uid is not a Firestore identity and its writes are
     * rejected by the rules.
     */
    suspend fun ensureAccount(anonymous: Boolean, email: String?, name: String?) {
        runCatching {
            val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return@runCatching
            val ref = FirebaseFirestore.getInstance().collection(COLLECTION).document(uid)
            val snap = ref.get().await()
            if (!snap.exists()) {
                runCatching {
                    ref.set(
                        mapOf(
                            "tier" to if (anonymous) AccountTier.GUEST.name else AccountTier.PENDING.name,
                            "email" to email,
                            "name" to name,
                            "createdAt" to FieldValue.serverTimestamp(),
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    ).await()
                }.onFailure {
                    // A concurrent requestAccess() may have created the doc;
                    // only surface the error if it truly still does not exist.
                    if (!ref.get().await().exists()) throw it
                }
            } else {
                val patch = mutableMapOf<String, Any>()
                // Keep the stored profile in sync with the Firebase user, but
                // never touch tier / access flags (those are admin-only).
                if (email != null && email.length <= 254 && snap.getString("email") != email) patch["email"] = email
                if (name != null && name.length <= 60 && snap.getString("name") != name) patch["name"] = name
                if (patch.isNotEmpty()) {
                    patch["updatedAt"] = FieldValue.serverTimestamp()
                    ref.update(patch).await()
                }
            }
            refresh()
        }.onSuccess { _lastError.value = null }
            .onFailure { _lastError.value = it.message ?: "Account sync failed" }
    }

    /** Mirrors an updated display name to `accounts/{uid}` (tier is untouched). */
    suspend fun updateName(name: String?) {
        if (name.isNullOrBlank()) return
        runCatching {
            val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return@runCatching
            FirebaseFirestore.getInstance().collection(COLLECTION).document(uid)
                .update(
                    mapOf(
                        "name" to name,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
        }
    }

    private companion object {
        const val COLLECTION = "accounts"
        const val ADMIN_EMAIL = "me@kafi.dev.bd"
    }
}