package com.hea.cli.mobile.backup

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*

/** Product backup budget, shared by both platform policy builders. */
const val PHOTO_BACKUP_CONCURRENT_JOBS = 4

/** Platform-neutral product settings. Both native UIs submit the same intent. */
data class PhotoBackupSettings(val albums: Set<String>, val wifiOnly: Boolean = true, val automatic: Boolean = false, val chargingOnly: Boolean = false) {
    fun policy(scope: AccountScope, destination: RemotePath, profile: BackupProfile? = null): BackupPolicy {
        require(albums.isNotEmpty()) { "photo_source_required" }
        return BackupPolicy(scope, profile?.policyId ?: "phone-photos", BackupKind.PHOTO_BACKUP, true,
            albums.sorted().map { BackupSource.MediaAlbum(it) }, destination,
            BackupConditions(network = if(wifiOnly) NetworkRequirement.WIFI_ONLY else NetworkRequirement.ANY,
                chargingOnly = chargingOnly, triggers = if(automatic) BackupTrigger.entries.toSet() else setOf(BackupTrigger.MANUAL)),
            transferLimits = TransferLimits(maxConcurrentJobs = PHOTO_BACKUP_CONCURRENT_JOBS, allowMeteredNetwork = true, trafficClass = TrafficClass.BACKUP), profile = profile)
    }
}
