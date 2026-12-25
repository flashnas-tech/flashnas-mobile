@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)
package com.hea.cli.mobile.client

import com.hea.cli.common.scope.*
import com.hea.cli.common.session.*
import com.hea.cli.fs.*
import com.hea.cli.mobile.app.IosPlatformStorage
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import platform.Foundation.*
import kotlin.test.*

/** Native entry-point contract: no route/HTTP probe may run after the account gate closes. */
class AppleAuthorizationTest {
    @Test fun nativeDownloadCancelsSocketAndRemovesPartialOnPeerRejection() = runTest {
        // Explicit loopback fixture URL supplied only by the test launch environment.
        val address = requireNotNull(NSProcessInfo.processInfo.environment["IOS_AUTH_FIXTURE"] as? String) { "Start ios_auth_fixture.py and set IOS_AUTH_FIXTURE" }
        require(address.startsWith("http://127.0.0.1:"))
        withContext(Dispatchers.Default) {
            val root = NSTemporaryDirectory() + "auth-stream-${uuid()}"
            AppleIO.mkdir(root)
            val storage = IosPlatformStorage("auth-stream-${uuid()}"); storage.prepare()
            val logs = IosDiagnosticLogs(storage, IosConsoleOutput { _, _ -> })
            val wire = AppleNetwork(RpcPriorityGate(), logs)
            val gate = AccountAuthorization()
            val scope = AccountScope(ServerIdentity("stream-fixture"), "user")
            val group = AuthorizedRequests(AccountAuthorizationLease(gate.activate(scope, "fixture"), gate), {
                authorizationFailure((it as? ClientException)?.code, true)
            }) { }
            suspend fun stats() = kotlinx.serialization.json.Json.parseToJsonElement(
                wire.message("$address/stats", io.ktor.http.HttpMethod.Get, 4096, null)
            ) as kotlinx.serialization.json.JsonObject
            try {
                val before = stats()
                val running = launch { group.run { wire.download("$address/stream", "fixture", "$root/partial") } }
                withTimeout(5_000) {
                    while ((stats().number("streamOpened") ?: 0) <= (before.number("streamOpened") ?: 0)) delay(20)
                }
                val started = nowMillis()
                assertFailsWith<AuthorizationRequired> { group.run { throw ClientException("unauthenticated") } }
                withTimeout(2_000) { running.join() }
                withTimeout(2_000) {
                    while ((stats().number("streamClosed") ?: 0) <= (before.number("streamClosed") ?: 0)) delay(20)
                }
                assertFalse(NSFileManager.defaultManager.fileExistsAtPath("$root/partial"))
                println("IOS_AUTH_NATIVE_CANCEL_MS=" + (nowMillis() - started))
            } finally { group.close(); wire.close(); AppleIO.remove(root) }
        }
    }

    @Test fun rejectedGrantBlocksRpcContentPublicationAndUploadBeforeNetwork() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try { withContext(Dispatchers.Main) {
            val id = uuid()
            val root = NSTemporaryDirectory() + "auth-contract-$id"
            val scope = AccountScope(ServerIdentity("auth-contract"), "test-user")
            val storage = IosPlatformStorage("auth-contract-$id")
            storage.prepare()
            var networkRequests = 0
            val logs = IosDiagnosticLogs(storage, IosConsoleOutput { _, line -> if (line.contains("ios.rpc.started")) networkRequests++ })
            val gate = AccountAuthorization()
            val status = gate.activate(scope, "fixture-only")
            var signals = 0
            val group = AuthorizedRequests(AccountAuthorizationLease(status, gate), { AuthorizationFailure.NONE }) { signals++ }
            val priority = RpcPriorityGate()
            val wire = AppleNetwork(priority, logs)
            val store = AppleFsStore(scope, root)
            // Deliberately unreachable. Rejection must happen before bootstrap or any content IO.
            val endpoint = ClientEndpoint("http://127.0.0.1:1", true, scope.server.deviceId)
            val session = ClientSession(scope.server.deviceId, scope.userId, "fixture", endpoint, id, false)
            val remote = AppleFsRemote(session, "fixture-only", wire, store, logs, priority, listOf(endpoint), root, group, valid = { true })
            val path = AccessPath("/spaces/sp_test-user/files/test.png")
            try {
                gate.reject(status)
                val rpc = assertFailsWith<ClientException> { remote.authenticated(ServerContract.STAT, fields()) }
                assertEquals("unauthenticated", rpc.code)
                assertIs<FsResult.Failure>(remote.read(path, FsContentVariant.ORIGINAL))
                assertIs<FsResult.Failure>(remote.fetchNative(path, FsContentVariant.THUMBNAIL))
                val reservation = store.reserveStage()
        val source = reservation.file
                byteArrayOf(1,2,3).data().writeToFile(source, true)
                val content = store.stage(reservation, AppleNetwork.Metadata(3, "image/png", null))
                assertFailsWith<ClientException> { remote.retainNative(path, FsContentVariant.ORIGINAL, content) }
                assertNull(store.content(path, FsContentVariant.ORIGINAL))
                store.release(content.ref)
                assertIs<FsResult.Failure>(remote.upload(AccessPath("/spaces/sp_test-user/files"), "test.png", object : com.hea.cli.protocol.common.BinarySource {
                    override val sizeBytes = 3L
                    override suspend fun open(offset: Long): com.hea.cli.protocol.common.BinaryReader = error("unauthorized source open")
                }))
                assertEquals(0, networkRequests)
                assertEquals(1, signals)
            } finally {
                remote.close(); wire.close(); group.close(); AppleIO.remove(root)
            }
        } } finally { Dispatchers.resetMain() }
    }
}
