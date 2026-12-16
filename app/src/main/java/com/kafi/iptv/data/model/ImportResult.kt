package com.kafi.iptv.data.model

/** Summary of a playlist refresh/import for user feedback. */
data class ImportResult(
    val added: Int,
    val updated: Int,
    val removed: Int,
    val total: Int
)
