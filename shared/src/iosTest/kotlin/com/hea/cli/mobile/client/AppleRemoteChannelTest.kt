@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.hea.cli.mobile.client

import com.hea.cli.common.routing.RemoteFailureKind
import com.hea.cli.common.routing.ReplaySafety
import com.hea.cli.common.scope.*
import com.hea.cli.common.session.*
import com.hea.cli.fs.*
import com.hea.cli.mobile.app.IosPlatformStorage
import io.ktor.http.HttpMethod
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import platform.Foundation.NSProcessInfo
import kotlin.test.*

/** Guest-local HTTP server records the actual HTTP requests received on each path. */
class AppleRemoteChannelTest {
    private enum class Scenario { READ, WRITE, RATE_LIMIT }

    @Test fun readUsesRemainingVerifiedChannel() = exercise(Scenario.READ)
    @Test fun ambiguousWriteIsSentOnlyOnce() = exercise(Scenario.WRITE)

    @Test fun rateLimitKeepsDelayAndNextReadUsesAlternate() = exercise(Scenario.RATE_LIMIT)

    private fun exercise(scenario: Scenario) = runTest {
        val address = requireNotNull(NSProcessInfo.processInfo.environment["IOS_AUTH_FIXTURE"] as? String)
        require(address.startsWith("http://127.0.0.1:"))
        val dispatcher = newSingleThreadContext("remote-channel-test")
        Dispatchers.setMain(dispatcher)
        try { withContext(dispatcher) {
            val storage = IosPlatformStorage("remote-channel-${uuid()}").also { it.prepare() }
            val logs = IosDiagnosticLogs(storage, IosConsoleOutput { _, _ -> })
            val priority = RpcPriorityGate()
            val wire = AppleNetwork(priority, logs)
            suspend fun control(action: String) = Json.parseToJsonElement(
                wire.message("$address/$action", HttpMethod.Get, 4096, null)).jsonObject
            val server = control("route-reset").text("deviceId")
            val scope = AccountScope(ServerIdentity(server), "fixture-user")
            fun candidate(id: String) = ClientEndpoint("$address/$id", false, server)
            val primary = candidate("primary")
            val session = ClientSession(server, scope.userId, "fixture", primary, uuid(), false)
            val auth = AccountAuthorization(::nowMillis)
            val group = AuthorizedRequests(AccountAuthorizationLease(auth.activate(scope, "fixture"), auth),
                { error -> clientAuthorizationFailure(error as? ClientException, true) }) {}
            val remote = AppleFsRemote(session, "only-for-this-fixture", wire, AppleFsStore(scope, storage.durable),
                logs, priority, listOf(candidate("foreign"), candidate("alternate")), storage.temporary, group, valid = { true })
            try {
                assertEquals("primary", remote.authenticated("fixture.read", fields()).text("via"))
                control(if (scenario == Scenario.RATE_LIMIT) "route-limit-primary" else "route-stop-primary")
                if (scenario == Scenario.WRITE) {
                    assertFailsWith<ClientException> {
                        remote.authenticated("fixture.write", fields(), ReplaySafety.NON_REPLAYABLE)
                    }
                    assertNull(control("stats").obj("routes")["alternate.authorized"])
                }
                if (scenario == Scenario.RATE_LIMIT) {
                    val failure = assertFailsWith<ClientException> { remote.authenticated("fixture.read", fields()) }
                    val reason = assertNotNull(failure.remoteAccessFailure)
                    assertEquals(RemoteFailureKind.RATE_LIMITED, reason.kind)
                    assertEquals(60_000L, reason.retryAfterMillis)
                    assertNull(control("stats").obj("routes")["alternate.authorized"])
                }
                assertEquals("alternate", remote.authenticated("fixture.read", fields()).text("via"))
                val counts = control("stats").obj("routes")
                assertEquals(2L, counts.number("primary.authorized"))
                assertTrue((counts.number("foreign.anonymous") ?: 0) > 0)
                assertNull(counts["foreign.authorized"])
                assertTrue((counts.number("alternate.anonymous") ?: 0) > 0)
                assertEquals(1L, counts.number("alternate.authorized"))
                assertEquals(AuthorizationState.ALLOWED, auth.states.value[scope]?.state)
            } finally {
                remote.close().join(); group.close(); wire.close()
                AppleIO.remove(storage.durable); AppleIO.remove(storage.cache); AppleIO.remove(storage.temporary)
            }
        } } finally { Dispatchers.resetMain(); dispatcher.close() }
    }
}
