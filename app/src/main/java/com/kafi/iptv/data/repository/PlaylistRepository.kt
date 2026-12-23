package com.kafi.iptv.data.repository

import com.kafi.iptv.data.local.dao.ChannelDao
import com.kafi.iptv.data.local.dao.PlaylistDao
import com.kafi.iptv.data.local.entity.ChannelEntity
import com.kafi.iptv.data.local.entity.PlaylistEntity
import com.kafi.iptv.data.model.AutoUpdateMode
import com.kafi.iptv.data.model.ContentType
import com.kafi.iptv.data.model.ImportResult
import com.kafi.iptv.data.model.ParsedChannel
import com.kafi.iptv.data.model.PlaylistType
import com.kafi.iptv.data.parser.IndexPlaylistParser
import com.kafi.iptv.data.parser.JsonPlaylistParser
import com.kafi.iptv.data.parser.M3uParser
import com.kafi.iptv.data.remote.HttpClientProvider
import com.kafi.iptv.data.remote.MacPortalClient
import com.kafi.iptv.data.remote.XtreamClient
import com.kafi.iptv.data.export.PlaylistExporter
import com.kafi.iptv.data.security.CredentialVault
import com.kafi.iptv.util.StableIds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Owns playlists and their channels: import (5 formats), refresh with
 * stable-id matching, editor operations, playlist management and export.
 * Provider passwords / MACs live in the [CredentialVault], never in the DB.
 */
class PlaylistRepository(
    private val playlistDao: PlaylistDao,
    private val channelDao: ChannelDao,
    private val vault: CredentialVault
) {

    // ---- Observers -------------------------------------------------------

    fun observePlaylists(): Flow<List<PlaylistEntity>> = playlistDao.observeAll()
    fun observePlaylist(id: Long): Flow<PlaylistEntity?> = playlistDao.observeById(id)
    fun observeActive(): Flow<PlaylistEntity?> = playlistDao.observeActive()
    fun observeChannels(playlistId: Long): Flow<List<ChannelEntity>> =
        channelDao.observeForPlaylist(playlistId)
    fun observeCategories(playlistId: Long): Flow<List<String>> =
        channelDao.observeCategories(playlistId)
    fun observeChannel(id: Long): Flow<ChannelEntity?> = channelDao.observeById(id)

    /** Fires whenever any channel row changes, so cloud sync can run immediately. */
    fun observeChannelChanges(): Flow<Int> = channelDao.observeTotalCount()
    fun search(query: String, playlistId: Long? = null): Flow<List<ChannelEntity>> =
        channelDao.search(query, playlistId)

    suspend fun getPlaylist(id: Long): PlaylistEntity? = playlistDao.getById(id)
    suspend fun getChannel(id: Long): ChannelEntity? = channelDao.getById(id)
    suspend fun findChannelByStableId(stableId: String, playlistId: Long? = null): ChannelEntity? {
        if (playlistId != null) {
            channelDao.getByStableIdInPlaylist(playlistId, stableId)?.let { return it }
        }
        return channelDao.getByStableId(stableId)
    }
    suspend fun getPlayableChannels(playlistId: Long): List<ChannelEntity> =
        channelDao.getPlayableForPlaylist(playlistId)

    /** Number of saved playlists (used for tier limits). */
    suspend fun playlistCount(): Int = playlistDao.count()

    /** Snapshot of all playlists (used by the auto-update worker). */
    suspend fun allPlaylists(): List<PlaylistEntity> = playlistDao.getAll()

    /** Same channel (by tvg-id or name) living in other playlists, for fallback. */
    suspend fun findAlternatives(channel: ChannelEntity): List<ChannelEntity> =
        channelDao.findAlternatives(channel.name, channel.tvgId.orEmpty(), channel.id)
            .filter { it.streamUrl != channel.streamUrl }
            .distinctBy { it.playlistId }

    /** Quick live/down probe for a single channel. */
    suspend fun isChannelLive(channel: ChannelEntity): Boolean {
        val url = resolvePlayableUrl(channel)
        return HttpClientProvider.isReachable(url, channel.userAgent, channel.referer)
    }

    /**
     * MAC portal channels keep a Stalker `cmd` until create_link resolves it at
     * play time; resolve it here too so status probes hit the real stream.
     */
    private suspend fun resolvePlayableUrl(channel: ChannelEntity): String {
        val url = channel.streamUrl
        val unresolved = url.contains("localhost", ignoreCase = true) ||
            url.startsWith("ffrt", ignoreCase = true) ||
            url.startsWith("ffmpeg", ignoreCase = true)
        if (!unresolved) return url
        val attrs = runCatching { JSONObject(channel.extraAttrs.orEmpty()) }.getOrNull() ?: return url
        val portal = attrs.optString("portal")
        val mac = attrs.optString("mac")
        val cmd = attrs.optString("cmd").ifBlank { url }
        if (portal.isBlank() || mac.isBlank()) return url
        val type = when (channel.contentType.uppercase()) {
            "VOD" -> "vod"
            "SERIES" -> "series"
            else -> "itv"
        }
        return runCatching { MacPortalClient.resolveStream(portal, mac, cmd, type) }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: url
    }

    /**
     * Probes many channels with bounded concurrency (default 20 sockets at a
     * time) and streams partial results via [onProgress] as they come in, so a
     * big playlist never blocks or floods the device all at once.
     */
    suspend fun probeStatuses(
        channels: List<ChannelEntity>,
        concurrency: Int = 20,
        onProgress: (Map<Long, Boolean>) -> Unit = {}
    ): Unit = withContext(Dispatchers.IO) {
        if (channels.isEmpty()) {
            onProgress(emptyMap())
            return@withContext
        }
        val gate = Semaphore(concurrency.coerceAtLeast(1))
        val acc = HashMap<Long, Boolean>()
        var done = 0
        coroutineScope {
            channels.map { ch ->
                async(Dispatchers.IO) {
                    val live = gate.withPermit { isChannelLive(ch) }
                    var snapshot: Map<Long, Boolean>? = null
                    synchronized(acc) {
                        acc[ch.id] = live
                        done++
                        if (done % 5 == 0 || done == channels.size) snapshot = acc.toMap()
                    }
                    snapshot?.let(onProgress)
                }
            }.awaitAll()
        }
    }

    // ---- Import (5 formats) ---------------------------------------------

    suspend fun importFromUrl(
        name: String,
        url: String,
        autoUpdateMode: AutoUpdateMode = AutoUpdateMode.MANUAL,
        onProgress: ((Int) -> Unit)? = null
    ): Long {
        val normalized = normalizeUrl(url)
        val text = HttpClientProvider.getString(normalized)
        return importFromContent(name, text, PlaylistType.URL, normalized, autoUpdateMode, onProgress)
    }

    suspend fun importFromJsonUrl(
        name: String,
        url: String,
        autoUpdateMode: AutoUpdateMode = AutoUpdateMode.MANUAL,
        onProgress: ((Int) -> Unit)? = null
    ): Long {
        val normalized = normalizeUrl(url)
        val text = HttpClientProvider.getString(normalized)
        val parsed = JsonPlaylistParser.parse(text)
        return persistNew(name, PlaylistType.JSON, normalized, null, null, autoUpdateMode, parsed, onProgress)
    }

    suspend fun importFromIndexUrl(
        name: String,
        url: String,
        autoUpdateMode: AutoUpdateMode = AutoUpdateMode.MANUAL,
        onProgress: ((Int) -> Unit)? = null
    ): Long {
        val normalized = normalizeUrl(url)
        val text = HttpClientProvider.getString(normalized)
        val parsed = IndexPlaylistParser.parse(text, normalized)
        return persistNew(name, PlaylistType.INDEX, normalized, null, null, autoUpdateMode, parsed, onProgress)
    }

    suspend fun importFromContent(
        name: String,
        content: String,
        type: PlaylistType,
        source: String?,
        autoUpdateMode: AutoUpdateMode = AutoUpdateMode.MANUAL,
        onProgress: ((Int) -> Unit)? = null
    ): Long = withContext(Dispatchers.IO) {
        val parsed = parseAuto(content, onProgress)
        persistNew(name, type, source, null, null, autoUpdateMode, parsed, onProgress)
    }

    suspend fun importFromXtream(
        name: String,
        server: String,
        username: String,
        password: String,
        includeVod: Boolean = true,
        includeSeries: Boolean = false,
        autoUpdateMode: AutoUpdateMode = AutoUpdateMode.MANUAL,
        onProgress: ((Int) -> Unit)? = null
    ): Long = withContext(Dispatchers.IO) {
        val base = server.trim()
        val masked = password
        val parsed = buildList {
            addAll(XtreamClient.fetchLiveChannels(base, username, masked))
            if (includeVod) addAll(runCatching { XtreamClient.fetchVodChannels(base, username, masked) }.getOrDefault(emptyList()))
            if (includeSeries) addAll(runCatching { XtreamClient.fetchSeriesChannels(base, username, masked) }.getOrDefault(emptyList()))
        }
        val id = persistNew(name, PlaylistType.XTREAM, base, username, masked, autoUpdateMode, parsed, onProgress)
        id
    }

    suspend fun importFromMacPortal(
        name: String,
        portal: String,
        mac: String,
        autoUpdateMode: AutoUpdateMode = AutoUpdateMode.MANUAL,
        onProgress: ((Int) -> Unit)? = null
    ): Long = withContext(Dispatchers.IO) {
        val cleanPortal = portal.trim()
        if (cleanPortal.isBlank()) error("Enter the MAC portal URL")
        val normalizedMac = MacPortalClient.normalizeMac(mac)
        if (!MAC_PATTERN.matches(normalizedMac)) {
            error("Enter a valid MAC address (e.g. 00:1A:79:AA:BB:CC)")
        }
        var reported = 0
        val report: (Int) -> Unit = { n ->
            if (n > reported) {
                reported = n
                onProgress?.invoke(n)
            }
        }
        val parsed = MacPortalClient.fetchChannels(cleanPortal, normalizedMac, onProgress = report)
        if (parsed.isEmpty()) {
            error("No channels found — check that the MAC is authorized on this portal and the URL is correct")
        }
        val id = playlistDao.insert(
            PlaylistEntity(
                name = name,
                type = PlaylistType.MAC_PORTAL,
                source = cleanPortal,
                autoUpdateMode = autoUpdateMode
            )
        )
        try {
            vault.put(macKey(id), normalizedMac)
            replaceChannels(id, parsed, report)
        } catch (t: Throwable) {
            // Never leave a half-created empty playlist behind if insertion fails.
            runCatching { channelDao.deleteForPlaylist(id) }
            runCatching { playlistDao.deleteById(id) }
            vault.remove(macKey(id))
            throw t
        }
        id
    }

    suspend fun createCustomPlaylist(name: String): Long =
        playlistDao.insert(PlaylistEntity(name = name, type = PlaylistType.CUSTOM))

    // ---- Cloud backup / restore helpers ---------------------------------

    /**
     * Recreates a playlist header from a cloud backup. Credentials (Xtream
     * password, MAC) go straight into the vault, never into the DB.
     */
    suspend fun restorePlaylist(
        name: String,
        type: PlaylistType,
        source: String?,
        username: String?,
        epgUrl: String?,
        password: String? = null,
        mac: String? = null,
        autoUpdateMode: AutoUpdateMode = AutoUpdateMode.MANUAL,
        isActive: Boolean = false
    ): Long {
        val id = playlistDao.insert(
            PlaylistEntity(
                name = name,
                type = type,
                source = source,
                username = username,
                epgUrl = epgUrl,
                autoUpdateMode = autoUpdateMode,
                isActive = isActive
            )
        )
        if (!password.isNullOrEmpty()) vault.put(passwordKey(id), password)
        if (!mac.isNullOrEmpty()) vault.put(macKey(id), mac)
        return id
    }

    // ---- Append into an existing playlist (Playlist Builder) -------------

    /** Fetches an M3U/JSON URL and appends its channels to [playlistId]. */
    suspend fun appendFromUrl(playlistId: Long, url: String): Int = withContext(Dispatchers.IO) {
        val normalized = normalizeUrl(url)
        val text = HttpClientProvider.getString(normalized)
        appendChannels(playlistId, parseAuto(text, null))
    }

    /** Logs into Xtream and appends its channels to [playlistId]. Password stays in the vault. */
    suspend fun appendFromXtream(
        playlistId: Long,
        server: String,
        username: String,
        password: String,
        includeVod: Boolean = true
    ): Int = withContext(Dispatchers.IO) {
        val base = server.trim()
        val parsed = buildList {
            addAll(XtreamClient.fetchLiveChannels(base, username, password))
            if (includeVod) {
                addAll(runCatching { XtreamClient.fetchVodChannels(base, username, password) }.getOrDefault(emptyList()))
            }
        }
        vault.put(passwordKey(playlistId), password)
        appendChannels(playlistId, parsed)
    }

    /** Reads a MAC portal and appends its channels to [playlistId]. MAC stays in the vault. */
    suspend fun appendFromMacPortal(playlistId: Long, portal: String, mac: String): Int =
        withContext(Dispatchers.IO) {
            val cleanPortal = portal.trim()
            if (cleanPortal.isBlank()) error("Enter the MAC portal URL")
            val normalizedMac = MacPortalClient.normalizeMac(mac)
            if (!MAC_PATTERN.matches(normalizedMac)) {
                error("Enter a valid MAC address (e.g. 00:1A:79:AA:BB:CC)")
            }
            val parsed = MacPortalClient.fetchChannels(cleanPortal, normalizedMac)
            if (parsed.isEmpty()) {
                error("No channels found — check that the MAC is authorized on this portal and the URL is correct")
            }
            val added = appendChannels(playlistId, parsed)
            vault.put(macKey(playlistId), normalizedMac)
            added
        }

    private suspend fun appendChannels(playlistId: Long, parsed: List<ParsedChannel>): Int {
        val start = channelDao.countForPlaylist(playlistId)
        val entities = parsed.mapIndexed { index, p -> toEntity(playlistId, p, start + index) }
        insertChunked(entities)
        playlistDao.updateCount(playlistId, channelDao.countForPlaylist(playlistId), System.currentTimeMillis())
        return entities.size
    }

    // ---- Refresh ---------------------------------------------------------

    /** Re-fetches a remote playlist and applies a diff. */
    suspend fun refresh(playlistId: Long): ImportResult = withContext(Dispatchers.IO) {
        val playlist = playlistDao.getById(playlistId)
            ?: return@withContext ImportResult(0, 0, 0, 0)
        val parsed: List<ParsedChannel> = when (playlist.type) {
            PlaylistType.URL -> parseAuto(HttpClientProvider.getString(playlist.source.orEmpty()), null)
            PlaylistType.JSON -> JsonPlaylistParser.parse(HttpClientProvider.getString(playlist.source.orEmpty()))
            PlaylistType.INDEX -> IndexPlaylistParser.parse(
                HttpClientProvider.getString(playlist.source.orEmpty()), playlist.source
            )
            PlaylistType.XTREAM -> {
                val pass = secretPassword(playlist)
                val base = playlist.source.orEmpty()
                val user = playlist.username.orEmpty()
                buildList {
                    addAll(XtreamClient.fetchLiveChannels(base, user, pass))
                    addAll(runCatching { XtreamClient.fetchVodChannels(base, user, pass) }.getOrDefault(emptyList()))
                }
            }
            PlaylistType.MAC_PORTAL -> {
                val mac = vault.get(macKey(playlistId))
                    ?: return@withContext ImportResult(0, 0, 0, channelDao.countForPlaylist(playlistId))
                MacPortalClient.fetchChannels(playlist.source.orEmpty(), mac)
            }
            else -> return@withContext ImportResult(
                0, 0, 0, channelDao.countForPlaylist(playlistId)
            )
        }
        // An empty response (portal hiccup, expired account, empty provider)
        // must never wipe the channels the user already has.
        if (parsed.isEmpty()) {
            return@withContext ImportResult(0, 0, 0, channelDao.countForPlaylist(playlistId))
        }
        applyDiff(playlistId, parsed)
    }

    private suspend fun applyDiff(playlistId: Long, parsed: List<ParsedChannel>): ImportResult {
        val existing = channelDao.getForPlaylist(playlistId).associateBy { it.stableId }
        val incoming = parsed.associateBy { StableIds.compute(it.tvgId, it.streamUrl, it.name) }

        val removedIds = (existing.keys - incoming.keys).mapNotNull { existing[it]?.id }
        if (removedIds.isNotEmpty()) channelDao.deleteByIds(removedIds)

        var position = existing.size
        val toAdd = (incoming.keys - existing.keys).map { sid ->
            toEntity(playlistId, incoming.getValue(sid), position++)
        }
        if (toAdd.isNotEmpty()) insertChunked(toAdd)

        var updated = 0
        for (sid in incoming.keys.intersect(existing.keys)) {
            val old = existing.getValue(sid)
            val new = incoming.getValue(sid)
            val extras = new.extraAttrs - "contentType"
            val extra = if (extras.isEmpty()) null else JSONObject(extras).toString()
            val merged = old.copy(
                name = new.name,
                streamUrl = new.streamUrl,
                logoUrl = new.logoUrl ?: old.logoUrl,
                category = new.category ?: old.category,
                tvgId = new.tvgId ?: old.tvgId,
                tvgName = new.tvgName ?: old.tvgName,
                tvgCountry = new.tvgCountry ?: old.tvgCountry,
                tvgLanguage = new.tvgLanguage ?: old.tvgLanguage,
                channelNumber = new.channelNumber ?: old.channelNumber,
                userAgent = new.userAgent ?: old.userAgent,
                referer = new.referer ?: old.referer,
                extraAttrs = extra ?: old.extraAttrs,
                contentType = new.extraAttrs["contentType"] ?: old.contentType
            )
            if (merged != old) {
                channelDao.update(merged)
                updated++
            }
        }

        val total = channelDao.countForPlaylist(playlistId)
        playlistDao.updateCount(playlistId, total, System.currentTimeMillis())
        return ImportResult(added = toAdd.size, updated = updated, removed = removedIds.size, total = total)
    }

    // ---- persistence helpers --------------------------------------------

    private suspend fun persistNew(
        name: String,
        type: PlaylistType,
        source: String?,
        username: String?,
        password: String?,
        autoUpdateMode: AutoUpdateMode,
        parsed: List<ParsedChannel>,
        onProgress: ((Int) -> Unit)?
    ): Long {
        val id = playlistDao.insert(
            PlaylistEntity(
                name = name,
                type = type,
                source = source,
                username = username,
                autoUpdateMode = autoUpdateMode
            )
        )
        if (!password.isNullOrEmpty()) vault.put(passwordKey(id), password)
        replaceChannels(id, parsed, onProgress)
        return id
    }

    private suspend fun replaceChannels(
        playlistId: Long,
        parsed: List<ParsedChannel>,
        onProgress: ((Int) -> Unit)?
    ) {
        channelDao.deleteForPlaylist(playlistId)
        val entities = parsed.mapIndexed { index, p -> toEntity(playlistId, p, index) }
        insertChunked(entities, onProgress)
        playlistDao.updateCount(playlistId, entities.size, System.currentTimeMillis())
    }

    private suspend fun insertChunked(
        entities: List<ChannelEntity>,
        onProgress: ((Int) -> Unit)? = null
    ) {
        var done = 0
        entities.chunked(500).forEach { chunk ->
            channelDao.insertAll(chunk)
            done += chunk.size
            onProgress?.invoke(done)
        }
    }

    // ---- Editor operations ----------------------------------------------

    suspend fun updateChannel(channel: ChannelEntity) = channelDao.update(channel)
    suspend fun deleteChannel(channel: ChannelEntity) = channelDao.delete(channel)
    suspend fun deleteChannels(ids: List<Long>) = channelDao.deleteByIds(ids)
    suspend fun setCategory(ids: List<Long>, category: String) =
        channelDao.setCategoryForIds(ids, category)
    suspend fun setHidden(ids: List<Long>, hidden: Boolean) =
        channelDao.setHiddenForIds(ids, hidden)
    suspend fun setEnabled(ids: List<Long>, enabled: Boolean) =
        channelDao.setEnabledForIds(ids, enabled)

    suspend fun addChannel(
        playlistId: Long,
        name: String,
        streamUrl: String,
        logoUrl: String?,
        category: String?,
        tvgId: String?,
        tvgName: String?
    ): Long {
        val entity = ChannelEntity(
            playlistId = playlistId,
            name = name,
            streamUrl = streamUrl,
            logoUrl = logoUrl,
            category = category,
            tvgId = tvgId,
            tvgName = tvgName,
            stableId = StableIds.compute(tvgId, streamUrl, name)
        )
        val id = channelDao.insert(entity)
        playlistDao.updateCount(playlistId, channelDao.countForPlaylist(playlistId), System.currentTimeMillis())
        return id
    }

    suspend fun duplicateChannel(channel: ChannelEntity): Long {
        val copy = channel.copy(
            id = 0,
            name = channel.name + " (copy)",
            stableId = "copy:${java.util.UUID.randomUUID()}"
        )
        val id = channelDao.insert(copy)
        playlistDao.updateCount(
            channel.playlistId,
            channelDao.countForPlaylist(channel.playlistId),
            System.currentTimeMillis()
        )
        return id
    }

    /** Copies channels (by id) into another playlist, e.g. a custom one. */
    suspend fun copyChannelsInto(targetPlaylistId: Long, channelIds: List<Long>) {
        val source = channelDao.getByIds(channelIds)
        val copies = source.map { it.copy(id = 0, playlistId = targetPlaylistId) }
        insertChunked(copies)
        playlistDao.updateCount(
            targetPlaylistId,
            channelDao.countForPlaylist(targetPlaylistId),
            System.currentTimeMillis()
        )
    }

    // ---- Playlist lifecycle / management --------------------------------

    suspend fun deletePlaylist(id: Long) {
        playlistDao.deleteById(id)
        vault.remove(passwordKey(id))
        vault.remove(macKey(id))
    }

    suspend fun setPlaylistEnabled(id: Long, enabled: Boolean) =
        playlistDao.setEnabled(id, enabled)

    suspend fun renamePlaylist(playlist: PlaylistEntity, name: String) =
        playlistDao.update(playlist.copy(name = name))

    suspend fun setAutoUpdateMode(id: Long, mode: AutoUpdateMode) {
        val p = playlistDao.getById(id) ?: return
        playlistDao.update(p.copy(autoUpdateMode = mode))
    }

    suspend fun setActive(id: Long) = playlistDao.setActive(id)

    /** Updates editable playlist metadata (name, source, username) and secret. */
    suspend fun updatePlaylist(
        playlist: PlaylistEntity,
        name: String,
        source: String?,
        username: String?,
        password: String?,
        mac: String? = null
    ) {
        playlistDao.update(
            playlist.copy(name = name, source = source, username = username, password = null)
        )
        if (!password.isNullOrEmpty()) vault.put(passwordKey(playlist.id), password)
        if (!mac.isNullOrEmpty()) vault.put(macKey(playlist.id), MacPortalClient.normalizeMac(mac))
    }

    /** Moves any legacy plaintext passwords into the vault (one-time). */
    suspend fun migrateLegacySecretsIfNeeded() = withContext(Dispatchers.IO) {
        for (p in playlistDao.getAll()) {
            if (!p.password.isNullOrEmpty()) {
                vault.put(passwordKey(p.id), p.password)
                playlistDao.update(p.copy(password = null))
            }
        }
    }

    /** Writes provider secrets from a cloud backup into the vault (blank values are skipped). */
    fun putSecrets(id: Long, password: String?, mac: String?) {
        if (!password.isNullOrEmpty()) vault.put(passwordKey(id), password)
        if (!mac.isNullOrEmpty()) vault.put(macKey(id), MacPortalClient.normalizeMac(mac))
    }

    /** Vault-backed accessors for the testers (never log these values). */
    suspend fun passwordFor(playlist: PlaylistEntity): String = secretPassword(playlist)
    fun macFor(playlistId: Long): String? = vault.get(macKey(playlistId))

    // ---- Export ----------------------------------------------------------

    suspend fun exportM3u(playlistId: Long): String =
        PlaylistExporter.toM3u(channelDao.getForPlaylist(playlistId))

    suspend fun exportJson(playlistId: Long): String =
        PlaylistExporter.toJson(channelDao.getForPlaylist(playlistId))

    suspend fun exportSelectedM3u(ids: List<Long>): String =
        PlaylistExporter.toM3u(channelDao.getByIds(ids))

    // ---- Helpers ---------------------------------------------------------

    private fun passwordKey(id: Long) = "playlist:$id:password"
    private fun macKey(id: Long) = "playlist:$id:mac"

    private fun secretPassword(playlist: PlaylistEntity): String =
        vault.get(passwordKey(playlist.id)) ?: playlist.password.orEmpty()

    private fun normalizeUrl(url: String): String {
        val s = url.trim()
        return if (s.startsWith("http://", true) || s.startsWith("https://", true)) s
        else "http://$s"
    }

    private fun parseAuto(content: String, onProgress: ((Int) -> Unit)?): List<ParsedChannel> {
        if (M3uParser.isProbablyM3u(content)) {
            return M3uParser.parse(content, onProgress)
        }
        // Not obviously M3U: try JSON first, but if it yields nothing (e.g. an M3U
        // that begins with comment lines before #EXTINF), fall back to the M3U
        // parser instead of returning an empty playlist.
        val json = runCatching { JsonPlaylistParser.parse(content) }.getOrDefault(emptyList())
        return if (json.isNotEmpty()) json else M3uParser.parse(content, onProgress)
    }

    private fun toEntity(playlistId: Long, p: ParsedChannel, position: Int): ChannelEntity {
        val contentType = p.extraAttrs["contentType"] ?: ContentType.LIVE
        val extras = p.extraAttrs - "contentType"
        val extra = if (extras.isEmpty()) null else JSONObject(extras).toString()
        return ChannelEntity(
            playlistId = playlistId,
            name = p.name,
            streamUrl = p.streamUrl,
            logoUrl = p.logoUrl,
            category = p.category,
            tvgId = p.tvgId,
            tvgName = p.tvgName,
            tvgCountry = p.tvgCountry,
            tvgLanguage = p.tvgLanguage,
            channelNumber = p.channelNumber,
            userAgent = p.userAgent,
            referer = p.referer,
            position = position,
            extraAttrs = extra,
            stableId = StableIds.compute(p.tvgId, p.streamUrl, p.name),
            contentType = contentType
        )
    }

    private companion object {
        val MAC_PATTERN = Regex("^([0-9A-F]{2}:){5}[0-9A-F]{2}$")
    }
}