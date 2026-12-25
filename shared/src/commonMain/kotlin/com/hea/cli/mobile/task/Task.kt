package com.hea.cli.mobile.task

import com.hea.cli.common.content.LocalContentRef
import com.hea.cli.mobile.media.MotionPhotoOutputPolicy
import com.hea.cli.mobile.media.MotionPhotoSource
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.protocol.common.RemotePath
import com.hea.cli.protocol.common.TransferProgress
import com.hea.cli.protocol.common.TransferLimits
import com.hea.cli.protocol.filecenter.DownloadRequest
import com.hea.cli.protocol.filecenter.MotionPhotoMetadata
import com.hea.cli.protocol.filecenter.FileTime

data class MotionPhotoUpload(
    /** Keeps the platform-detected source layout and its evidence with the resumable task. */
    val source: MotionPhotoSource,
    /** Reusable merged artifact in protected account work storage. */
    val mergedArtifact: LocalContentRef? = null,
    val metadata: MotionPhotoMetadata? = null,
)

data class MotionPhotoDownload(
    val metadata: MotionPhotoMetadata,
    val outputPolicy: MotionPhotoOutputPolicy = MotionPhotoOutputPolicy(),
    val albumName: String? = null,
)

enum class TaskState {
    QUEUED, RUNNING, PAUSED, WAITING_NETWORK, WAITING_AUTHENTICATION,
    WAITING_PERMISSION, RETRY_SCHEDULED, RECONCILIATION_REQUIRED, ORPHANED,
    SUCCEEDED, FAILED, CANCELLED,
}

const val BACKUP_SOURCE_REMOVED = "backup_source_removed"
fun TaskRecord.sourceRemoved() = isPhotoBackupTask() && state == TaskState.SUCCEEDED && failureCode == BACKUP_SOURCE_REMOVED

enum class BackupKind { PHOTO_BACKUP, FILE_BACKUP, ALBUM_METADATA_BACKUP }

enum class NetworkRequirement { ANY, WIFI_ONLY, UNMETERED }

data class PhotoDownloadTarget(val albumName: String, val fileName: String, val mimeType: String, val motionPhoto: Boolean = false)

sealed interface TaskPayload {
    data class Upload(
        val source: LocalContentRef,
        val destination: RemotePath,
        val fileName: String,
        val motionPhoto: MotionPhotoUpload? = null,
        val sourceTime: FileTime? = null,
        /** Optional server gallery association; frozen with the destination when enqueued. */
        val albumId: String? = null,
        val sourceFileTimes: com.hea.cli.mobile.media.SourceFileTimes = com.hea.cli.mobile.media.SourceFileTimes(),
        val sourceMetadata: kotlinx.serialization.json.JsonObject? = null,
        /** Client-only capture-time evidence, never part of upload metadata. */
        val captureTimeEvidence: Map<String, String> = emptyMap(),
        /** Missing on older tasks; keep the original platform policy when replaying a create. */
        val keepBothOnConflict: Boolean? = null,
    ) : TaskPayload {
        init {
            if (motionPhoto != null) require(motionPhoto.source.image.content == source)
        }
    }
    data class Download(
        val request: DownloadRequest,
        val fileId: String?,
        val expectedRevision: String?,
        val motionPhoto: MotionPhotoDownload? = null,
        val photos: PhotoDownloadTarget? = null,
        val fileName: String? = null,
        val outputTree: String? = null,
        /** Frozen, account-local manifest keyed by the task's idempotency key. */
        val albumItems: Int? = null,
    ) : TaskPayload {
        init {
            require(fileName == null || validFileName(fileName))
            require(albumItems == null || (albumItems > 0 && photos != null && request.source is com.hea.cli.protocol.filecenter.DownloadSource.File && outputTree == null))
        }
        companion object {
            fun validFileName(name: String) = name.isNotEmpty() && name != "." && name != ".." &&
                name.none { it == '/' || it == '\\' || it.code < 32 }
        }
    }
    data class Backup(
        val kind: BackupKind, val policyId: String, val source: LocalContentRef,
        val sourceRevision: String, val destination: RemotePath, val fileName: String,
        val remoteFileId: String? = null,
        val remoteRevision: String? = null,
        val resumableOffset: Long = 0,
        val sourceTime: FileTime? = null,
        val sourceFileTimes: com.hea.cli.mobile.media.SourceFileTimes = com.hea.cli.mobile.media.SourceFileTimes(),
        val motionPhoto: MotionPhotoUpload? = null,
        val profile: com.hea.cli.mobile.backup.BackupProfile? = null,
        val recoverExisting: Boolean = false,
        val backupRoot: RemotePath? = null,
    ) : TaskPayload {
        init { require(motionPhoto == null || motionPhoto.source.image.content == source) }
    }
    data class AlbumMetadataBackup(
        val policyId: String,
        val albumId: String,
        val sourceRevision: String,
    ) : TaskPayload
    /** Monitoring a NAS job; stopping it requires an explicit remote command. */
    data class RemoteDownload(val remoteTaskId: String) : TaskPayload
}

data class TaskRef(val scope: AccountScope, val id: String)
data class TaskConstraints(
    val network: NetworkRequirement = NetworkRequirement.ANY,
    val chargingOnly: Boolean = false,
    val minimumBatteryPercent: Int? = null,
    val onlyWhenIdle: Boolean = false,
) {
    init { require(minimumBatteryPercent == null || minimumBatteryPercent in 0..100) }
}
data class RetryPolicy(val maxAttempts: Int = 3, val initialDelayMillis: Long = 1_000, val maxDelayMillis: Long = 60_000) {
    init { require(maxAttempts > 0 && initialDelayMillis >= 0 && maxDelayMillis >= initialDelayMillis) }
}

data class TaskRequest(
    val scope: AccountScope,
    val payload: TaskPayload,
    /** Local deduplication key; does not imply the server supports idempotent writes. */
    val idempotencyKey: String,
    val constraints: TaskConstraints = TaskConstraints(),
    val limits: TransferLimits = TransferLimits(),
    val retry: RetryPolicy = RetryPolicy(),
) {
    init { require(idempotencyKey.isNotBlank()) }
}

enum class TaskPhase { READING, EXTRACTING, TRANSFERRING, SYNCING }

data class TaskCheckpoint(
    val completedBytes: Long,
    val transferId: String? = null,
    val sourceRevision: String? = null,
    val remoteRevision: String? = null,
    val workContent: LocalContentRef? = null,
    /** Actual published path after server collision handling; present only after commit. */
    val remotePath: String? = null,
    /** Frozen metadata snapshot time; retrying a first chunk must not change its JSON body. */
    val metadataObservedAt: Long? = null,
    /** Frozen full first-request metadata and resolved gallery target; replay must preserve both. */
    val sourceMetadata: kotlinx.serialization.json.JsonObject? = null,
    val albumId: String? = null,
    val captureTimeEvidence: Map<String, String> = emptyMap(),
    val phase: TaskPhase = TaskPhase.TRANSFERRING,
    val publication: UploadPublication? = null,
    /** Successful prefix only. The rest of this checkpoint belongs to the next asset. */
    val albumSaved: Int? = null,
) {
    init { require(completedBytes >= 0) }
}

data class TaskRecord(
    val ref: TaskRef,
    val request: TaskRequest,
    val state: TaskState,
    val revision: Long,
    val attempts: Int = 0,
    val progress: TransferProgress? = null,
    val checkpoint: TaskCheckpoint? = null,
    val nextAttemptAtEpochMillis: Long? = null,
    /** Stable diagnostic code; display text is resolved by the shared i18n layer. */
    val failureCode: String? = null,
) {
    init { require(ref.scope == request.scope && revision >= 0 && attempts >= 0) }
}

/**
 * A platform execution window ending is not a failed business attempt. Keep
 * the latest durable checkpoint, release the claimed attempt and let the OS
 * window host wake the database queue again; business retry policy stays in the task.
 */
internal fun TaskRecord.yieldExecutionWindow(code: String): TaskRecord = copy(
    state = TaskState.RETRY_SCHEDULED,
    attempts = (attempts - 1).coerceAtLeast(0),
    nextAttemptAtEpochMillis = null,
    failureCode = code,
)
