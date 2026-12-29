package com.hea.cli.mobile.task

import com.hea.cli.protocol.common.*
import com.hea.cli.mobile.client.BackupAlbumRecovery
import com.hea.cli.mobile.client.BACKUP_VERIFY_BATCH_SIZE
import com.hea.cli.common.logging.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

const val TASK_QUEUE_CANDIDATE_LIMIT = 64
const val TASK_QUEUE_CONDITION_RECHECK_MS = 30_000L
private const val TASK_RETRY_MAX_EXPONENT = 20
val TASK_QUEUE_STATES = setOf(TaskState.QUEUED, TaskState.RETRY_SCHEDULED, TaskState.WAITING_NETWORK)

/** A platform lease supplies IO and OS observations, never business retry decisions or URLs. */
interface TaskRunEnvironment {
    val store: ObservableTaskStore
    val executor: TaskExecutor
    suspend fun conditionsMet(record: TaskRecord): Boolean
    val conditionBlockCode: String? get() = null
    val conditionChanges: Flow<Unit>
    suspend fun changed(record: TaskRecord, progressOnly: Boolean)
    suspend fun close()
}
interface TaskQueueHost {
    suspend fun open(record: TaskRecord): Outcome<TaskRunEnvironment>
}

/** One account/window. The platform serializes windows; CAS remains the durable ownership boundary. */
class TaskQueueRunner(
    private val store: TaskStore,
    private val host: TaskQueueHost,
    private val now: () -> Long,
) {
    suspend fun drain(logger: Logger? = null): Outcome<Unit> {
        val window = BackupAlbumRecovery.Window(store.scope) {
            when (val ready = store.ready(now(), BACKUP_VERIFY_BATCH_SIZE)) {
                is Outcome.Success -> ready.value
                is Outcome.Failure -> emptyList() // Read-ahead is optional. Still check the active path.
            }
        }
        return withContext(window) { drainWindow(logger) }
    }

    private suspend fun drainWindow(logger: Logger?): Outcome<Unit> = supervisorScope {
        val active = mutableMapOf<TaskRef, Pair<Job, Int>>()
        val completed = Channel<Pair<TaskRef, Outcome<Unit>>>(Channel.UNLIMITED)
        try {
            while (true) {
                currentCoroutineContext().ensureActive()
                // Do not parse rows/check conditions once per checkpoint while all slots are occupied.
                if (active.isNotEmpty() && active.size >= active.values.minOf { it.second }) {
                    val (ref, result) = completed.receive()
                    active.remove(ref)
                    if (result is Outcome.Failure) return@supervisorScope result
                    continue
                }
                // Read at most the vacancies plus currently-starting rows, not a page of media JSON per completion.
                val candidateLimit = (active.values.minOfOrNull { it.second } ?: 1).coerceAtMost(TASK_QUEUE_CANDIDATE_LIMIT)
                val candidates = when (val rows = store.ready(now(), candidateLimit)) {
                    is Outcome.Failure -> return@supervisorScope rows
                    is Outcome.Success -> rows.value
                }
                var launched = false
                for (record in candidates) {
                    if (record.ref in active) continue
                    val limit = minOf(record.request.limits.maxConcurrentJobs, active.values.minOfOrNull { it.second } ?: Int.MAX_VALUE)
                    if (active.size >= limit) continue
                    val job = launch(start = CoroutineStart.LAZY) {
                        var result: Outcome<Unit> = Outcome.Success(Unit)
                        try { result = TaskAttemptRunner(host, now).run(record, logger) }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { result = Outcome.Failure(ProtocolFailure.Unavailable) }
                        finally { completed.trySend(record.ref to result) }
                    }
                    // Admission uses the currently strictest owner, but a new owner keeps its own
                    // budget. Inheriting the effective minimum pins a raised policy forever while
                    // old and new attempts overlap, even after every old owner has finished.
                    active[record.ref] = job to record.request.limits.maxConcurrentJobs
                    job.start(); launched = true
                }
                if (active.isEmpty()) return@supervisorScope Outcome.Success(Unit)
                if (!launched) {
                    val (ref, result) = completed.receive()
                    active.remove(ref)
                    if (result is Outcome.Failure) return@supervisorScope result
                }
                while (true) {
                    val (ref, result) = completed.tryReceive().getOrNull() ?: break
                    active.remove(ref)
                    if (result is Outcome.Failure) return@supervisorScope result
                }
            }
            @Suppress("UNREACHABLE_CODE") Outcome.Success(Unit)
        } finally {
            withContext(NonCancellable) { active.values.forEach { it.first.cancel() }; active.values.map { it.first }.joinAll() }
            completed.close()
        }
    }
}

/** Shared WM/UIDT lifecycle. The last accepted revision is the execution's fencing token. */
class TaskAttemptRunner(private val host: TaskQueueHost, private val now: () -> Long) {
    private class StateChanged : CancellationException("task_state_changed")
    private class ConditionsChanged : CancellationException("task_conditions_changed")
    private class StorageWriteFailure(val reason: ProtocolFailure) : Exception()
    suspend fun run(candidate: TaskRecord, logger: Logger? = null): Outcome<Unit> {
        val trace = BusinessDiagnostics(logger, "task.attempt", mapOf("taskId" to candidate.ref.id))
        try {
            return attempt(candidate, trace).also {
                if (it is Outcome.Success) trace.event("finished") else trace.result(it)
            }
        }
        catch (error: Exception) { trace.exception(error); throw error }
    }
    private suspend fun attempt(candidate: TaskRecord, trace: BusinessDiagnostics): Outcome<Unit> {
        trace.stage("environment")
        val environment = when (val result = host.open(candidate)) {
            is Outcome.Failure -> return result
            is Outcome.Success -> result.value
        }
        var owned: TaskRecord? = null
        val gate = Mutex()
        // A committed CAS and its in-memory revision must survive cancellation together.
        suspend fun save(next: TaskRecord): Boolean = withContext(NonCancellable) {
            val previous = owned ?: return@withContext false
            when (val result = environment.store.update(next, previous.revision)) {
                is Outcome.Failure -> if (result.reason == ProtocolFailure.Conflict) {
                    trace.event("stale_result", mapOf("revision" to previous.revision.toString()))
                    return@withContext false
                } else throw StorageWriteFailure(result.reason)
                is Outcome.Success -> Unit
            }
            if (previous.state != next.state || previous.checkpoint?.phase != next.checkpoint?.phase) {
                trace.event("persisted", mapOf("state" to next.state.name, "revision" to next.revision.toString(),
                    "phase" to (next.checkpoint?.phase?.name ?: "NONE"), "attempt" to next.attempts.toString(),
                    "nextAttemptAt" to (next.nextAttemptAtEpochMillis ?: 0).toString(),
                    "code" to businessCode(next.failureCode ?: "none"),
                    "completedBytes" to (next.checkpoint?.completedBytes ?: 0).toString()))
            }
            owned = next
            true
        }
        try {
            val record = when (val loaded = environment.store.get(candidate.ref)) {
                is Outcome.Failure -> return loaded
                is Outcome.Success -> loaded.value ?: return Outcome.Success(Unit)
            }
            if (record.state !in TASK_QUEUE_STATES || (record.nextAttemptAtEpochMillis ?: 0) > now()) {
                trace.event("skipped", mapOf("state" to record.state.name, "code" to "not_ready"))
                return Outcome.Success(Unit)
            }
            trace.stage("conditions")
            if (!environment.conditionsMet(record)) {
                trace.event("blocked", mapOf("code" to "conditions_unmet"))
                val waiting = record.copy(state = TaskState.WAITING_NETWORK, revision = record.revision + 1,
                    failureCode = environment.conditionBlockCode,
                    nextAttemptAtEpochMillis = now() + TASK_QUEUE_CONDITION_RECHECK_MS)
                when (val saved = environment.store.update(waiting, record.revision)) {
                    is Outcome.Failure -> return if (saved.reason == ProtocolFailure.Conflict) Outcome.Success(Unit) else saved
                    is Outcome.Success -> environment.changed(waiting, false)
                }
                return Outcome.Success(Unit)
            }
            if (record.attempts >= record.request.retry.maxAttempts) {
                trace.warning("exhausted", mapOf("code" to "retry_exhausted"))
                val failed = record.copy(state = TaskState.FAILED, failureCode = "retry_exhausted", revision = record.revision + 1)
                when (val saved = environment.store.update(failed, record.revision)) {
                    is Outcome.Failure -> return saved
                    is Outcome.Success -> environment.changed(failed, false)
                }
                return Outcome.Success(Unit)
            }
            trace.stage("claim")
            val claimed = withContext(NonCancellable) {
                environment.store.claim(record, now()).also {
                    if (it is Outcome.Success) owned = it.value
                }
            }
            if (claimed is Outcome.Failure) {
                trace.event("claim_rejected", mapOf("code" to businessFailureCode(claimed.reason)))
                return if (claimed.reason == ProtocolFailure.Conflict) Outcome.Success(Unit) else claimed
            }
            currentCoroutineContext().ensureActive()
            trace.stage("execute", mapOf("attempt" to requireNotNull(owned).attempts.toString(), "revision" to requireNotNull(owned).revision.toString()))
            environment.changed(requireNotNull(owned), false)
            val result = coroutineScope {
                val executionScope = this
                val state = launch {
                    environment.store.observeState(record.ref).collect {
                        if (it != TaskState.RUNNING) executionScope.cancel(StateChanged())
                    }
                }
                val conditions = launch {
                    environment.conditionChanges.collect {
                        if (!environment.conditionsMet(record)) executionScope.cancel(ConditionsChanged())
                    }
                }
                try {
                    environment.executor.execute(requireNotNull(owned)) { checkpoint, progress ->
                        currentCoroutineContext().ensureActive()
                        gate.withLock {
                            val current = requireNotNull(owned)
                            val next = current.copy(checkpoint = checkpoint, progress = progress, revision = current.revision + 1)
                            if (!save(next)) throw StateChanged()
                            environment.changed(next, true)
                        }
                    }
                } finally { state.cancel(); conditions.cancel() }
            }
            gate.withLock {
                val current = requireNotNull(owned)
                val next = when (result) {
                    TaskExecutionResult.Completed -> current.copy(state = TaskState.SUCCEEDED, failureCode = null, nextAttemptAtEpochMillis = null)
                    TaskExecutionResult.SourceRemoved -> current.copy(state = TaskState.SUCCEEDED, failureCode = BACKUP_SOURCE_REMOVED, progress = null, nextAttemptAtEpochMillis = null)
                    is TaskExecutionResult.Blocked -> current.copy(state = result.state, failureCode = result.code,
                        attempts = if (result.state in setOf(TaskState.WAITING_AUTHENTICATION, TaskState.WAITING_NETWORK)) (current.attempts - 1).coerceAtLeast(0) else current.attempts,
                        nextAttemptAtEpochMillis = if (result.state == TaskState.WAITING_NETWORK) now() + TASK_QUEUE_CONDITION_RECHECK_MS else null)
                    is TaskExecutionResult.Failed -> current.afterFailure(result.code, result.retryable, now())
                }.copy(revision = current.revision + 1)
                trace.stage("commit_result")
                if (result is TaskExecutionResult.Failed) trace.warning("execution_failed", mapOf("code" to businessCode(result.code), "retrying" to (next.state == TaskState.RETRY_SCHEDULED).toString()))
                if (save(next)) environment.changed(next, false)
            }
        } catch (cancelled: CancellationException) {
            trace.event("interrupted", mapOf("code" to when (cancelled) {
                is ConditionsChanged -> "conditions_changed"
                is StateChanged -> "state_changed"
                else -> "window_cancelled"
            }))
            // User controls already changed the revision: this CAS cannot undo pause/cancel/resume.
            withContext(NonCancellable) {
                gate.withLock {
                    val current = owned
                    if (current?.state == TaskState.RUNNING) {
                        val next = current.copy(state = if (cancelled is ConditionsChanged) TaskState.WAITING_NETWORK else TaskState.QUEUED,
                            attempts = (current.attempts - 1).coerceAtLeast(0), revision = current.revision + 1,
                            failureCode = if (cancelled is ConditionsChanged) environment.conditionBlockCode else current.failureCode,
                            nextAttemptAtEpochMillis = if (cancelled is ConditionsChanged) now() + TASK_QUEUE_CONDITION_RECHECK_MS else null)
                        if (save(next)) environment.changed(next, false)
                    }
                }
            }
            if (cancelled !is StateChanged && cancelled !is ConditionsChanged) throw cancelled
        } catch (error: StorageWriteFailure) {
            return Outcome.Failure(error.reason)
        } catch (error: Exception) {
            trace.warning("executor_exception", mapOf("type" to (error::class.simpleName ?: "Exception")))
            val current = owned ?: return Outcome.Failure(ProtocolFailure.Unavailable)
            if (current.state == TaskState.RUNNING) {
                val next = current.afterFailure("executor_exception", true, now()).copy(revision = current.revision + 1)
                if (save(next)) environment.changed(next, false)
            }
        } finally { withContext(NonCancellable) { environment.close() } }
        return Outcome.Success(Unit)
    }
}

internal fun TaskRecord.afterFailure(code: String, retryable: Boolean, now: Long): TaskRecord {
    val retry = retryable && attempts < request.retry.maxAttempts
    val multiplier = 1L shl (attempts - 1).coerceIn(0, TASK_RETRY_MAX_EXPONENT)
    val initial = request.retry.initialDelayMillis
    val delay = if (initial > Long.MAX_VALUE / multiplier) request.retry.maxDelayMillis
        else (initial * multiplier).coerceAtMost(request.retry.maxDelayMillis)
    return copy(state = if (retry) TaskState.RETRY_SCHEDULED else TaskState.FAILED, failureCode = code,
        nextAttemptAtEpochMillis = if (retry) now + delay else null)
}
