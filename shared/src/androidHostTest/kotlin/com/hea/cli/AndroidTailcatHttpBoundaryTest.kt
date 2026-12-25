package com.hea.cli

import com.hea.cli.mobile.client.*
import com.hea.cli.mobile.network.*
import com.hea.cli.mobile.media.*
import com.hea.cli.common.logging.Logger
import com.hea.cli.common.logging.LogSink
import kotlinx.coroutines.*
import okhttp3.*
import okio.BufferedSink
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

class AndroidTailcatHttpBoundaryTest {
    private val origin = "https://tailcat-test.invalid"
    @Test fun playbackValidatesLogicalOriginBeforeTailcatRewriteAndKeepsRange() = runBlocking<Unit> {
        val writes = StringBuilder(); val dials = AtomicInteger()
        val transport = object : TailcatByteClient {
            override suspend fun dial(timeoutMillis: Long): TailcatByteStream {
                dials.incrementAndGet()
                return object : TailcatByteStream {
                    var sent = false
                    override suspend fun read(timeoutMillis: Long): ByteArray {
                        if (sent) return ByteArray(0)
                        sent = true
                        return "HTTP/1.1 206 Partial Content\r\nContent-Length: 3\r\nContent-Range: bytes 2-4/5\r\nConnection: close\r\n\r\ncde".toByteArray()
                    }
                    override suspend fun write(bytes: ByteArray, timeoutMillis: Long) { writes.append(bytes.decodeToString()) }
                    override suspend fun closeWrite(timeoutMillis: Long) = Unit
                    override suspend fun close() = Unit
                }
            }
            override suspend fun close() = Unit
        }
        val http = AndroidTailcatHttp(origin, transport) {}
        val guarded = playbackHttpClient(http.native, origin, Logger("test.playback", LogSink {}))
        try {
            assertNotSame(http.native.dispatcher, guarded.dispatcher)
            guarded.newCall(Request.Builder().url("$origin/video.mp4").header("Range", "bytes=2-4").build()).awaitResponse().use {
                assertEquals(206, it.code); assertEquals("cde", it.body!!.string())
            }
            assertTrue(writes.contains("Range: bytes=2-4"))
            for (url in listOf("http://tailcat-test.invalid/", "https://other.invalid/segment.ts", "https://tailcat-test.invalid:444/", "https://user@tailcat-test.invalid/")) {
                assertFailsWith<MediaOriginRejected> { guarded.newCall(Request.Builder().url(url).build()).awaitResponse() }
            }
            assertEquals(1, dials.get())
        } finally {
            guarded.dispatcher.cancelAll(); guarded.dispatcher.executorService.shutdown(); http.close()
        }
    }

    @Test fun playbackDiagnosticsDoNotExposeExceptionMessages() {
        val detail = playbackFailureFields(IOException("https://private.invalid/secret?token=secret",
            MediaOriginRejected()))
        assertEquals("media_origin_rejected", detail["code"])
        assertFalse(detail.toString().contains("secret"))
    }

    @Test fun wrongOriginAndConsentRejectBeforeDial() = runBlocking<Unit> {
        val dials = AtomicInteger()
        val transport = object : TailcatByteClient {
            override suspend fun dial(timeoutMillis: Long): TailcatByteStream { dials.incrementAndGet(); error("must_not_dial") }
            override suspend fun close() = Unit
        }
        var allowed = true
        val http = AndroidTailcatHttp(origin, transport) { if (!allowed) throw IOException("consent_required") }
        try {
            for (url in listOf("https://other.invalid/", "http://tailcat-test.invalid/", "https://tailcat-test.invalid:444/", "https://user@tailcat-test.invalid/")) {
                assertEquals("tailcat_origin_mismatch", assertFailsWith<IOException> {
                    http.native.newCall(Request.Builder().url(url).build()).awaitResponse()
                }.message)
            }
            allowed = false
            assertEquals("consent_required", assertFailsWith<IOException> {
                http.native.newCall(Request.Builder().url(origin).build()).awaitResponse()
            }.message)
            assertEquals(0, dials.get())
        } finally { http.close() }
    }

    @Test fun failedWriteIsNotReplayedAndCarriesTransferredBytes() = runBlocking<Unit> {
        val dials = AtomicInteger(); val closed = AtomicInteger(); val writes = AtomicInteger()
        val transport = object : TailcatByteClient {
            override suspend fun dial(timeoutMillis: Long): TailcatByteStream {
                dials.incrementAndGet()
                return object : TailcatByteStream {
                    override suspend fun read(timeoutMillis: Long): ByteArray = throw TailcatTransportFailure("closed")
                    override suspend fun write(bytes: ByteArray, timeoutMillis: Long) {
                        writes.incrementAndGet(); throw TailcatTransportFailure("network_failed", 7)
                    }
                    override suspend fun closeWrite(timeoutMillis: Long) = Unit
                    override suspend fun close() { closed.incrementAndGet() }
                }
            }
            override suspend fun close() = Unit
        }
        val http = AndroidTailcatHttp(origin, transport) {}
        try {
            val body = object : RequestBody() {
                override fun contentType(): MediaType? = null
                override fun contentLength() = 100L
                override fun writeTo(sink: BufferedSink) { sink.write(ByteArray(100)) }
            }
            val error = assertFailsWith<IOException> {
                http.native.newCall(Request.Builder().url(origin).post(body).build()).awaitResponse()
            }
            val writeError = (listOf(error) + error.suppressed.toList()).filterIsInstance<TailcatSocketFailure>()
                .first { it.transferred > 0 }
            assertEquals(7L, writeError.transferred)
            assertEquals(1, dials.get()); assertEquals(1, writes.get())
        } finally { http.close() }
        assertEquals(1, closed.get())
    }

    @Test fun closeWaitsForLateDialAndDisposesTheResult() = runBlocking<Unit> {
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val disposed = AtomicInteger()
        val transport = object : TailcatByteClient {
            override suspend fun dial(timeoutMillis: Long): TailcatByteStream = withContext(NonCancellable) {
                entered.complete(Unit); release.await()
                object : TailcatByteStream {
                    override suspend fun read(timeoutMillis: Long) = ByteArray(0)
                    override suspend fun write(bytes: ByteArray, timeoutMillis: Long) = Unit
                    override suspend fun closeWrite(timeoutMillis: Long) = Unit
                    override suspend fun close() { disposed.incrementAndGet() }
                }
            }
            override suspend fun close() = Unit
        }
        val http = AndroidTailcatHttp(origin, transport) {}
        val socket = http.native.socketFactory.createSocket()
        val target = InetSocketAddress(http.native.dns.lookup("tailcat-test.invalid").single(), 443)
        val connecting = async(Dispatchers.IO) { assertFailsWith<IOException> { socket.connect(target, 5000) } }
        withTimeout(5000) { entered.await() }
        val closing = async(start = CoroutineStart.UNDISPATCHED) { http.close() }
        try { assertFalse(closing.isCompleted); assertTrue(socket.isClosed) }
        finally { release.complete(Unit); withTimeout(5000) { connecting.await(); closing.await() } }
        assertEquals(1, disposed.get())
    }
}
