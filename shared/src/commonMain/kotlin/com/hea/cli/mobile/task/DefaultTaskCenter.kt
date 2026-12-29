package com.hea.cli.mobile.task

import com.hea.cli.common.logging.Logger
import com.hea.cli.common.logging.businessOutcome
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.flow.collect

class DefaultTaskCenter(
    private val store: ObservableTaskStore,
    private val scheduler: TaskScheduler,
    private val notifications: TaskNotifications,
    private val logger: Logger? = null,
    private val canExecute: suspend () -> Boolean = { true },
    private val scanControl: com.hea.cli.mobile.backup.BackupScanControl? = null,
) : TaskCenter {
    override val scope: AccountScope = store.scope
    override suspend fun enqueue(request: TaskRequest, userInitiated: Boolean): Outcome<TaskRecord> = businessOutcome(
        logger, "task.enqueue", mapOf("payload" to payloadKind(request.payload)), compactSuccess = true) { enqueueObserved(request, userInitiated) }
    private suspend fun enqueueObserved(request: TaskRequest, userInitiated: Boolean): Outcome<TaskRecord> {
        if (request.scope != scope) return Outcome.Failure(ProtocolFailure.InvalidInput)
        if (!canExecute()) return Outcome.Failure(ProtocolFailure.Unauthenticated)
        val photoBackup = (request.payload as? TaskPayload.Backup)?.kind == BackupKind.PHOTO_BACKUP || request.payload is TaskPayload.AlbumMetadataBackup
        val inserted = if (photoBackup && scanControl != null) scanControl.register { store.insert(request) } else store.insert(request)
        return when (inserted) {
        is Outcome.Failure -> {
            logger?.warn("task.enqueue_failed", mapOf("reason" to failureCode(inserted.reason),
                "payload" to payloadKind(request.payload)))
            inserted
        }
        is Outcome.Success -> {
            // Append-only scans already report queued and skipped totals per page. Repeated
            // discovery of the same rows must not crowd execution evidence out of feedback.
            if (!(photoBackup && request.idempotencyKey.startsWith("append:"))) logger?.info("task.enqueued", mapOf(
                "taskId" to inserted.value.ref.id,
                "payload" to payloadKind(request.payload),
                "userInitiated" to userInitiated.toString(),
                "networkRequirement" to inserted.value.request.constraints.network.name,
                "requestedNetwork" to request.constraints.network.name,
                "trafficClass" to request.limits.trafficClass.name,
                "state" to inserted.value.state.name,
            ))
            if (!canExecute()) {
                transition(inserted.value.ref, TaskState.PAUSED, false)
                return Outcome.Failure(ProtocolFailure.Unauthenticated)
            }
            if (inserted.value.state == TaskState.QUEUED) {
                when (val scheduled = scheduler.schedule(inserted.value, userInitiated = userInitiated)) {
                    is Outcome.Failure -> {
                        logger?.error("task.schedule_failed", mapOf("taskId" to inserted.value.ref.id,
                            "reason" to failureCode(scheduled.reason)))
                        return scheduled
                    }
                    is Outcome.Success -> Unit
                }
            }
            inserted
        }
        }
    }
    override suspend fun list(page: PageRequest, states: Set<TaskState>) = store.list(page, states)
    override suspend fun resumePhotoBackup(): Outcome<Unit> {
        if (!canExecute()) return Outcome.Failure(ProtocolFailure.Unauthenticated)
        if (scheduler is QueueTaskScheduler) {
            return when (val result = store.resumePhotoBackupQueue()) {
                is Outcome.Failure -> result
                is Outcome.Success -> scheduler.wake(scope, userInitiated = true)
            }
        }
        return when (val changed = store.resumePhotoBackup()) {
            is Outcome.Failure -> changed
            is Outcome.Success -> scheduler.scheduleBatch(changed.value)
        }
    }
    override suspend fun stopPhotoBackup(target: TaskState): Outcome<Unit> {
        if (target != TaskState.PAUSED && target != TaskState.CANCELLED) return Outcome.Failure(ProtocolFailure.InvalidInput)
        return when (val stopped = store.stopPhotoBackup(target)) {
            is Outcome.Failure -> stopped
            is Outcome.Success -> {
                logger?.info("backup.photo.control", mapOf("state" to target.name, "count" to stopped.value.size.toString()))
                scheduler.cancelPhotoBackup(scope, stopped.value)
            }
        }
    }
    override suspend fun pause(ref: TaskRef): Outcome<Unit> = transition(ref, TaskState.PAUSED, false)
    override suspend fun cancel(ref: TaskRef): Outcome<Unit> = transition(ref, TaskState.CANCELLED, false)
    override suspend fun resume(ref: TaskRef): Outcome<Unit> = transition(ref, TaskState.QUEUED, true)
    override suspend fun retry(ref: TaskRef): Outcome<Unit> = transition(ref, TaskState.QUEUED, true)
    override suspend fun observe(onChange: suspend (TaskRecord) -> Unit) {
        store.changes().collect { records -> records.forEach { onChange(it) } }
    }
    private suspend fun transition(ref: TaskRef, target: TaskState, schedule: Boolean): Outcome<Unit> = businessOutcome(
        logger, "task.control", mapOf("taskId" to ref.id, "targetState" to target.name)) { transitionObserved(ref, target, schedule) }
    private suspend fun transitionObserved(ref: TaskRef, target: TaskState, schedule: Boolean): Outcome<Unit> {
        if (ref.scope != scope) return Outcome.Failure(ProtocolFailure.InvalidInput)
        if (schedule && !canExecute()) return Outcome.Failure(ProtocolFailure.Unauthenticated)
        repeat(TASK_CONTROL_CAS_ATTEMPTS) {
            if (schedule && !canExecute()) return Outcome.Failure(ProtocolFailure.Unauthenticated)
            val current = when (val result = store.get(ref)) { is Outcome.Failure -> return result; is Outcome.Success -> result.value ?: return Outcome.Failure(ProtocolFailure.NotFound) }
            if (current.state == target) return if (schedule) scheduler.schedule(current, userInitiated = true) else scheduler.cancel(ref)
            if (current.state == TaskState.SUCCEEDED || (current.state == TaskState.CANCELLED && target != TaskState.CANCELLED)) return Outcome.Failure(ProtocolFailure.Conflict)
            if (schedule && current.state == TaskState.RUNNING) return Outcome.Failure(ProtocolFailure.Conflict)
            val next = current.copy(state = target, revision = current.revision + 1, nextAttemptAtEpochMillis = null,
                failureCode = if (target == TaskState.PAUSED && !canExecute()) "account_session_stopped" else null,
                attempts = if (schedule) 0 else current.attempts)
            when (val updated = store.update(next, current.revision)) {
                is Outcome.Failure -> if (updated.reason != ProtocolFailure.Conflict) {
                    logger?.warn("task.control_failed", mapOf("taskId" to ref.id, "targetState" to target.name,
                        "reason" to failureCode(updated.reason)))
                    return updated
                }
                is Outcome.Success -> {
                    logger?.info("task.state_changed", mapOf("taskId" to ref.id,
                        "previousState" to current.state.name, "state" to target.name))
                    if (schedule && !canExecute()) {
                        transition(ref, TaskState.PAUSED, false)
                        return Outcome.Failure(ProtocolFailure.Unauthenticated)
                    }
                    // A slow notification must not extend an explicitly stopped transfer.
                    if (!schedule) {
                        val cancelled = scheduler.cancel(ref)
                        notifications.publish(next)
                        return cancelled
                    }
                    notifications.publish(next)
                    return scheduler.schedule(next, userInitiated = true)
                }
            }
        }
        return Outcome.Failure(ProtocolFailure.Conflict)
    }

    private fun payloadKind(payload: TaskPayload): String = when (payload) {
        is TaskPayload.Upload -> "UPLOAD"
        is TaskPayload.Download -> "DOWNLOAD"
        is TaskPayload.Backup -> "BACKUP"
        is TaskPayload.AlbumMetadataBackup -> "ALBUM_METADATA_BACKUP"
        is TaskPayload.RemoteDownload -> "REMOTE_DOWNLOAD"
    }

    private fun failureCode(reason: ProtocolFailure): String = when (reason) {
        ProtocolFailure.Unauthenticated -> "unauthenticated"
        ProtocolFailure.PermissionDenied -> "permission_denied"
        ProtocolFailure.NotFound -> "not_found"
        ProtocolFailure.Conflict -> "conflict"
        ProtocolFailure.InvalidInput -> "invalid_input"
        ProtocolFailure.Unavailable -> "unavailable"
        ProtocolFailure.Timeout -> "timeout"
        ProtocolFailure.Cancelled -> "cancelled"
        is ProtocolFailure.Remote -> reason.code
        is ProtocolFailure.InvalidResponse -> "invalid_response"
        is ProtocolFailure.Unknown -> reason.diagnosticCode ?: "unknown"
    }
}
