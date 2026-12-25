@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hea.cli.mobile.client

import com.hea.cli.fs.ContentRef
import com.hea.cli.fs.RemoteContent
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.TransferProgress
import kotlinx.coroutines.*
import platform.Foundation.*

/** Private task target. The DB checkpoint follows fsync and precedes atomic publication. */
internal class AppleFileDownload(private val open: suspend () -> RemoteContent) {
    suspend fun run(record: TaskRecord, file: String,
        checkpoint: suspend (TaskCheckpoint, TransferProgress) -> Unit) {
        val part = "$file.part"
        var saved = record.checkpoint ?: TaskCheckpoint(0, workContent = ContentRef(record.ref.id))
        if (saved.workContent != null && saved.workContent.id != record.ref.id) fail("invalid_download_target")
        withContext(Dispatchers.Default) { AppleIO.mkdir(file.substringBeforeLast('/')) }
        // SYNCING is durable only after the complete bytes reached disk. A rename can precede
        // the task's final DB write; replay must not delete or download the published result.
        if (saved.phase == TaskPhase.SYNCING) {
            withContext(Dispatchers.Default) {
                if (AppleIO.regular(file)) {
                    if (AppleIO.size(file) != saved.completedBytes) fail("download_target_changed")
                } else {
                    if (!AppleIO.regular(part) || AppleIO.size(part) != saved.completedBytes) fail("download_target_changed")
                    AppleIO.move(part, file)
                }
            }
            return
        }
        val content = open()
        val total = content.sizeBytes
        if (saved.completedBytes > total) fail("download_target_changed")
        if (saved.completedBytes > 0 && (saved.remoteRevision == null || saved.remoteRevision != content.revision))
            fail("source_changed")
        saved = saved.copy(remoteRevision = content.revision, workContent = ContentRef(record.ref.id))
        val handle = withContext(Dispatchers.Default) {
            if (AppleIO.regular(file)) fail("download_target_changed")
            if (saved.completedBytes > 0 && (!AppleIO.regular(part) || AppleIO.size(part) < saved.completedBytes))
                fail("download_target_changed")
            val target = if (AppleIO.regular(part)) NSFileHandle.fileHandleForWritingAtPath(part)
                ?: fail("storage_write_failed") else AppleIO.openWrite(part)
            try {
                if (!target.truncateAtOffset(saved.completedBytes.toULong(), null)) fail("storage_write_failed")
                AppleIO.seek(target, saved.completedBytes)
                target
            } catch (error: Throwable) { AppleIO.close(target); throw error }
        }
        try {
            checkpoint(saved, TransferProgress(saved.completedBytes, total))
            val reader = content.source.open(saved.completedBytes)
            try {
                var position = saved.completedBytes
                while (position < total) {
                    currentCoroutineContext().ensureActive()
                    val count = minOf(1024 * 1024L, total - position).toInt()
                    val bytes = reader.read(count) ?: fail("content_truncated")
                    if (bytes.isEmpty() || bytes.size > count) fail("invalid_content_chunk")
                    withContext(Dispatchers.Default) { AppleIO.write(handle, bytes); AppleIO.sync(handle) }
                    position += bytes.size
                    saved = saved.copy(completedBytes = position)
                    checkpoint(saved, TransferProgress(position, total))
                }
                withContext(Dispatchers.Default) { AppleIO.sync(handle) }
                saved = saved.copy(phase = TaskPhase.SYNCING)
                checkpoint(saved, TransferProgress(total, total))
            } finally { withContext(NonCancellable) { reader.close() } }
        } finally { withContext(NonCancellable + Dispatchers.Default) { AppleIO.close(handle) } }
        currentCoroutineContext().ensureActive()
        withContext(Dispatchers.Default) { AppleIO.move(part, file) }
    }
}
