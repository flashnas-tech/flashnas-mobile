package com.hea.cli.mobile.task

import com.hea.cli.mobile.shared.R

/** Use the same localized wording in the system notification and both app surfaces. */
val PhotoBackupStatus.labelRes: Int get() = when (this) {
    PhotoBackupStatus.TRANSFERRING -> R.string.hea_backup
    PhotoBackupStatus.WAITING_WIFI -> R.string.hea_wait_wifi
    PhotoBackupStatus.OFFLINE -> R.string.hea_backup_offline
    PhotoBackupStatus.WAITING_NETWORK -> R.string.hea_wait_network
    PhotoBackupStatus.CONNECTION_FAILED -> R.string.hea_backup_connection_failed
    PhotoBackupStatus.CHECKING -> R.string.hea_backup_checking
    PhotoBackupStatus.PREPARING -> R.string.hea_backup_preparing
    PhotoBackupStatus.VERIFYING -> R.string.hea_backup_verifying
    PhotoBackupStatus.QUEUED -> R.string.hea_queued
    PhotoBackupStatus.PAUSED -> R.string.hea_paused
    PhotoBackupStatus.PERMISSION -> R.string.hea_wait_permission
    PhotoBackupStatus.LOGIN -> R.string.hea_wait_auth
    PhotoBackupStatus.FAILED -> R.string.hea_failed
    PhotoBackupStatus.FINISHED -> R.string.hea_backup_finished
}
