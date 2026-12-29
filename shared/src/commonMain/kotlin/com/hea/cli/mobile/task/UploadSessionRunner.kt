package com.hea.cli.mobile.task

import com.hea.cli.protocol.common.TransferProgress
import com.hea.cli.common.logging.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

const val TASK_UPLOAD_CHUNK_BYTES = 4L * 1024 * 1024
const val TASK_UPLOAD_PREFIX_BYTES = 64L * 1024

/** Confirmed remote fact, not a second task or an endpoint binding. */
data class UploadPublication(
    val uploadId: String,
    val itemId: String?,
    val path: String,
    val sizeBytes: Long,
    val albumId: String? = null,
    val albumState: String? = null,
    val preparationComplete: Boolean = true,
) {
    init { require(uploadId.isNotBlank() && path.startsWith("/") && sizeBytes >= 0) }
}

sealed interface UploadSessionStatus {
    data class Receiving(val uploadId: String, val offset: Long, val total: Long,
        val prefixBytes: Long = 0, val prefixSha256: String? = null) : UploadSessionStatus
    data class Published(val receipt: UploadPublication) : UploadSessionStatus
    data class Deferred(val code: String) : UploadSessionStatus
    data class Rejected(val code: String) : UploadSessionStatus
}
sealed interface UploadPreparation {
    data class Ready(val checkpoint: TaskCheckpoint, val totalBytes: Long) : UploadPreparation
    /** A verified file does not imply an upload session or publication receipt. */
    data class Reused(val checkpoint: TaskCheckpoint, val itemId: String, val path: String,
        val sizeBytes: Long) : UploadPreparation
    data class Failed(val result: TaskExecutionResult) : UploadPreparation
}

/** Platform adapters provide protocol/stream IO; the same recovery engine is used on both platforms. */
interface UploadSessionIo {
    suspend fun query(uploadId: String): UploadSessionStatus
    suspend fun prepare(checkpoint: suspend (TaskCheckpoint, TransferProgress) -> Unit): UploadPreparation
    suspend fun recordExisting(file: UploadPreparation.Reused): Unit = error("unexpected_existing_file")
    suspend fun verifyPrefix(status: UploadSessionStatus.Receiving): Boolean
    suspend fun send(checkpoint: TaskCheckpoint, total: Long, count: Long, idempotencyKey: String,
        progress: suspend (TransferProgress) -> Unit): UploadSessionStatus
    /** Idempotent local mapping only. Must not create a new upload. */
    suspend fun recordPublication(receipt: UploadPublication)
}

class UploadSessionRunner(private val logger: Logger? = null) {
    suspend fun run(record: TaskRecord, io: UploadSessionIo,
        checkpoint: suspend (TaskCheckpoint, TransferProgress) -> Unit): TaskExecutionResult {
        val trace = BusinessDiagnostics(logger, "transfer.upload", mapOf("taskId" to record.ref.id, "attempt" to record.attempts.toString()))
        try {
            return runSession(record, io, trace, checkpoint).also { result ->
                when (result) {
                    TaskExecutionResult.Completed -> trace.completed()
                    TaskExecutionResult.SourceRemoved -> trace.event("source_removed", mapOf("code" to BACKUP_SOURCE_REMOVED))
                    is TaskExecutionResult.Failed -> trace.failed(result.code)
                    is TaskExecutionResult.Blocked -> trace.event("blocked", mapOf("state" to result.state.name, "code" to businessCode(result.code)))
                }
            }
        } catch (error: Exception) { trace.exception(error); throw error }
    }
    private suspend fun runSession(record: TaskRecord, io: UploadSessionIo, trace: BusinessDiagnostics,
        checkpoint: suspend (TaskCheckpoint, TransferProgress) -> Unit): TaskExecutionResult {
        var saved = record.checkpoint ?: TaskCheckpoint(0)
        var total = saved.publication?.sizeBytes ?: record.progress?.totalBytes
        var prepared = false
        suspend fun save(next: TaskCheckpoint, progress: TransferProgress = TransferProgress(next.completedBytes, total)) {
            checkpoint(next, progress) // durable CAS before changing the local recovery truth
            saved = next
        }
        suspend fun finish(receipt: UploadPublication): TaskExecutionResult {
            if (saved.transferId != null && saved.transferId != receipt.uploadId)
                return TaskExecutionResult.Failed("upload_session_mismatch", false)
            if (total != null && total != receipt.sizeBytes)
                return TaskExecutionResult.Failed("upload_size_mismatch", false)
            val photo = record.request.payload as? TaskPayload.Backup
            if (photo?.kind == BackupKind.PHOTO_BACKUP && saved.remoteRevision != null &&
                receipt.path != photo.destination.value.trimEnd('/') + "/" + photo.fileName)
                return TaskExecutionResult.Failed("backup_target_changed", false)
            trace.stage("publication")
            total = receipt.sizeBytes
            save(saved.copy(completedBytes = receipt.sizeBytes, transferId = receipt.uploadId,
                remotePath = receipt.path, publication = receipt, phase = TaskPhase.SYNCING))
            if (!receipt.preparationComplete) return TaskExecutionResult.Failed("upload_preparation_pending", true)
            trace.stage("association")
            val album = saved.albumId
            if (album != null && (receipt.albumId != album || receipt.albumState != "added"))
                return TaskExecutionResult.Failed("album_association_unconfirmed", true)
            if (record.request.payload is TaskPayload.Backup && receipt.itemId == null)
                return TaskExecutionResult.Failed("backup_item_id_missing", false)
            trace.stage("mapping")
            io.recordPublication(receipt)
            trace.event("mapping_saved")
            return TaskExecutionResult.Completed
        }
        trace.stage("recover", mapOf("offset" to saved.completedBytes.toString(), "published" to (saved.publication != null).toString(), "resumable" to (saved.transferId != null).toString()))
        saved.publication?.let { receipt ->
            if (receipt.preparationComplete && (saved.albumId == null ||
                    (receipt.albumId == saved.albumId && receipt.albumState == "added"))) return finish(receipt)
        }
        // Query BEFORE touching the source. Published tasks can finish after original media is removed.
        var state = saved.transferId?.let { trace.stage("query"); io.query(it) }
        var preparationRetried = false
        while (true) {
            currentCoroutineContext().ensureActive()
            when (val current = state) {
                is UploadSessionStatus.Published -> {
                    if (current.receipt.preparationComplete) return finish(current.receipt)
                    val persisted = finish(current.receipt)
                    if (persisted is TaskExecutionResult.Failed && !persisted.retryable) return persisted
                    if (preparationRetried) return persisted
                    // Already published: explicit completion retry has zero file bytes and needs no source.
                    preparationRetried = true
                    trace.stage("finalize")
                    state = io.send(saved, current.receipt.sizeBytes, 0, "mobile-${record.ref.id}") { }
                    continue
                }
                is UploadSessionStatus.Deferred -> return TaskExecutionResult.Failed(current.code, true)
                is UploadSessionStatus.Rejected -> return TaskExecutionResult.Failed(current.code, false)
                else -> Unit
            }
            if (!prepared) {
                trace.stage("prepare")
                when (val result = io.prepare { next, progress -> save(next, progress) }) {
                    is UploadPreparation.Failed -> return result.result
                    is UploadPreparation.Ready -> {
                        total = result.totalBytes
                        save(result.checkpoint)
                        prepared = true
                    }
                    is UploadPreparation.Reused -> {
                        val payload = record.request.payload as? TaskPayload.Backup
                        val next = result.checkpoint
                        if (payload?.kind != BackupKind.PHOTO_BACKUP || state != null || saved.transferId != null ||
                            next.transferId != null || next.publication != null || next.completedBytes != 0L ||
                            result.itemId.isBlank() || next.albumId.isNullOrBlank() || result.sizeBytes < 0 ||
                            result.path != payload.destination.value.trimEnd('/') + "/" + payload.fileName)
                            return TaskExecutionResult.Failed("invalid_backup_match", false)
                        total = result.sizeBytes
                        save(next.copy(remotePath = result.path, phase = TaskPhase.SYNCING))
                        trace.stage("mapping")
                        io.recordExisting(result)
                        trace.event("mapping_saved")
                        return TaskExecutionResult.Completed
                    }
                }
            }
            val size = requireNotNull(total)
            if (state is UploadSessionStatus.Receiving) {
                val receiving = state
                if (receiving.total != size || receiving.offset !in 0..size ||
                    (saved.transferId != null && saved.transferId != receiving.uploadId))
                    return TaskExecutionResult.Failed("upload_progress_invalid", false)
                trace.stage("verify_prefix", mapOf("offset" to receiving.offset.toString()))
                if (receiving.prefixBytes !in 0..minOf(size, TASK_UPLOAD_PREFIX_BYTES) ||
                    !io.verifyPrefix(receiving)) return TaskExecutionResult.Failed("upload_source_changed", false)
                save(saved.copy(transferId = receiving.uploadId, completedBytes = receiving.offset,
                    phase = TaskPhase.TRANSFERRING))
            }
            val count = minOf(TASK_UPLOAD_CHUNK_BYTES, size - saved.completedBytes)
            val before = saved.completedBytes
            trace.stage("send", mapOf("offset" to before.toString(), "bytes" to count.toString()))
            val sent = io.send(saved, size, count, "mobile-${record.ref.id}") { progress ->
                // Display can advance; only response-confirmed bytes enter the checkpoint.
                checkpoint(saved, progress)
            }
            // A replayed Create can discover an existing empty session after the first
            // chunk rolled back. Adopt/validate its ID in the next iteration, then send
            // Continue. Only an already-bound continuation must advance the offset.
            if (sent is UploadSessionStatus.Receiving && sent.offset <= before && saved.transferId != null)
                return TaskExecutionResult.Failed("upload_no_progress", true)
            state = sent
        }
    }
}

/** Local target is authoritative about fsync and publication; never append to a published file. */
enum class DownloadRecoveryAction { COMPLETE, COMMIT, RESTART, RESUME }
fun downloadRecoveryAction(directory: Boolean, committed: Boolean, durableBytes: Long,
    checkpoint: TaskCheckpoint?): DownloadRecoveryAction = when {
    committed -> DownloadRecoveryAction.COMPLETE
    checkpoint?.phase == TaskPhase.SYNCING && checkpoint.completedBytes == durableBytes -> DownloadRecoveryAction.COMMIT
    directory -> DownloadRecoveryAction.RESTART
    else -> DownloadRecoveryAction.RESUME
}
