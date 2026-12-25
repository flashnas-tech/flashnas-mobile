package com.hea.cli.mobile.backup

import com.hea.cli.common.content.LocalContentRef
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.mobile.task.BackupKind
import com.hea.cli.mobile.task.NetworkRequirement
import com.hea.cli.mobile.task.TaskConstraints
import com.hea.cli.protocol.common.RemotePath
import com.hea.cli.protocol.common.TrafficClass
import com.hea.cli.protocol.common.TransferLimits
import com.hea.cli.protocol.filecenter.FileTime

sealed interface BackupSource {
    data class MediaAlbum(val albumId: String) : BackupSource
    data class AlbumMetadata(val albumId: String) : BackupSource
    /** Opaque persisted provider grant; raw Android URI / iOS bookmark stays in adapter. */
    data class Directory(val grantId: String) : BackupSource
}

enum class BackupTrigger { MANUAL, APP_FOREGROUND, SYSTEM_BACKGROUND, PERIODIC }

/** Recreating a deliberately removed NAS album requires a new explicit user action. */
val BackupTrigger.recreateRemovedSourceAlbum: Boolean get() = this == BackupTrigger.MANUAL

data class BackupConditions(
    val network: NetworkRequirement = NetworkRequirement.WIFI_ONLY,
    val chargingOnly: Boolean = false,
    val minimumBatteryPercent: Int? = null,
    val onlyWhenIdle: Boolean = false,
    val triggers: Set<BackupTrigger> = setOf(BackupTrigger.MANUAL, BackupTrigger.SYSTEM_BACKGROUND),
) {
    init {
        require(minimumBatteryPercent == null || minimumBatteryPercent in 0..100)
        require(triggers.isNotEmpty())
    }
}

fun BackupConditions.toTaskConstraints(): TaskConstraints = TaskConstraints(
    network = network,
    chargingOnly = chargingOnly,
    minimumBatteryPercent = minimumBatteryPercent,
    onlyWhenIdle = onlyWhenIdle,
)

/** The charging switch controls automatic backup; an explicit start still respects network limits. */
fun BackupConditions.forTrigger(trigger: BackupTrigger): BackupConditions =
    if (trigger == BackupTrigger.MANUAL) copy(chargingOnly = false) else this

data class BackupPolicy(
    val scope: AccountScope,
    val id: String,
    val kind: BackupKind,
    val enabled: Boolean,
    val sources: List<BackupSource>,
    val destination: RemotePath,
    val conditions: BackupConditions = BackupConditions(),
    val transferLimits: TransferLimits = TransferLimits(trafficClass = TrafficClass.BACKUP),
    val profile: BackupProfile? = null,
)

data class BackupItem(
    val source: LocalContentRef,
    val revision: String,
    val fileName: String,
    val sizeBytes: Long?,
    val checksum: String? = null,
    /** Provider directory segments; never an absolute filesystem path. */
    val relativeDirectory: List<String> = emptyList(),
    /** Captured from the original provider before any staging/merging. */
    val sourceTime: FileTime? = null,
    val sourceFileTimes: com.hea.cli.mobile.media.SourceFileTimes = com.hea.cli.mobile.media.SourceFileTimes(),
    val motionPhoto: com.hea.cli.mobile.task.MotionPhotoUpload? = null,
) {
    init {
        require(motionPhoto == null || motionPhoto.source.image.content == source)
        require(revision.isNotBlank())
        require(fileName.isNotBlank())
        require('/' !in fileName && '\\' !in fileName)
        require(sizeBytes == null || sizeBytes >= 0)
        require(fileName !in setOf(".", "..") && '\u0000' !in fileName)
        require(relativeDirectory.all { it.isNotBlank() && it !in setOf(".", "..") && '/' !in it && '\\' !in it && '\u0000' !in it })
    }
}

fun BackupPolicy.destinationFor(item: BackupItem): RemotePath = if (item.relativeDirectory.isEmpty()) destination
else RemotePath(destination.value.trimEnd('/') + "/" + item.relativeDirectory.joinToString("/"))

data class BackupMapping(
    val scope: AccountScope,
    val policyId: String,
    val source: LocalContentRef,
    val sourceRevision: String,
    val remoteFileId: String?,
    val remotePath: RemotePath,
    val verifiedAtEpochMillis: Long,
    /** Actual published bytes, including the merged container and metadata. */
    val publishedSizeBytes: Long? = null,
)

enum class BackupBlockReason { DISABLED, SOURCE_PERMISSION_REQUIRED, SOURCE_MISSING, AUTHENTICATION_REQUIRED }

data class RemoteBackupProbe(
    val exists: Boolean,
    val complete: Boolean,
    val remoteFileId: String? = null,
    val remoteRevision: String? = null,
    val remoteSizeBytes: Long? = null,
    val remoteChecksum: String? = null,
    val resumableOffset: Long = 0,
    val mapping: BackupMapping? = null,
) {
    init {
        require(resumableOffset >= 0)
        require(remoteSizeBytes == null || remoteSizeBytes >= 0)
        require(remoteSizeBytes == null || resumableOffset <= remoteSizeBytes)
    }
}

data class AlbumBackupItem(
    val sourceAlbumId: String,
    val name: String,
    val description: String? = null,
    val type: Int? = null,
    val coverMediaId: String? = null,
    val mediaIds: List<String> = emptyList(),
    val revision: String,
) {
    init {
        require(sourceAlbumId.isNotBlank())
        require(name.isNotBlank())
        require(revision.isNotBlank())
    }
}

data class RemoteAlbumState(
    val remoteAlbumId: String,
    val name: String,
    val description: String? = null,
    val type: Int? = null,
    val coverMediaId: String? = null,
    val mediaIds: Set<String> = emptySet(),
    val revision: String? = null,
)

sealed interface AlbumSyncOperation {
    data class Create(val item: AlbumBackupItem) : AlbumSyncOperation
    data class Update(val remoteAlbumId: String, val item: AlbumBackupItem) : AlbumSyncOperation
    data class AddMedia(val remoteAlbumId: String, val mediaIds: List<String>) : AlbumSyncOperation
    data class RemoveMedia(val remoteAlbumId: String, val mediaIds: List<String>) : AlbumSyncOperation
}

data class AlbumBackupPlan(val operations: List<AlbumSyncOperation>, val skipped: Int)

/** Remote state remains authoritative; a paired image's original size is not its upload size. */
fun RemoteBackupProbe.matches(item: BackupItem): Boolean {
    if (!exists || !complete) return false
    if (item.motionPhoto == null) return item.sizeBytes != null && remoteSizeBytes == item.sizeBytes
    val saved = mapping ?: return false
    return saved.source == item.source && saved.sourceRevision == item.revision &&
        saved.remoteFileId != null && saved.remoteFileId == remoteFileId &&
        saved.publishedSizeBytes != null && saved.publishedSizeBytes == remoteSizeBytes
}
