package com.hea.cli.mobile.backup

import com.hea.cli.mobile.task.*

/** One checkpoint per nonempty -> empty transition, including in-flight uploads. */
class BackupQueueDrain {
    private var busy = false
    fun update(records: List<TaskRecord>): Boolean {
        val next = records.any {
            (it.request.payload as? TaskPayload.Backup)?.kind == BackupKind.PHOTO_BACKUP &&
                (it.state in TASK_QUEUE_STATES || it.state == TaskState.RUNNING)
        }
        return update(next)
    }
    /** Platforms can project queue presence without materializing task payloads. */
    fun update(hasPendingPhotos: Boolean): Boolean =
        (busy && !hasPendingPhotos).also { busy = hasPendingPhotos }
}
