package com.kafi.iptv.data.model

/** Structured result of a single tester run, shown and copied by the user. */
data class TestReport(
    val title: String,
    val success: Boolean,
    val responseTimeMs: Long? = null,
    val lines: List<String> = emptyList(),
    val timestamp: Long = System.currentTimeMillis()
) {
    fun toClipboardText(): String = buildString {
        append(title).append('\n')
        append(if (success) "RESULT: SUCCESS" else "RESULT: FAILED").append('\n')
        responseTimeMs?.let { append("Time: ").append(it).append(" ms\n") }
        lines.forEach { append(it).append('\n') }
    }
}