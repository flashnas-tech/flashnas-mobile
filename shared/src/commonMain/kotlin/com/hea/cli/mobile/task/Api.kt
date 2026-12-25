package com.hea.cli.mobile.task

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.protocol.common.Outcome
import com.hea.cli.protocol.common.Page
import com.hea.cli.protocol.common.PageRequest

interface TaskStore {
    val scope: AccountScope
    suspend fun list(page: PageRequest, states: Set<TaskState> = emptySet()): Outcome<Page<TaskRecord>>
    suspend fun get(ref: TaskRef): Outcome<TaskRecord?>
    /** Atomically deduplicates idempotencyKey within this scope. */
    suspend fun insert(request: TaskRequest): Outcome<TaskRecord>
    /** Compare-and-set protects checkpoints from concurrent/stale workers. */
    suspend fun update(record: TaskRecord, expectedRevision: Long): Outcome<Unit>
    suspend fun claim(record: TaskRecord, nowEpochMillis: Long): Outcome<TaskRecord> {
        if (record.state !in TASK_EXECUTABLE_STATES || record.nextAttemptAtEpochMillis?.let { it > nowEpochMillis } == true)
            return Outcome.Failure(com.hea.cli.protocol.common.ProtocolFailure.Conflict)
        val claimed = record.copy(state = TaskState.RUNNING, revision = record.revision + 1,
            attempts = record.attempts + 1, failureCode = null)
        return when (val updated = update(claimed, record.revision)) {
            is Outcome.Failure -> updated
            is Outcome.Success -> Outcome.Success(claimed)
        }
    }
    /** Bounded due candidates; implementations should filter in the database, not decode history. */
    suspend fun ready(nowEpochMillis: Long, limit: Int): Outcome<List<TaskRecord>> {
        require(limit > 0)
        val ready = mutableListOf<TaskRecord>()
        var page = 1
        while (ready.size < limit) {
            val rows = when (val result = list(PageRequest(page++, TASK_CONTROL_PAGE_SIZE), TASK_QUEUE_STATES)) {
                is Outcome.Failure -> return result
                is Outcome.Success -> result.value.items
            }
            ready += rows.filter { (it.nextAttemptAtEpochMillis ?: 0) <= nowEpochMillis }.take(limit-ready.size)
            if (rows.size < TASK_CONTROL_PAGE_SIZE) break
        }
        return Outcome.Success(ready)
    }
    suspend fun nextReadyAt(): Outcome<Long?> {
        var page = 1
        var earliest: Long? = null
        while (true) {
            val rows = when (val result = list(PageRequest(page++, TASK_CONTROL_PAGE_SIZE), TASK_QUEUE_STATES)) {
                is Outcome.Failure -> return result
                is Outcome.Success -> result.value.items
            }
            rows.forEach { earliest = minOf(earliest ?: Long.MAX_VALUE, it.nextAttemptAtEpochMillis ?: 0) }
            if (rows.size < TASK_CONTROL_PAGE_SIZE) return Outcome.Success(earliest)
        }
    }
    suspend fun resumePhotoBackupQueue(): Outcome<Unit> = when (val result = resumePhotoBackup()) {
        is Outcome.Failure -> result
        is Outcome.Success -> Outcome.Success(Unit)
    }
    /** Only after the platform has exclusive account ownership and every prior executor has exited. */
    suspend fun releaseInterruptedExecutions(): Outcome<Unit> {
        while (true) {
            val rows = when (val result = list(PageRequest(1, TASK_CONTROL_PAGE_SIZE), setOf(TaskState.RUNNING))) {
                is Outcome.Failure -> return result
                is Outcome.Success -> result.value.items
            }
            if (rows.isEmpty()) return Outcome.Success(Unit)
            for (record in rows) {
                val next = record.copy(state = TaskState.QUEUED, revision = record.revision + 1,
                    attempts = (record.attempts - 1).coerceAtLeast(0), nextAttemptAtEpochMillis = null)
                when (val saved = update(next, record.revision)) {
                    is Outcome.Failure -> if (saved.reason != com.hea.cli.protocol.common.ProtocolFailure.Conflict) return saved
                    is Outcome.Success -> Unit
                }
            }
        }
    }
    suspend fun remove(ref: TaskRef): Outcome<Unit>
    suspend fun resumePhotoBackup(): Outcome<List<TaskRecord>> = persistPhotoBackupResume(this)
    /** Returns only backup references; persists controls before scheduler work begins. */
    suspend fun stopPhotoBackup(target: TaskState): Outcome<List<TaskRef>> = persistPhotoBackupStop(this, target)
}

/** Every implementation rejects cross-scope references before accessing storage. */
interface TaskCenter {
    val scope: AccountScope
    /**
     * Enqueues work owned by this account. User initiated work may be promoted
     * to an Android foreground worker; policy/background work remains ordinary
     * WorkManager work and is still represented by durable notifications.
     */
    suspend fun enqueue(request: TaskRequest, userInitiated: Boolean = false): Outcome<TaskRecord>
    suspend fun list(page: PageRequest, states: Set<TaskState> = emptySet()): Outcome<Page<TaskRecord>>
    suspend fun resumePhotoBackup(): Outcome<Unit> = resumePhotoBackupIndividually(this)
    suspend fun stopPhotoBackup(target: TaskState): Outcome<Unit>
    suspend fun pause(ref: TaskRef): Outcome<Unit>
    suspend fun resume(ref: TaskRef): Outcome<Unit>
    suspend fun retry(ref: TaskRef): Outcome<Unit>
    /** Cancels local execution/monitoring; does not implicitly delete NAS data/jobs. */
    suspend fun cancel(ref: TaskRef): Outcome<Unit>
    /** Emits snapshots until cancellation; closes with the owning account session. */
    suspend fun observe(onChange: suspend (TaskRecord) -> Unit)
}
