package com.hea.cli.mobile

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.WorkManager
import androidx.work.Configuration
import com.hea.cli.mobile.app.AndroidClientRuntime
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.common.logging.*
import com.hea.cli.common.routing.*
import com.hea.cli.common.scope.*
import com.hea.cli.common.session.*
import com.hea.cli.mobile.network.*
import com.hea.cli.mobile.client.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import java.net.ServerSocket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

@RunWith(AndroidJUnit4::class)
class CredentialVerificationWireTest {
    @Test fun passwordProofFailureVerifiesWithoutReplayingWriteOrLosingAccount() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val logger = Logger("credential-fixture", LogSink {})
        val network = AndroidNetworkMonitor(context, logger)
        val http = AndroidRouteHttp(network, true)
        val socket = ServerSocket(0, 16, java.net.InetAddress.getByName("127.0.0.1"))
        val threads = Executors.newCachedThreadPool()
        val connections = java.util.concurrent.CopyOnWriteArrayList<java.net.Socket>()
        val writes = AtomicInteger(); val probes = AtomicInteger(); val reads = AtomicInteger()
        val verifyCode = AtomicInteger(200)
        val restricted = java.util.concurrent.atomic.AtomicBoolean(false)
        val scope = AccountScope(ServerIdentity("credential-fixture-${java.util.UUID.randomUUID()}"), "a1b2c3")
        threads.submit {
            while (!socket.isClosed) {
                val client = try { socket.accept() } catch (_: Exception) { break }
                connections.add(client)
                threads.submit {
                    try { client.use {
                        val input = it.getInputStream().bufferedReader(); input.readLine() ?: return@use
                        var length = 0
                        while (true) {
                            val line = input.readLine() ?: return@use
                            if (line.isEmpty()) break
                            if (line.startsWith("Content-Length:", true)) length = line.substringAfter(':').trim().toInt()
                        }
                        val body = CharArray(length); var offset = 0
                        while (offset < length) { val n = input.read(body, offset, length-offset); if (n < 0) return@use; offset += n }
                        val request = JSONObject(String(body)); val method = request.getString("method")
                        var status = 200
                        val envelope = JSONObject().put("id", request.get("id")).put("jsonrpc", "2.0")
                        when (method) {
                            ServerContract.BOOTSTRAP -> envelope.put("result", JSONObject().put("server", JSONObject().put("deviceId", scope.server.deviceId))
                                .put("setup", JSONObject().put("initialized", true).put("registrationAllowed", false)))
                            ServerContract.PRE_AUTH -> envelope.put("result", JSONObject().put("algorithm", "challenge_v1").put("preAuthId", "fixture")
                                .put("salt", "fixture").put("newSalt", "fixture-new").put("challenge", "fixture"))
                            ServerContract.LOGIN -> envelope.put("result", JSONObject().put("session", JSONObject().put("expiresAt", System.currentTimeMillis()+60_000).put("accessToken", "fixture-token"))
                                .put("context", JSONObject().put("server", JSONObject().put("deviceId", scope.server.deviceId))
                                    .put("user", JSONObject().put("userId", scope.userId).put("userName", "fixture").put("needChangePassword", true))))
                            ServerContract.CHANGE_PASSWORD -> { writes.incrementAndGet(); envelope.put("error", JSONObject().put("code", 1001)) }
                            ServerContract.REFRESH_SESSION -> {
                                probes.incrementAndGet(); Thread.sleep(80)
                                status = if (verifyCode.get() >= 1000) 200 else verifyCode.get()
                                envelope.put("result", JSONObject().put("session", JSONObject().put("expiresAt", System.currentTimeMillis()+60_000))
                                    .put("context", JSONObject().put("server", JSONObject().put("deviceId", scope.server.deviceId))
                                        .put("user", JSONObject().put("userId", scope.userId).put("needChangePassword", restricted.get()))))
                            }
                            else -> { reads.incrementAndGet(); envelope.put("result", JSONObject()) }
                        }
                        if (method == ServerContract.REFRESH_SESSION && verifyCode.get() >= 1000) {
                            envelope.remove("result"); envelope.put("error", JSONObject().put("code", verifyCode.get()))
                        }
                        val payload = envelope.toString().toByteArray()
                        it.getOutputStream().apply {
                            write("HTTP/1.1 $status Fixture\r\nContent-Type: application/json\r\nContent-Length: ${payload.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            write(payload); flush()
                        }
                    } } catch (_: Exception) { }
                }
            }
        }
        val gate = AccountAuthorization(System::currentTimeMillis)
        val router = object : EndpointRouter {
            override suspend fun select(request: RouteRequest, network: NetworkState): Outcome<RouteDecision> = Outcome.Success(RouteDecision.Use(
                VerifiedRoute(Endpoint("fixture", scope.server, ServiceEntry("http://127.0.0.1:${socket.localPort}", AccessKind.LOCAL_NETWORK)), network.generation)))
            override suspend fun report(request: RouteRequest, feedback: RouteFeedback, network: NetworkState) = select(request, network)
        }
        try {
            var persisted = 0
            val status = gate.activate(scope, "fixture")
            val wire = AndroidAccountWire(scope, "fixture", router, network, http, logger, AccountAuthorizationLease(status, gate),
                persistVerified = { received, expiry -> assertEquals(status.generation, received.generation); assertTrue(expiry > System.currentTimeMillis()); persisted++ })
            assertFailsWith<RemoteRpcException> { wire.call(ServerContract.CHANGE_PASSWORD, JSONObject(), ReplaySafety.NON_REPLAYABLE) }
            assertEquals(1, writes.get()); assertEquals(1, probes.get()); assertEquals(1, persisted)
            assertEquals(AuthorizationState.ALLOWED, gate.states.value[scope]?.state)
            wire.call("storage.stat", JSONObject()); assertEquals(1, reads.get())

            verifyCode.set(503)
            assertFails { wire.call(ServerContract.CHANGE_PASSWORD, JSONObject(), ReplaySafety.NON_REPLAYABLE) }
            val count = writes.get()
            assertFails { wire.call("storage.stat", JSONObject()) }
            assertEquals(1, reads.get()); assertEquals(count, writes.get())
            assertEquals(AuthorizationState.ALLOWED, gate.states.value[scope]?.state)
            verifyCode.set(200)
            delay(2_050)
            wire.call("storage.stat", JSONObject())
            assertEquals(2, reads.get()); assertEquals(count, writes.get())

            verifyCode.set(1001)
            assertFailsWith<AuthRequiredException> { wire.call(ServerContract.CHANGE_PASSWORD, JSONObject(), ReplaySafety.NON_REPLAYABLE) }
            assertEquals(AuthorizationState.LOGIN_REQUIRED, gate.states.value[scope]?.state)
            val finalProbes = probes.get()
            assertFailsWith<AuthRequiredException> { wire.call("storage.stat", JSONObject()) }
            assertEquals(finalProbes, probes.get()); assertEquals(2, reads.get())
            try { WorkManager.getInstance(context) } catch (_: IllegalStateException) { WorkManager.initialize(context, Configuration.Builder().build()) }
            val runtime = AndroidClientRuntime(context)
            val selected = runtime.registry.selected().valueOrThrow()
            val client = AndroidServerClient(runtime)
            restricted.set(true); verifyCode.set(200)
            assertTrue(client.login("http://127.0.0.1:${socket.localPort}", "fixture", "fixture", expectedDeviceId = scope.server.deviceId))
            val beforeProof = writes.get()
            assertEquals("invalid_password", assertFailsWith<ClientException> { client.changePassword("wrong", "replacement") }.code)
            assertEquals(beforeProof + 1, writes.get())
            assertEquals(AuthorizationState.PASSWORD_CHANGE_REQUIRED, runtime.authorization.states.value[scope]?.state)
            verifyCode.set(1001)
            assertEquals("authentication_required", assertFailsWith<ClientException> { client.changePassword("wrong", "replacement") }.code)
            assertEquals(beforeProof + 2, writes.get())
            assertEquals(AuthorizationState.LOGIN_REQUIRED, runtime.authorization.states.value[scope]?.state)
            withTimeout(5_000) { while (runtime.sessions.load(scope).valueOrThrow()?.credential != null) delay(10) }
            assertEquals(scope, runtime.registry.selected().valueOrThrow())
            assertEquals(AuthorizationState.LOGIN_REQUIRED, runtime.sessions.load(scope).valueOrThrow()?.authorizationState)
            runtime.registry.removeAccount(scope).valueOrThrow()
            runtime.registry.select(selected).valueOrThrow()
            println("AUTH_PROOF writes=${writes.get()} probes=${probes.get()} reads=${reads.get()} no_write_replay=true")
        } finally { http.close(); socket.close(); connections.forEach { it.close() }; threads.shutdownNow() }
    }
}
