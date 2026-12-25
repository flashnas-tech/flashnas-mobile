@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hea.cli.mobile.client

import platform.Foundation.NSLock

internal actual class SpaceCatalogGate actual constructor() {
    private val lock = NSLock()
    actual fun <T> locked(block: () -> T): T {
        lock.lock()
        try { return block() } finally { lock.unlock() }
    }
}
