package com.hea.cli.mobile.client

internal actual class SpaceCatalogGate actual constructor() {
    private val lock = Any()
    actual fun <T> locked(block: () -> T): T = synchronized(lock, block)
}
