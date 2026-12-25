package com.hea.cli.protocol.filecenter

import com.hea.cli.protocol.common.RemotePath
import com.hea.cli.protocol.common.ProtocolFailure

sealed interface DownloadSource {
    data class File(val path: RemotePath) : DownloadSource
    data class Directory(val path: RemotePath) : DownloadSource
    data class Album(val id: String) : DownloadSource {
        init { require(id.isNotBlank() && id !in setOf(".", "..") && id.none { it == '/' || it == '\\' || it.code < 32 }) }
    }
}

enum class ArchiveFormat { ZIP }

data class ArchiveOptions(
    val format: ArchiveFormat = ArchiveFormat.ZIP,
    val fileName: String? = null,
) {
    init {
        fileName?.let {
            require(it.isNotBlank())
            require('/' !in it && '\\' !in it)
        }
    }
}

data class UploadRequest(
    val destination: RemotePath,
    val fileName: String,
    val mimeType: String? = null,
    val overwrite: Boolean = false,
    /** Provider revision used for incremental probing; it is not a transport token. */
    val sourceRevision: String? = null,
    /** Optional known digest. The source is still streamed when a digest is required. */
    val sourceChecksum: String? = null,
    val sizeBytes: Long? = null,
    /** The source is still one merged JPEG/HEIC payload on the wire. */
    val motionPhotoMetadata: MotionPhotoMetadata? = null,
    /** Core adapter maps epochMillis to creationTimestamp (decimal milliseconds).
     * Core currently restores file mtime with it; it is not an EXIF override.
     * Unknown is omitted. origin is local evidence and is not sent to core.
     */
    val sourceTime: FileTime? = null,
) {
    init {
        require(fileName.isNotBlank())
        require('/' !in fileName && '\\' !in fileName)
        require(sizeBytes == null || sizeBytes >= 0)
    }
}

data class UploadSession(
    val transferId: String,
    val request: UploadRequest,
    val resumeFromByte: Long = 0,
    val remoteFileId: String? = null,
    val remoteRevision: String? = null,
    val expiresAtEpochMillis: Long? = null,
) {
    init {
        require(transferId.isNotBlank())
        require(resumeFromByte >= 0)
        require(request.sizeBytes == null || resumeFromByte <= request.sizeBytes)
    }
}

data class UploadCheckpoint(
    val sessionId: String,
    val completedBytes: Long,
    val sourceRevision: String? = null,
) {
    init {
        require(sessionId.isNotBlank())
        require(completedBytes >= 0)
    }
}

data class UploadResult(
    val file: FileEntry,
    val completedBytes: Long,
    val checksum: String? = null,
    val skippedAsExisting: Boolean = false,
) {
    init { require(completedBytes >= 0) }
}

data class UploadProbe(
    val exists: Boolean,
    val complete: Boolean = false,
    val remoteFileId: String? = null,
    val remoteRevision: String? = null,
    val remoteSizeBytes: Long? = null,
    val remoteChecksum: String? = null,
    val resumableOffset: Long = 0,
) {
    init {
        require(!complete || exists)
        require(resumableOffset >= 0)
        require(remoteSizeBytes == null || remoteSizeBytes >= 0)
        require(remoteSizeBytes == null || resumableOffset <= remoteSizeBytes)
    }
}

data class DownloadRequest(
    val source: DownloadSource,
    /** Required for directory downloads; omitted for a single file. */
    val archive: ArchiveOptions? = null,
) {
    init { require((source !is DownloadSource.File) == (archive != null)) }
}

/** Stable server-side snapshot used to make a resumed ZIP byte range meaningful. */
data class DownloadSession(
    val transferId: String,
    val request: DownloadRequest,
    val totalBytes: Long?,
    val archiveFingerprint: String?,
    val expiresAtEpochMillis: Long? = null,
) {
    init {
        require(transferId.isNotBlank())
        require(totalBytes == null || totalBytes >= 0)
    }
}

data class DownloadCheckpoint(
    val sessionId: String,
    val completedBytes: Long,
    val archiveFingerprint: String? = null,
) {
    init {
        require(sessionId.isNotBlank())
        require(completedBytes >= 0)
    }
}

data class DownloadResult(
    val session: DownloadSession,
    val completedBytes: Long,
    val contentLength: Long?,
    val checksum: String? = null,
) {
    init {
        require(completedBytes >= 0)
        require(contentLength == null || contentLength >= 0)
    }
}

data class DownloadPrepareFailure(val reason: ProtocolFailure, val retryable: Boolean)
