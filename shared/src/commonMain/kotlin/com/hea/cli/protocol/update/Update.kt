package com.hea.cli.protocol.update

data class AvailableUpdate(
    val version: String,
    val downloadId: String,
    val sizeBytes: Long? = null,
    val releaseNotes: String? = null,
    val mandatory: Boolean = false,
)
