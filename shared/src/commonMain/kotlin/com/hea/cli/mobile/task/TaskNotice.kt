package com.hea.cli.mobile.task

import com.hea.cli.protocol.common.*

fun TaskRecord.isPhotoBackupTask() = (request.payload as? TaskPayload.Backup)?.kind == BackupKind.PHOTO_BACKUP || request.payload is TaskPayload.AlbumMetadataBackup

/** A scan hold lasts until resume-all. Its stop of existing rows is a one-time operation. */
internal data class PhotoBackupHold(val target: TaskState?, val applied: Boolean) {
    init { require(target == null || target == TaskState.PAUSED || target == TaskState.CANCELLED) }

    val pendingStop: TaskState? get() = target?.takeUnless { applied }

    /** Called before exposing task controls or claiming work, serialized with changes to the hold. */
    suspend fun recover(store: TaskStore, acknowledge: () -> Boolean): Outcome<Unit> {
        val stop = pendingStop ?: return Outcome.Success(Unit)
        when (val result = store.stopPhotoBackup(stop)) {
            is Outcome.Failure -> return result
            is Outcome.Success -> Unit
        }
        return if (acknowledge()) Outcome.Success(Unit) else Outcome.Failure(ProtocolFailure.Unavailable)
    }
}

const val TASK_CONTROL_PAGE_SIZE = 100
const val TASK_CONTROL_CAS_ATTEMPTS = 8
fun photoBackupStopStates(target: TaskState): Set<TaskState> {
    require(target == TaskState.PAUSED || target == TaskState.CANCELLED)
    return TaskState.entries.toSet() - if (target == TaskState.PAUSED)
        setOf(TaskState.SUCCEEDED, TaskState.CANCELLED, TaskState.FAILED, TaskState.ORPHANED, TaskState.RECONCILIATION_REQUIRED)
    else setOf(TaskState.SUCCEEDED)
}

/** Portable fallback: persist every intent before any OS cancellation is awaited. */
suspend fun persistPhotoBackupStop(store: TaskStore, target: TaskState): Outcome<List<TaskRef>> {
    val refs = mutableListOf<TaskRef>()
    var page = 1
    while (true) {
        val rows = when (val result = store.list(PageRequest(page++, TASK_CONTROL_PAGE_SIZE))) {
            is Outcome.Failure -> return result
            is Outcome.Success -> result.value.items
        }
        refs += rows.filter { it.isPhotoBackupTask() && it.state in photoBackupStopStates(target) }.map { it.ref }
        if (rows.size < TASK_CONTROL_PAGE_SIZE) break
    }
    for (ref in refs) {
        var saved = false
        for (attempt in 0 until TASK_CONTROL_CAS_ATTEMPTS) {
            val current = when (val result = store.get(ref)) {
                is Outcome.Failure -> return result
                is Outcome.Success -> result.value ?: break
            }
            if (current.state == target || current.state !in photoBackupStopStates(target)) { saved = true; break }
            when (val result = store.update(current.copy(state = target, revision = current.revision + 1,
                nextAttemptAtEpochMillis = null, failureCode = null), current.revision)) {
                is Outcome.Success -> { saved = true; break }
                is Outcome.Failure -> if (result.reason != ProtocolFailure.Conflict) return result
            }
        }
        if (!saved) return Outcome.Failure(ProtocolFailure.Conflict)
    }
    return Outcome.Success(refs)
}

/** Collect before mutating: state-filtered offsets must not skip rows during bulk controls. */
suspend fun controlPhotoBackup(center: TaskCenter, command: String): Outcome<Unit> {
    if (command !in setOf("pause", "resume", "retry", "cancel")) return Outcome.Failure(ProtocolFailure.InvalidInput)
    if (command == "pause" || command == "cancel") return center.stopPhotoBackup(if (command == "pause") TaskState.PAUSED else TaskState.CANCELLED)
    return center.resumePhotoBackup()
}

val PHOTO_BACKUP_RESUME_STATES = setOf(TaskState.PAUSED, TaskState.WAITING_NETWORK,
    TaskState.WAITING_PERMISSION, TaskState.WAITING_AUTHENTICATION, TaskState.RETRY_SCHEDULED, TaskState.FAILED)

suspend fun persistPhotoBackupResume(store: TaskStore): Outcome<List<TaskRecord>> {
    val pending = mutableListOf<TaskRecord>()
    var page = 1
    while (true) {
        val rows = when (val result = store.list(PageRequest(page++, TASK_CONTROL_PAGE_SIZE))) {
            is Outcome.Failure -> return result
            is Outcome.Success -> result.value.items
        }
        pending += rows.filter { it.isPhotoBackupTask() && it.state in PHOTO_BACKUP_RESUME_STATES }
        if (rows.size < TASK_CONTROL_PAGE_SIZE) break
    }
    val changed = mutableListOf<TaskRecord>()
    for (record in pending) {
        val next = record.copy(state = TaskState.QUEUED, revision = record.revision + 1,
            attempts = 0, nextAttemptAtEpochMillis = null, failureCode = null)
        when (val result = store.update(next, record.revision)) {
            is Outcome.Success -> changed += next
            is Outcome.Failure -> if (result.reason != ProtocolFailure.Conflict) return result
        }
    }
    return Outcome.Success(changed)
}

suspend fun resumePhotoBackupIndividually(center: TaskCenter): Outcome<Unit> {
    val pending = mutableListOf<TaskRecord>()
    var page = 1
    while (true) {
        val rows = when (val result = center.list(PageRequest(page++, TASK_CONTROL_PAGE_SIZE))) {
            is Outcome.Failure -> return result
            is Outcome.Success -> result.value.items
        }
        pending += rows.filter { it.isPhotoBackupTask() && it.state in PHOTO_BACKUP_RESUME_STATES }
        if (rows.size < TASK_CONTROL_PAGE_SIZE) break
    }
    for (record in pending) {
        val result = center.resume(record.ref)
        if (result is Outcome.Failure && result.reason != ProtocolFailure.Conflict) return result
    }
    return Outcome.Success(Unit)
}

val TASK_EXECUTABLE_STATES = setOf(TaskState.QUEUED, TaskState.WAITING_NETWORK,
    TaskState.WAITING_PERMISSION, TaskState.WAITING_AUTHENTICATION, TaskState.RETRY_SCHEDULED)
