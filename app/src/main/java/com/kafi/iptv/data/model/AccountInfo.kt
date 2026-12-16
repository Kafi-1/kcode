package com.kafi.iptv.data.model

/**
 * Provider-agnostic account summary used by the Expiry / Account Information
 * tester. Only values actually returned by the provider are populated; unknown
 * fields stay null rather than being invented.
 */
data class AccountInfo(
    /** "Xtream Codes" or "MAC Portal". */
    val provider: String,
    /** Active / Expired / Disabled / Trial / Unknown. */
    val status: String? = null,
    val isTrial: Boolean = false,
    val accountId: String? = null,
    val createdAtEpochSec: Long? = null,
    val expiresAtEpochSec: Long? = null,
    val maxConnections: Int? = null,
    val activeConnections: Int? = null,
    val allowedFormats: List<String> = emptyList(),
    val timezone: String? = null,
    /** Extra non-sensitive metadata returned by the provider. */
    val extra: Map<String, String> = emptyMap()
) {
    /** Days until expiry, or null when unknown. Never negative. */
    val remainingDays: Long?
        get() = expiresAtEpochSec?.let { exp ->
            if (exp <= 0) null
            else ((exp - System.currentTimeMillis() / 1000).coerceAtLeast(0)) / 86_400
        }

    /** True when the provider reports no expiry (null/zero). */
    val isUnlimited: Boolean
        get() = expiresAtEpochSec == null || expiresAtEpochSec <= 0
}