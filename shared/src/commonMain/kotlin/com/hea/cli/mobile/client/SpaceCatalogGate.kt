package com.hea.cli.mobile.client

/** Short synchronous commit/lifecycle boundary. Blocks must not reenter or suspend. */
internal expect class SpaceCatalogGate() {
    fun <T> locked(block: () -> T): T
}
