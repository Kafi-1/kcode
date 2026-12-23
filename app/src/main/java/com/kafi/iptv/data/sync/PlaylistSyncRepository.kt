package com.kafi.iptv.data.sync

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.SetOptions
import com.kafi.iptv.data.account.AccountProvider
import com.kafi.iptv.data.model.AccountTier
import com.kafi.iptv.data.model.AutoUpdateMode
import com.kafi.iptv.data.model.PlaylistType
import com.kafi.iptv.data.model.TestReport
import com.kafi.iptv.data.repository.PlaylistRepository
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.tasks.await

/**
 * Mirrors user data to `users/{uid}/...` in Firestore for cloud backup/restore.
 *
 * Only playlist headers are stored in the cloud — never channels:
 *  * XTREAM     → name, source (server URL), username, password
 *  * MAC_PORTAL → name, source (portal), mac
 *  * URL / JSON / M3U → name, source (playlist URL)
 * plus small header metadata (epgUrl, channelCount, autoUpdateMode, isActive).
 * Channels are re-fetched from the source after a restore. Legacy per-channel
 * docs from older builds are deleted on sync. The local DB stays the source of
 * truth.
 *
 * SECURITY NOTE: credentials (Xtream password, portal MAC) are stored in plain
 * text in Firestore under users/{uid}/playlists. Firestore rules restrict reads
 * to the owner and admins only; treat the Firebase project as a trusted backend
 * (strong admin accounts, App Check once all clients are registered).
 *
 * Tier gating: only [AccountTier.APPROVED] accounts may back up or restore.
 * Unapproved accounts keep working locally; sync returns a clear error instead
 * of silently writing.
 */
class PlaylistSyncRepository(
    private val repo: PlaylistRepository,
    private val accountProvider: AccountProvider
) {

    private val _lastSyncError = MutableStateFlow<String?>(null)
    val lastSyncError: StateFlow<String?> = _lastSyncError.asStateFlow()

    private val _lastSyncAt = MutableStateFlow<Long?>(null)
    val lastSyncAt: StateFlow<Long?> = _lastSyncAt.asStateFlow()

    /** Accounts whose legacy per-channel cloud docs were already cleaned this session. */
    private val cleanedUids = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /**
     * Cloud writes are keyed by the Firebase uid. The local-first sign-in uid is
     * a different value, so a missing Firebase session must surface as an error
     * instead of silently writing nowhere.
     */
    private fun requireUid(): String {
        val uid = runCatching { FirebaseAuth.getInstance().currentUser?.uid }
            .getOrElse { throw IllegalStateException("Firebase isn't configured on this build: ${it.message}") }
        return uid ?: throw IllegalStateException(
            "Cloud session missing — sign out and sign in again so Firebase can create one"
        )
    }

    private fun <T> record(result: Result<T>): Result<T> {
        val error = result.exceptionOrNull()?.message
        _lastSyncError.value = error
        if (error == null) _lastSyncAt.value = System.currentTimeMillis()
        return result
    }

    private suspend fun cloudAllowed(tier: AccountTier): Boolean =
        tier == AccountTier.APPROVED || accountProvider.isAdmin.first()

    /** Turns terse Firestore codes into actionable messages for the UI. */
    private fun Throwable.cloudMessage(): IllegalStateException {
        val message = when ((this as? FirebaseFirestoreException)?.code) {
            FirebaseFirestoreException.Code.PERMISSION_DENIED ->
                "Cloud permission denied — account must be APPROVED and App Check must allow this build"
            FirebaseFirestoreException.Code.UNAVAILABLE ->
                "Cloud unreachable — check your internet connection and retry"
            FirebaseFirestoreException.Code.DEADLINE_EXCEEDED ->
                "Cloud request timed out — retry"
            FirebaseFirestoreException.Code.RESOURCE_EXHAUSTED ->
                "Cloud quota exceeded — wait a moment and retry"
            else -> message ?: "Cloud sync failed"
        }
        return IllegalStateException(message)
    }

    /** Surfaces a clear "waiting for approval" state while auto-sync is skipped. */
    fun noteApprovalRequired(tier: AccountTier) {
        _lastSyncError.value =
            "Approval required — current tier is ${tier.name}; cloud sync unlocks after admin approval"
    }

    /** Full backup of playlists (same as [backupAll], used by the profile action). */
    suspend fun backupPlaylists(): Result<Int> = backupAll()

    /**
     * Full backup: every playlist header (credentials included) plus the
     * provided test history. Returns the number of playlists written.
     */
    suspend fun backupAll(testHistory: List<TestReport> = emptyList()): Result<Int> = runCatching {
        val uid = requireUid()
        // Auto-sync fires on every edit, so only hit the network for the tier
        // when the cached tier is not already allowed.
        var tier = accountProvider.tier.first()
        if (!cloudAllowed(tier)) {
            accountProvider.refresh()
            tier = accountProvider.tier.first()
        }
        if (!cloudAllowed(tier)) {
            error("Approval required — current tier is ${tier.name}; backup unlocks after admin approval")
        }
        val db = FirebaseFirestore.getInstance()
        val playlistsCol = db.collection("users").document(uid).collection("playlists")
        val playlists = repo.allPlaylists()
        // Batched writes: auto-sync now fires on every edit, so writing each
        // playlist as its own round-trip would be far too slow on large lists.
        val writes = mutableListOf<Pair<DocumentReference, Map<String, Any>>>()
        var count = 0
        playlists.forEach { p ->
            val doc = playlistsCol.document(p.id.toString())
            writes += doc to buildMap {
                put("name", p.name)
                put("type", p.type.name)
                p.source?.let { put("source", it) }
                p.username?.let { put("username", it) }
                // Credentials live in the vault, not in the Room DB. Read them
                // regardless of playlist type: Playlist Builder (CUSTOM)
                // playlists also keep Xtream passwords / portal MACs there.
                val password = runCatching { repo.passwordFor(p) }.getOrNull()
                if (!password.isNullOrEmpty()) put("password", password)
                val mac = runCatching { repo.macFor(p.id) }.getOrNull()
                if (!mac.isNullOrEmpty()) put("mac", mac)
                p.epgUrl?.let { put("epgUrl", it) }
                put("channelCount", p.channelCount)
                put("lastUpdated", p.lastUpdated)
                put("autoUpdateMode", p.autoUpdateMode.name)
                put("isActive", p.isActive)
                put("updatedAt", FieldValue.serverTimestamp())
            }
            count++
        }
        val testsCol = db.collection("users").document(uid).collection("tests")
        testHistory.forEachIndexed { i, t ->
            writes += testsCol.document("${t.timestamp}_$i") to buildMap {
                put("title", t.title)
                put("success", t.success)
                t.responseTimeMs?.let { put("responseTimeMs", it) }
                put("timestamp", t.timestamp)
                put("lines", t.lines)
            }
        }
        writes.chunked(BATCH_LIMIT).forEach { chunk ->
            val batch = db.batch()
            chunk.forEach { (ref, data) -> batch.set(ref, data, SetOptions.merge()) }
            batch.commit().await()
        }
        // Older builds mirrored every channel (with its stream URL) under
        // playlists/{id}/channels — remove those once per app session, in
        // parallel across playlists so a backup costs one round-trip instead of
        // one sequential read per playlist.
        if (playlists.isNotEmpty() && cleanedUids.add(uid)) {
            val cleanupOk = runCatching {
                coroutineScope {
                    playlists.map { p ->
                        async {
                            val channelsCol = playlistsCol.document(p.id.toString())
                                .collection("channels")
                            while (true) {
                                val docs = channelsCol.limit(CLEANUP_LIMIT)
                                    .get().await().documents
                                if (docs.isEmpty()) break
                                docs.chunked(BATCH_LIMIT).forEach { chunk ->
                                    val batch = db.batch()
                                    chunk.forEach { batch.delete(it.reference) }
                                    batch.commit().await()
                                }
                                if (docs.size < CLEANUP_LIMIT) break
                            }
                        }
                    }.awaitAll()
                }
            }.isSuccess
            if (!cleanupOk) cleanedUids.remove(uid)
        }
        count
    }.recoverCatching { throw it.cloudMessage() }.also { record(it) }

    /**
     * Restores all backed-up playlists into the local DB. Requires an APPROVED
     * account. Channels aren't stored in the cloud, so remote playlists are
     * re-fetched from their source right after restoring the header.
     */
    suspend fun restoreAll(): Result<Int> = runCatching {
        val uid = requireUid()
        var tier = accountProvider.tier.first()
        if (!cloudAllowed(tier)) {
            accountProvider.refresh()
            tier = accountProvider.tier.first()
        }
        if (!cloudAllowed(tier)) {
            error("Approval required — current tier is ${tier.name}; approve this account in the admin panel")
        }
        val db = FirebaseFirestore.getInstance()
        val playlistsSnap = db.collection("users").document(uid).collection("playlists")
            .get().await()
        // Conflict handling: a playlist with the same name+type already on the
        // device is reused instead of duplicated; a remote-only entry is created.
        val localByKey = repo.allPlaylists().associateBy { it.type to it.name }.toMutableMap()
        var restored = 0
        var failed = 0
        val failures = mutableListOf<String>()
        val toRefresh = mutableListOf<Long>()
        playlistsSnap.documents.forEach { doc ->
            val name = doc.getString("name") ?: return@forEach
            val type = runCatching {
                PlaylistType.valueOf(doc.getString("type") ?: PlaylistType.CUSTOM.name)
            }.getOrDefault(PlaylistType.CUSTOM)
            val autoUpdateMode = runCatching {
                AutoUpdateMode.valueOf(doc.getString("autoUpdateMode") ?: AutoUpdateMode.MANUAL.name)
            }.getOrDefault(AutoUpdateMode.MANUAL)
            runCatching {
                val existing = localByKey[type to name]
                val id = if (existing != null) {
                    // Reused local entry: still pull the cloud credentials into
                    // the vault so a restored MAC/password fills a missing one.
                    repo.putSecrets(
                        existing.id,
                        doc.getString("password"),
                        doc.getString("mac")
                    )
                    existing.id
                } else {
                    val newId = repo.restorePlaylist(
                        name = name,
                        type = type,
                        source = doc.getString("source"),
                        username = doc.getString("username"),
                        epgUrl = doc.getString("epgUrl"),
                        password = doc.getString("password"),
                        mac = doc.getString("mac"),
                        autoUpdateMode = autoUpdateMode,
                        isActive = doc.getBoolean("isActive") ?: false
                    )
                    repo.getPlaylist(newId)?.let { localByKey[type to name] = it }
                    newId
                }
                if (type.isRemote) toRefresh += id
                restored++
            }.onFailure {
                failed++
                failures += name
            }
        }
        // Re-fetch channels for remote sources in parallel (bounded) instead of
        // one playlist at a time; a network failure keeps the restored header.
        if (toRefresh.isNotEmpty()) {
            val gate = Semaphore(3)
            coroutineScope {
                toRefresh.map { id ->
                    async {
                        gate.withPermit { runCatching { repo.refresh(id) } }
                    }
                }.awaitAll()
            }
        }
        if (failed > 0) {
            error("Restored $restored playlist(s); $failed failed (${failures.joinToString().take(120)})")
        }
        restored
    }.recoverCatching { throw it.cloudMessage() }.also { record(it) }

    /** Reads one page of remote metadata, ordered by name. */
    suspend fun pullPlaylists(
        pageSize: Long = 20,
        startAfterName: String? = null
    ): Result<List<Map<String, Any?>>> = runCatching {
        val uid = requireUid()
        var query = FirebaseFirestore.getInstance()
            .collection("users").document(uid).collection("playlists")
            .orderBy("name")
            .limit(pageSize)
        if (!startAfterName.isNullOrBlank()) query = query.startAfter(startAfterName)
        query.get().await().documents.map { it.data.orEmpty() }
    }.recoverCatching { throw it.cloudMessage() }

    private companion object {
        /** Firestore caps a batch at 500 writes; leave headroom. */
        const val BATCH_LIMIT = 400

        /** Legacy channel docs removed per sync pass. */
        const val CLEANUP_LIMIT = 400L
    }
}
