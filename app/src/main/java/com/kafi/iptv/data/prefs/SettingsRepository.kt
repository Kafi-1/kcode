package com.kafi.iptv.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Theme options; default is [DARK]. */
enum class ThemeMode { SYSTEM, LIGHT, DARK }

data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.DARK,
    val gridView: Boolean = true,
    val autoPlay: Boolean = true,
    val hardwareDecoder: Boolean = true,
    val autoReconnect: Boolean = true,
    val rememberLastChannel: Boolean = true,
    val historyLimit: Int = 100,
    val autoBackup: Boolean = false
)

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "kafi_settings")

class SettingsRepository(context: Context) {

    private val store = context.applicationContext.dataStore

    val settings: Flow<AppSettings> = store.data.map { p ->
        AppSettings(
            themeMode = ThemeMode.entries.getOrElse(p[KEY_THEME] ?: ThemeMode.DARK.ordinal) { ThemeMode.DARK },
            gridView = p[KEY_GRID] ?: true,
            autoPlay = p[KEY_AUTOPLAY] ?: true,
            hardwareDecoder = p[KEY_HW] ?: true,
            autoReconnect = p[KEY_RECONNECT] ?: true,
            rememberLastChannel = p[KEY_REMEMBER] ?: true,
            historyLimit = p[KEY_HISTORY] ?: 100,
            autoBackup = p[KEY_AUTO_BACKUP] ?: false
        )
    }

    suspend fun setThemeMode(mode: ThemeMode) = store.edit { it[KEY_THEME] = mode.ordinal }
    suspend fun setGridView(value: Boolean) = store.edit { it[KEY_GRID] = value }
    suspend fun setAutoPlay(value: Boolean) = store.edit { it[KEY_AUTOPLAY] = value }
    suspend fun setHardwareDecoder(value: Boolean) = store.edit { it[KEY_HW] = value }
    suspend fun setAutoReconnect(value: Boolean) = store.edit { it[KEY_RECONNECT] = value }
    suspend fun setRememberLastChannel(value: Boolean) = store.edit { it[KEY_REMEMBER] = value }
    suspend fun setAutoBackup(value: Boolean) = store.edit { it[KEY_AUTO_BACKUP] = value }

    private companion object {
        val KEY_THEME = intPreferencesKey("theme_mode")
        val KEY_GRID = booleanPreferencesKey("grid_view")
        val KEY_AUTOPLAY = booleanPreferencesKey("auto_play")
        val KEY_HW = booleanPreferencesKey("hardware_decoder")
        val KEY_RECONNECT = booleanPreferencesKey("auto_reconnect")
        val KEY_REMEMBER = booleanPreferencesKey("remember_last_channel")
        val KEY_HISTORY = intPreferencesKey("history_limit")
        val KEY_AUTO_BACKUP = booleanPreferencesKey("auto_backup")
    }
}
