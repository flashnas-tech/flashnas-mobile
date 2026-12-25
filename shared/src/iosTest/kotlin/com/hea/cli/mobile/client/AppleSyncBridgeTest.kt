@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hea.cli.mobile.client

import kotlinx.cinterop.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import platform.posix.*
import platform.darwin.inet_addr
import kotlin.test.*

class AppleSyncBridgeTest {

    @Test fun failureDiagnosticsNeverExposeUnknownExceptionText() {
        assertEquals("connect_unknown", syncBridgeFailure(ClientException("private-path-token"), false))
        assertEquals("transfer_unknown", syncBridgeFailure(IllegalStateException("private-path-token"), true))
        assertEquals("connect_timeout", syncBridgeFailure(TailcatTransportFailure("timeout"), false))
        assertEquals("transfer_sync_bridge_read_failed", syncBridgeFailure(IllegalStateException("sync_bridge_read_failed"), true))
    }

    @Test fun loopbackCopiesBytesAndHalfCloseStillReceivesReply() = runBlocking {
        val finished = CompletableDeferred<Unit>()
        val bridge = AppleSyncBridge { block ->
            val chunks = Channel<ByteArray>(2)
            try {
                block(object : TailcatByteStream {
                    override suspend fun write(bytes: ByteArray, timeoutMillis: Long) { chunks.send(bytes) }
                    override suspend fun read(timeoutMillis: Long) = chunks.receive()
                    override suspend fun closeWrite(timeoutMillis: Long) { chunks.send(byteArrayOf(7, 8, 9)); chunks.send(ByteArray(0)) }
                    override suspend fun close() {}
                })
            } finally { chunks.close(); finished.complete(Unit) }
        }
        val fd = connectSyncTestSocket(bridge.address)
        try {
            withTimeout(5_000) {
                val payload = ByteArray(8192) { (it % 251).toByte() }
                var sent = 0
                while (sent < payload.size) {
                    val n = payload.usePinned { send(fd, it.addressOf(sent), (payload.size - sent).toULong(), 0) }.toInt()
                    if (n > 0) sent += n else { check(errno == EAGAIN || errno == EWOULDBLOCK); delay(10) }
                }
                assertEquals(0, shutdown(fd, SHUT_WR))
                val reply = ArrayList<Byte>(); val buffer = ByteArray(4096)
                while (true) {
                    val n = buffer.usePinned { recv(fd, it.addressOf(0), buffer.size.toULong(), 0) }.toInt()
                    if (n == 0) break
                    if (n > 0) reply.addAll(buffer.take(n)) else { check(errno == EAGAIN || errno == EWOULDBLOCK); delay(10) }
                }
                assertContentEquals(payload + byteArrayOf(7, 8, 9), reply.toByteArray())
                finished.await()
            }
        } finally { close(fd); bridge.close(); bridge.close() }
    }

    @Test fun fourStreamLimitAndCancellationCloseIdleConnections() = runBlocking {
        val started = Channel<Unit>(8); val stopped = Channel<Unit>(8)
        val bridge = AppleSyncBridge {
            started.send(Unit)
            try { awaitCancellation() } finally { stopped.trySend(Unit) }
        }
        val peers = mutableListOf<Int>()
        try {
            repeat(5) { peers += connectSyncTestSocket(bridge.address) }
            withTimeout(5_000) { repeat(4) { started.receive() } }
            assertNull(withTimeoutOrNull(100) { started.receive() })
            withTimeout(3_000) { bridge.close() }
            repeat(4) { assertTrue(stopped.tryReceive().isSuccess) }
            assertTrue(started.tryReceive().isFailure)
        } finally { peers.forEach { close(it) }; bridge.close() }
        // Even immediate closure must dispose the listener before launch gets scheduled.
        repeat(10) { withTimeout(3_000) { AppleSyncBridge { awaitCancellation() }.close() } }
    }
}

internal fun connectSyncTestSocket(address: String): Int = memScoped {
        assertTrue(address.startsWith("tcp://127.0.0.1:"))
        val fd = socket(AF_INET, SOCK_STREAM, 0)
        check(fd >= 0)
        try {
            val addr = alloc<sockaddr_in>(); memset(addr.ptr, 0, sizeOf<sockaddr_in>().toULong())
            addr.sin_len = sizeOf<sockaddr_in>().toUByte(); addr.sin_family = AF_INET.toUByte()
            addr.sin_addr.s_addr = inet_addr("127.0.0.1")
            val port = address.substringAfterLast(':').toInt()
            val portBytes = addr.ptr.reinterpret<UByteVar>()
            portBytes[2] = (port shr 8).toUByte(); portBytes[3] = port.toUByte()
            check(connect(fd, addr.ptr.reinterpret(), sizeOf<sockaddr_in>().toUInt()) == 0)
            check(fcntl(fd, F_SETFL, fcntl(fd, F_GETFL, 0) or O_NONBLOCK) == 0)
            val yes = alloc<IntVar>(); yes.value = 1
            check(setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, yes.ptr, sizeOf<IntVar>().toUInt()) == 0)
            fd
        } catch (error: Throwable) { close(fd); throw error }
    }

