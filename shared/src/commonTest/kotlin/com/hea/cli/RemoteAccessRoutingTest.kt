package com.hea.cli

import com.hea.cli.common.logging.*
import com.hea.cli.common.routing.*
import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class RemoteAccessRoutingTest {
    private val server = ServerIdentity("nas")
    private val primary = Endpoint("primary", server, ServiceEntry("https://one.invalid", AccessKind.PUBLIC_NETWORK))
    private val alternate = Endpoint("alternate", server, ServiceEntry("https://two.invalid", AccessKind.PUBLIC_NETWORK))
    private val network = NetworkState("wifi", NetworkTransport.WIFI, true, false)
    private val read = RouteRequest(server, ReplaySafety.READ_ONLY)
    private var time = 0L
    private val probes = mutableListOf<String>()
    private fun router(entries: List<Endpoint>, wrongAlternate: Boolean = false, probeDelay: suspend (Endpoint) -> Unit = {}) = DefaultEndpointRouter(
        object : EndpointCatalog {
            override suspend fun list(server: ServerIdentity) = Outcome.Success(entries)
            override suspend fun replace(server: ServerIdentity, entries: List<Endpoint>) = Outcome.Success(Unit)
        }, object : EndpointIdentityProbe {
            override suspend fun verify(endpoint: Endpoint, network: NetworkState): Outcome<ServerIdentity> {
                probes += endpoint.id
                probeDelay(endpoint)
                return Outcome.Success(if (wrongAlternate && endpoint == alternate) ServerIdentity("other") else server)
            }
        }, Logger("test", LogSink { }), monotonicMillis = { time }, failureCooldownMillis = 1000)
    private fun Outcome<RouteDecision>.decision() = assertIs<Outcome.Success<RouteDecision>>(this).value

    private val tailcat = Endpoint("p2p", server, primary.entry.copy(transport = EndpointTransport.TAILCAT, connectionPath = ConnectionPath.UNKNOWN))
    private val lan = Endpoint("lan", server, ServiceEntry("http://lan.invalid", AccessKind.LOCAL_NETWORK))
    private val cellular = network.copy(generation = "cell", transport = NetworkTransport.CELLULAR, localNetworkAvailable = false)

    @Test fun eligibleLanThenTailcatThenOriginalProxyOrder() = runTest {
        val router = router(listOf(primary, alternate, tailcat, lan))
        assertEquals(lan, assertIs<RouteDecision.Use>(router.select(read, network.copy(localNetworkAvailable = true)).decision()).route.endpoint)
        val route = assertIs<RouteDecision.Use>(router.select(read, cellular).decision()).route
        assertEquals(tailcat, route.endpoint)
        assertEquals(primary, assertIs<RouteDecision.Use>(router.report(read, RouteFeedback(route, RequestObservation.CONNECTION_FAILED), cellular).decision()).route.endpoint)
        assertEquals(listOf("lan", "p2p", "primary"), probes)
    }

    @Test fun slowTailcatYieldsOnlyWhenAnotherEndpointIsEligible() = runTest {
        val router = router(listOf(primary, tailcat)) { if (it == tailcat) kotlinx.coroutines.delay(10_000) }
        assertEquals(primary, assertIs<RouteDecision.Use>(router.select(read, cellular).decision()).route.endpoint)
        assertEquals(5000L, testScheduler.currentTime)
        val single = router(listOf(lan, tailcat)) { kotlinx.coroutines.delay(10_000) }
        assertEquals(tailcat, assertIs<RouteDecision.Use>(single.select(read, cellular).decision()).route.endpoint)
        assertEquals(15000L, testScheduler.currentTime)
    }

    @Test fun callerCancellationDuringNativeProbeDoesNotFallBack() = runTest {
        val router = router(listOf(primary, tailcat)) { kotlinx.coroutines.delay(10_000) }
        val result = kotlinx.coroutines.withTimeoutOrNull(100) { router.select(read, cellular) }
        assertNull(result)
        assertEquals(listOf("p2p"), probes)
    }

    @Test fun concurrentCallersObserveOneCooldownAndNetworkChangeDoesNotBypassIt() = runTest {
        val router = router(listOf(primary))
        val route = assertIs<RouteDecision.Use>(router.select(read, network).decision()).route
        assertEquals(RouteDecision.WaitForRetry(60_000), router.report(read,
            RouteFeedback(route, RequestObservation.RATE_LIMITED, retryAfterMillis = 60_000), network).decision())
        repeat(20) { assertEquals(RouteDecision.WaitForRetry(60_000), router.select(read, network).decision()) }
        val cellular = network.copy(generation = "cellular", transport = NetworkTransport.CELLULAR, localNetworkAvailable = false)
        time = 59_000
        assertEquals(RouteDecision.WaitForRetry(1000), router.select(read, cellular).decision())
        assertEquals(listOf("primary"), probes)
        time = 60_000
        assertIs<RouteDecision.Use>(router.select(read, cellular).decision())
        assertEquals(listOf("primary", "primary"), probes)
    }

    @Test fun rateLimitedRouteCanOnlyFallBackToIdentityVerifiedCandidate() = runTest {
        for (wrong in listOf(false, true)) {
            val router = router(listOf(primary, alternate), wrong)
            val route = assertIs<RouteDecision.Use>(router.select(read, network).decision()).route
            val next = router.report(read, RouteFeedback(route, RequestObservation.RATE_LIMITED, retryAfterMillis = 60_000), network).decision()
            if (wrong) assertEquals(RouteDecision.WaitForRetry(60_000), next)
            else assertEquals(alternate, assertIs<RouteDecision.Use>(next).route.endpoint)
        }
    }

    @Test fun unknownWriteDeliveryNeverReturnsAnAutomaticReplay() = runTest {
        val router = router(listOf(primary, alternate))
        val route = assertIs<RouteDecision.Use>(router.select(read, network).decision()).route
        assertEquals(RouteDecision.ReconcileBeforeRetry, router.report(read.copy(replaySafety = ReplaySafety.NON_REPLAYABLE),
            RouteFeedback(route, RequestObservation.RATE_LIMITED, retryAfterMillis = 1000), network).decision())
        assertEquals(listOf("primary"), probes)
    }

    @Test fun lateFailureDoesNotClearNewNetworkRouteOrRevokeIt() = runTest {
        val router = router(listOf(primary))
        val old = assertIs<RouteDecision.Use>(router.select(read, network).decision()).route
        val current = network.copy(generation = "new")
        val selected = assertIs<RouteDecision.Use>(router.select(read, current).decision()).route
        for (observation in listOf(RequestObservation.CONNECTION_FAILED, RequestObservation.RATE_LIMITED, RequestObservation.AUTHENTICATION_FAILED)) {
            assertEquals(selected, assertIs<RouteDecision.Use>(router.report(read,
                RouteFeedback(old, observation, retryAfterMillis = 1000), current).decision()).route)
            assertEquals(selected, router.active.value.route)
        }
    }

    @Test fun manualRecoveryClearsOnlyTransportCooldownOnCurrentNetwork() = runTest {
        val router = router(listOf(primary, alternate), wrongAlternate = true)
        val route = assertIs<RouteDecision.Use>(router.select(read, network).decision()).route
        router.report(read, RouteFeedback(route, RequestObservation.CONNECTION_FAILED), network)
        val count = probes.size
        router.retryFailedConnections("stale-generation")
        assertEquals(RouteDecision.WaitForNetwork, router.select(read, network).decision())
        assertEquals(count, probes.size)
        router.retryFailedConnections(network.generation)
        assertEquals(primary, assertIs<RouteDecision.Use>(router.select(read, network).decision()).route.endpoint)
        router.report(read, RouteFeedback(route, RequestObservation.RATE_LIMITED, retryAfterMillis = 9000), network)
        router.retryFailedConnections(network.generation)
        assertEquals(RouteDecision.WaitForRetry(9000), router.select(read, network).decision())
        assertEquals(count + 1, probes.size)
    }

    @Test fun repeatedLimitCannotShortenCooldownAndOfflineDoesNotClaimRetryWillConnect() = runTest {
        val router = router(listOf(primary))
        val route = assertIs<RouteDecision.Use>(router.select(read, network).decision()).route
        router.report(read, RouteFeedback(route, RequestObservation.RATE_LIMITED, retryAfterMillis = 10_000), network)
        time = 1000
        assertEquals(RouteDecision.WaitForRetry(9000), router.report(read,
            RouteFeedback(route, RequestObservation.RATE_LIMITED, retryAfterMillis = 1), network).decision())
        assertEquals(RouteDecision.WaitForNetwork, router.select(read,
            NetworkState("offline", NetworkTransport.NONE, false, false)).decision())
    }
}
