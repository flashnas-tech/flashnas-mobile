package com.hea.cli.mobile.task

import com.hea.cli.protocol.common.Outcome
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** OS scheduler never contains credentials, URLs or file contents in job input. */
interface TaskScheduler {
    suspend fun schedule(record: TaskRecord, userInitiated: Boolean = false): Outcome<Unit>
    suspend fun scheduleBatch(records: List<TaskRecord>): Outcome<Unit> {
        for (record in records) {
            val result = schedule(record, userInitiated = true)
            if (result is Outcome.Failure) return result
        }
        return Outcome.Success(Unit)
    }
    suspend fun cancel(ref: TaskRef): Outcome<Unit>
    suspend fun cancelPhotoBackup(scope: com.hea.cli.common.scope.AccountScope, refs: List<TaskRef>): Outcome<Unit> {
        for (ref in refs) {
            val result = cancel(ref)
            if (result is Outcome.Failure) return result
        }
        return Outcome.Success(Unit)
    }
}

/** Queue wakeup contains account identity only; task retry/state stays in TaskStore. */
interface QueueTaskScheduler : TaskScheduler {
    suspend fun wake(scope: com.hea.cli.common.scope.AccountScope, userInitiated: Boolean = false): Outcome<Unit>
}

interface ObservableTaskStore : TaskStore {
    fun changes(): Flow<List<TaskRecord>>
    fun observe(ref: TaskRef): Flow<TaskRecord?> = changes().map { it.firstOrNull { record -> record.ref == ref } }
    /** Control observers need state only, not a deserialized media checkpoint. */
    fun observeState(ref: TaskRef): Flow<TaskState?> = observe(ref).map { it?.state }
}

/** Business runner injects protocol adapters; platform workers own constraints/lifetime only. */
interface TaskExecutor {
    suspend fun execute(record: TaskRecord, checkpoint: suspend (TaskCheckpoint, com.hea.cli.protocol.common.TransferProgress) -> Unit): TaskExecutionResult
}

sealed interface TaskExecutionResult {
    data object Completed : TaskExecutionResult
    /** Source confirmed deleted; handled, without a publication or success mapping. */
    data object SourceRemoved : TaskExecutionResult
    data class Blocked(val state: TaskState, val code: String) : TaskExecutionResult {
        init { require(state in setOf(TaskState.WAITING_NETWORK, TaskState.WAITING_PERMISSION, TaskState.WAITING_AUTHENTICATION, TaskState.RECONCILIATION_REQUIRED)) }
    }
    data class Failed(val code: String, val retryable: Boolean) : TaskExecutionResult
}

interface TaskNotifications {
    suspend fun publish(record: TaskRecord)
    suspend fun remove(ref: TaskRef)
}
