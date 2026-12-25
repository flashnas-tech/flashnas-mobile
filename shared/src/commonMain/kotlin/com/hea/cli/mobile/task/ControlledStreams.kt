package com.hea.cli.mobile.task

import com.hea.cli.protocol.common.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

class TransferBudgetExceeded : Exception("transfer_budget_exceeded")

/** Protocol adapters receive this bounded source instead of opening a file themselves. */
class ControlledSource(
    private val source: BinarySource,
    private val task: TaskRef,
    private val limits: TransferLimits,
    private val traffic: TrafficController,
    private val beforeRead: suspend () -> Unit = {},
) : BinarySource {
    override val sizeBytes: Long get() = source.sizeBytes
    override suspend fun open(offset: Long): BinaryReader {
        require(offset in 0..sizeBytes)
        val reader = source.open(offset)
        return object : BinaryReader {
            private var position = offset
            override suspend fun read(maxBytes: Int): ByteArray? {
                require(maxBytes > 0); currentCoroutineContext().ensureActive(); beforeRead()
                if (position == sizeBytes) return null
                val wanted = minOf(maxBytes.toLong(), 64 * 1024L, sizeBytes - position)
                val grant = traffic.acquire(task, wanted, limits)
                if (grant.bytes <= 0) throw TransferBudgetExceeded()
                val bytes = reader.read(grant.bytes.toInt()) ?: error("source_truncated")
                check(bytes.isNotEmpty() && bytes.size <= grant.bytes) { "source_chunk_invalid" }
                position += bytes.size
                return bytes
            }
            override suspend fun close() = reader.close()
        }
    }
}

/** The durable callback runs only after the platform sink fsyncs the chunk. */
class ControlledSink(
    private val sink: BinarySink,
    private val task: TaskRef,
    private val limits: TransferLimits,
    private val traffic: TrafficController,
    private val beforeWrite: suspend () -> Unit = {},
    private val durable: suspend (Long) -> Unit = {},
) : BinarySink {
    override suspend fun write(offset: Long, bytes: ByteArray) {
        require(offset >= 0 && bytes.isNotEmpty() && bytes.size <= 1024 * 1024 && offset <= Long.MAX_VALUE - bytes.size)
        var written = 0
        while (written < bytes.size) {
            currentCoroutineContext().ensureActive(); beforeWrite()
            val grant = traffic.acquire(task, minOf(64 * 1024L, (bytes.size - written).toLong()), limits)
            if (grant.bytes <= 0) throw TransferBudgetExceeded()
            val count = grant.bytes.toInt()
            sink.write(offset + written, bytes.copyOfRange(written, written + count))
            written += count
            durable(offset + written)
        }
    }
}
