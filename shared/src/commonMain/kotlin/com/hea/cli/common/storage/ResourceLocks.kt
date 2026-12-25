package com.hea.cli.common.storage

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Locks exist only while owned/waited for. Unrelated resources never share a hash stripe. */
class ResourceLocks<K> {
    private class Entry(val mutex: Mutex = Mutex(), var users: Int = 0)
    private val guard = Mutex()
    private val entries = mutableMapOf<K, Entry>()
    suspend fun <T> withResource(key: K, block: suspend () -> T): T {
        val entry = guard.withLock { entries.getOrPut(key) { Entry() }.also { it.users++ } }
        try { return entry.mutex.withLock { block() } }
        finally { withContext(NonCancellable) { guard.withLock { if (--entry.users == 0) entries.remove(key) } } }
    }
}
