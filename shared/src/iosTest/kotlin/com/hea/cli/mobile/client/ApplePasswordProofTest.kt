@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)
package com.hea.cli.mobile.client

import com.hea.cli.common.scope.*
import com.hea.cli.common.session.*
import com.hea.cli.common.routing.ReplaySafety
import com.hea.cli.fs.*
import com.hea.cli.mobile.app.IosPlatformStorage
import io.ktor.http.HttpMethod
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import platform.Foundation.*
import kotlin.test.*

/** Explicit native loopback integration; requires ios_auth_fixture.py, never contacts a user's NAS. */
class ApplePasswordProofTest {
    @Test fun coldRestoreOutageKeepsOnlineIntentAndRecoversWithoutRelogin() = runTest {
        val address = requireNotNull(NSProcessInfo.processInfo.environment["IOS_AUTH_FIXTURE"] as? String)
        require(address.startsWith("http://127.0.0.1:"))
        val dispatcher = newSingleThreadContext("restore-test-main")
        Dispatchers.setMain(dispatcher)
        try { withContext(Dispatchers.Main) {
            val storage = IosPlatformStorage("restore-recovery-${uuid()}"); storage.prepare()
            storage.legalNetwork.update(true)
            val logs = IosDiagnosticLogs(storage, IosConsoleOutput { _, _ -> })
            val wire = AppleNetwork(RpcPriorityGate(), logs)
            suspend fun control(action: String) = Json.parseToJsonElement(
                wire.message("$address/$action", HttpMethod.Get, 4096, null)).jsonObject
            val state = control("proof-offline")
            val endpoint = ClientEndpoint(address, true, state.text("deviceId"))
            val savedAccounts = PersistentAccountSessions(AppleSessionIndex(storage), AppleCredentialStore(), ::uuid)
            val saved = savedAccounts.remember(AuthenticatedClient(
                ClientSession(state.text("deviceId"), "a1b2c3", "fixture-user", endpoint, uuid(), false),
                "fixture-only-token", nowMillis() + 3600_000, personalRoot = "/spaces/sp_a1b2c3/files"))
            val client = IosRemoteClient(storage, logs)
            try {
                val restored = assertNotNull(client.restore())
                assertFalse(restored.offline)
                assertEquals(SessionRecoveryState.CACHED, client.recoveryState)
                assertEquals(saved.scope, savedAccounts.selected()!!.scope)
                assertEquals(saved.session.credential, savedAccounts.find(saved.scope)!!.session.credential)
                val recoveryStarted = kotlin.time.TimeSource.Monotonic.markNow()
                val requestsBeforeRecovery = control("proof-valid").number("protected")!!
                // Stay on the same network and let the normal 30-second foreground monitor run.
                withTimeout(40_000) {
                    while (client.recoveryState != SessionRecoveryState.VERIFIED) delay(50)
                }
                assertTrue(control("stats").number("protected")!! > requestsBeforeRecovery)
                println("IOS_FOREGROUND_SESSION_RECOVERED elapsedMs=${recoveryStarted.elapsedNow().inWholeMilliseconds}")
                assertEquals(restored.generation, client.currentSession!!.generation)
                assertEquals("/spaces/sp_a1b2c3/files", client.personalRoot)
                assertEquals(saved.session.credential, savedAccounts.find(saved.scope)!!.session.credential)
                val offline = client.openOffline()
                assertTrue(offline.offline)
                delay(250) // Let the cancelled online owner's requests drain.
                val before = control("stats").number("protected")
                client.refreshConnection()
                delay(250)
                assertEquals(before, control("stats").number("protected"))
            } finally {
                client.close(); control("proof-valid"); wire.close()
                savedAccounts.removeAccount(saved.scope)
                AppleIO.remove(storage.durable); AppleIO.remove(storage.cache); AppleIO.remove(storage.temporary)
            }
        } } finally { Dispatchers.resetMain(); dispatcher.close() }
    }

    @Test fun addressCacheFailureDoesNotBlockVerifiedRpc() = runTest {
        val address = requireNotNull(NSProcessInfo.processInfo.environment["IOS_AUTH_FIXTURE"] as? String)
        require(address.startsWith("http://127.0.0.1:"))
        Dispatchers.setMain(Dispatchers.Default)
        try { withContext(Dispatchers.Default) {
            val root = NSTemporaryDirectory() + "address-cache-${uuid()}"
            val storage = IosPlatformStorage("address-cache-${uuid()}"); storage.prepare()
            var warnings = 0
            val logs = IosDiagnosticLogs(storage, IosConsoleOutput { _, line ->
                if (line.contains("ios.discovery.persist_failed")) warnings++
            })
            val priority = RpcPriorityGate(); val wire = AppleNetwork(priority, logs)
            val state = Json.parseToJsonElement(wire.message("$address/proof-valid", HttpMethod.Get, 4096, null)).jsonObject
            val scope = AccountScope(ServerIdentity(state.text("deviceId")), "a1b2c3")
            val endpoint = ClientEndpoint(address, true, scope.server.deviceId)
            val session = ClientSession(scope.server.deviceId, scope.userId, "fixture", endpoint, uuid(), false)
            val gate = AccountAuthorization(::nowMillis)
            val group = AuthorizedRequests(AccountAuthorizationLease(gate.activate(scope, "fixture"), gate),
                { AuthorizationFailure.NONE }) { }
            var writes = 0; var failWrite = true
            val remote = AppleFsRemote(session, "fixture", wire, AppleFsStore(scope, root), logs, priority,
                listOf(endpoint), root, group, valid = { true }, persistEndpoint = {
                    writes++; if (failWrite) throw IllegalStateException("fixture_disk_unavailable")
                })
            try {
                val row = remote.authenticated(ServerContract.REFRESH_SESSION, fields())
                assertEquals(scope.server.deviceId, row.obj("context").obj("server").text("deviceId"))
                assertTrue(writes > 0); assertTrue(warnings > 0)
                failWrite = false
                remote.authenticated(ServerContract.REFRESH_SESSION, fields())
                val committedWrites = writes
                repeat(3) { remote.authenticated(ServerContract.REFRESH_SESSION, fields()) }
                assertEquals(committedWrites, writes)
                assertEquals(AuthorizationState.ALLOWED, gate.states.value[scope]?.state)
            } finally { remote.close().join(); group.close(); wire.close(); AppleIO.remove(root) }
        } } finally { Dispatchers.resetMain() }
    }

    @Test fun proofFailureVerifiesGrantAndNeverReplaysPasswordWrite() = runTest {
        val address = requireNotNull(NSProcessInfo.processInfo.environment["IOS_AUTH_FIXTURE"] as? String)
        require(address.startsWith("http://127.0.0.1:"))
        Dispatchers.setMain(Dispatchers.Default)
        try { withContext(Dispatchers.Default) {
            val root = NSTemporaryDirectory() + "auth-proof-${uuid()}"
            val storage = IosPlatformStorage("auth-proof-${uuid()}"); storage.prepare()
            val logs = IosDiagnosticLogs(storage, IosConsoleOutput { _, _ -> })
            val priority = RpcPriorityGate(); val wire = AppleNetwork(priority, logs)
            suspend fun control(action: String) = Json.parseToJsonElement(wire.message("$address/$action", HttpMethod.Get, 4096, null)).jsonObject
            val before = control("proof-valid")
            val scope = AccountScope(ServerIdentity(before.text("deviceId")), "a1b2c3")
            val endpoint = ClientEndpoint(address, true, scope.server.deviceId)
            val session = ClientSession(scope.server.deviceId, scope.userId, "fixture", endpoint, uuid(), false)
            val gate = AccountAuthorization(::nowMillis)
            val status = gate.activate(scope, "fixture")
            var events = 0; var persisted = 0
            val group = AuthorizedRequests(AccountAuthorizationLease(status, gate), { error ->
                val e = error as? ClientException
                clientAuthorizationFailure(e, true)
            }) { events++ }
            val store = AppleFsStore(scope, root)
            val remote = AppleFsRemote(session, "fixture", wire, store, logs, priority, listOf(endpoint), root, group,
                valid = { true }, persistVerified = { persisted++ })
            suspend fun proof() = remote.authenticated(ServerContract.CHANGE_PASSWORD, fields(), ReplaySafety.NON_REPLAYABLE)
            try {
                assertEquals("invalid_password", assertFailsWith<ClientException> { proof() }.code)
                assertEquals(AuthorizationState.ALLOWED, gate.states.value[scope]?.state)
                assertEquals(1, persisted); assertEquals(0, events)
                control("proof-offline")
                assertEquals("network_failed", assertFailsWith<ClientException> { proof() }.code)
                val count = control("stats").number("proofWrites")
                assertEquals("network_failed", assertFailsWith<ClientException> { remote.authenticated(ServerContract.REFRESH_SESSION, fields()) }.code)
                assertEquals(count, control("stats").number("proofWrites"))
                assertEquals(AuthorizationState.ALLOWED, gate.states.value[scope]?.state)
                control("proof-valid")
                delay(2_050)
                remote.authenticated(ServerContract.REFRESH_SESSION, fields())
                assertEquals(count, control("stats").number("proofWrites"))
                // A proxy HTTP 401 is not a NAS account rejection. Retain the grant
                // while verification is pending; only the NAS RPC result revokes it.
                control("proof-http401")
                assertEquals("network_failed", assertFailsWith<ClientException> { proof() }.code)
                assertEquals(AuthorizationState.ALLOWED, gate.states.value[scope]?.state)
                assertEquals(0, events)
                control("proof-invalid")
                delay(2_050)
                assertEquals("unauthenticated", assertFailsWith<ClientException> {
                    remote.authenticated(ServerContract.REFRESH_SESSION, fields())
                }.code)
                assertEquals("unauthenticated", assertFailsWith<ClientException> { proof() }.code)
                assertEquals(AuthorizationState.LOGIN_REQUIRED, gate.states.value[scope]?.state)
                assertEquals(1, events)
                val after = control("stats")
                assertEquals((before.number("proofWrites") ?: 0) + 3, after.number("proofWrites"))
                assertEquals("unauthenticated", assertFailsWith<ClientException> { remote.authenticated(ServerContract.STAT, fields()) }.code)
                assertEquals(after.number("protected"), control("stats").number("protected"))
                println("IOS_PASSWORD_PROOF_PASS writes=3 no_replay=true")
            } finally { remote.close(); group.close(); wire.close(); AppleIO.remove(root) }
        } } finally { Dispatchers.resetMain() }
    }
}
