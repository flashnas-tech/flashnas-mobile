package com.hea.cli.mobile.client

import io.ktor.http.*
import io.ktor.http.cio.*
import io.ktor.utils.io.*
import kotlinx.coroutines.*
import kotlinx.coroutines.CancellationException

/** Account owner provides the client lifetime; each exchange owns and joins exactly one stream. */
internal class AppleTailcatHttp(
    origin: String,
    private val dial: suspend () -> AppleTailcatStream,
) {
    private val origin = Url(origin)
    internal class Response(val status: Int, val headers: Headers, val body: ByteReadChannel)

    suspend fun <T> exchange(url: String, method: HttpMethod, headers: Headers, length: Long = 0,
        sendBody: suspend (suspend (ByteArray) -> Unit) -> Unit = {},
        consume: suspend (Response) -> T): T {
        val target = Url(url)
        if (target.protocol != origin.protocol || target.host != origin.host || target.port != origin.port ||
            target.user != null || target.password != null || target.fragment.isNotEmpty() || length < 0)
            throw TailcatTransportFailure("invalid_target")
        val request = buildString {
            append(method.value); append(' '); append(target.encodedPath.ifEmpty { "/" })
            if (target.encodedQuery.isNotEmpty()) { append('?'); append(target.encodedQuery) }
            append(" HTTP/1.1\r\nHost: ")
            append(if (target.host.contains(':')) "[${target.host}]" else target.host)
            append(':'); append(target.port); append("\r\nConnection: close\r\nContent-Length: "); append(length); append("\r\n")
            for ((name, values) in headers.entries()) {
                if (name.lowercase() in setOf("host", "connection", "content-length", "transfer-encoding", "expect", "upgrade"))
                    throw TailcatTransportFailure("invalid_headers")
                for (value in values) {
                    if (name.any { it.code !in 33..126 || it in "()<>@,;:\\\"/[]?={} " } || value.any { it == '\r' || it == '\n' || it == '\u0000' })
                        throw TailcatTransportFailure("invalid_headers")
                    append(name); append(": "); append(value); append("\r\n")
                }
            }
            append("\r\n")
        }.encodeToByteArray()
        if (request.size > 65536) throw TailcatTransportFailure("invalid_headers")
        val stream = dial()
        try {
            return coroutineScope {
                val input = ByteChannel(autoFlush = true)
                val reader = launch {
                    try {
                        while (true) {
                            val chunk = stream.read(60_000)
                            if (chunk.isEmpty()) break
                            input.writeFully(chunk)
                        }
                        input.flushAndClose()
                    } catch (error: Exception) { input.cancel(safe(error)) }
                }
                val sender = async {
                    suspend fun send(bytes: ByteArray) {
                        var offset = 0
                        while (offset < bytes.size) {
                            val end = minOf(offset + 65536, bytes.size)
                            stream.write(if (offset == 0 && end == bytes.size) bytes else bytes.copyOfRange(offset, end), 60_000)
                            offset = end
                        }
                    }
                    send(request)
                    var sent = 0L
                    sendBody { bytes ->
                        if (bytes.size.toLong() > length - sent) throw TailcatTransportFailure("request_length_mismatch", sent)
                        send(bytes); sent += bytes.size
                    }
                    if (sent != length) throw TailcatTransportFailure("request_length_mismatch", sent)
                    // Do not half-close: the NAS HTTP server may abandon its response on FIN.
                }
                try {
                    val head = responseHead(input)
                    val contentLengths = head.headers.getAll(HttpHeaders.ContentLength).orEmpty()
                    val encodings = head.headers.getAll(HttpHeaders.TransferEncoding).orEmpty()
                    if (contentLengths.size > 1 || encodings.size > 1 || contentLengths.isNotEmpty() && encodings.isNotEmpty())
                        throw TailcatTransportFailure("invalid_response")
                    val size = contentLengths.singleOrNull()?.let {
                        if (it.isEmpty() || it.any { c -> c !in '0'..'9' }) throw TailcatTransportFailure("invalid_response")
                        it.toLongOrNull() ?: throw TailcatTransportFailure("invalid_response")
                    }
                    if (encodings.isNotEmpty() && !encodings.single().equals("chunked", true)) throw TailcatTransportFailure("invalid_response")
                    val body = ByteChannel(autoFlush = true)
                    val decoder = launch {
                        try {
                            if (method != HttpMethod.Head && head.status !in listOf(204, 304)) {
                                if (size != null) {
                                    if (input.copyTo(body, size) != size) {
                                        input.closedCause?.let { throw it }
                                        throw TailcatTransportFailure("content_truncated")
                                    }
                                } else {
                                    parseHttpBody(HttpProtocolVersion.HTTP_1_1, -1, encodings.singleOrNull(),
                                        ConnectionOptions.parse("close"), input, body)
                                    input.closedCause?.let { throw it }
                                }
                            }
                            body.flushAndClose()
                        } catch (error: Exception) { body.cancel(safe(error)) }
                    }
                    try { consume(Response(head.status, head.headers, body)).also { sender.await() } }
                    finally { withContext(NonCancellable) { decoder.cancelAndJoin(); body.cancel() } }
                } finally {
                    withContext(NonCancellable) { sender.cancelAndJoin(); reader.cancelAndJoin(); input.cancel() }
                }
            }
        } catch (error: ClosedByteChannelException) {
            // Ktor wraps a cancelled channel's cause. Preserve the sanitized transport reason.
            throw safe(error)
        } finally { withContext(NonCancellable) { stream.close() } }
    }

    private class Head(val status: Int, val headers: Headers)
    private suspend fun responseHead(input: ByteReadChannel): Head {
        try {
            var total = 0
            repeat(9) { // At most eight informational responses followed by the final response.
                val raw = StringBuilder()
                while (true) {
                    val line = input.readUTF8Line(8192) ?: run {
                        input.closedCause?.let { throw it }
                        throw TailcatTransportFailure("content_truncated")
                    }
                    total += line.encodeToByteArray().size + 2
                    if (total > 65536) throw TailcatTransportFailure("invalid_response")
                    raw.append(line).append("\r\n")
                    if (line.isEmpty()) break
                }
                val parsed = parseResponse(ByteReadChannel(raw.toString().encodeToByteArray())) ?: throw TailcatTransportFailure("invalid_response")
                try {
                    if (parsed.status !in 100..599 || parsed.status == 101) throw TailcatTransportFailure("invalid_response")
                    if (parsed.status >= 200) {
                        val headers = Headers.build { for (offset in parsed.headers.offsets()) {
                            append(parsed.headers.nameAtOffset(offset).toString(), parsed.headers.valueAtOffset(offset).toString())
                        } }
                        return Head(parsed.status, headers)
                    }
                } finally { parsed.release() }
            }
            throw TailcatTransportFailure("invalid_response")
        } catch (error: Exception) { throw safe(error) }
    }

    private fun safe(error: Exception): Exception {
        var cause: Throwable = error
        repeat(8) {
            if (cause is CancellationException || cause is TailcatTransportFailure) return cause as Exception
            if (cause !is ClosedByteChannelException) return TailcatTransportFailure("invalid_response")
            cause = cause.cause ?: return TailcatTransportFailure("invalid_response")
        }
        return TailcatTransportFailure("invalid_response")
    }
}
