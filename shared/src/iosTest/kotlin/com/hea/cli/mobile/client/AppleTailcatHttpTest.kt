@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package com.hea.cli.mobile.client

import com.hea.cli.fs.RpcPriorityGate
import com.hea.cli.mobile.app.IosPlatformStorage
import com.hea.cli.protocol.common.*
import io.ktor.http.*
import io.ktor.utils.io.*
import kotlinx.io.readString
import kotlinx.coroutines.*
import kotlinx.coroutines.CancellationException
import kotlin.test.*

internal const val TAILCAT_HTTP_ORIGIN = "http://fixture-nas.invalid:38999"

internal suspend fun <T> withTailcatWire(transport: AppleTailcatHttp,
    allowed: () -> Boolean = { true }, block: suspend (AppleNetwork, String) -> T): T {
    val storage = IosPlatformStorage("tailcat-http-${uuid()}")
    storage.prepare()
    val wire = AppleNetwork(RpcPriorityGate(), IosDiagnosticLogs(storage, IosConsoleOutput { _, _ -> }), transport, allowed)
    try { return block(wire, storage.temporary) }
    finally {
        wire.close()
        for (path in listOf(storage.temporary, storage.cache, storage.durable)) AppleIO.remove(path)
    }
}

class AppleTailcatHttpTest {
    private class Scripted(response: String, val stayOpen: Boolean = false) : AppleTailcatStream {
        val input = ByteReadChannel(response.encodeToByteArray())
        val sent = StringBuilder()
        val started = CompletableDeferred<Unit>()
        var closed = false
        var reading = false
        override suspend fun read(timeoutMillis: Long): ByteArray {
            started.await()
            reading = true
            try {
                val buffer = ByteArray(1024)
                val count = input.readAvailable(buffer)
                if (count < 0) { if (stayOpen) awaitCancellation(); return byteArrayOf() }
                return buffer.copyOf(count)
            } finally { reading = false }
        }
        override suspend fun write(bytes: ByteArray, timeoutMillis: Long) { sent.append(bytes.decodeToString()); started.complete(Unit) }
        override suspend fun closeWrite(timeoutMillis: Long) { error("must_not_half_close_http") }
        override suspend fun close() { closed = true; assertFalse(reading) }
        fun transport() = AppleTailcatHttp(TAILCAT_HTTP_ORIGIN) { this }
    }
    private suspend fun body(stream: Scripted): String = stream.transport().exchange(
        "$TAILCAT_HTTP_ORIGIN/file", HttpMethod.Get, Headers.Empty) { it.body.readRemaining().readString() }

    @Test fun fixedChunkedAndCloseDelimitedBodies() = runBlocking {
        for (response in listOf(
            "HTTP/1.1 200 OK\r\nContent-Length: 5\r\n\r\nhello",
            "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n2\r\nhe\r\n3\r\nllo\r\n0\r\n\r\n",
            "HTTP/1.1 200 OK\r\n\r\nhello",
            "HTTP/1.1 100 Continue\r\n\r\nHTTP/1.1 200 OK\r\nContent-Length: 5\r\n\r\nhello",
            "HTTP/1.1 100 Continue\r\n\r\n".repeat(8) + "HTTP/1.1 200 OK\r\nContent-Length: 5\r\n\r\nhello",
        )) {
            val stream = Scripted(response)
            assertEquals("hello", body(stream))
            assertTrue(stream.closed)
            assertTrue(stream.sent.startsWith("GET /file HTTP/1.1\r\nHost: fixture-nas.invalid:38999\r\n"))
        }
    }

    @Test fun malformedFramingFailsEvenWhenConsumerOnlyReadsHeaders() = runBlocking {
        for (headers in listOf(
            "Content-Length: 1\r\nContent-Length: 1",
            "Content-Length: -1", "Content-Length: 1, 1", "Content-Length: 9223372036854775808",
            "Content-Length: 1\r\nTransfer-Encoding: chunked", "Transfer-Encoding: gzip",
            "Transfer-Encoding: chunked\r\nTransfer-Encoding: chunked",
        )) {
            val stream = Scripted("HTTP/1.1 200 OK\r\n$headers\r\n\r\n")
            assertFailsWith<TailcatTransportFailure> {
                stream.transport().exchange("$TAILCAT_HTTP_ORIGIN/file", HttpMethod.Get, Headers.Empty) { it.status }
            }
            assertTrue(stream.closed)
        }
    }

    @Test fun truncatedBodiesAndBadHeadersNeverExposeWireData() = runBlocking {
        for (response in listOf(
            "HTTP/1.1 200 OK\r\nContent-Length: 8\r\n\r\nshort",
            "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n9\r\nshort",
            "HTTP/1.1 101 Switching Protocols\r\n\r\n",
            "HTTP/1.1 200 OK\r\nX-Secret: " + "PRIVATE".repeat(2000) + "\r\n\r\n",
            "HTTP/1.1 200 OK\r\n" + "X-Secret: ${"PRIVATE".repeat(500)}\r\n".repeat(24) + "\r\n",
            "HTTP/1.1 100 Continue\r\n\r\n".repeat(9),
        )) {
            val stream = Scripted(response)
            val error = assertFailsWith<TailcatTransportFailure> { body(stream) }
            assertFalse(error.toString().contains("PRIVATE"))
            assertTrue(stream.closed)
        }
    }

    @Test fun invalidTargetsHeadersAndMissingConsentNeverDial() = runBlocking {
        var dials = 0
        val transport = AppleTailcatHttp(TAILCAT_HTTP_ORIGIN) { dials++; error("unexpected_dial") }
        for (url in listOf("http://other.invalid/file", "$TAILCAT_HTTP_ORIGIN/file#secret", "https://fixture-nas.invalid:38999/file")) {
            assertFailsWith<TailcatTransportFailure> { transport.exchange(url, HttpMethod.Get, Headers.Empty) { } }
        }
        assertFailsWith<TailcatTransportFailure> {
            transport.exchange(TAILCAT_HTTP_ORIGIN, HttpMethod.Get, headersOf("Host", "other")) { }
        }
        withTailcatWire(transport, { false }) { wire, _ ->
            assertEquals("consent_required", assertFailsWith<ClientException> {
                wire.message(TAILCAT_HTTP_ORIGIN, HttpMethod.Get, 100, "secret")
            }.code)
        }
        assertEquals(0, dials)
    }

    @Test fun redirectsAndQuotaKeepCommonErrorsWithoutReplay() = runBlocking {
        for (status in listOf(302, 401, 429)) {
            var dials = 0
            val stream = Scripted("HTTP/1.1 $status Error\r\nLocation: http://other.invalid\r\nRetry-After: 17\r\nContent-Length: 0\r\n\r\n")
            withTailcatWire(AppleTailcatHttp(TAILCAT_HTTP_ORIGIN) { dials++; stream }) { wire, _ ->
                val error = assertFailsWith<ClientException> { wire.message(TAILCAT_HTTP_ORIGIN, HttpMethod.Post, 100, "secret", "{}") }
                assertEquals("http_failed", error.code)
                if (status == 429) assertNotNull(error.remoteAccessFailure)
            }
            assertEquals(1, dials)
            assertTrue(stream.closed)
            assertTrue(stream.sent.contains("Accept: application/json"))
        }
    }

    @Test fun htmlAndWrongRpcIdNeverBecomeAuthenticationFailures() = runBlocking {
        val bad = "{\"jsonrpc\":\"2.0\",\"id\":\"other-request\",\"error\":{\"code\":1001}}"
        for ((mime, body) in listOf("text/html" to "<html>Sign in to provider</html>", "application/json" to bad)) {
            val stream = Scripted("HTTP/1.1 200 OK\r\nContent-Type: $mime\r\nContent-Length: ${body.encodeToByteArray().size}\r\n\r\n$body")
            withTailcatWire(stream.transport()) { wire, _ ->
                val error = assertFailsWith<ClientException> { wire.rpc("$TAILCAT_HTTP_ORIGIN/api/v1/rpc", "fixture", fields(), "token") }
                assertEquals(com.hea.cli.common.session.AuthorizationFailure.NONE, clientAuthorizationFailure(error, true))
                if (mime == "text/html") assertEquals(com.hea.cli.common.routing.RemoteFailureKind.ACCESS_BLOCKED, error.remoteAccessFailure?.kind)
                else assertEquals("invalid_response", error.code)
            }
            assertTrue(stream.closed)
        }
    }

    @Test fun metadataStopsBodyAndCancellationJoinsReader() = runBlocking {
        val stream = Scripted("HTTP/1.1 200 OK\r\nContent-Length: 10000000000\r\nETag: fixture\r\n\r\n", true)
        withTimeout(2000) {
            withTailcatWire(stream.transport()) { wire, _ -> assertEquals(10000000000, wire.inspect(TAILCAT_HTTP_ORIGIN, "fixture", "test-task").size) }
        }
        assertTrue(stream.closed)
        val waiting = Scripted("", true)
        val job = async { body(waiting) }
        waiting.started.await()
        job.cancel()
        assertFailsWith<CancellationException> { job.await() }
        assertTrue(waiting.closed)
    }

    @Test fun boundedReadRangeMismatchAndPartialDownloadCleanup() = runBlocking {
        val large = Scripted("HTTP/1.1 200 OK\r\nContent-Length: 5\r\n\r\nhello")
        withTailcatWire(large.transport()) { wire, _ ->
            assertEquals("response_too_large", assertFailsWith<ClientException> { wire.message(TAILCAT_HTTP_ORIGIN, HttpMethod.Get, 4, null) }.code)
        }
        val range = Scripted("HTTP/1.1 206 Partial\r\nContent-Length: 2\r\nContent-Range: bytes 0-1/10\r\nETag: changed\r\n\r\nab")
        withTailcatWire(range.transport()) { wire, _ ->
            assertEquals("source_changed", assertFailsWith<ClientException> { wire.chunk(TAILCAT_HTTP_ORIGIN, "fixture", 0, 2, 10, "original", "test-task") }.code)
        }
        val truncated = Scripted("HTTP/1.1 200 OK\r\nContent-Length: 10000\r\n\r\npartial")
        withTailcatWire(truncated.transport()) { wire, root ->
            val target = "$root/partial"
            assertFailsWith<TailcatTransportFailure> { wire.download(TAILCAT_HTTP_ORIGIN, "fixture", target) }
            assertFalse(AppleIO.fm.fileExistsAtPath(target))
        }
    }

    @Test fun requestLengthMismatchClosesWithoutReplay() = runBlocking {
        for (payload in listOf("", "too long")) {
            val stream = Scripted("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n")
            assertFailsWith<TailcatTransportFailure> {
                stream.transport().exchange(TAILCAT_HTTP_ORIGIN, HttpMethod.Post, Headers.Empty, 3,
                    { send -> send(payload.encodeToByteArray()) }) { it.status }
            }
            assertTrue(stream.closed)
        }
    }

    @Test fun uploadSourceMismatchClosesReaderAndStream() = runBlocking {
        for (payload in listOf(null, byteArrayOf(), ByteArray(4))) {
            var readerClosed = false
            val source = object : BinarySource {
                override val sizeBytes = 3L
                override suspend fun open(offset: Long): BinaryReader = object : BinaryReader {
                    override suspend fun read(maxBytes: Int) = payload
                    override suspend fun close() { readerClosed = true }
                }
            }
            val stream = Scripted("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n")
            withTailcatWire(stream.transport()) { wire, _ ->
                assertEquals("upload_source_changed", assertFailsWith<ClientException> {
                    wire.upload(TAILCAT_HTTP_ORIGIN, "fixture", source, fields(), 0, 3)
                }.code)
            }
            assertTrue(readerClosed)
            assertTrue(stream.closed)
        }
    }

    @Test fun htmlIsRejectedAsUploadReplyButRemainsAValidUserFile() = runBlocking {
        val body = "<html>user document</html>"
        fun response() = Scripted("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: ${body.length}\r\n\r\n$body")
        withTailcatWire(response().transport()) { wire, root ->
            val destination = "$root/document.html"
            assertEquals(body.length.toLong(), wire.download(TAILCAT_HTTP_ORIGIN, "fixture", destination).size)
            val file = AppleIO.openRead(destination)
            try { assertEquals(body, AppleIO.read(file, body.length).decodeToString()) }
            finally { AppleIO.close(file) }
        }
        val empty = object : BinarySource {
            override val sizeBytes = 0L
            override suspend fun open(offset: Long): BinaryReader = error("empty source must not be opened")
        }
        withTailcatWire(response().transport()) { wire, _ ->
            val error = assertFailsWith<ClientException> { wire.upload(TAILCAT_HTTP_ORIGIN, "fixture", empty, fields(), 0, 0) }
            assertEquals(com.hea.cli.common.routing.RemoteFailureKind.ACCESS_BLOCKED, error.remoteAccessFailure?.kind)
        }
    }

    @Test fun nativeTimeoutSurvivesChannelWrapping() = runBlocking {
        var closed = false
        val stream = object : AppleTailcatStream {
            var headerRead = false
            override suspend fun read(timeoutMillis: Long): ByteArray {
                if (headerRead) throw TailcatTransportFailure("timeout")
                headerRead = true
                return "HTTP/1.1 200 OK\r\nContent-Length: 5\r\n\r\n".encodeToByteArray()
            }
            override suspend fun write(bytes: ByteArray, timeoutMillis: Long) { }
            override suspend fun closeWrite(timeoutMillis: Long) { error("unexpected_half_close") }
            override suspend fun close() { closed = true }
        }
        val transport = AppleTailcatHttp(TAILCAT_HTTP_ORIGIN) { stream }
        assertEquals("timeout", assertFailsWith<TailcatTransportFailure> {
            transport.exchange(TAILCAT_HTTP_ORIGIN, HttpMethod.Get, Headers.Empty) { it.body.readRemaining() }
        }.kind)
        assertTrue(closed)
    }
}
