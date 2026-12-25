package com.hea.cli.mobile.interaction

import com.hea.cli.protocol.common.OperationReceipt
import com.hea.cli.protocol.common.Outcome
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.protocol.filecenter.FileTime

/** Platform-facing interactions which are not server protocol contracts. */

enum class MediaKind { IMAGE, VIDEO, AUDIO, LIVE_PHOTO, OTHER }

enum class MediaAccessState { FULL, SELECTED, LEGACY, DENIED }

data class LocalAlbum(
    val id: String,
    val name: String,
    val imageCount: Int = 0,
    val videoCount: Int = 0,
)

data class LocalMedia(
    val contentId: String,
    val kind: MediaKind,
    val name: String,
    val sizeBytes: Long? = null,
    val takenAt: String? = null,
    /** Opaque provider reference; never an absolute path. */
    val sourceRef: String? = null,
    val sourceRevision: String? = null,
    val motionPhotoEvidence: String? = null,
    /** Client-resolved album time: capture first, original local time otherwise (MediaTime).
     * Normally available; null describes an incomplete provider record, never today's date.
     * Transport maps this to media.capturedAt, never server filesystem times.
     */
    val uploadTime: FileTime? = null,
    val sourceFileTimes: com.hea.cli.mobile.media.SourceFileTimes = com.hea.cli.mobile.media.SourceFileTimes(),
    /** Metadata-only candidate; not a claim that this resource is a Motion Photo. */
    val motionCandidate: com.hea.cli.mobile.media.MotionPhotoCandidate? = null,
    /** Android provider volume + relative directory; null when unavailable, never guess a root. */
    val backupDirectory: List<String>? = null,
)

interface LocalMediaInteractions {
    suspend fun accessState(): MediaAccessState
    suspend fun requestAccess(): MediaAccessState
    suspend fun listAlbums(): List<LocalAlbum>
    suspend fun listMedia(albumId: String, page: Int = 1, pageSize: Int = 200): List<LocalMedia>
}

data class DiagnosticBundle(val contentId: String, val sizeBytes: Long)

interface DiagnosticsInteractions {
    /** Export only this account's diagnostics and redacted process-level events. */
    suspend fun exportLogs(scope: AccountScope): Outcome<DiagnosticBundle>
    suspend fun uploadLogs(scope: AccountScope, remark: String): Outcome<OperationReceipt>
}
