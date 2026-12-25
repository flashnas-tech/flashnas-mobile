@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hea.cli.mobile.client

import com.hea.cli.common.scope.*
import kotlinx.cinterop.*
import kotlinx.coroutines.*
import platform.posix.*
import kotlin.test.*

/** Real loopback + merged Tailcat archive, explicit isolated DERP fixture. */
class AppleSyncBridgeNativeTest {
    @Test fun nativeSyncPortBridgePreservesBytesAndHalfClose() = runBlocking {
        withTimeout(90_000) {
            val scope = AccountScope(ServerIdentity("sync-bridge-nas"), "sync-bridge-user")
            val f = tailcatNativeFixture(scope)
            val client = openAppleTailcat(TailcatConnection(scope, 38998, f.connection.capabilityForTransport(), 38999))
            val bridge = AppleSyncBridge { block ->
                val stream = client.dialSync(15_000)
                try { block(stream) } finally { withContext(NonCancellable) { stream.close() } }
            }
            val fd = connectSyncTestSocket(bridge.address)
            try {
                val receiver = async {
                    val stream = f.accept()
                    try {
                        var count = 0
                        while (true) {
                            val bytes = stream.read(15_000)
                            if (bytes.isEmpty()) break
                            for (byte in bytes) { assertEquals((count % 251).toByte(), byte); count++ }
                        }
                        assertEquals(8 * 1024 * 1024, count)
                        repeat(32) { stream.write(ByteArray(65536) { 42 }, 15_000) }
                        stream.closeWrite(15_000)
                    } finally { stream.close() }
                }
                var sent = 0
                repeat(128) {
                    val buffer = ByteArray(65536) { ((sent + it) % 251).toByte() }
                    var offset = 0
                    while (offset < buffer.size) {
                        ensureActive()
                        val n = buffer.usePinned { send(fd, it.addressOf(offset), (buffer.size - offset).toULong(), 0) }.toInt()
                        if (n > 0) { sent += n; offset += n }
                        else { check(errno == EAGAIN || errno == EWOULDBLOCK); delay(5) }
                    }
                }
                assertEquals(0, shutdown(fd, SHUT_WR))
                val buffer = ByteArray(65536); var received = 0
                while (true) {
                    ensureActive()
                    val n = buffer.usePinned { recv(fd, it.addressOf(0), buffer.size.toULong(), 0) }.toInt()
                    if (n == 0) break
                    if (n > 0) { repeat(n) { assertEquals(42.toByte(), buffer[it]) }; received += n }
                    else { check(errno == EAGAIN || errno == EWOULDBLOCK); delay(5) }
                }
                assertEquals(2 * 1024 * 1024, received)
                receiver.await()
                assertTrue(client.probePath(5_000) in setOf(TailcatPath.DIRECT_IPV4, TailcatPath.DIRECT_IPV6, TailcatPath.RELAY))
            } finally {
                close(fd); bridge.close(); client.close(); f.close()
            }
        }
    }
}
