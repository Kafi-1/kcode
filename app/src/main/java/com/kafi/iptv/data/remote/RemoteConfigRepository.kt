package com.kafi.iptv.data.remote

import android.content.Context
import androidx.core.content.pm.PackageInfoCompat
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.tasks.await

/** Remote app-control document written by the admin panel (`meta/app_config`). */
data class AppConfig(
    val latestVersionCode: Long = 0L,
    val latestVersionName: String = "",
    val minVersionCode: Long = 0L,
    val updateUrl: String = "",
    val forceUpdate: Boolean = false,
    val message: String = ""
)

/** Whether the app may be used, or must be updated first. */
sealed interface AppGate {
    object Loading : AppGate
    object Open : AppGate
    data class Blocked(
        val message: String,
        val updateUrl: String,
        val requiredVersionName: String = ""
    ) : AppGate
}

/**
 * Reads the admin-controlled app config and compares it with the installed
 * version. The last fetched config is cached so a force update applies on the
 * very next launch, before the network answers. Failures keep the current gate
 * so an offline user is never locked out.
 */
class RemoteConfigRepository(private val context: Context) {

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // Must be initialized before `_state`: cachedGate()/evaluate() reads them.
    val installedVersionCode: Long = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        PackageInfoCompat.getLongVersionCode(info)
    }.getOrDefault(0L)

    val installedVersionName: String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    }.getOrDefault("")

    private val _state = MutableStateFlow<AppGate>(cachedGate())
    val state: StateFlow<AppGate> = _state.asStateFlow()

    suspend fun refresh() {
        val config = runCatching { fetch() }.getOrNull() ?: return
        cache(config)
        _state.value = evaluate(config)
    }

    private suspend fun fetch(): AppConfig {
        val snap = FirebaseFirestore.getInstance()
            .collection("meta")
            .document(DOC)
            .get()
            .await()
        if (!snap.exists()) return AppConfig()
        return AppConfig(
            latestVersionCode = snap.getLong("latestVersionCode") ?: 0L,
            latestVersionName = snap.getString("latestVersionName").orEmpty(),
            minVersionCode = snap.getLong("minVersionCode") ?: 0L,
            updateUrl = snap.getString("updateUrl").orEmpty(),
            forceUpdate = snap.getBoolean("forceUpdate") == true,
            message = snap.getString("message").orEmpty()
        )
    }

    private fun evaluate(config: AppConfig): AppGate {
        // Publishing a new latestVersionCode from the admin panel blocks every
        // older build: the app stays on the update screen until it is updated.
        // minVersionCode stays as an additional hard floor.
        val belowMin = config.minVersionCode > 0L && installedVersionCode < config.minVersionCode
        val belowLatest = config.latestVersionCode > 0L && installedVersionCode < config.latestVersionCode
        val outdated = belowMin || belowLatest
        return if (outdated) {
            val required = config.latestVersionName.takeIf { it.isNotBlank() }
            AppGate.Blocked(
                config.message.takeIf { it.isNotBlank() } ?: DEFAULT_MESSAGE,
                config.updateUrl,
                required.orEmpty()
            )
        } else {
            AppGate.Open
        }
    }

    /** True when the last cached config already forces an update (cold-start gate). */
    fun isBlockedNow(): Boolean = _state.value is AppGate.Blocked

    private fun cachedGate(): AppGate {
        val cached = AppConfig(
            latestVersionCode = prefs.getLong(KEY_LATEST_CODE, 0L),
            latestVersionName = prefs.getString(KEY_LATEST_NAME, null).orEmpty(),
            minVersionCode = prefs.getLong(KEY_MIN_CODE, 0L),
            updateUrl = prefs.getString(KEY_UPDATE_URL, null).orEmpty(),
            forceUpdate = prefs.getBoolean(KEY_FORCE, false),
            message = prefs.getString(KEY_MESSAGE, null).orEmpty()
        )
        return evaluate(cached)
    }

    private fun cache(config: AppConfig) {
        prefs.edit()
            .putLong(KEY_LATEST_CODE, config.latestVersionCode)
            .putString(KEY_LATEST_NAME, config.latestVersionName)
            .putLong(KEY_MIN_CODE, config.minVersionCode)
            .putString(KEY_UPDATE_URL, config.updateUrl)
            .putBoolean(KEY_FORCE, config.forceUpdate)
            .putString(KEY_MESSAGE, config.message)
            .apply()
    }

    private companion object {
        const val PREFS = "remote_app_config"
        const val DOC = "app_config"
        const val KEY_LATEST_CODE = "latestVersionCode"
        const val KEY_LATEST_NAME = "latestVersionName"
        const val KEY_MIN_CODE = "minVersionCode"
        const val KEY_UPDATE_URL = "updateUrl"
        const val KEY_FORCE = "forceUpdate"
        const val KEY_MESSAGE = "message"
        const val DEFAULT_MESSAGE = "This version is no longer supported. Please update to continue."
    }
}