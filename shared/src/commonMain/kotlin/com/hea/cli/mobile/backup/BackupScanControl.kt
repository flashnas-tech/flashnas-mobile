package com.hea.cli.mobile.backup

import com.hea.cli.protocol.common.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Independent scan switch. Only intent is persisted by the adapter; scans are never task rows. */
class BackupScanControl(private val held: () -> Boolean) {
    private val gate = Mutex()
    private var scanner: Job? = null
    private var changingProfile = false
    suspend fun start(job: Job): Boolean = gate.withLock {
        if (held() || changingProfile || scanner?.isActive == true) return@withLock false
        scanner = job
        true
    }
    suspend fun finished(job: Job) = gate.withLock { if (scanner === job) scanner = null }
    /** Serialize the switch with final task registration, never with scan/network IO. */
    suspend fun switch(persist: () -> Boolean): Outcome<Unit> = gate.withLock {
        if (!persist()) return@withLock Outcome.Failure(ProtocolFailure.Unavailable)
        if (held()) scanner?.cancel()
        Outcome.Success(Unit)
    }
    /** Fence new scans and registration while selecting a profile; never hold the gate while joining. */
    suspend fun <T> changeProfile(change: suspend () -> T): T {
        val running = gate.withLock {
            check(!changingProfile)
            changingProfile = true
            scanner.also { it?.cancel() }
        }
        try { running?.join(); return change() }
        finally { withContext(NonCancellable) { gate.withLock { changingProfile = false } } }
    }
    suspend fun <T> register(insert: suspend () -> Outcome<T>): Outcome<T> = gate.withLock {
        if (held() || changingProfile) Outcome.Failure(ProtocolFailure.Cancelled) else insert()
    }
}
