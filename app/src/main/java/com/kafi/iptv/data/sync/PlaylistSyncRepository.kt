package com.kafi.iptv.data.sync

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.kafi.iptv.data.account.AccountProvider
import com.kafi.iptv.data.local.entity.ChannelEntity
import com.kafi.iptv.data.model.AccountTier
import com.kafi.iptv.data.model.ContentType
import com.kafi.iptv.data.model.PlaylistType
import com.kafi.iptv.data.model.TestReport
import com.kafi.iptv.data.repository.PlaylistRepository
import com.kafi.iptv.util.StableIds
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.tasks.await

/**
 * Mirrors user data to `users/{uid}/...` in Firestore for cloud backup/restore.
 *
 * Secrets (Xtream passwords, MAC addresses) stored in the vault are **never**
 * uploaded — only non-secret channel/playlist fields and test history. The
 * local DB stays the source of truth. Restore is gated on the server-mirrored
 * account tier: only [AccountTier.APPROVED] accounts may pull data back down.
 */
class PlaylistSyncRepository(
    private val repo: PlaylistRepository,
    private val accountProvider: AccountProvider
) {

    private val _lastSyncError = MutableStateFlow<String?>(null)
    val lastSyncError: StateFlow<String?> = _lastSyncError.asStateFlow()

    private val _lastSyncAt = MutableStateFlow<Long?>(null)
    val lastSyncAt: StateFlow<Long?> = _lastSyncAt.asStateFlow()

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

    /** Full backup of playlists/channels (same as [backupAll], used by the profile action). */
    suspend fun backupPlaylists(): Result<Int> = backupAll()

    /**
     * Full backup: every playlist header, every channel (non-secret fields) and
     * the provided test history. Returns the number of playlists written.
     */
    suspend fun backupAll(testHistory: List<TestReport> = emptyList()): Result<Int> = runCatching {
        val uid = requireUid()
        val db = FirebaseFirestore.getInstance()
        val playlistsCol = db.collection("users").document(uid).collection("playlists")
        // Batched writes: auto-sync now fires on every edit, so writing each
        // channel as its own round-trip would be far too slow on large lists.
        val writes = mutableListOf<Pair<DocumentReference, Map<String, Any>>>()
        var count = 0
        repo.allPlaylists().forEach { p ->
            val doc = playlistsCol.document(p.id.toString())
            writes += doc to buildMap {
                put("name", p.name)
                put("type", p.type.name)
                p.source?.let { put("source", it) }
                p.username?.let { put("username", it) }
                p.epgUrl?.let { put("epgUrl", it) }
                put("channelCount", p.channelCount)
                put("lastUpdated", p.lastUpdated)
                put("autoUpdateMode", p.autoUpdateMode.name)
                put("isActive", p.isActive)
                put("updatedAt", FieldValue.serverTimestamp())
            }
            val channelsCol = doc.collection("channels")
            repo.getChannels(p.id).forEachIndexed { i, c ->
                writes += channelsCol.document(i.toString()) to buildMap {
                    put("name", c.name)
                    put("streamUrl", c.streamUrl)
                    c.logoUrl?.let { put("logoUrl", it) }
                    c.category?.let { put("category", it) }
                    c.tvgId?.let { put("tvgId", it) }
                    c.tvgName?.let { put("tvgName", it) }
                    c.tvgCountry?.let { put("tvgCountry", it) }
                    c.tvgLanguage?.let { put("tvgLanguage", it) }
                    c.channelNumber?.let { put("channelNumber", it) }
                    put("position", c.position)
                    c.extraAttrs?.let { put("extraAttrs", it) }
                    put("contentType", c.contentType)
                    put("stableId", c.stableId)
                }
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
            chunk.forEach { (ref, data) -> batch.set(ref, data) }
            batch.commit().await()
        }
        count
    }.also { record(it) }

    /**
     * Restores all backed-up playlists + channels into the local DB. Requires an
     * APPROVED account; credentials are absent by design, so restored Xtream/MAC
     * playlists will ask the user to re-enter them.
     */
    suspend fun restoreAll(): Result<Int> = runCatching {
        val uid = requireUid()
        accountProvider.refresh()
        val tier = accountProvider.tier.first()
        if (tier != AccountTier.APPROVED) {
            error("Approval required — current tier is ${tier.name}; approve this account in the admin panel")
        }
        val db = FirebaseFirestore.getInstance()
        val playlistsSnap = db.collection("users").document(uid).collection("playlists")
            .get().await()
        var restored = 0
        playlistsSnap.documents.forEach { doc ->
            val name = doc.getString("name") ?: return@forEach
            val type = runCatching {
                PlaylistType.valueOf(doc.getString("type") ?: PlaylistType.CUSTOM.name)
            }.getOrDefault(PlaylistType.CUSTOM)
            val newId = repo.restorePlaylist(
                name = name,
                type = type,
                source = doc.getString("source"),
                username = doc.getString("username"),
                epgUrl = doc.getString("epgUrl")
            )
            val channels = doc.reference.collection("channels").get().await().documents.mapNotNull { c ->
                val url = c.getString("streamUrl") ?: return@mapNotNull null
                val chName = c.getString("name") ?: url
                ChannelEntity(
                    playlistId = newId,
                    name = chName,
                    streamUrl = url,
                    logoUrl = c.getString("logoUrl"),
                    category = c.getString("category"),
                    tvgId = c.getString("tvgId"),
                    tvgName = c.getString("tvgName"),
                    tvgCountry = c.getString("tvgCountry"),
                    tvgLanguage = c.getString("tvgLanguage"),
                    channelNumber = c.getString("channelNumber"),
                    position = (c.getLong("position") ?: 0L).toInt(),
                    extraAttrs = c.getString("extraAttrs"),
                    contentType = c.getString("contentType") ?: ContentType.LIVE,
                    stableId = c.getString("stableId")
                        ?: StableIds.compute(c.getString("tvgId"), url, chName)
                )
            }
            repo.restoreChannels(newId, channels)
            restored++
        }
        restored
    }.also { record(it) }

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
    }

    private companion object {
        /** Firestore caps a batch at 500 writes; leave headroom. */
        const val BATCH_LIMIT = 400
    }
}