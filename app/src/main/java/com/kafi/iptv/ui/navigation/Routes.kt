package com.kafi.iptv.ui.navigation

import android.net.Uri

/** Central place for navigation routes and argument keys. */
object Routes {
    // Bottom-navigation tabs
    const val HOME = "home"
    const val TESTING = "testing"
    const val EDITOR_HOME = "editor_home"
    const val BUILDER = "builder"
    const val SETTINGS = "settings"

    // Secondary destinations
    const val ADD_PLAYLIST = "add_playlist"
    const val SEARCH = "search"
    const val FAVORITES = "favorites"
    const val FINDER = "stream_finder"
    const val PROFILE = "profile"
    const val TEST_HISTORY = "test_history"

    const val ARG_PLAYLIST_ID = "playlistId"
    const val ARG_CHANNEL_ID = "channelId"
    const val ARG_TESTER_KIND = "kind"
    const val ARG_URL = "url"

    const val DIRECT_TESTER = "direct_tester?$ARG_URL={$ARG_URL}"

    const val TESTER = "tester/{$ARG_TESTER_KIND}"

    const val PLAYLIST_DETAIL = "playlist_detail/{$ARG_PLAYLIST_ID}"
    const val CHANNEL_STATUS = "channel_status/{$ARG_PLAYLIST_ID}"
    const val EDITOR = "editor/{$ARG_PLAYLIST_ID}"
    const val BUILDER_DETAIL = "builder_detail/{$ARG_PLAYLIST_ID}"
    const val CHANNEL_DETAIL = "channel_detail/{$ARG_CHANNEL_ID}"
    const val PLAYER = "player/{$ARG_CHANNEL_ID}?$ARG_PLAYLIST_ID={$ARG_PLAYLIST_ID}"

    fun tester(kind: String) = "tester/$kind"
    fun directTester(url: String? = null) =
        "direct_tester?$ARG_URL=${Uri.encode(url.orEmpty())}"
    fun playlistDetail(id: Long) = "playlist_detail/$id"
    fun channelStatus(id: Long) = "channel_status/$id"
    fun editor(id: Long) = "editor/$id"
    fun builderDetail(id: Long) = "builder_detail/$id"
    fun channelDetail(id: Long) = "channel_detail/$id"
    fun player(channelId: Long, playlistId: Long? = null) =
        "player/$channelId?$ARG_PLAYLIST_ID=${playlistId ?: -1L}"

    val topLevelRoutes = setOf(HOME, TESTING, EDITOR_HOME, BUILDER, SETTINGS)
}