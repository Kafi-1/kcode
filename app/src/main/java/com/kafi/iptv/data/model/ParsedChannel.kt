package com.kafi.iptv.data.model

/** A channel as produced by a parser/importer, before it is persisted. */
data class ParsedChannel(
    val name: String,
    val streamUrl: String,
    val logoUrl: String? = null,
    val category: String? = null,
    val tvgId: String? = null,
    val tvgName: String? = null,
    val tvgCountry: String? = null,
    val tvgLanguage: String? = null,
    val channelNumber: String? = null,
    val userAgent: String? = null,
    val referer: String? = null,
    val extraAttrs: Map<String, String> = emptyMap()
)
