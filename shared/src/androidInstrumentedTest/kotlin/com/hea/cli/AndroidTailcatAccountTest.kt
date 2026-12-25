package com.hea.cli

import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.common.logging.*
import com.hea.cli.common.routing.*
import com.hea.cli.common.scope.*
import com.hea.cli.mobile.client.*
import com.hea.cli.mobile.network.*
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

class AndroidTailcatAccountTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().context
    private val logger = Logger("native-fixture", LogSink {})
    private val scope = AccountScope(ServerIdentity("nas"), "user")
    private fun material(target: AccountScope = scope): TailcatConnection {
        val data = Json.parseToJsonElement(File(context.cacheDir, "tailcat-peer.json").readText()).jsonObject
        return TailcatConnection(target, data.getValue("httpPort").jsonPrimitive.int, data.getValue("address").jsonPrimitive.content)
    }

    private fun task() = TaskRecord(TaskRef(scope, "native-task"), TaskRequest(scope,
        TaskPayload.Upload(com.hea.cli.fs.ContentRef("content://fixture/1"), RemotePath("/backup"), "fixture.bin"),
        "native-task", limits = TransferLimits(allowMeteredNetwork = true)), TaskState.QUEUED, 0)

    @Test fun taskNetworkSharesAccountTransportAndInterruptsOnlyTaskBodies() = runBlocking<Unit> {
        withTimeout(30_000) {
            val networks = AndroidNetworkMonitor(context, logger)
            val routes = AndroidRouteHttp(networks)
            val account = AndroidTailcatAccount(scope, { material() }, {}, {})
            routes.replaceNative(account)
            val route = VerifiedRoute(account.candidate, networks.current().generation)
            val taskRoutes = AndroidTaskRoutes()
            val tasks = AndroidTaskNetwork(networks, taskRoutes, routes)
            val record = task()
            try {
                routes.open(route).use { ordinary ->
                    tasks.open(record, route).use { lease ->
                        assertEquals(route, taskRoutes.route(record.ref))
                        val call = lease.native.newCall(Request.Builder().url(lease.resolve("/wait")).build())
                        call.awaitResponse().use { response ->
                            val reader = async { assertFailsWith<IOException> {
                                interruptibleHttpRead(call::cancel) { response.body!!.string() }
                            } }
                            delay(50); tasks.close(); reader.await()
                        }
                    }
                    ordinary.native.newCall(Request.Builder().url(ordinary.resolve("/denied")).build())
                        .awaitResponse().use { assertEquals(401, it.code) }
                }
                // A resumed task gets a fresh lease on the same account-owned native channel.
                tasks.open(record, route).use { resumed ->
                    val call = resumed.native.newCall(Request.Builder().url(resumed.resolve("/range"))
                        .header("Range", "bytes=10-19").build())
                    call.awaitResponse().use { response ->
                        assertEquals(206, response.code)
                        assertEquals("0123456789", interruptibleHttpRead(call::cancel) { response.body!!.string() })
                    }
                    var closed = 0
                    resumed.invokeOnClose { closed++ }
                    resumed.close(); resumed.close()
                    resumed.invokeOnClose { closed++ }
                    assertEquals(2, closed)
                }
            } finally { tasks.close(); routes.awaitClosed() }
        }
    }

    @Test fun taskInterruptedDuringNativeInitializationCannotPublishLateLease() = runBlocking<Unit> {
        withTimeout(30_000) {
            val networks = AndroidNetworkMonitor(context, logger)
            val routes = AndroidRouteHttp(networks)
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val account = AndroidTailcatAccount(scope, {
                entered.complete(Unit); release.await(); material()
            }, {}, {})
            routes.replaceNative(account)
            val route = VerifiedRoute(account.candidate, networks.current().generation)
            val taskRoutes = AndroidTaskRoutes()
            val tasks = AndroidTaskNetwork(networks, taskRoutes, routes)
            val record = task()
            try {
                val pending = async { assertFailsWith<IOException> { tasks.open(record, route) } }
                entered.await(); tasks.close(); release.complete(Unit)
                assertEquals("task_network_interrupted", pending.await().message)
                assertNull(taskRoutes.route(record.ref))
                tasks.open(record, route).use { resumed ->
                    resumed.native.newCall(Request.Builder().url(resumed.resolve("/denied")).build())
                        .awaitResponse().use { assertEquals(401, it.code) }
                }
            } finally { release.complete(Unit); tasks.close(); routes.awaitClosed() }
        }
    }

    @Test fun accountRouterUsesNativeForRpcAndIsolatesLeases() = runBlocking<Unit> {
        withTimeout(60_000) {
            val networks = AndroidNetworkMonitor(context, logger)
            val routes = AndroidRouteHttp(networks)
            val opened = AtomicInteger()
            val account = AndroidTailcatAccount(scope, { material() }, {}, {}, open = { opened.incrementAndGet(); openAndroidTailcat(it) })
            routes.replaceNative(account)
            val catalog = object : EndpointCatalog {
                override suspend fun list(server: ServerIdentity) = Outcome.Success(listOfNotNull(routes.nativeCandidate))
                override suspend fun replace(server: ServerIdentity, entries: List<Endpoint>) = Outcome.Failure(ProtocolFailure.InvalidInput)
            }
            val router = DefaultEndpointRouter(catalog, AndroidAccountWire.identityProbe(routes, logger), logger)
            try {
                val wire = AndroidAccountWire(scope, "fixture-only", router, networks, routes, logger)
                assertEquals("nas", wire.call("fixture.read", JSONObject()).getJSONObject("server").getString("deviceId"))
                val route = VerifiedRoute(account.candidate, networks.current().generation)
                val first = async { routes.open(route) }; val second = async { routes.open(route) }
                val one = first.await(); val two = second.await()
                try {
                    val pending = one.native.newCall(Request.Builder().url(one.resolve("/wait")).build())
                    pending.awaitResponse().use { body ->
                        val reader = async { assertFailsWith<IOException> { interruptibleHttpRead(pending::cancel) { body.body!!.string() } } }
                        delay(50); one.close(); reader.await()
                    }
                    two.native.newCall(Request.Builder().url(two.resolve("/denied")).build()).awaitResponse().use { assertEquals(401, it.code) }
                    assertEquals(1, opened.get())
                } finally { one.close(); two.close() }
                assertIs<Outcome.Failure>(AndroidEndpointCatalog(context).replace(scope.server, listOf(account.candidate)))
            } finally { routes.awaitClosed() }
            assertFailsWith<IOException> { routes.open(VerifiedRoute(account.candidate, networks.current().generation)) }
        }
    }

    @Test fun mismatchedIdentityAndMissingOwnerNeverReachBusiness() = runBlocking<Unit> {
        withTimeout(30_000) {
            val networks = AndroidNetworkMonitor(context, logger)
            val routes = AndroidRouteHttp(networks)
            val wrongScope = AccountScope(ServerIdentity("wrong-nas"), "user")
            val wrong = AndroidTailcatAccount(wrongScope, { material(wrongScope) }, {}, {})
            val route = VerifiedRoute(wrong.candidate, networks.current().generation)
            try {
                assertEquals("native_connection_unavailable", assertFailsWith<IOException> { routes.open(route) }.message)
                routes.replaceNative(wrong)
                assertEquals("identity_mismatch", assertFailsWith<ClientException> { routes.open(route) }.code)
            } finally { routes.awaitClosed(); wrong.close() }
        }
    }

    @Test fun replacingOwnerCancelsOldBodiesAndRejectsOldCandidate() = runBlocking<Unit> {
        withTimeout(30_000) {
            val networks = AndroidNetworkMonitor(context, logger)
            val routes = AndroidRouteHttp(networks)
            val first = AndroidTailcatAccount(scope, { material() }, {}, {})
            routes.replaceNative(first)
            val old = VerifiedRoute(first.candidate, networks.current().generation)
            try {
                val lease = routes.open(old)
                val call = lease.native.newCall(Request.Builder().url(lease.resolve("/wait")).build())
                val response = call.awaitResponse()
                try {
                    val reading = async { assertFailsWith<IOException> { interruptibleHttpRead(call::cancel) { response.body!!.string() } } }
                    delay(50)
                    val replacement = AndroidTailcatAccount(scope, { material() }, {}, {})
                    routes.replaceNative(replacement)
                    reading.await()
                    assertEquals("native_route_mismatch", assertFailsWith<IOException> { routes.open(old) }.message)
                    routes.open(VerifiedRoute(replacement.candidate, networks.current().generation)).use { next ->
                        next.native.newCall(Request.Builder().url(next.resolve("/denied")).build()).awaitResponse().use { assertEquals(401, it.code) }
                    }
                } finally { response.closeOnIo(); lease.close() }
            } finally { routes.awaitClosed() }
        }
    }
}
