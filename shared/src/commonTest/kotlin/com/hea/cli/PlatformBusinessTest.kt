package com.hea.cli

import com.hea.cli.common.logging.*
import com.hea.cli.common.routing.*
import com.hea.cli.common.scope.*
import com.hea.cli.mobile.backup.*
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import com.hea.cli.fs.ContentRef
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class PlatformBusinessTest {
    private val server = ServerIdentity("server")
    private val scope = AccountScope(server, "user")
    private val lan = Endpoint("lan", server, ServiceEntry("http://192.0.2.1", AccessKind.LOCAL_NETWORK))
    private val nat = Endpoint("nat", server, ServiceEntry("https://example.invalid", AccessKind.PUBLIC_NETWORK))
    private val network = NetworkState("network-a", NetworkTransport.WIFI, true, false)
    private val catalog = object : EndpointCatalog {
        override suspend fun list(server: ServerIdentity) = Outcome.Success(listOf(lan, nat))
        override suspend fun replace(server: ServerIdentity, entries: List<Endpoint>) = Outcome.Success(Unit)
    }
    @Test fun failedLanUsesNatAndReprobesAfterCooldown() = runTest {
        var time = 0L
        val probes = mutableListOf<String>()
        val router = DefaultEndpointRouter(catalog, object : EndpointIdentityProbe {
            override suspend fun verify(endpoint: Endpoint, network: NetworkState): Outcome<ServerIdentity> {
                probes += endpoint.id; return Outcome.Success(server)
            }
        }, Logger("test", LogSink { }), monotonicMillis = { time }, failureCooldownMillis = 100)
        val request = RouteRequest(server, ReplaySafety.READ_ONLY)
        val first = assertIs<RouteDecision.Use>(assertIs<Outcome.Success<RouteDecision>>(router.select(request, network)).value)
        assertEquals(lan, first.route.endpoint)
        val next = assertIs<RouteDecision.Use>(assertIs<Outcome.Success<RouteDecision>>(router.report(request,
            RouteFeedback(first.route, RequestObservation.CONNECTION_FAILED), network)).value)
        assertEquals(nat, next.route.endpoint)
        time = 101
        assertEquals(lan, assertIs<RouteDecision.Use>(assertIs<Outcome.Success<RouteDecision>>(router.select(request, network)).value).route.endpoint)
        assertEquals(listOf("lan", "nat", "lan"), probes)
    }
    @Test fun ambiguousWriteMustNotReplayAtAnotherEntry() = runTest {
        val router = DefaultEndpointRouter(catalog, object : EndpointIdentityProbe {
            override suspend fun verify(endpoint: Endpoint, network: NetworkState) = Outcome.Success(server)
        }, Logger("test", LogSink { }))
        val request = RouteRequest(server, ReplaySafety.NON_REPLAYABLE)
        val result = router.report(request, RouteFeedback(VerifiedRoute(lan, network.generation), RequestObservation.TIMED_OUT), network)
        assertEquals(RouteDecision.ReconcileBeforeRetry, assertIs<Outcome.Success<RouteDecision>>(result).value)
    }
    @Test fun networkSwitchInvalidatesRouteAndLanDoesNotRequireInternet() = runTest {
        val probes = mutableListOf<String>()
        val router = DefaultEndpointRouter(catalog, object : EndpointIdentityProbe {
            override suspend fun verify(endpoint: Endpoint, network: NetworkState): Outcome<ServerIdentity> {
                probes += network.generation + ":" + endpoint.id
                return Outcome.Success(server)
            }
        }, Logger("test", LogSink { }))
        val request = RouteRequest(server, ReplaySafety.READ_ONLY)
        val localOnly = network.copy(generation = "lan-only", internetAvailable = false)
        assertEquals(lan, assertIs<RouteDecision.Use>(router.select(request, localOnly).let { assertIs<Outcome.Success<RouteDecision>>(it).value }).route.endpoint)
        val offline = NetworkState("offline", NetworkTransport.NONE, false, false)
        assertEquals(RouteDecision.WaitForNetwork, assertIs<Outcome.Success<RouteDecision>>(router.select(request, offline)).value)
        assertNull(router.active.value.route)
        val cellular = NetworkState("cellular", NetworkTransport.CELLULAR, true, true)
        assertEquals(nat, assertIs<RouteDecision.Use>(assertIs<Outcome.Success<RouteDecision>>(router.select(request, cellular)).value).route.endpoint)
        assertEquals(lan, assertIs<RouteDecision.Use>(assertIs<Outcome.Success<RouteDecision>>(router.select(request, network.copy(generation = "wifi-return"))).value).route.endpoint)
        assertEquals(listOf("lan-only:lan", "cellular:nat", "wifi-return:lan"), probes)
    }
    @Test fun wrongDeviceIsNeverSelectedForCredentials() = runTest {
        val router = DefaultEndpointRouter(catalog, object : EndpointIdentityProbe {
            override suspend fun verify(endpoint: Endpoint, network: NetworkState) = Outcome.Success(ServerIdentity("wrong-device"))
        }, Logger("test", LogSink { }))
        assertEquals(RouteDecision.WaitForNetwork, assertIs<Outcome.Success<RouteDecision>>(router.select(RouteRequest(server, ReplaySafety.READ_ONLY), network)).value)
        assertEquals(RequestObservation.IDENTITY_MISMATCH, router.active.value.observation)
        assertNull(router.active.value.route)
    }
    @Test fun backupPreservesNestedNamesAndRejectsTraversal() {
        val policy = BackupPolicy(scope, "policy", BackupKind.FILE_BACKUP, true, emptyList(), RemotePath("/backup"))
        val item = BackupItem(ContentRef("source"), "revision", "same.jpg", 1, relativeDirectory = listOf("a", "b"))
        assertEquals("/backup/a/b", policy.destinationFor(item).value)
        assertFailsWith<IllegalArgumentException> { item.copy(relativeDirectory = listOf("..")) }
        assertFailsWith<IllegalArgumentException> { item.copy(fileName = "..") }
    }
    @Test fun streamBudgetStopsBeforeWritingUnbudgetedBytes() = runTest {
        val writes = mutableListOf<Pair<Long, Int>>()
        val durable = mutableListOf<Long>()
        val sink = ControlledSink(object : BinarySink {
            override suspend fun write(offset: Long, bytes: ByteArray) { writes += offset to bytes.size }
        }, TaskRef(scope, "job"), TransferLimits(maxBytesPerJob = 70_000), DefaultTrafficController(), durable = { durable += it })
        assertFailsWith<TransferBudgetExceeded> { sink.write(0, ByteArray(90_000)) }
        assertEquals(listOf(0L to 65_536, 65_536L to 4_464), writes)
        assertEquals(listOf(65_536L, 70_000L), durable)
    }
    @Test fun uploadReaderNeverRequestsMoreThanBoundedChunk() = runTest {
        val requested = mutableListOf<Int>()
        val source = ControlledSource(object : BinarySource {
            override val sizeBytes = 100_000L
            override suspend fun open(offset: Long) = object : BinaryReader {
                override suspend fun read(maxBytes: Int): ByteArray { requested += maxBytes; return ByteArray(maxBytes) }
                override suspend fun close() { }
            }
        }, TaskRef(scope, "upload"), TransferLimits(), DefaultTrafficController())
        val reader = source.open()
        assertEquals(65_536, reader.read(Int.MAX_VALUE)?.size)
        assertEquals(34_464, reader.read(Int.MAX_VALUE)?.size)
        assertNull(reader.read(Int.MAX_VALUE)); reader.close()
        assertEquals(listOf(65_536, 34_464), requested)
    }
}
