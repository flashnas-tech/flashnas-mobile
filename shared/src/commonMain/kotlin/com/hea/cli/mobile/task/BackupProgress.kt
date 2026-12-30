package com.hea.cli.mobile.task

/** One photo/video is one unit, never count chunks as completed media. */
data class BackupProgress(val total: Int, val completed: Int, val failed: Int, val running: Int, val waiting: Int, val failedItems: Int = failed) {
    val finished: Boolean get() = total > 0 && completed + failed == total
    /** During discovery the queue is only a lower bound. Failed items have their own status. */
    fun remainingText(scanning: Boolean): String {
        val pending = (total - completed - failed).coerceAtLeast(0)
        return when {
            !scanning -> pending.toString()
            pending > 0 -> "≥$pending"
            else -> "…"
        }
    }
    companion object {
        fun fromStates(states: List<TaskState>) = BackupProgress(states.size,
            states.count { it == TaskState.SUCCEEDED },
            states.count { it in setOf(TaskState.FAILED, TaskState.CANCELLED, TaskState.ORPHANED, TaskState.RECONCILIATION_REQUIRED) },
            states.count { it == TaskState.RUNNING },
            states.count { it in setOf(TaskState.QUEUED, TaskState.PAUSED, TaskState.WAITING_NETWORK, TaskState.WAITING_PERMISSION, TaskState.WAITING_AUTHENTICATION, TaskState.RETRY_SCHEDULED) },
            states.count { it == TaskState.FAILED })
        fun from(records: List<TaskRecord>): BackupProgress = fromStates(records.filter {
            (it.request.payload as? TaskPayload.Backup)?.kind == BackupKind.PHOTO_BACKUP
        }.associateBy { record ->
            val payload = record.request.payload as TaskPayload.Backup
            Triple(payload.policyId, payload.source, payload.sourceRevision)
        }.values.filterNot { it.sourceRemoved() }.map { it.state })
    }
}

/** A waiting file does not block other uploads in the same backup. */
fun backupWaitingForNetwork(running: Int, waitingForNetwork: Boolean) = running == 0 && waitingForNetwork
