@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package com.hea.cli.mobile.client

import com.hea.cli.fs.RpcPriorityGate
import com.hea.cli.protocol.common.BinarySource
import io.ktor.client.*
import io.ktor.client.engine.darwin.*
import io.ktor.client.plugins.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.http.content.*
import io.ktor.utils.io.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import platform.Foundation.*

/** Objective-C Foundation URL parsing; no Swift URL/JSON bridge in network operations. */
object IosClientAddresses {
    @Throws(Exception::class)
    fun origin(text: String, allowLocalHTTP: Boolean): String {
        val url = NSURLComponents.componentsWithString(text.trim()) ?: fail("invalid_address")
        val host = url.host?.lowercase().orEmpty()
        if (
            host.isEmpty() ||
                url.user != null ||
                url.password != null ||
                url.query != null ||
                url.fragment != null ||
                url.path.orEmpty() !in listOf("", "/") ||
                !(url.scheme == "https" ||
                    url.scheme == "http" && allowLocalHTTP && localHost(host))
        )
            fail("invalid_address")
        url.path = ""
        return url.URL?.absoluteString ?: fail("invalid_address")
    }

    fun localHost(raw: String): Boolean {
        val host = raw.trim('[', ']').lowercase()
        if (
            host == "localhost" ||
                host.endsWith(".local") ||
                host.endsWith(".local.") ||
                host == "::1"
        )
            return true
        val parts = host.split('.').mapNotNull { it.toIntOrNull() }
        if (parts.size == 4 && parts.all { it in 0..255 })
            return parts[0] == 10 ||
                parts[0] == 127 ||
                parts[0] == 192 && parts[1] == 168 ||
                parts[0] == 172 && parts[1] in 16..31 ||
                parts[0] == 169 && parts[1] == 254
        return ':' in host &&
            (host.startsWith("fc") || host.startsWith("fd") || host.startsWith("fe80:"))
    }

    @Throws(Exception::class)
    fun parseAccess(raw: String): ClientAccessFields {
        if (isNasConnectionLink(raw.trim())) return readImportedFields(raw.trim())
        val parts = NSURLComponents.componentsWithString(raw.trim()) ?: fail("invalid_qr")
        if (
            parts.scheme !in listOf("https", "http") ||
                parts.host.isNullOrEmpty() ||
                parts.user != null ||
                parts.password != null
        )
            fail("invalid_qr")
        val query =
            parts.queryItems
                ?.map { (it as NSURLQueryItem).let { it.name to it.value.orEmpty() } }
                .orEmpty()
        parts.path = ""
        parts.query = null
        parts.fragment = null
        val base = parts.URL?.absoluteString ?: fail("invalid_qr")
        if (query.none { it.first == "d" && it.second.trim().isNotEmpty() }) origin(base, true)
        return accessFields(query, base) { encoded ->
            val normalized =
                encoded.replace('-', '+').replace('_', '/').let {
                    it + "=".repeat((4 - it.length % 4) % 4)
                }
            NSData.create(base64EncodedString = normalized, options = 0u)?.let {
                NSString.create(data = it, encoding = NSUTF8StringEncoding)?.toString()
            } ?: encoded
        }
    }
}

/** The task coroutine carries this only for photo backups, including nested recovery RPCs. */
internal class ApplePhotoNetwork(
    val wifiOnly: Boolean,
    private val permitted: () -> Boolean,
    val beginWrite: () -> (() -> Unit),
) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<ApplePhotoNetwork>
    fun check() { if (!permitted()) throw ApplePhotoNetworkWait() }
}

internal class ApplePhotoNetworkWait : Exception()

internal class AppleNetwork(
    private val gate: RpcPriorityGate,
    private val logs: IosDiagnosticLogs,
    private val tailcat: AppleTailcatHttp? = null,
    private val networkAllowed: () -> Boolean = { true },
) : ClientWire {
    private var client = makeClient()

    private var wifiClient: HttpClient? = null

    private suspend fun requestClient(): HttpClient {
        val photo = currentCoroutineContext()[ApplePhotoNetwork] ?: return client
        photo.check()
        if (!photo.wifiOnly) return client
        return wifiClient ?: makeClient(wifiOnly = true).also { wifiClient = it }
    }

    private fun makeClient(wifiOnly: Boolean = false) =
        HttpClient(Darwin) {
            followRedirects = false
            expectSuccess = false
            install(HttpTimeout) {
                requestTimeoutMillis = 120_000
                connectTimeoutMillis = 30_000
                socketTimeoutMillis = 60_000
            }
            HttpResponseValidator {
                handleResponseExceptionWithRequest { error, _ ->
                    if (error is DarwinHttpRequestException && error.origin.domain == NSURLErrorDomain) {
                        throw ClientException("network_failed", error.origin.code.toString())
                    }
                }
            }
            engine {
                configureSession {
                    if (wifiOnly) allowsCellularAccess = false
                    HTTPCookieStorage = null
                    URLCredentialStorage = null
                    URLCache = null
                }
            }
        }

    fun reset() {
        close()
        client = makeClient()
    }

    fun close() {
        wifiClient?.coroutineContext?.cancelChildren()
        wifiClient?.close()
        wifiClient = null
        client.coroutineContext.cancelChildren()
        client.close()
    }

    override fun origin(address: String, local: Boolean) = IosClientAddresses.origin(address, local)

    override fun hash(value: String) = sha256(value.encodeToByteArray())

    override fun uuid() = com.hea.cli.mobile.client.uuid()

    override suspend fun rpc(
        endpoint: String,
        method: String,
        params: JsonObject,
        token: String?,
    ): JsonObject {
        val lease = gate.beginRpc()
        val id = uuid()
        val trace=RequestDiagnostics(com.hea.cli.common.logging.Logger("mobile.nas",com.hea.cli.common.logging.LogSink { logs.write(it) }),id,method,"nas")
        trace.started()
        logs.event("ios.rpc.started", "INFO", mapOf("method" to method, "requestId" to id))
        try {
            // Writes/challenges must not be replayed automatically after an ambiguous delivery.
            val body =
                message(
                    endpoint,
                    HttpMethod.Post,
                    8 * 1024 * 1024,
                    token,
                    fields("jsonrpc" to "2.0", "id" to id, "method" to method, "params" to params)
                        .toString(),
                )
            val envelope = Json.parseToJsonElement(body) as? JsonObject ?: fail("invalid_response")
            validateNasRpcEnvelope(envelope, id)
            (envelope["error"] as? JsonObject)?.let {
                throw appleRpcFailure(it)
            }
            val result = envelope["result"] as? JsonObject ?: fail("invalid_response")
            trace.completed()
            return result
        } catch (e: Exception) {
            trace.failed(e)
            logs.event(
                "ios.rpc.failed",
                "WARN",
                mapOf(
                    "method" to method,
                    "requestId" to id,
                    "code" to ((e as? ClientException)?.code ?: "network_failed"),
                ),
            )
            throw e
        } finally {
            lease.close()
        }
    }

    private fun HttpRequestBuilder.configure(token: String?, range: String? = null) {
        if (!networkAllowed()) fail("consent_required")
        if (token != null) header(HttpHeaders.Authorization, "Bearer $token")
        header(HttpHeaders.AcceptEncoding, "identity")
        header(ServerContract.REQUESTED_WITH_HEADER, ServerContract.REQUESTED_WITH_VALUE)
        if (range != null) header(HttpHeaders.Range, range)
    }

    private fun check(response: HttpResponse) = check(response.status.value, response.headers)

    private fun check(status: Int, headers: Headers, expectJson: Boolean = false) {
        val html = expectJson && com.hea.cli.common.routing.isHtmlResponse(headers[HttpHeaders.ContentType])
        if (status !in 200..299 || html)
            throw ClientException(
                "http_failed", status.toString(),
                remoteAccessFailure = com.hea.cli.common.routing.remoteHttpFailure(
                    status, headers[HttpHeaders.RetryAfter],
                    (NSDate().timeIntervalSince1970 * 1000).toLong(), expectedJsonButReceivedHtml = html),
            )
    }

    private suspend fun <T> nativeExchange(url: String, method: HttpMethod, token: String?,
        range: String? = null, length: Long = 0, mime: String? = null, idempotencyKey: String? = null,
        timeoutMillis: Long = 120_000, asyncHead: Boolean = false, acceptJson: Boolean = false, taskId: String? = null, preview: Boolean = false,
        body: suspend (suspend (ByteArray) -> Unit) -> Unit = {},
        consume: suspend (AppleTailcatHttp.Response) -> T): T {
        if (!networkAllowed()) fail("consent_required")
        currentCoroutineContext()[ApplePhotoNetwork]?.check()
        val headers = Headers.build {
            if (token != null) append(HttpHeaders.Authorization, "Bearer $token")
            append(HttpHeaders.AcceptEncoding, "identity")
            append(ServerContract.REQUESTED_WITH_HEADER, ServerContract.REQUESTED_WITH_VALUE)
            if (preview) append(ServerContract.PREVIEW_EDGE_HEADER, ServerContract.PREVIEW_EDGE.toString())
            if (taskId != null) append(ServerContract.DOWNLOAD_TASK_HEADER, taskId)
            if (asyncHead) append("Prefer", "respond-async")
            if (range != null) append(HttpHeaders.Range, range)
            if (mime != null) append(HttpHeaders.ContentType, mime)
            if (acceptJson) append(HttpHeaders.Accept, "application/json")
            if (idempotencyKey != null) append("Idempotency-Key", idempotencyKey)
        }
        return withTimeout(timeoutMillis) {
            (tailcat ?: fail("network_failed")).exchange(url, method, headers, length, body) { response ->
                check(response.status, response.headers, acceptJson)
                consume(response)
            }
        }
    }

    suspend fun message(
        url: String,
        method: HttpMethod,
        limit: Int,
        token: String?,
        body: String? = null,
    ): String {
        if (tailcat != null) {
            val bytes = body?.encodeToByteArray() ?: ByteArray(0)
            return nativeExchange(url, method, token, length = bytes.size.toLong(),
                mime = if (body != null) "application/json" else null, acceptJson = true,
                body = { send -> if (bytes.isNotEmpty()) send(bytes) }) {
                readBounded(it.body, limit).decodeToString()
            }
        }
        return requestClient()
            .prepareRequest(url) {
                this.method = method
                configure(token)
                header(HttpHeaders.Accept, "application/json")
                if (body != null) {
                    contentType(ContentType.Application.Json)
                    setBody(body)
                }
            }
            .execute { response ->
                check(response.status.value, response.headers, expectJson = true)
                val bytes = readBounded(response, limit)
                bytes.decodeToString()
            }

    }

    private suspend fun readBounded(response: HttpResponse, limit: Int): ByteArray = readBounded(response.bodyAsChannel(), limit)

    private suspend fun readBounded(channel: ByteReadChannel, limit: Int): ByteArray {
        val buffer = ByteArray(65536)
        val chunks = mutableListOf<ByteArray>()
        var total = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val count = channel.readAvailable(buffer)
            if (count < 0) break
            if (count == 0) continue
            total += count
            if (total > limit) fail("response_too_large")
            chunks += buffer.copyOf(count)
        }
        // Ktor readAvailable returns EOF even for a channel closed with an error.
        channel.closedCause?.let { throw it }
        return ByteArray(total).also { result ->
            var at = 0
            for (chunk in chunks) {
                chunk.copyInto(result, at)
                at += chunk.size
            }
        }
    }

    suspend fun livePart(url: String, token: String, limit: Int): ByteArray {
        if (tailcat != null) return nativeExchange(url, HttpMethod.Get, token) { readBounded(it.body, limit) }
        return client.prepareGet(url) { configure(token) }.execute {
            check(it)
            readBounded(it, limit)
        }
    }

    data class Metadata(val size: Long, val mime: String?, val revision: String?)

    suspend fun inspect(url: String, token: String, taskId: String, compatible: Boolean = false, preview: Boolean = false): Metadata {
        fun metadata(headers: Headers): Metadata {
            val size = headers[HttpHeaders.ContentLength]?.toLongOrNull() ?: fail("invalid_content_length")
            val revision = headers[HttpHeaders.ETag]
            if (size < 0 || size > 0 && revision.isNullOrEmpty()) fail("source_revision_missing")
            return Metadata(size, headers[HttpHeaders.ContentType]?.substringBefore(';'), revision)
        }
        suspend fun head(): Metadata? = if (tailcat != null) {
            nativeExchange(url, HttpMethod.Head, token, asyncHead = compatible, preview = preview) {
                if (compatible && it.status == 202) null else metadata(it.headers)
            }
        } else client.prepareHead(url) {
            configure(token)
            if (preview) header(ServerContract.PREVIEW_EDGE_HEADER, ServerContract.PREVIEW_EDGE.toString())
            if (compatible) header("Prefer", "respond-async")
        }.execute {
            check(it)
            if (compatible && it.status.value == 202) null else metadata(it.headers)
        }
        val result = com.hea.cli.mobile.media.awaitCompatibleVideo { head() }
        // A zero-length file has no Range read. Fetch it once and verify it is still empty.
        if (result.size == 0L) {
            if (tailcat != null) nativeExchange(url, HttpMethod.Get, token, taskId = taskId) {
                if (metadata(it.headers) != result) fail("source_changed")
                readBounded(it.body, 0)
            } else client.prepareGet(url) {
                configure(token)
                header(ServerContract.DOWNLOAD_TASK_HEADER, taskId)
            }.execute { check(it); if (metadata(it.headers) != result) fail("source_changed"); readBounded(it, 0) }
        }
        return result
    }

    suspend fun chunk(
        url: String,
        token: String,
        offset: Long,
        count: Int,
        total: Long,
        revision: String?,
        taskId: String,
        preview: Boolean = false,
    ): ByteArray {
        awaitTransfer()
        if (tailcat != null) return nativeExchange(url, HttpMethod.Get, token, range = "bytes=$offset-${offset+count-1}", taskId = taskId, preview = preview) {
            if (it.status != 206 || it.headers[HttpHeaders.ContentRange] != "bytes $offset-${offset+count-1}/$total") fail("invalid_range")
            if (revision != null && it.headers[HttpHeaders.ETag] != revision) fail("source_changed")
            readBounded(it.body, count).also { bytes -> if (bytes.size != count) fail("content_truncated") }
        }
        return client
            .prepareGet(url) { configure(token, "bytes=$offset-${offset+count-1}"); header(ServerContract.DOWNLOAD_TASK_HEADER, taskId); if (preview) header(ServerContract.PREVIEW_EDGE_HEADER, ServerContract.PREVIEW_EDGE.toString()) }
            .execute {
                check(it)
                if (
                    it.status.value != 206 ||
                        it.headers[HttpHeaders.ContentRange] !=
                            "bytes $offset-${offset+count-1}/$total"
                )
                    fail("invalid_range")
                if (revision != null && it.headers[HttpHeaders.ETag] != revision)
                    fail("source_changed")
                readBounded(it, count).also { if (it.size != count) fail("content_truncated") }
            }
    }

    suspend fun download(url: String, token: String, destination: String, taskId: String? = null, preview: Boolean = false): Metadata {
        if (!networkAllowed()) fail("consent_required")
        if (tailcat != null) {
            try {
                return nativeExchange(url, HttpMethod.Get, token, timeoutMillis = 3_600_000, taskId = taskId, preview = preview) { response ->
                    if (response.status != 200) fail("invalid_response")
                    withContext(Dispatchers.Default) {
                        val file = AppleIO.openWrite(destination)
                        var count = 0L
                        try {
                            val buffer = ByteArray(65536)
                            while (true) {
                                awaitTransfer()
                                val read = response.body.readAvailable(buffer)
                                if (read < 0) break
                                if (read == 0) continue
                                AppleIO.write(file, buffer.copyOf(read)); count += read
                            }
                            response.body.closedCause?.let { throw it }
                        } finally { AppleIO.close(file) }
                        Metadata(count, response.headers[HttpHeaders.ContentType]?.substringBefore(';'), response.headers[HttpHeaders.ETag])
                    }
                }
            } catch (error: Exception) {
                withContext(NonCancellable + Dispatchers.Default) { runCatching { AppleIO.remove(destination) } }
                throw error
            }
        }
        return AppleNativeDownload(gate, logs, destination).fetch(url, token, taskId, preview)
    }

    private suspend fun awaitTransfer() {
        if (!networkAllowed()) fail("consent_required")
        if (gate.pending > 0)
            logs.event("fs.transfer.yield_rpc", "INFO", mapOf("count" to gate.pending.toString()))
        gate.awaitTransfer()
    }

    suspend fun upload(url: String, token: String, source: BinarySource, metadata: JsonObject, offset: Long, count: Long, idempotencyKey: String? = null): String {
        val json = metadata.toString().encodeToByteArray()
        val header = ByteArray(4) { index -> (json.size ushr (24 - index * 8)).toByte() } + json
        val photo = currentCoroutineContext()[ApplePhotoNetwork]
        suspend fun writeBody(send: suspend (ByteArray) -> Unit) {
            photo?.check()
            send(header)
            if (count == 0L) return
            val reader = source.open(offset)
            var position = offset
            var endWrite: (() -> Unit)? = null
            try {
                while (position < offset + count) {
                    awaitTransfer()
                    currentCoroutineContext().ensureActive()
                    val bytes = reader.read(minOf(65536L, offset + count - position).toInt())
                        ?: fail("upload_source_changed")
                    if (bytes.isEmpty() || bytes.size > offset + count - position) fail("upload_source_changed")
                    photo?.check()
                    send(bytes)
                    if (endWrite == null) endWrite = photo?.beginWrite?.invoke()
                    position += bytes.size
                }
            } finally {
                endWrite?.invoke()
                withContext(NonCancellable) { reader.close() }
            }
        }
        if (tailcat != null) return nativeExchange(url, HttpMethod.Post, token, length = header.size + count,
            mime = "application/octet-stream", idempotencyKey = idempotencyKey, timeoutMillis = 3_600_000, acceptJson = true,
            body = { send -> writeBody(send) }) { readBounded(it.body, 1048576).decodeToString() }
        val body = object : OutgoingContent.WriteChannelContent() {
            override val contentType = ContentType.Application.OctetStream
            override val contentLength = header.size + count
            override suspend fun writeTo(channel: ByteWriteChannel) {
                writeBody { channel.writeFully(it) }
            }
        }
        return requestClient()
            .preparePost(url) {
                configure(token)
                idempotencyKey?.let { header("Idempotency-Key",it) }
                setBody(body)
                timeout { requestTimeoutMillis = 3_600_000 }
            }
            .execute {
                check(it.status.value, it.headers, expectJson = true)
                readBounded(it, 1048576).decodeToString()
            }
    }
}

/** Decode stable transport codes; do not infer outcomes from localized server messages.
 * Authentication handling remains unchanged, including raw detail for the account gate.
 */
internal fun appleRpcFailure(error: JsonObject): ClientException {
    val data = error["data"] as? JsonObject
    return clientRpcFailure(error.text("code"), data?.text("reason"))
}
