package com.hea.cli

import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.mobile.client.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.io.File
import kotlin.test.*

/** Explicit local peer required; never silently falls back to a public service. */
class AndroidTailcatNativeTest {
    @Test fun officialDiscoveryProbeReportsPathAndKeepsTransportUsable() = runBlocking<Unit> {
        val client = client()
        try {
            val stream = client.dial(15_000)
            try {
                assertTrue(client.probePath(5_000) in setOf(TailcatPath.RELAY, TailcatPath.DIRECT_IPV4, TailcatPath.DIRECT_IPV6))
                stream.write(byteArrayOf(2), 5_000)
                assertContentEquals(byteArrayOf(42), stream.read(5_000))
                stream.write(byteArrayOf(9), 5_000)
                stream.closeWrite(5_000)
                assertTrue(stream.read(5_000).isEmpty())
            } finally { stream.close() }
        } finally { client.close() }
        assertEquals("closed", assertFailsWith<TailcatTransportFailure> { client.probePath(100) }.kind)
    }
    private suspend fun client(): TailcatByteClient {
        val context = InstrumentationRegistry.getInstrumentation().context
        val data = Json.parseToJsonElement(File(context.cacheDir, "tailcat-peer.json").readText()).jsonObject
        return openAndroidTailcat(TailcatMaterial(data.getValue("port").jsonPrimitive.int,
            data.getValue("address").jsonPrimitive.content))
    }

    @Test fun duplexLargeStreamAndHalfClose() = runBlocking<Unit> {
        withTimeout(60_000) {
            val client = client()
            try {
                val connection = client.dial(15_000)
                try {
                    connection.write(byteArrayOf(1), 5000)
                    val size = 8 * 1024 * 1024
                    val writer = async {
                        var offset = 0
                        while (offset < size) {
                            connection.write(ByteArray(65536) { ((offset + it) % 251).toByte() }, 10_000)
                            offset += 65536
                        }
                        connection.closeWrite(5000)
                    }
                    var received = 0
                    while (true) {
                        val bytes = connection.read(15_000)
                        if (bytes.isEmpty()) break
                        assertTrue(bytes.size <= 65536)
                        for (i in bytes.indices) check(bytes[i] == ((received + i) % 251).toByte()) { "byte_mismatch" }
                        received += bytes.size
                    }
                    writer.await()
                    assertEquals(size, received)
                    assertTrue(connection.read(100).isEmpty())
                } finally { connection.close() }
            } finally { client.close() }
        }
    }

    @Test fun timeoutAndCancelledReadsLeaveStreamReusable() = runBlocking<Unit> {
        withTimeout(60_000) {
            val client = client()
            try {
                val connection = client.dial(15_000)
                try {
                    connection.write(byteArrayOf(2), 5000)
                    assertEquals("timeout", assertFailsWith<TailcatTransportFailure> { connection.read(10) }.kind)
                    assertContentEquals(byteArrayOf(42), connection.read(5000))
                    repeat(20) {
                        val pending = async { connection.read(30_000) }
                        delay(20)
                        pending.cancelAndJoin()
                        assertTrue(pending.isCancelled)
                    }
                    connection.write(byteArrayOf(9), 5000)
                    connection.closeWrite(5000)
                    assertTrue(connection.read(5000).isEmpty())
                } finally { connection.close() }
            } finally { client.close() }
        }
    }

    @Test fun parentCloseWakesConcurrentBlockedReads() = runBlocking<Unit> {
        withTimeout(30_000) {
            val client = client()
            val streams = mutableListOf<TailcatByteStream>()
            try {
                repeat(4) { streams.add(client.dial(15_000).also { it.write(byteArrayOf(3), 5000) }) }
                val readers = streams.map { stream -> async {
                    try { assertTrue(stream.read(20_000).isEmpty()) }
                    catch (error: TailcatTransportFailure) { assertEquals("closed", error.kind) }
                } }
                delay(100)
                client.close()
                readers.awaitAll()
                assertEquals("closed", assertFailsWith<TailcatTransportFailure> { client.dial(100) }.kind)
            } finally { streams.forEach { it.close() }; client.close() }
        }
    }
}
