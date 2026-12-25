@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hea.cli.mobile.client

import kotlinx.cinterop.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import platform.posix.*
import platform.darwin.inet_addr

/** Engine-owned loopback only; all descriptor operations stay on one serial dispatcher. */
internal class AppleSyncBridge(
    private val failure: (String) -> Unit = {},
    private val transfer: suspend (suspend (TailcatByteStream) -> Unit) -> Unit,
) {
    private val dispatcher = Dispatchers.Default.limitedParallelism(1)
    private val lifetime = SupervisorJob()
    private val scope = CoroutineScope(lifetime + dispatcher)
    private val listener = syncSocket()
    private var lastFailure: String? = null
    val address: String

    init {
        try {
            address = memScoped {
                val addr = alloc<sockaddr_in>()
                memset(addr.ptr, 0, sizeOf<sockaddr_in>().toULong())
                addr.sin_len = sizeOf<sockaddr_in>().toUByte()
                addr.sin_family = AF_INET.toUByte()
                addr.sin_addr.s_addr = inet_addr("127.0.0.1")
                check(bind(listener, addr.ptr.reinterpret(), sizeOf<sockaddr_in>().toUInt()) == 0) { "sync_bridge_bind_failed" }
                check(listen(listener, 4) == 0) { "sync_bridge_listen_failed" }
                val size = alloc<socklen_tVar>(); size.value = sizeOf<sockaddr_in>().toUInt()
                check(getsockname(listener, addr.ptr.reinterpret(), size.ptr) == 0) { "sync_bridge_address_failed" }
                // sockaddr_in's port occupies bytes 2..3 in network byte order.
                val portBytes = addr.ptr.reinterpret<UByteVar>()
                val port = (portBytes[2].toInt() shl 8) or portBytes[3].toInt()
                "tcp://127.0.0.1:$port"
            }
        } catch (error: Throwable) { platform.posix.close(listener); throw error }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val slots = Semaphore(4)
            try {
                while (isActive) {
                    slots.acquire()
                    var accepted = false
                    try {
                        val fd = acceptSocket(listener)
                        try { configureSyncSocket(fd) } catch (error: Throwable) { platform.posix.close(fd); throw error }
                        launch(start = CoroutineStart.UNDISPATCHED) {
                            var established = false
                            try {
                                transfer { stream -> established = true; lastFailure = null; pumpSyncSocket(fd, stream) }
                            } catch (error: CancellationException) { throw error }
                              catch (error: Exception) {
                                val kind = syncBridgeFailure(error, established)
                                if (lastFailure != kind) { lastFailure = kind; failure(kind) }
                            } finally { platform.posix.close(fd); slots.release() }
                        }
                        accepted = true
                    } finally { if (!accepted) slots.release() }
                }
            } catch (error: CancellationException) { throw error }
              catch (_: Exception) { failure("listener_failed") }
            finally { platform.posix.close(listener) }
        }
    }

    suspend fun close() = withContext(NonCancellable) { lifetime.cancelAndJoin() }
}

internal fun syncBridgeFailure(error: Exception, established: Boolean): String {
    val code = when (error) {
        is TailcatTransportFailure -> error.kind
        is ClientException -> error.code
        is IllegalStateException -> error.message
        else -> null
    }
    val safe = code?.takeIf { it in setOf("timeout", "closed", "cancelled", "network_failed",
        "sync_transport_unavailable", "identity_mismatch", "consent_required", "invalid_response",
        "sync_bridge_read_failed", "sync_bridge_write_failed") } ?: "unknown"
    return (if (established) "transfer_" else "connect_") + safe
}

private fun syncSocket(): Int {
    val fd = socket(AF_INET, SOCK_STREAM, 0)
    check(fd >= 0) { "sync_bridge_socket_failed" }
    try { configureSyncSocket(fd); return fd }
    catch (error: Throwable) { platform.posix.close(fd); throw error }
}

private fun configureSyncSocket(fd: Int) = memScoped {
    val flags = fcntl(fd, F_GETFL, 0)
    check(flags >= 0 && fcntl(fd, F_SETFL, flags or O_NONBLOCK) == 0) { "sync_bridge_socket_failed" }
    val yes = alloc<IntVar>(); yes.value = 1
    check(setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, yes.ptr, sizeOf<IntVar>().toUInt()) == 0) { "sync_bridge_socket_failed" }
}

private fun socketWouldWait(): Boolean = errno == EAGAIN || errno == EWOULDBLOCK || errno == EINTR

private suspend fun acceptSocket(listener: Int): Int {
    while (true) {
        currentCoroutineContext().ensureActive()
        val fd = accept(listener, null, null)
        if (fd >= 0) return fd
        check(socketWouldWait()) { "sync_bridge_accept_failed" }
        delay(20)
    }
}

private suspend fun pumpSyncSocket(fd: Int, stream: TailcatByteStream) = coroutineScope {
    val outbound = async {
        val buffer = ByteArray(65_536)
        while (true) {
            ensureActive()
            val count = buffer.usePinned { recv(fd, it.addressOf(0), buffer.size.toULong(), 0) }.toInt()
            when {
                count == 0 -> { stream.closeWrite(15_000); break }
                count > 0 -> stream.write(buffer.copyOf(count), 30_000)
                socketWouldWait() -> delay(10)
                else -> error("sync_bridge_read_failed")
            }
        }
    }
    val inbound = async {
        while (true) {
            ensureActive()
            val bytes = try { stream.read(30_000) }
            catch (error: TailcatTransportFailure) { if (error.kind == "timeout") continue else throw error }
            if (bytes.isEmpty()) { shutdown(fd, SHUT_WR); break }
            var offset = 0
            while (offset < bytes.size) {
                ensureActive()
                val count = bytes.usePinned { send(fd, it.addressOf(offset), (bytes.size - offset).toULong(), 0) }.toInt()
                when {
                    count > 0 -> offset += count
                    count < 0 && socketWouldWait() -> delay(10)
                    else -> error("sync_bridge_write_failed")
                }
            }
        }
    }
    awaitAll(outbound, inbound)
    Unit
}
