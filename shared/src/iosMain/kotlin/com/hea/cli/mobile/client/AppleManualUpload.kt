package com.hea.cli.mobile.client

import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.JsonObject

/** Same session recovery as backup; only private file-source preparation differs. */
internal class AppleManualUpload(
    private val query: suspend (String) -> JsonObject,
    private val send: suspend (BinarySource, JsonObject, Long, Long, String?) -> JsonObject,
    private val published: suspend () -> Unit,
    private val logger: com.hea.cli.common.logging.Logger? = null,
) {
    suspend fun run(record: TaskRecord, file: String,
        checkpoint: suspend (TaskCheckpoint, TransferProgress) -> Unit): TaskExecutionResult {
        val payload = record.request.payload as TaskPayload.Upload
        var source: AppleFileSource? = null
        return UploadSessionRunner(logger).run(record, object : UploadSessionIo {
            override suspend fun query(uploadId: String) = decodeUploadSession(query.invoke(uploadId))
            override suspend fun prepare(checkpoint: suspend (TaskCheckpoint, TransferProgress) -> Unit): UploadPreparation {
                val input = withContext(Dispatchers.Default) { AppleFileSource(file) }
                source = input
                val revision = "${input.sizeBytes}:${AppleIO.modified(file)}"
                val saved = record.checkpoint ?: TaskCheckpoint(0)
                if (saved.sourceRevision != null && saved.sourceRevision != revision)
                    return UploadPreparation.Failed(TaskExecutionResult.Failed("upload_source_changed", false))
                return UploadPreparation.Ready(saved.copy(sourceRevision = revision, albumId = payload.albumId), input.sizeBytes)
            }
            override suspend fun verifyPrefix(status: UploadSessionStatus.Receiving): Boolean {
                if (status.prefixBytes == 0L) return true
                val reader = requireNotNull(source).open(0)
                return try {
                    val bytes = reader.read(status.prefixBytes.toInt()) ?: return false
                    bytes.size.toLong() == status.prefixBytes && sha256(bytes) == status.prefixSha256
                } finally { withContext(NonCancellable) { reader.close() } }
            }
            override suspend fun send(checkpoint: TaskCheckpoint, total: Long, count: Long,
                idempotencyKey: String, progress: suspend (TransferProgress) -> Unit): UploadSessionStatus {
                val input = source ?: object : BinarySource {
                    override val sizeBytes = total
                    override suspend fun open(offset: Long): BinaryReader = error("published upload has no source")
                }
                val metadata = if (checkpoint.transferId == null) fields(
                    "target" to fields("kind" to "path", "target" to ServerContract.target(payload.destination.value.trimEnd('/') + "/" + payload.fileName)),
                    "totalBytes" to total, "chunkBytes" to count,
                    "conflict" to if (payload.keepBothOnConflict == true) "autoRename" else "fail",
                    "album" to payload.albumId?.let { fields("albumId" to it) },
                ) else fields("uploadId" to checkpoint.transferId, "offsetBytes" to checkpoint.completedBytes, "chunkBytes" to count)
                return decodeUploadSession(send.invoke(input, metadata, checkpoint.completedBytes, count,
                    if (checkpoint.transferId == null) idempotencyKey else null))
            }
            override suspend fun recordPublication(receipt: UploadPublication) { published() }
        }, checkpoint)
    }
}
