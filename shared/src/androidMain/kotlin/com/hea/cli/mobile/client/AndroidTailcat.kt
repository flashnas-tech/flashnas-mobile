@file:OptIn(kotlinx.coroutines.InternalCoroutinesApi::class)

package com.hea.cli.mobile.client

import com.hea.cli.tailcat.NativeTailcat
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.Executors

/** JNI boundary. Test doubles exercise races without loading an Android library on the host. */
internal interface AndroidTailcatApi {
    fun abiVersion(): Int
    fun token(nanos: Long): LongArray
    fun cancel(token: Long): Int
    fun close(handle: Long): Int
    fun client(config: ByteArray): LongArray
    fun dial(client: Long, token: Long, port: Int): LongArray
    fun probePath(client: Long, token: Long, bytes: ByteArray): Long
    fun read(stream: Long, token: Long, bytes: ByteArray, offset: Int, length: Int): Long
    fun write(stream: Long, token: Long, bytes: ByteArray, offset: Int, length: Int): Long
    fun closeWrite(stream: Long, token: Long): Int
}

private object JniTailcatApi : AndroidTailcatApi {
    override fun abiVersion() = NativeTailcat.abiVersion()
    override fun token(nanos: Long) = NativeTailcat.token(nanos)
    override fun cancel(token: Long) = NativeTailcat.cancel(token)
    override fun close(handle: Long) = NativeTailcat.close(handle)
    override fun client(config: ByteArray) = NativeTailcat.client(config)
    override fun dial(client: Long, token: Long, port: Int) = NativeTailcat.dial(client, token, port)
    override fun probePath(client: Long, token: Long, bytes: ByteArray) = NativeTailcat.probePath(client, token, bytes)
    override fun read(stream: Long, token: Long, bytes: ByteArray, offset: Int, length: Int) =
        NativeTailcat.read(stream, token, bytes, offset, length)
    override fun write(stream: Long, token: Long, bytes: ByteArray, offset: Int, length: Int) =
        NativeTailcat.write(stream, token, bytes, offset, length)
    override fun closeWrite(stream: Long, token: Long) = NativeTailcat.closeWrite(stream, token)
}

// Closing a parent joins blocked IO: never enqueue it behind those same blocked calls.
private val tailcatTeardown by lazy {
    CoroutineScope(SupervisorJob() + Executors.newSingleThreadExecutor { task ->
        Thread(task, "tailcat-close").apply { isDaemon = true }
    }.asCoroutineDispatcher())
}

internal class AndroidTailcatCalls(val api: AndroidTailcatApi) {
    fun failure(status: Int, transferred: Long = 0) = TailcatTransportFailure(when (status) {
        1 -> "invalid_connection"; 2 -> "closed"; 3 -> "timeout"; 4 -> "cancelled"; else -> "network_failed"
    }, transferred)
    fun check(status: Int) { if (status != 0) throw failure(status) }
    fun handle(result: LongArray): Long {
        if (result.size != 2) throw TailcatTransportFailure("invalid_response")
        check(result[0].toInt())
        if (result[1] == 0L) throw TailcatTransportFailure("invalid_response")
        return result[1]
    }
    fun closeAsync(raw: Long) = tailcatTeardown.async {
        val status = api.close(raw)
        if (status != 0 && status != 2) throw failure(status)
    }
    suspend fun close(raw: Long) = withContext(NonCancellable) { closeAsync(raw).await() }

    suspend fun <T> call(timeoutMillis: Long, discard: suspend (T) -> Unit = {}, body: (Long) -> T): T {
        require(timeoutMillis in 0..Long.MAX_VALUE / 1_000_000) { "invalid_timeout" }
        val caller = currentCoroutineContext()
        caller.ensureActive()
        val token = handle(api.token(timeoutMillis * 1_000_000))
        return withContext(NonCancellable) {
            val cancellation = caller[Job]?.invokeOnCompletion(onCancelling = true, invokeImmediately = true) {
                if (it != null) api.cancel(token)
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
                api.close(token)
            }
        }
    }
}

internal class AndroidTailcatHandle(raw: Long, private val calls: AndroidTailcatCalls) {
    private var value = raw
    private var closing: Deferred<Unit>? = null
    @Synchronized fun get(): Long = value.takeIf { it != 0L } ?: throw TailcatTransportFailure("closed")
    suspend fun close() = withContext(NonCancellable) {
        val task = synchronized(this@AndroidTailcatHandle) {
            closing ?: calls.closeAsync(value).also { closing = it; value = 0 }
        }
        task.await()
    }
}

internal suspend fun openAndroidTailcat(material: TailcatMaterial,
    api: AndroidTailcatApi = JniTailcatApi): TailcatByteClient {
    val capability = material.capabilityForTransport()
    if (material.port !in 1..65535 || capability.isEmpty() || capability.length > 4096 ||
        capability.any { it.code !in 33..126 }) throw TailcatTransportFailure("invalid_connection")
    if (api.abiVersion() != 1) throw TailcatTransportFailure("unsupported")
    val calls = AndroidTailcatCalls(api)
    val raw = calls.call(30_000, discard = { calls.close(it) }) {
        calls.handle(api.client(fields("address" to capability).toString().encodeToByteArray()))
    }
    return AndroidTailcatClient(AndroidTailcatHandle(raw, calls), material.port, calls, material.syncPort)
}

private class AndroidTailcatClient(private val owner: AndroidTailcatHandle, private val port: Int,
    private val calls: AndroidTailcatCalls, private val syncPort: Int?) : TailcatByteClient {
    override suspend fun probePath(timeoutMillis: Long): TailcatPath {
        val client = owner.get()
        val path = calls.call(timeoutMillis) { token ->
            val bytes = ByteArray(4096)
            val result = calls.api.probePath(client, token, bytes)
            calls.check((result ushr 32).toInt())
            val count = result and 0xffffffffL
            if (count !in 1..4096) throw TailcatTransportFailure("invalid_response")
            try { decodeTailcatPath(bytes.decodeToString(0, count.toInt(), throwOnInvalidSequence = true)) }
            finally { bytes.fill(0) }
        }
        owner.get()
        return path
    }
    override suspend fun dial(timeoutMillis: Long): TailcatByteStream = dialPort(port,timeoutMillis)
    override suspend fun dialSync(timeoutMillis: Long): TailcatByteStream =
        dialPort(syncPort ?: throw TailcatTransportFailure("sync_transport_unavailable"),timeoutMillis)
    private suspend fun dialPort(port:Int,timeoutMillis:Long):TailcatByteStream {
        val client = owner.get()
        val raw = calls.call(timeoutMillis, discard = { calls.close(it) }) {
            calls.handle(calls.api.dial(client, it, port))
        }
        try { owner.get() } catch (error: Exception) { calls.close(raw); throw error }
        return AndroidTailcatStream(AndroidTailcatHandle(raw, calls), calls)
    }
    override suspend fun close() = owner.close()
    override fun toString() = "TailcatByteClient([redacted])"
}

internal class AndroidTailcatStream(private val owner: AndroidTailcatHandle,
    private val calls: AndroidTailcatCalls) : TailcatByteStream {
    private val reading = Mutex()
    private val writing = Mutex()
    private var eof = false
    private var pendingStatus: Int? = null
    override suspend fun read(timeoutMillis: Long): ByteArray = reading.withLock {
        val raw = owner.get()
        pendingStatus?.let { pendingStatus = null; throw calls.failure(it) }
        if (eof) return@withLock ByteArray(0)
        calls.call(timeoutMillis) { token ->
            val buffer = ByteArray(65536)
            val result = calls.api.read(raw, token, buffer, 0, buffer.size)
            val status = (result ushr 32).toInt()
            val count = result and 0xffffffffL
            if (count > buffer.size) throw TailcatTransportFailure("invalid_response")
            if (status == 6) eof = true
            if (status != 0 && status != 6) {
                if (count == 0L) throw calls.failure(status)
                pendingStatus = status
            }
            if (count == 0L && status == 0) throw TailcatTransportFailure("invalid_response")
            buffer.copyOf(count.toInt())
        }
    }
    override suspend fun write(bytes: ByteArray, timeoutMillis: Long) = writing.withLock {
        require(bytes.size <= 65536) { "chunk_too_large" }
        val raw = owner.get()
        calls.call(timeoutMillis) { token ->
            var offset = 0
            while (offset < bytes.size) {
                val result = calls.api.write(raw, token, bytes, offset, bytes.size - offset)
                val status = (result ushr 32).toInt()
                val count = result and 0xffffffffL
                if (count > bytes.size - offset) throw TailcatTransportFailure("invalid_response", offset.toLong())
                offset += count.toInt()
                if (status != 0) throw calls.failure(status, offset.toLong())
                if (count == 0L) throw TailcatTransportFailure("network_failed", offset.toLong())
            }
        }
    }
    override suspend fun closeWrite(timeoutMillis: Long) = writing.withLock {
        val raw = owner.get()
        calls.call(timeoutMillis) { calls.check(calls.api.closeWrite(raw, it)) }
    }
    override suspend fun close() = owner.close()
    override fun toString() = "TailcatByteStream([redacted])"
}
