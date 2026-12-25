package com.hea.cli.mobile.task

import com.hea.cli.protocol.common.*

/** Called after execution stops; manual pauses, cancellations and checkpoints are preserved. */
suspend fun waitForSessionAuthentication(store: TaskStore): Outcome<Unit> = changeAuthenticationWait(store, false)
suspend fun resumeSessionAuthentication(store: TaskStore): Outcome<Unit> = changeAuthenticationWait(store, true)
private suspend fun changeAuthenticationWait(store: TaskStore, resume: Boolean): Outcome<Unit> {
    val states = if (resume) setOf(TaskState.WAITING_AUTHENTICATION)
        else setOf(TaskState.QUEUED, TaskState.RUNNING, TaskState.RETRY_SCHEDULED, TaskState.WAITING_NETWORK)
    while (true) {
        val rows = when (val result = store.list(PageRequest(perPage = TASK_CONTROL_PAGE_SIZE), states)) {
            is Outcome.Failure -> return result
            is Outcome.Success -> result.value.items
        }
        if (rows.isEmpty()) return Outcome.Success(Unit)
        for (record in rows) {
            val next = record.copy(state = if (resume) TaskState.QUEUED else TaskState.WAITING_AUTHENTICATION,
                revision = record.revision + 1, nextAttemptAtEpochMillis = null,
                failureCode = if (resume) null else "authentication_required",
                attempts = if (!resume && record.state == TaskState.RUNNING) (record.attempts - 1).coerceAtLeast(0) else record.attempts)
            when (val result = store.update(next, record.revision)) {
                is Outcome.Failure -> if (result.reason != ProtocolFailure.Conflict) return result
                is Outcome.Success -> Unit
            }
        }
    }
}

/** Called after platform execution has quiesced. Preserve destinations and all durable checkpoints. */
suspend fun pauseSessionTasks(store: TaskStore, notifications: TaskNotifications): Outcome<Unit> {
    val executable = setOf(TaskState.QUEUED, TaskState.RUNNING, TaskState.WAITING_NETWORK,
        TaskState.WAITING_AUTHENTICATION, TaskState.WAITING_PERMISSION, TaskState.RETRY_SCHEDULED)
    var backup: TaskRecord? = null
    while (true) {
        // Always take the first page: successfully paused rows leave this filtered collection.
        val batch = when (val result = store.list(PageRequest(perPage = 100), executable)) {
            is Outcome.Failure -> return result
            is Outcome.Success -> result.value.items
        }
        if (batch.isEmpty()) {
            backup?.let { notifications.publish(it) }
            return Outcome.Success(Unit)
        }
        for (record in batch) {
            val paused = record.copy(state = TaskState.PAUSED, revision = record.revision + 1,
                nextAttemptAtEpochMillis = null, failureCode = "account_session_stopped")
            when (val saved = store.update(paused, record.revision)) {
                is Outcome.Failure -> return saved
                is Outcome.Success -> if ((record.request.payload as? TaskPayload.Backup)?.kind == BackupKind.PHOTO_BACKUP)
                    backup = paused else notifications.publish(paused)
            }
        }
    }
}

/** Automatic rescans must not perform metadata repair for a batch stopped by logout. */
suspend fun hasSessionPausedBackup(store: TaskStore): Outcome<Boolean> {
    var page = 1
    while (true) {
        val rows = when (val result = store.list(PageRequest(page++, 100), setOf(TaskState.PAUSED))) {
            is Outcome.Failure -> return result
            is Outcome.Success -> result.value.items
        }
        if (rows.any { it.failureCode == "account_session_stopped" &&
                (it.request.payload is TaskPayload.Backup || it.request.payload is TaskPayload.AlbumMetadataBackup) })
            return Outcome.Success(true)
        if (rows.size < 100) return Outcome.Success(false)
    }
}
