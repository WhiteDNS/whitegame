package com.whitegame.app.connection

/** What a console needs to use the shared tunnel, or why sharing is not running. */
data class ShareInfo(
    val addresses: List<String> = emptyList(),
    val port: Int = 0,
    val clients: Int = 0,
    val error: String? = null
)
