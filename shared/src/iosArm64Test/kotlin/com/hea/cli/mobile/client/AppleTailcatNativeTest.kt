@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package com.hea.cli.mobile.client

import com.hea.cli.common.scope.*
import com.hea.cli.native.tailcat.*
import kotlinx.cinterop.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import platform.Foundation.*
import kotlin.test.*

/** Explicit isolated relay fixture only; no user installation or public network. */
class AppleTailcatNativeTest {
    private val scope = AccountScope(ServerIdentity("fixture-nas"), "fixture-user")
    private suspend fun fixture() = tailcatNativeFixture(scope)
    @Test fun invalidInputsFailWithoutNetworkAndErrorsAreSafe() = runBlocking {
        val error = assertFailsWith<TailcatTransportFailure> {
            openAppleTailcat(TailcatConnection(scope, 1234, "PRIVATE_INVALID_ADDRESS"))
        }
        assertFalse(error.toString().contains("PRIVATE"))
        assertEquals("invalid_connection", error.kind)
        assertFailsWith<TailcatTransportFailure> { openAppleTailcat(TailcatConnection(scope, 65536, "private")) }
        for (port in listOf(0, 65536, 1234)) {
            assertEquals("invalid_connection", assertFailsWith<TailcatTransportFailure> {
                openAppleTailcat(TailcatConnection(scope, 1234, "private", port))
            }.kind)
        }
        Unit
    }
    @Test fun protectedSyncPortUsesSameOwnerAndReportsActualPath() = runBlocking {
        withTimeout(60_000) {
            val f = fixture()
            val connection = TailcatConnection(scope, 38998, f.connection.capabilityForTransport(), 38999)
            val client = openAppleTailcat(connection)
            try {
                val peer = async(Dispatchers.Default) {
                    val stream = f.accept()
                    try {
                        assertContentEquals(byteArrayOf(4, 2), stream.read(15_000))
                        stream.write(byteArrayOf(2, 4), 15_000)
                    } finally { stream.close() }
                }
                val stream = client.dialSync(15_000)
                try {
                    stream.write(byteArrayOf(4, 2), 15_000)
                    assertContentEquals(byteArrayOf(2, 4), stream.read(15_000))
                    peer.await()
                    assertTrue(client.probePath(5_000) in setOf(TailcatPath.DIRECT_IPV4,
                        TailcatPath.DIRECT_IPV6, TailcatPath.RELAY))
                } finally { stream.close() }
                client.close()
                assertEquals("closed", assertFailsWith<TailcatTransportFailure> { client.dialSync(10) }.kind)
            } finally { client.close(); f.close() }
        }
    }
    @Test fun chunkedBidirectionalTransferAndHalfClose() = runBlocking {
        withTimeout(90_000) {
            val f = fixture()
            val client = openAppleTailcat(f.connection)
            try {
                val total = 8 * 1024 * 1024
                val receiver = async(Dispatchers.Default) {
                    val stream = f.accept()
                    try {
                        var offset = 0
                        while (true) {
                            val bytes = stream.read(15_000)
                            if (bytes.isEmpty()) break
                            for (b in bytes) { assertEquals((offset % 251).toByte(), b); offset++ }
                        }
                        assertEquals(total, offset)
                        repeat(32) { stream.write(ByteArray(65536) { 42 }, 15_000) }
                        stream.closeWrite(15_000)
                    } finally { stream.close() }
                }
                val stream = client.dial(15_000)
                try {
                    var offset = 0
                    repeat(total / 65536) {
                        stream.write(ByteArray(65536) { ((offset + it) % 251).toByte() }, 15_000)
                        offset += 65536
                    }
                    stream.closeWrite(15_000)
                    var received = 0
                    while (true) {
                        val bytes = stream.read(15_000)
                        if (bytes.isEmpty()) break
                        assertTrue(bytes.all { it == 42.toByte() })
                        received += bytes.size
                    }
                    assertEquals(2 * 1024 * 1024, received)
                    receiver.await()
                } finally { stream.close() }
                client.close(); client.close()
                assertEquals("closed", assertFailsWith<TailcatTransportFailure> { client.dial(10) }.kind)
            } finally { client.close(); f.close() }
        }
    }
    @Test fun cancellationAfterNativeSuccessDisposesTheReturnedHandle() = runBlocking {
        var raw = 0uL
        var discarded = false
        val job = async(Dispatchers.Default, start = CoroutineStart.LAZY) {
            val self = currentCoroutineContext().job
            TailcatNativeCalls.call(2000, discard = { value: ULong ->
                TailcatNativeCalls.close(value); discarded = true
            }) {
                raw = TailcatNativeCalls.handle { tc_token_new(-1, it, null) }
                self.cancel()
                raw
            }
        }
        job.start()
        assertFailsWith<CancellationException> { job.await() }
        assertTrue(discarded)
        assertTrue(raw != 0uL)
        assertEquals(TC_CLOSED.toInt(), tc_close(raw, null))
    }
    @Test fun cancelIdleReadReuseAndParentCloseJoinNativeCalls() = runBlocking {
        withTimeout(60_000) {
            val f = fixture()
            val client = openAppleTailcat(f.connection)
            val peers = mutableListOf<AppleTailcatStream>()
            val streams = mutableListOf<AppleTailcatStream>()
            try {
                repeat(4) {
                    val accept = async(Dispatchers.Default) { f.accept() }
                    streams += client.dial(15_000)
                    peers += accept.await()
                }
                val stream = streams.first()
                repeat(20) {
                    val reading = launch(Dispatchers.Default) { stream.read(30_000) }
                    delay(20)
                    reading.cancel()
                    withTimeout(2000) { reading.join() }
                }
                peers.first().write(byteArrayOf(1, 2, 3), 2000)
                assertContentEquals(byteArrayOf(1, 2, 3), stream.read(2000))
                val reads = streams.map { current -> async(Dispatchers.Default) { runCatching { current.read(30_000) } } }
                delay(50)
                withTimeout(3000) { client.close() }
                reads.forEach { assertTrue(it.await().isFailure) }
                streams.forEach { assertFailsWith<TailcatTransportFailure> { it.write(byteArrayOf(1), 100) } }
                client.close()
            } finally {
                client.close()
                streams.forEach { it.close() }
                peers.forEach { it.close() }
                f.close()
            }
        }
    }
}
