package com.hea.cli.mobile.ui

import com.hea.cli.mobile.task.*

/** Controls retain the scope of the operation. The account headline comes from photoActivity. */
internal data class BackupPresentation(val active: Boolean, val paused: Boolean, val failed: Boolean)
internal fun backupPresentation(tasks: List<TaskRecord>, scanning: Boolean): BackupPresentation {
    val rows = tasks.filter { it.isPhotoBackupTask() }
    val executing = scanning || rows.any { it.state in setOf(TaskState.RUNNING, TaskState.QUEUED, TaskState.RETRY_SCHEDULED) }
    val paused = rows.any { it.state == TaskState.PAUSED }
    val failed = rows.any { it.state == TaskState.FAILED }
    return BackupPresentation(executing || rows.any { it.state in setOf(TaskState.WAITING_NETWORK, TaskState.WAITING_PERMISSION, TaskState.WAITING_AUTHENTICATION) }, paused, failed)
}
