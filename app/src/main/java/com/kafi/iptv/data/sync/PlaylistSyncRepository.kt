package com.kafi.iptv.data.sync

import com.google.firebase.auth.FirebaseAuth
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

    private fun uidOrNull(): String? =
        runCatching { FirebaseAuth.getInstance().currentUser?.uid }.getOrNull()

    /** Metadata-only playlist mirror (kept for the profile quick-backup action). */
    suspend fun backupPlaylists(): Result<Int> = runCatching {
        val uid = uidOrNull() ?: error("Not signed in")
        val col = FirebaseFirestore.getInstance()
            .collection("users").document(uid).collection("playlists")
        var count = 0
        repo.allPlaylists().forEach { p ->
            col.document(p.id.toString()).set(
                mapOf(
                    "name" to p.name,
                    "type" to p.type.name,
                    "channelCount" to p.channelCount,
                    "lastUpdated" to p.lastUpdated,
                    "autoUpdateMode" to p.autoUpdateMode.name,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            count++
        }
        count
    }

    /**
     * Full backup: every playlist header, every channel (non-secret fields) and
     * the provided test history. Returns the number of playlists written.
     */
    suspend fun backupAll(testHistory: List<TestReport> = emptyList()): Result<Int> = runCatching {
        val uid = uidOrNull() ?: error("Not signed in")
        val db = FirebaseFirestore.getInstance()
        val playlistsCol = db.collection("users").document(uid).collection("playlists")
        var count = 0
        repo.allPlaylists().forEach { p ->
            val doc = playlistsCol.document(p.id.toString())
            doc.set(
                buildMap<String, Any> {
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
            ).await()
            val channelsCol = doc.collection("channels")
            repo.getChannels(p.id).forEachIndexed { i, c ->
                channelsCol.document(i.toString()).set(
                    buildMap<String, Any> {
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
                ).await()
            }
            count++
        }
        val testsCol = db.collection("users").document(uid).collection("tests")
        testHistory.forEachIndexed { i, t ->
            testsCol.document("${t.timestamp}_$i").set(
                buildMap<String, Any> {
                    put("title", t.title)
                    put("success", t.success)
                    t.responseTimeMs?.let { put("responseTimeMs", it) }
                    put("timestamp", t.timestamp)
                    put("lines", t.lines)
                }
            ).await()
        }
        count
    }

    /**
     * Restores all backed-up playlists + channels into the local DB. Requires an
     * APPROVED account; credentials are absent by design, so restored Xtream/MAC
     * playlists will ask the user to re-enter them.
     */
    suspend fun restoreAll(): Result<Int> = runCatching {
        val uid = uidOrNull() ?: error("Not signed in")
        accountProvider.refresh()
        val tier = accountProvider.tier.first()
        if (tier != AccountTier.APPROVED) error("Approval required")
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
    }

    /** Reads one page of remote metadata, ordered by name. */
    suspend fun pullPlaylists(
        pageSize: Long = 20,
        startAfterName: String? = null
    ): Result<List<Map<String, Any?>>> = runCatching {
        val uid = uidOrNull() ?: error("Not signed in")
        var query = FirebaseFirestore.getInstance()
            .collection("users").document(uid).collection("playlists")
            .orderBy("name")
            .limit(pageSize)
        if (!startAfterName.isNullOrBlank()) query = query.startAfter(startAfterName)
        query.get().await().documents.map { it.data.orEmpty() }
    }
}