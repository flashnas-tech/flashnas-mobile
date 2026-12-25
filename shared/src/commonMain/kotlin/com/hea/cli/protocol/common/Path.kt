package com.hea.cli.protocol.common

/** Paths are logical service paths, never local filesystem paths or URLs. */
data class RemotePath(val value: String) {
    init { require(value.isNotBlank()) }
}
