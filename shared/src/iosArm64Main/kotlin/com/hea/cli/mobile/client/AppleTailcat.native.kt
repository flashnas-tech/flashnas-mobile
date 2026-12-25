@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class,
    kotlinx.coroutines.InternalCoroutinesApi::class, kotlinx.coroutines.DelicateCoroutinesApi::class,
    kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.hea.cli.mobile.client

import com.hea.cli.native.tailcat.*
import kotlinx.cinterop.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import platform.Foundation.NSLock

/** ABI calls never return supplier error strings to logs or callers. */
internal object TailcatNativeCalls {
    // A separate executor is essential: tc_close joins reads that can occupy the IO pool.
    private val teardown = CoroutineScope(SupervisorJob() + newSingleThreadContext("tailcat-close"))

    fun failure(status: Int, transferred: Long = 0): TailcatTransportFailure = TailcatTransportFailure(
        when (status) { TC_INVALID_ARGUMENT.toInt() -> "invalid_connection"; TC_CLOSED.toInt() -> "closed"
            TC_TIMEOUT.toInt() -> "timeout"; TC_CANCELLED.toInt() -> "cancelled"; else -> "network_failed" }, transferred)
    fun check(status: Int) { if (status != TC_OK.toInt()) throw failure(status) }
    fun handle(call: (CPointer<ULongVar>) -> Int): ULong = memScoped {
        val out = alloc<ULongVar>(); out.value = 0u
        check(call(out.ptr))
        if (out.value == 0uL) throw TailcatTransportFailure("invalid_response")
        out.value
    }
    fun closeAsync(raw: ULong): Deferred<Unit> = teardown.async {
        val status = tc_close(raw, null)
        if (status != TC_OK.toInt() && status != TC_CLOSED.toInt()) throw failure(status)
    }
    suspend fun close(raw: ULong) = withContext(NonCancellable) { closeAsync(raw).await() }

    /** Cancellation signals directly, but buffers/token remain owned until C returns.
     * NonCancellable retains a successful handle long enough to dispose it if cancellation wins.
     */
    suspend fun <T> call(timeoutMillis: Long, discard: suspend (T) -> Unit = {}, body: (ULong) -> T): T {
        require(timeoutMillis in 0..Long.MAX_VALUE / 1_000_000) { "invalid_timeout" }
        val caller = currentCoroutineContext()
        caller.ensureActive()
        val token = handle { tc_token_new(timeoutMillis * 1_000_000, it, null) }
        return withContext(NonCancellable) {
            val cancellation = caller[Job]?.invokeOnCompletion(onCancelling = true, invokeImmediately = true) {
                if (it != null) tc_token_cancel(token, null)
            }
            try {
                val result = withContext(Dispatchers.IO) { body(token) }
                if (!caller.isActive) { discard(result); caller.ensureActive() }
                result
            } catch (error: Exception) {
                caller.ensureActive()
                throw error
            } finally {
                cancellation?.dispose()
                tc_close(token, null)
            }
        }
    }
}

/** Explicit account-owner lifetime. No cleaner/GC action is needed for normal shutdown. */
internal class NativeHandle(raw: ULong) {
    private val lock = NSLock()
    private var value = raw
    private var closing: Deferred<Unit>? = null
    fun get(): ULong {
        lock.lock()
        try { if (value == 0uL) throw TailcatTransportFailure("closed"); return value }
        finally { lock.unlock() }
    }
    suspend fun close() = withContext(NonCancellable) {
        val task: Deferred<Unit>
        lock.lock()
        try {
            task = closing ?: TailcatNativeCalls.closeAsync(value).also { closing = it; value = 0u }
        } finally { lock.unlock() }
        task.await()
    }
}

internal actual suspend fun openAppleTailcat(connection: TailcatMaterial): AppleTailcatClient {
    if (connection.port !in 1..65535 || connection.capabilityForTransport().isEmpty()
        || connection.capabilityForTransport().length > 4096
        || connection.capabilityForTransport().any { it.code !in 33..126 }
        || connection.syncPort?.let { it !in 1..65535 || it == connection.port } == true)
        throw TailcatTransportFailure("invalid_connection")
    if (tc_abi_version() != 1u) throw TailcatTransportFailure("unsupported")
    val raw = TailcatNativeCalls.call(30_000, discard = { TailcatNativeCalls.close(it) }) {
        memScoped {
            val config = fields("address" to connection.capabilityForTransport()).toString()
            TailcatNativeCalls.handle { tc_client_new(config.cstr.ptr, it, null) }
        }
    }
    return NativeClient(NativeHandle(raw), connection.port, connection.syncPort)
}

private class NativeClient(private val owner: NativeHandle, private val port: Int,
    private val syncPort: Int?) : AppleTailcatClient {
    override suspend fun probePath(timeoutMillis: Long): TailcatPath {
        val client = owner.get()
        val path = TailcatNativeCalls.call(timeoutMillis) { token -> memScoped {
            val output = alloc<CPointerVar<ByteVar>>(); output.value = null
            try {
                TailcatNativeCalls.check(tc_client_disco_ping(client, token, output.ptr, null))
                val ptr = output.value ?: throw TailcatTransportFailure("invalid_response")
                // Bound before converting a supplier-allocated string into Kotlin memory.
                var size = 0
                while (size <= 4096 && ptr[size] != 0.toByte()) size++
                if (size !in 1..4096) throw TailcatTransportFailure("invalid_response")
                decodeTailcatPath(ptr.readBytes(size).decodeToString(throwOnInvalidSequence = true))
            } finally { tc_free(output.value) }
        } }
        owner.get()
        return path
    }
    override suspend fun dial(timeoutMillis: Long): AppleTailcatStream = dialPort(port, timeoutMillis)
    override suspend fun dialSync(timeoutMillis: Long): AppleTailcatStream =
        dialPort(syncPort ?: throw TailcatTransportFailure("sync_transport_unavailable"), timeoutMillis)
    private suspend fun dialPort(targetPort: Int, timeoutMillis: Long): AppleTailcatStream {
        val client = owner.get()
        val raw = TailcatNativeCalls.call(timeoutMillis, discard = { TailcatNativeCalls.close(it) }) { token ->
            TailcatNativeCalls.handle { tc_client_dial(client, token, targetPort.toUShort(), TC_TCP.toInt(), it, null) }
        }
        // Detect a parent close racing a successfully completed dial.
        try { owner.get() } catch (e: Exception) { TailcatNativeCalls.close(raw); throw e }
        return NativeStream(NativeHandle(raw))
    }
    override suspend fun close() = owner.close()
    override fun toString() = "AppleTailcatClient([redacted])"
}

internal class NativeStream(private val owner: NativeHandle) : AppleTailcatStream {
    private val reading = Mutex()
    private val writing = Mutex()
    private var eof = false
    private var pendingStatus: Int? = null
    override suspend fun read(timeoutMillis: Long): ByteArray = reading.withLock {
        val raw = owner.get()
        pendingStatus?.let { pendingStatus = null; throw TailcatNativeCalls.failure(it) }
        if (eof) return@withLock ByteArray(0)
        TailcatNativeCalls.call(timeoutMillis) { token -> memScoped {
            val buffer = ByteArray(65536)
            val count = alloc<ULongVar>(); count.value = 0u
            val status = buffer.usePinned { tc_conn_read(raw, token, it.addressOf(0), buffer.size.toULong(), count.ptr, null) }
            if (count.value > buffer.size.toULong()) throw TailcatTransportFailure("invalid_response")
            if (status == TC_EOF.toInt()) eof = true
            if (status != TC_OK.toInt() && status != TC_EOF.toInt()) {
                if (count.value == 0uL) throw TailcatNativeCalls.failure(status)
                pendingStatus = status
            }
            if (count.value == 0uL && status == TC_OK.toInt()) throw TailcatTransportFailure("invalid_response")
            buffer.copyOf(count.value.toInt())
        } }
    }
    override suspend fun write(bytes: ByteArray, timeoutMillis: Long) = writing.withLock {
        require(bytes.size <= 65536) { "chunk_too_large" }
        val raw = owner.get()
        TailcatNativeCalls.call(timeoutMillis) { token -> memScoped {
            var offset = 0
            bytes.usePinned { data ->
                val count = alloc<ULongVar>()
                while (offset < bytes.size) {
                    count.value = 0u
                    val status = tc_conn_write(raw, token, data.addressOf(offset), (bytes.size - offset).toULong(), count.ptr, null)
                    if (count.value > (bytes.size - offset).toULong()) throw TailcatTransportFailure("invalid_response", offset.toLong())
                    offset += count.value.toInt()
                    if (status != TC_OK.toInt()) throw TailcatNativeCalls.failure(status, offset.toLong())
                    if (count.value == 0uL) throw TailcatTransportFailure("network_failed", offset.toLong())
                }
            }
        } }
    }
    override suspend fun closeWrite(timeoutMillis: Long) = writing.withLock {
        val raw = owner.get()
        TailcatNativeCalls.call(timeoutMillis) { TailcatNativeCalls.check(tc_conn_close_write(raw, it, null)) }
    }
    override suspend fun close() = owner.close()
    override fun toString() = "AppleTailcatStream([redacted])"
}
