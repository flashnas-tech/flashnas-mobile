package com.hea.cli.fs

import com.hea.cli.protocol.common.BinaryReader
import com.hea.cli.protocol.common.BinarySource
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Optional platform storage capability; partial work is never returned by content(). */
interface FsStreamingStore : FsLocalStore {
    @Throws(Exception::class)
    suspend fun source(ref: ContentRef): BinarySource
    @Throws(Exception::class)
    suspend fun beginContent(path: AccessPath, variant: FsContentVariant, metadata: RemoteContent): FsContentWriter
}

interface FsContentWriter {
    @Throws(Exception::class)
    suspend fun append(bytes: ByteArray)
    /** Atomic publication in protected storage, only after exact length validation. */
    @Throws(Exception::class)
    suspend fun commit(): ContentRef
    @Throws(Exception::class)
    suspend fun abort()
}

/** Native transport implements wire encoding; Fs owns the public upload entry. */
interface FsUploadRemote : FsRemoteSource {
    @Throws(Exception::class)
    suspend fun upload(destination: AccessPath, fileName: String, source: BinarySource): FsResult<Unit>
}

/** Cache a complete sequential read. Seeking readers retain no misleading complete snapshot. */
internal class RetainingSource(
    private val content: RemoteContent,
    private val begin: suspend () -> FsContentWriter,
    private val publish: suspend (FsContentWriter) -> Unit,
) : BinarySource {
    override val sizeBytes = content.sizeBytes
    init { require(sizeBytes >= 0 && content.source.sizeBytes == sizeBytes) }
    override suspend fun open(offset: Long): BinaryReader {
        require(offset in 0..sizeBytes)
        val input = content.source.open(offset)
        val writer = try { if (offset == 0L) begin() else null }
        catch (error: Exception) { input.close(); throw error }
        return object : BinaryReader {
            private var position = offset
            private var committed = false
            private var closed = false
            override suspend fun read(maxBytes: Int): ByteArray? {
                check(!closed)
                require(maxBytes > 0)
                currentCoroutineContext().ensureActive()
                if (position == sizeBytes) {
                    if (writer != null && !committed) { publish(writer); committed = true }
                    return null
                }
                val limit = minOf(maxBytes.toLong(), 65_536L, sizeBytes - position).toInt()
                val bytes = input.read(limit) ?: error("content_truncated")
                check(bytes.isNotEmpty() && bytes.size <= limit) { "invalid_content_chunk" }
                writer?.append(bytes)
                position += bytes.size
                if (position == sizeBytes && writer != null && !committed) {
                    currentCoroutineContext().ensureActive()
                    publish(writer)
                    committed = true
                }
                return bytes
            }
            override suspend fun close() {
                if (closed) return
                closed = true
                withContext(NonCancellable) {
                    try { input.close() } finally { if (!committed) writer?.abort() }
                }
            }
        }
    }
}
