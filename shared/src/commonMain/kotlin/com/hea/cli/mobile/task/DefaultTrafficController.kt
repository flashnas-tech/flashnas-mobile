package com.hea.cli.mobile.task

import com.hea.cli.protocol.common.TransferLimits
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.TimeSource

/** Paces bounded chunks before IO; the job byte budget counts transmitted bytes including retries. */
class DefaultTrafficController : TrafficController {
    private data class Budget(var limits: TransferLimits, var nextAt: Long = 0, var granted: Long = 0)
    private val mutex = Mutex()
    private val epoch = TimeSource.Monotonic.markNow()
    private val budgets = mutableMapOf<TaskRef, Budget>()
    override suspend fun acquire(task: TaskRef, requestedBytes: Long, limits: TransferLimits): TrafficGrant {
        require(requestedBytes in 1..1024 * 1024)
        val reservation = mutex.withLock {
            val budget = budgets.getOrPut(task) { Budget(limits) }
            val available = budget.limits.maxBytesPerJob?.let { (it - budget.granted).coerceAtLeast(0) } ?: requestedBytes
            val bytes = minOf(requestedBytes, available)
            if (bytes == 0L) return@withLock 0L to 0L
            val now = epoch.elapsedNow().inWholeMilliseconds
            val wait = (budget.nextAt - now).coerceAtLeast(0)
            val duration = budget.limits.maxBytesPerSecond?.let { ((bytes.toDouble() * 1000) / it).toLong().coerceAtLeast(1) } ?: 0
            budget.nextAt = maxOf(now, budget.nextAt) + duration
            budget.granted += bytes
            bytes to wait
        }
        if (reservation.second > 0) delay(reservation.second)
        return TrafficGrant(reservation.first, reservation.second > 0)
    }
    override suspend fun update(task: TaskRef, limits: TransferLimits) { mutex.withLock { budgets.getOrPut(task) { Budget(limits) }.limits = limits } }
    override suspend fun cancel(task: TaskRef) { mutex.withLock { budgets.remove(task) } }
}
