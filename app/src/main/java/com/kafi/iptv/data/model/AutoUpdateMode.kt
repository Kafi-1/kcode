package com.kafi.iptv.data.model

/** How often a playlist should be refreshed in the background. */
enum class AutoUpdateMode {
    /** Every 5 minutes while the app is active (foreground interval). */
    MIN_5,
    /** Every 30 minutes (WorkManager periodic). */
    MIN_30,
    /** Every 24 hours (WorkManager periodic). */
    DAILY,
    /** Never auto-updates; only manual refresh. */
    MANUAL,
    /** Refresh once whenever the app is opened/resumed. */
    ON_OPEN;

    companion object {
        fun fromName(value: String?): AutoUpdateMode =
            entries.firstOrNull { it.name == value } ?: MANUAL
    }
}