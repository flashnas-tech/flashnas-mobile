package com.hea.cli.mobile.task

import com.hea.cli.protocol.filecenter.UploadRequest

/** Keep original provider time even when source bytes come from a staged/merged work file. */
fun TaskPayload.Upload.toUploadRequest(sizeBytes: Long?, mimeType: String? = null): UploadRequest = UploadRequest(
    destination = destination,
    fileName = fileName,
    mimeType = mimeType,
    sizeBytes = sizeBytes,
    motionPhotoMetadata = motionPhoto?.metadata,
    sourceTime = sourceTime,
)

fun TaskPayload.Backup.toUploadRequest(sizeBytes: Long?, mimeType: String? = null): UploadRequest = UploadRequest(
    destination = destination,
    fileName = fileName,
    mimeType = mimeType,
    sourceRevision = sourceRevision,
    sizeBytes = sizeBytes,
    sourceTime = sourceTime,
)
