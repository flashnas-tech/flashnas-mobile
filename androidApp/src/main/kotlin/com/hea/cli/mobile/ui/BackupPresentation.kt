package com.hea.cli.mobile.ui

import com.hea.cli.mobile.task.*
import com.hea.cli.mobile.testhost.R

/** One projection for home, backup settings and batch controls. */
internal data class BackupPresentation(val label: Int?, val active: Boolean, val paused: Boolean, val failed: Boolean)
internal fun backupPresentation(tasks: List<TaskRecord>, scanning: Boolean): BackupPresentation {
    val rows = tasks.filter { it.isPhotoBackupTask() }
    val executing = scanning || rows.any { it.state in setOf(TaskState.RUNNING, TaskState.QUEUED, TaskState.RETRY_SCHEDULED) }
    val paused = rows.any { it.state == TaskState.PAUSED }
    val failed = rows.any { it.state == TaskState.FAILED }
    val label = when {
        scanning -> R.string.mobile_backup_scanning
        executing -> com.hea.cli.mobile.shared.R.string.hea_backup
        paused -> R.string.mobile_paused
        failed -> R.string.mobile_failed
        rows.any { it.state == TaskState.WAITING_NETWORK } -> R.string.mobile_backup_waiting_network
        rows.any { it.state == TaskState.WAITING_PERMISSION || it.state == TaskState.WAITING_AUTHENTICATION } -> R.string.mobile_backup_waiting_access
        rows.isNotEmpty() && rows.all { it.state == TaskState.SUCCEEDED } -> com.hea.cli.mobile.shared.R.string.hea_backup_finished
        else -> null
    }
    return BackupPresentation(label, executing || rows.any { it.state in setOf(TaskState.WAITING_NETWORK, TaskState.WAITING_PERMISSION, TaskState.WAITING_AUTHENTICATION) }, paused, failed)
}
