package com.hea.cli.mobile

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.common.logging.*
import com.hea.cli.common.routing.*
import com.hea.cli.common.scope.*
import com.hea.cli.common.session.*
import com.hea.cli.mobile.network.*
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
class AccountWireAuthorizationTest {
    @Test fun dispatchGuardRunsAfterRouteWaitWithoutRetryOrNetworkFailureFeedback(): Unit = runBlocking {
        withTimeout(10_000) {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val logger = Logger("dispatch-fixture", LogSink {})
            val network = AndroidNetworkMonitor(context, logger)
            val http = AndroidRouteHttp(network, true)
            val socket = ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
            val selecting = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val scope = AccountScope(ServerIdentity("dispatch-fixture"), "a")
            val routeCalls = AtomicInteger()
            val feedback = AtomicInteger()
            val guardCalls = AtomicInteger()
            val current = java.util.concurrent.atomic.AtomicBoolean(true)
            // IOException is intentionally used: a local guard rejection must not enter read retries.
            val rejected = java.io.IOException("fixture_source_retired")
            val router = object : EndpointRouter {
                override suspend fun select(request: RouteRequest, state: NetworkState): Outcome<RouteDecision> {
                    routeCalls.incrementAndGet()
                    selecting.complete(Unit)
                    release.await()
                    return Outcome.Success(RouteDecision.Use(VerifiedRoute(Endpoint("fixture", scope.server,
                        ServiceEntry("http://127.0.0.1:${socket.localPort}", AccessKind.LOCAL_NETWORK)), network.current().generation)))
                }
                override suspend fun report(request: RouteRequest, value: RouteFeedback, state: NetworkState): Outcome<RouteDecision> {
                    feedback.incrementAndGet()
                    error("local refusal must not score a route")
                }
            }
            try {
                val wire = AndroidAccountWire(scope, "fixture", router, network, http, logger)
                val pending = async {
                    runCatching { wire.call("storage.stat", JSONObject(), beforeDispatch = {
                        guardCalls.incrementAndGet()
                        if (!current.get()) throw rejected
                    }) }
                }
                selecting.await()
                current.set(false)
                release.complete(Unit)
                assertSame(rejected, pending.await().exceptionOrNull())
                assertEquals(1, guardCalls.get())
                assertEquals(1, routeCalls.get())
                assertEquals(0, feedback.get())
                // The call has completed, and no HTTP work is left to race this observation.
                socket.soTimeout = 200
                assertFailsWith<java.net.SocketTimeoutException> { socket.accept().use { error("unexpected HTTP connection") } }
            } finally { release.complete(Unit); http.close(); socket.close() }
        }
    }

    @Test fun actualHttpAndRpcFailuresCloseOnlyTheCorrectGrant() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val logger = Logger("fixture", LogSink {})
        val network = AndroidNetworkMonitor(context, logger)
        val http = AndroidRouteHttp(network, true)
        val socket = ServerSocket(0, 16, java.net.InetAddress.getByName("127.0.0.1"))
        val threads = Executors.newCachedThreadPool()
        val requests = AtomicInteger()
        val responseCode = AtomicInteger(401)
        val connections = java.util.concurrent.CopyOnWriteArrayList<java.net.Socket>()
        threads.submit {
            while (!socket.isClosed) {
                val client = try { socket.accept() } catch (_: Exception) { break }
                connections.add(client)
                threads.submit {
                    try { client.use {
                        val input = it.getInputStream().bufferedReader()
                        input.readLine() ?: return@use
                        var length = 0
                        while (true) {
                            val line = input.readLine() ?: return@use
                            if (line.isEmpty()) break
                            if (line.startsWith("Content-Length:", true)) length = line.substringAfter(':').trim().toInt()
                        }
                        val body = CharArray(length); var offset = 0
                        while (offset < length) { val n = input.read(body, offset, length-offset); if (n < 0) return@use; offset += n }
                        requests.incrementAndGet()
                        val id = JSONObject(String(body)).get("id")
                        val code = responseCode.get()
                        val status = if (code < 1000) code else 200
                        val result = if (code >= 1000) JSONObject().put("jsonrpc", "2.0").put("id", id)
                            .put("error", JSONObject().put("code", code).put("message", "fixture")).toString() else "{}"
                        val payload = result.toByteArray()
                        it.getOutputStream().apply {
                            write("HTTP/1.1 $status Fixture\r\nContent-Type: application/json\r\nContent-Length: ${payload.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            write(payload); flush()
                        }
                    } } catch (_: Exception) { /* fixture cleanup */ }
                }
            }
        }
        val scope = AccountScope(ServerIdentity("wire-fixture"), "a")
        val gate = AccountAuthorization()
        val router = object : EndpointRouter {
            override suspend fun select(request: RouteRequest, network: NetworkState): Outcome<RouteDecision> = Outcome.Success(RouteDecision.Use(
                VerifiedRoute(Endpoint("fixture", scope.server, ServiceEntry("http://127.0.0.1:${socket.localPort}", AccessKind.LOCAL_NETWORK)), network.generation)))
            override suspend fun report(request: RouteRequest, feedback: RouteFeedback, network: NetworkState) = select(request, network)
        }
        try {
            for (code in listOf(401, 1001, 1012, 403, 500)) {
                responseCode.set(code)
                val grant = gate.activate(scope, "fixture-$code")
                val wire = AndroidAccountWire(scope, "fixture-$code", router, network, http, logger, AccountAuthorizationLease(grant, gate))
                val failure = assertFails { wire.call("storage.stat", JSONObject()) }
                println("AUTH_WIRE fixture_code=$code received=${failure.javaClass.simpleName}:${failure.message} requests=${requests.get()}")
                val expected = when (code) { 1001 -> AuthorizationState.LOGIN_REQUIRED; 1012 -> AuthorizationState.PASSWORD_CHANGE_REQUIRED; else -> AuthorizationState.ALLOWED }
                assertEquals(expected, gate.states.value[scope]?.state)
                val before = requests.get()
                assertFails { wire.call("storage.stat", JSONObject()) }
                // A read-only stat retries a temporary HTTP 500 once. A closed grant
                // must be rejected before either dispatch.
                val dispatches = when {
                    expected != AuthorizationState.ALLOWED -> 0
                    code == 500 -> 2
                    else -> 1
                }
                assertEquals(before + dispatches, requests.get(), "HTTP/RPC fixture $code")
                assertEquals(expected, gate.states.value[scope]?.state) // Gate refusal must not downgrade restricted credentials.
            }
        } finally { http.close(); socket.close(); connections.forEach { it.close() }; threads.shutdownNow() }
    }
}
