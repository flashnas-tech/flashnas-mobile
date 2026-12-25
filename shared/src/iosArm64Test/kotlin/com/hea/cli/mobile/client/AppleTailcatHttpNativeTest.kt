@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
package com.hea.cli.mobile.client

import com.hea.cli.common.scope.*
import com.hea.cli.common.session.*
import com.hea.cli.common.routing.ReplaySafety
import kotlinx.coroutines.test.*
import com.hea.cli.protocol.common.*
import com.hea.cli.fs.*
import com.hea.cli.mobile.app.IosPlatformStorage
import io.ktor.http.cio.*
import io.ktor.utils.io.*
import kotlinx.coroutines.*
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*
import kotlin.test.*

/** Real AppleNetwork + C ABI + isolated DERP, never a user NAS or public relay. */
class AppleTailcatHttpNativeTest {
    private val scope = AccountScope(ServerIdentity("http-fixture-nas"), "http-fixture-user")

    private suspend fun serve(fixture: TailcatHttpNativeFixture, allowCancelledConnection: Boolean = false,
        block: suspend (AppleTailcatStream, Request, ByteReadChannel) -> Unit) = coroutineScope {
        val stream = fixture.accept()
        val input = ByteChannel(autoFlush = true)
        val pump = launch(Dispatchers.Default) {
            try {
                while (true) {
                    val bytes = stream.read(15_000)
                    if (bytes.isEmpty()) break
                    input.writeFully(bytes)
                }
                input.flushAndClose()
            } catch (e: Exception) { input.cancel(e) }
        }
        try {
            val request = parseRequest(input) ?: run {
                currentCoroutineContext().ensureActive()
                // Runtime shutdown may close an accepted background probe before sending headers.
                if (allowCancelledConnection) return@coroutineScope
                error("request_missing")
            }
            try { block(stream, request, input) } finally { request.release() }
        } finally { withContext(NonCancellable) { pump.cancelAndJoin(); stream.close() } }
    }

    private suspend fun AppleTailcatStream.response(body: String) {
        val bytes = body.encodeToByteArray()
        write("HTTP/1.1 200 OK\r\nContent-Length: ${bytes.size}\r\n\r\n".encodeToByteArray(), 15_000)
        write(bytes, 15_000)
    }

    @Test fun realKeychainRuntimeRestoreAndExpiredReloginWithoutCloud() = runtimeLoginScenario(false)
    @Test fun firstNativeDiscoveryLoginThenKeychainRestoreAndReloginWithoutCloud() = runtimeLoginScenario(true)
    @Test fun firstDiscoveryFallsBackFromUnreachableHttpBeforeNativeLogin() = runtimeLoginScenario(true, true)

    private fun runtimeLoginScenario(firstContact: Boolean, includeHttp: Boolean = false) = runBlocking {
        Dispatchers.setMain(Dispatchers.Default)
        try { withTimeout(60_000) {
            val account = AccountScope(ServerIdentity("restore-${uuid()}"), "a1b2c3")
            val fixture = tailcatNativeFixture(account)
            val storage = IosPlatformStorage("tailcat-relogin-${uuid()}"); storage.prepare(); storage.legalNetwork.update(true)
            val logs = IosDiagnosticLogs(storage, IosConsoleOutput { _, _ -> })
            var endpoint = ClientEndpoint("http://127.0.0.1:1", true, account.server.deviceId)
            val index = AppleSessionIndex(storage)
            val sessions = PersistentAccountSessions(index, AppleCredentialStore(), ::uuid)
            val clients = mutableListOf<IosRemoteClient>()
            val hashWire = AppleNetwork(RpcPriorityGate(), logs)
            var loginRequests = 0
            var refreshRequests = 0
            var peer: Job? = null
            try {
                // Fixture provisioned locally before the transport scenario; Cloud never supplies it.
                run {
                val saved = sessions.remember(AuthenticatedClient(ClientSession(account.server.deviceId, account.userId,
                    "fixture", endpoint, uuid(), false), "fixture-old", nowMillis() + 60_000,
                    personalRoot = "/spaces/sp_a1b2c3/files"))
                sessions.rememberTailcatConnection(account, saved.session.credential!!, fixture.connection, nowMillis()) {}
                if (firstContact) sessions.removeAccount(account)
                }
                val server = fields("deviceId" to account.server.deviceId, "displayName" to "Fixture NAS", "serverVersion" to "fixture",
                    "cloudRpcUrl" to "https://verified-nas-cloud.invalid/flash/api/rpc")
                val context = fields("server" to server, "user" to fields("userId" to account.userId, "userName" to "fixture"),
                    "personalRoot" to "/spaces/sp_a1b2c3/files")
                peer = launch(Dispatchers.Default) {
                    while (isActive) serve(fixture, allowCancelledConnection = true) { stream, request, input ->
                        val bytes = ByteArray(request.headers["Content-Length"].toString().toInt())
                        try { input.readFully(bytes) }
                        catch (_: kotlinx.io.EOFException) { return@serve } // Cancelled probe during runtime teardown.
                        val rpc = Json.parseToJsonElement(bytes.decodeToString()).jsonObject
                        val method = rpc.text("method")
                        var rejected = false
                        val result = when (method) {
                            ServerContract.BOOTSTRAP -> {
                                assertNull(request.headers["Authorization"])
                                fields("server" to server, "setup" to fields("initialized" to true, "registrationAllowed" to false))
                            }
                            ServerContract.PRE_AUTH -> {
                                assertNull(request.headers["Authorization"])
                                assertEquals("fixture", rpc.obj("params").text("userName"))
                                fields("algorithm" to "challenge_v1", "preAuthId" to "fixture", "salt" to "salt", "challenge" to "challenge")
                            }
                            ServerContract.LOGIN -> {
                                assertNull(request.headers["Authorization"]); loginRequests++
                                rejected = rpc.obj("params").text("clientProof") != hashWire.hash("challenge" + hashWire.hash("saltpassword"))
                                fields("context" to context, "session" to fields("accessToken" to "fixture-new", "expiresAt" to nowMillis() + 60_000))
                            }
                            ServerContract.REFRESH_SESSION -> {
                                assertTrue(request.headers["Authorization"].toString() in setOf("Bearer fixture-old", "Bearer fixture-new"))
                                refreshRequests++
                                fields("context" to context, "session" to fields("expiresAt" to nowMillis() + 60_000))
                            }
                            "remoteAccessor.clientConnection" -> Json.parseToJsonElement(fixture.connection.encodeForSecretStorage()).jsonObject
                            else -> error("unexpected_method:$method")
                        }
                        stream.response(if (rejected) fields("jsonrpc" to "2.0", "id" to rpc["id"],
                            "error" to fields("code" to 1001, "message" to "unauthenticated")).toString()
                        else fields("jsonrpc" to "2.0", "id" to rpc["id"], "result" to result).toString())
                    }
                }
                fun client() = IosRemoteClient(storage, logs).also { clients += it }
                val first = client()
                val restored = if (firstContact) {
                    var cloudOnline = true
                    var cloudRequests = 0
                    val base = IosFeedbackPlatform(storage, logs)
                    // This legacy fixture exercises the brands that still support Cloud discovery.
                    val cloud = object : FeedbackPlatform by base {
                        override fun material() = fields("version" to "3.0.0", "keyId" to "fixture", "product" to "recalquera-flash",
                            "platform" to "ios", "architecture" to "arm64", "buildMaterial" to "01".repeat(32)).toString()
                        override suspend fun exchangeObserved(url: String, method: String, proof: String, body: ByteArray, requestId: String): String {
                            check(cloudOnline); cloudRequests++
                            assertEquals("https://discovery.invalid/flash/api/rpc", url)
                            val rpc = Json.parseToJsonElement(body.decodeToString()).jsonObject
                            val result = when (rpc.text("method")) {
                                "device.register" -> fields("id" to installationId(), "clientKind" to "mobileHost", "product" to "recalquera-flash")
                                "device.reportClient" -> fields()
                                "discovery.resolve" -> fields("deviceId" to account.server.deviceId, "resolvedAt" to nowMillis(), "endpoints" to
                                    JsonArray(if (includeHttp) listOf(fields("validUntil" to null, "endpoint" to fields(
                                        "url" to "http://127.0.0.1:1", "networkScope" to "lan", "routeKind" to "direct"))) else emptyList()))
                                else -> error("unexpected_cloud_request")
                            }
                            return fields("jsonrpc" to "2.0", "id" to rpc["id"], "result" to result).toString()
                        }
                    }
                    val cancelled = first.resolveWithPlatform("https://discovery.invalid/flash/api/rpc", "fixture-home", cloud)
                    first.cancelOperations()
                    assertFailsWith<ClientException> { first.login(cancelled.last(), "fixture", "password") }
                    assertEquals(0, loginRequests)
                    val found = first.resolveWithPlatform("https://discovery.invalid/flash/api/rpc", "fixture-home", cloud)
                    assertEquals(6, cloudRequests); assertEquals(if (includeHttp) 2 else 1, found.size)
                    assertFailsWith<ClientException> { first.login(cancelled.last(), "fixture", "password") }
                    endpoint = first.bootstrap(found.first()).candidate
                    assertEquals(EndpointTransport.TAILCAT, endpoint.transport); assertNull(endpoint.displayAddress)
                    assertTrue(sessions.accounts().isEmpty())
                    storage.legalNetwork.update(false)
                    assertFailsWith<ClientException> { first.login(endpoint, "fixture", "password") }
                    assertEquals(0, loginRequests); storage.legalNetwork.update(true)
                    assertFailsWith<ClientException> { first.login(endpoint, "fixture", "wrong") }
                    assertEquals(1, loginRequests); assertTrue(sessions.accounts().isEmpty())
                    val value = first.login(endpoint, "fixture", "password")
                    assertEquals(2, loginRequests); loginRequests = 0
                    assertEquals(6, cloudRequests); cloudOnline = false
                    assertNotNull(sessions.selected()!!.tailcatCredential)
                    value
                } else first.restore(account.server.deviceId, account.userId)!!
                assertFalse(restored.offline, "initial runtime must authenticate over native transport")
                assertEquals(account.userId, restored.userId)
                assertEquals("Fixture NAS", first.serverInfo!!.displayName)
                first.close()
                sessions.forgetGrant(account)
                val second = client()
                assertFailsWith<ClientException> { second.restore(account.server.deviceId, account.userId) }
                assertEquals(account.userId, second.recoveryAccount!!.userId)
                assertFailsWith<ClientException> { second.loginSavedAccount(account.server.deviceId, account.userId, endpoint, "wrong") }
                assertEquals(1, loginRequests)
                assertNull(sessions.find(account)!!.session.credential)
                assertNotNull(sessions.find(account)!!.tailcatCredential)
                val logged = second.loginSavedAccount(account.server.deviceId, account.userId, endpoint, "password")
                assertEquals(account.userId, logged.userId); assertEquals(endpoint, logged.candidate)
                assertEquals(2, loginRequests)
                assertEquals("fixture-new", sessions.token(sessions.find(account)!!, nowMillis()))
                second.close()
                val third = client()
                val reopened = third.restore(account.server.deviceId, account.userId)!!
                assertFalse(reopened.offline, "recreated runtime must use the persisted new grant")
                assertEquals(account.userId, reopened.userId)
                assertEquals(if (firstContact) 1 else 2, refreshRequests)
                assertFalse(index.read()!!.contains(fixture.connection.capabilityForTransport()))
                assertFalse(index.read()!!.contains("fixture-new"))
            } finally {
                clients.forEach { it.close() }
                peer?.cancelAndJoin()
                sessions.clearServerConnection(account.server)
                sessions.removeAccount(account)
                hashWire.close(); fixture.close()
                listOf(storage.durable, storage.cache, storage.temporary).forEach(AppleIO::remove)
            }
        } } finally { Dispatchers.resetMain() }
    }

    @Test fun accountFileAdapterFallsBackFromHttpAndDoesNotReplayWrites() = runBlocking {
        Dispatchers.setMain(Dispatchers.Default)
        try { withTimeout(60_000) {
            val fixture = tailcatNativeFixture(scope)
            val storage = IosPlatformStorage("tailcat-route-${uuid()}"); storage.prepare()
            val logs = IosDiagnosticLogs(storage, IosConsoleOutput { _, _ -> })
            val gate = RpcPriorityGate()
            val origin = "http://127.0.0.1:1"
            val endpoint = ClientEndpoint(origin, true, scope.server.deviceId)
            val session = ClientSession(scope.server.deviceId, scope.userId, "fixture", endpoint, uuid(), false)
            val auth = AccountAuthorization(::nowMillis)
            val group = AuthorizedRequests(AccountAuthorizationLease(auth.activate(scope, "fixture-token"), auth),
                { AuthorizationFailure.NONE }) { }
            val wire = AppleNetwork(gate, logs)
            val owner = AppleTailcatAccount(scope, origin, gate, logs, {}, { fixture.connection }, { true })
            val remote = AppleFsRemote(session, "fixture-token", wire, AppleFsStore(scope, storage.durable), logs,
                gate, listOf(endpoint), storage.temporary, group, { true }, tailcat = owner)
            var writes = 0
            try {
                val peer = async(Dispatchers.Default) {
                    // Owner and route each independently verify the NAS before authenticated IO.
                    repeat(2) {
                        serve(fixture) { stream, request, input ->
                            assertNull(request.headers["Authorization"])
                            val body = ByteArray(request.headers["Content-Length"].toString().toInt()); input.readFully(body)
                            val rpc = Json.parseToJsonElement(body.decodeToString()).jsonObject
                            assertEquals(ServerContract.BOOTSTRAP, rpc.text("method"))
                            stream.response(fields("jsonrpc" to "2.0", "id" to rpc["id"],
                                "result" to fields("server" to fields("deviceId" to scope.server.deviceId))).toString())
                        }
                    }
                    serve(fixture) { stream, request, input ->
                        assertEquals("Bearer fixture-token", request.headers["Authorization"].toString())
                        val body = ByteArray(request.headers["Content-Length"].toString().toInt()); input.readFully(body)
                        val rpc = Json.parseToJsonElement(body.decodeToString()).jsonObject
                        assertEquals("fixture.read", rpc.text("method"))
                        stream.response(fields("jsonrpc" to "2.0", "id" to rpc["id"], "result" to fields("ok" to true)).toString())
                    }
                    // Actual file adapter entry points must select the same native wire as RPC.
                    serve(fixture) { stream, request, _ ->
                        assertEquals("Bearer fixture-token", request.headers["Authorization"].toString())
                        stream.write("HTTP/1.1 200 OK\r\nContent-Length: 3\r\nETag: fixture\r\n\r\nabc".encodeToByteArray(), 15_000)
                    }
                    serve(fixture) { stream, request, _ ->
                        assertEquals("bytes=0-2", request.headers["Range"].toString())
                        stream.write("HTTP/1.1 206 Partial\r\nContent-Range: bytes 0-2/3\r\nETag: fixture\r\nContent-Length: 3\r\n\r\nabc".encodeToByteArray(), 15_000)
                    }
                    serve(fixture) { stream, request, _ ->
                        assertTrue(request.uri.toString().endsWith("?type=archive"))
                        stream.response("abc")
                    }
                    serve(fixture) { stream, request, input ->
                        assertEquals("/uploads", request.uri.toString())
                        val prefix = ByteArray(4); input.readFully(prefix)
                        val size = prefix.fold(0) { n, b -> (n shl 8) or (b.toInt() and 255) }
                        val metadata = ByteArray(size); input.readFully(metadata)
                        val body = ByteArray(3); input.readFully(body); assertEquals("abc", body.decodeToString())
                        stream.response(fields("state" to "completed", "result" to fields("file" to fields(
                            "name" to "fixture.bin", "kind" to "file", "size" to 3,
                            "location" to fields("spaceId" to "sp_http-fixture-user", "path" to "fixture.bin"),
                            "times" to fields()))).toString())
                    }
                    serve(fixture) { stream, request, input ->
                        assertEquals("Bearer fixture-token", request.headers["Authorization"].toString())
                        val body = ByteArray(request.headers["Content-Length"].toString().toInt()); input.readFully(body)
                        assertEquals("fixture.write", Json.parseToJsonElement(body.decodeToString()).jsonObject.text("method"))
                        writes++
                        stream.write("HTTP/1.1 200 OK\r\nContent-Length: 100\r\n\r\npartial".encodeToByteArray(), 15_000)
                    }
                }
                assertTrue(remote.authenticated("fixture.read", fields()).flag("ok"))
                val path = AccessPath("/spaces/sp_http-fixture-user/files/fixture.bin")
                val content = assertIs<FsResult.Success<FsRead<RemoteContent>>>(remote.read(path, FsContentVariant.ORIGINAL)).value.value
                val reader = content.source.open()
                try { assertEquals("abc", reader.read(3)!!.decodeToString()) } finally { reader.close() }
                assertEquals(3L, remote.downloadArchive(com.hea.cli.protocol.filecenter.DownloadSource.Directory(com.hea.cli.protocol.common.RemotePath(path.value)), "${storage.temporary}/archive", "test-archive"))
                val source = object : BinarySource {
                    override val sizeBytes = 3L
                    override suspend fun open(offset: Long): BinaryReader = object : BinaryReader {
                        var at = offset.toInt()
                        override suspend fun read(maxBytes: Int): ByteArray? {
                            if (at == 3) return null
                            val end = minOf(3, at + maxBytes)
                            return "abc".encodeToByteArray().copyOfRange(at, end).also { at = end }
                        }
                        override suspend fun close() {}
                    }
                }
                assertIs<FsResult.Success<Unit>>(remote.upload(AccessPath("/spaces/sp_http-fixture-user/files"), "fixture.bin", source))
                assertFails { remote.authenticated("fixture.write", fields(), ReplaySafety.NON_REPLAYABLE) }
                peer.await()
                assertEquals(1, writes)
                remote.close().join()
                assertFailsWith<CancellationException> { remote.authenticated("fixture.read", fields()) }
                Unit
            } finally {
                remote.close().join(); group.close(); wire.close(); fixture.close()
                listOf(storage.durable, storage.cache, storage.temporary).forEach(AppleIO::remove)
            }
        } } finally { Dispatchers.resetMain() }
    }

    @Test fun accountOwnerVerifiesIdentityBeforeAuthenticatedBusiness() = runBlocking {
        withTimeout(30_000) {
            val fixture = tailcatNativeFixture(scope)
            val storage = IosPlatformStorage("tailcat-owner-${uuid()}"); storage.prepare()
            val logs = IosDiagnosticLogs(storage, IosConsoleOutput { _, _ -> })
            fun owner(account: AccountScope) = AppleTailcatAccount(account, TAILCAT_HTTP_ORIGIN,
                RpcPriorityGate(), logs, {},
                { TailcatConnection(account, fixture.connection.port, fixture.connection.capabilityForTransport()) }, { true })
            val current = owner(scope)
            val wrong = owner(scope.copy(server = ServerIdentity("different-nas")))
            suspend fun identity() = serve(fixture) { stream, request, input ->
                assertNull(request.headers["Authorization"])
                val body = ByteArray(request.headers["Content-Length"].toString().toInt()); input.readFully(body)
                val rpc = Json.parseToJsonElement(body.decodeToString()).jsonObject
                assertEquals(ServerContract.BOOTSTRAP, rpc["method"]!!.jsonPrimitive.content)
                stream.response(fields("jsonrpc" to "2.0", "id" to rpc["id"]!!,
                    "result" to fields("server" to fields("deviceId" to scope.server.deviceId))).toString())
            }
            try {
                val peer = async(Dispatchers.Default) {
                    identity()
                    serve(fixture) { stream, request, _ ->
                        assertEquals("Bearer fixture-token", request.headers["Authorization"].toString())
                        stream.response("verified")
                    }
                    identity()
                }
                assertEquals("verified", current.use { it.message(TAILCAT_HTTP_ORIGIN, io.ktor.http.HttpMethod.Get, 100, "fixture-token") })
                assertEquals("identity_mismatch", assertFailsWith<ClientException> {
                    wrong.use { error("must_not_reach_business") }
                }.code)
                peer.await()
            } finally {
                current.close(); wrong.close(); fixture.close()
                listOf(storage.durable, storage.cache, storage.temporary).forEach(AppleIO::remove)
            }
        }
    }

    @Test fun rpcUploadRangeAndMultiMiBDownloadPreserveBusinessProtocol() = runBlocking {
        withTimeout(120_000) {
            val fixture = tailcatNativeFixture(scope)
            val client = openAppleTailcat(fixture.connection)
            val transport = AppleTailcatHttp(TAILCAT_HTTP_ORIGIN) { client.dial(15_000) }
            val total = 8 * 1024 * 1024
            try {
                withTailcatWire(transport) { wire, root ->
                    val peer = async(Dispatchers.Default) {
                        serve(fixture) { stream, request, input ->
                            assertEquals("/api/v1/rpc", request.uri.toString())
                            assertEquals("Bearer fixture-token", request.headers["Authorization"].toString())
                            assertEquals(ServerContract.REQUESTED_WITH_VALUE, request.headers[ServerContract.REQUESTED_WITH_HEADER].toString())
                            val body = ByteArray(request.headers["Content-Length"].toString().toInt())
                            input.readFully(body)
                            val json = Json.parseToJsonElement(body.decodeToString()).jsonObject
                            assertEquals("fixture.read", json["method"]!!.jsonPrimitive.content)
                            stream.response(fields("jsonrpc" to "2.0", "id" to json["id"]!!, "result" to fields("ok" to true)).toString())
                        }
                        serve(fixture) { stream, request, input ->
                            assertEquals("/uploads", request.uri.toString())
                            assertEquals("fixture-idempotency", request.headers["Idempotency-Key"].toString())
                            val prefix = ByteArray(4); input.readFully(prefix)
                            val size = prefix.fold(0) { value, byte -> (value shl 8) or (byte.toInt() and 255) }
                            val metadata = ByteArray(size); input.readFully(metadata)
                            assertEquals("fixture.bin", Json.parseToJsonElement(metadata.decodeToString()).jsonObject["name"]!!.jsonPrimitive.content)
                            assertEquals((total + 4 + size).toString(), request.headers["Content-Length"].toString())
                            val buffer = ByteArray(65536)
                            repeat(total / buffer.size) {
                                input.readFully(buffer)
                                assertTrue(buffer.all { it == 42.toByte() })
                            }
                            stream.response("{\"ok\":true}")
                        }
                        serve(fixture) { stream, request, _ ->
                            assertEquals("bytes=5-8", request.headers["Range"].toString())
                            stream.write("HTTP/1.1 206 Partial\r\nContent-Range: bytes 5-8/10\r\nETag: fixture\r\nContent-Length: 4\r\n\r\nfghi".encodeToByteArray(), 15_000)
                        }
                        serve(fixture) { stream, _, _ ->
                            stream.write("HTTP/1.1 200 OK\r\nContent-Length: $total\r\nETag: fixture\r\n\r\n".encodeToByteArray(), 15_000)
                            repeat(total / 65536) { stream.write(ByteArray(65536) { 42 }, 15_000) }
                        }
                    }
                    assertEquals(true, wire.rpc("$TAILCAT_HTTP_ORIGIN/api/v1/rpc", "fixture.read", fields(), "fixture-token")["ok"]!!.jsonPrimitive.boolean)
                    var readerClosed = false
                    val source = object : BinarySource {
                        override val sizeBytes = total.toLong()
                        override suspend fun open(offset: Long): BinaryReader = object : BinaryReader {
                            var remaining = total.toLong() - offset
                            override suspend fun read(maxBytes: Int): ByteArray? {
                                if (remaining == 0L) return null
                                val count = minOf(remaining, maxBytes.toLong()).toInt()
                                remaining -= count
                                return ByteArray(count) { 42 }
                            }
                            override suspend fun close() { readerClosed = true }
                        }
                    }
                    assertEquals("{\"ok\":true}", wire.upload("$TAILCAT_HTTP_ORIGIN/uploads", "fixture-token", source, fields("name" to "fixture.bin"), 0, total.toLong(), "fixture-idempotency"))
                    assertTrue(readerClosed)
                    assertEquals("fghi", wire.chunk("$TAILCAT_HTTP_ORIGIN/file", "fixture-token", 5, 4, 10, "fixture", taskId = "fixture-range").decodeToString())
                    assertEquals(total.toLong(), wire.download("$TAILCAT_HTTP_ORIGIN/file", "fixture-token", "$root/download").size)
                    val file = AppleIO.openRead("$root/download")
                    try {
                        var received = 0
                        while (true) {
                            val bytes = AppleIO.read(file, 65536)
                            if (bytes.isEmpty()) break
                            received += bytes.size
                            assertTrue(bytes.all { it == 42.toByte() })
                        }
                        assertEquals(total, received)
                    } finally { AppleIO.close(file) }
                    peer.await()
                }
            } finally { client.close(); fixture.close() }
        }
    }

    @Test fun cancelledDownloadJoinsNativeReadAndRemovesPartial() = runBlocking {
        withTimeout(30_000) {
            val fixture = tailcatNativeFixture(scope)
            val client = openAppleTailcat(fixture.connection)
            try {
                withTailcatWire(AppleTailcatHttp(TAILCAT_HTTP_ORIGIN) { client.dial(15_000) }) { wire, root ->
                    val sent = CompletableDeferred<Unit>()
                    val peer = launch(Dispatchers.Default) {
                        serve(fixture) { stream, _, _ ->
                            stream.write("HTTP/1.1 200 OK\r\nContent-Length: 100000000\r\n\r\npartial".encodeToByteArray(), 15_000)
                            sent.complete(Unit)
                            awaitCancellation()
                        }
                    }
                    val transfer = async { wire.download("$TAILCAT_HTTP_ORIGIN/file", "fixture", "$root/partial") }
                    sent.await()
                    transfer.cancel()
                    withTimeout(3000) { assertFailsWith<CancellationException> { transfer.await() } }
                    assertFalse(AppleIO.fm.fileExistsAtPath("$root/partial"))
                    peer.cancelAndJoin()
                }
            } finally { client.close(); fixture.close() }
        }
    }
}
