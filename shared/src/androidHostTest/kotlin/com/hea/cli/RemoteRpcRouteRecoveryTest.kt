package com.hea.cli

import com.hea.cli.common.logging.*
import com.hea.cli.common.routing.*
import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.mobile.network.HttpStatusException
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.*

class RemoteRpcRouteRecoveryTest {
    private val server = ServerIdentity("nas")
    private val read = RouteRequest(server, ReplaySafety.READ_ONLY)
    private val write = read.copy(replaySafety = ReplaySafety.NON_REPLAYABLE)
    private val network = NetworkState("cell", NetworkTransport.CELLULAR, true, true)
    private val zero = Endpoint("zero", server, ServiceEntry("https://zero.invalid", AccessKind.PUBLIC_NETWORK))
    private val ngrok = Endpoint("ngrok", server, ServiceEntry("https://ngrok.invalid", AccessKind.PUBLIC_NETWORK))
    private val tailcat = Endpoint("native", server, zero.entry.copy(transport = EndpointTransport.TAILCAT))
    private val offline = mutableSetOf(tailcat)
    private val wrong = mutableSetOf<Endpoint>()
    private val probes = mutableListOf<Endpoint>()
    private var slow: Endpoint? = null
    private fun router(entries: List<Endpoint> = listOf(zero, ngrok, tailcat)) = DefaultEndpointRouter(
        object : EndpointCatalog {
            override suspend fun list(server: ServerIdentity) = Outcome.Success(entries)
            override suspend fun replace(server: ServerIdentity, entries: List<Endpoint>) = Outcome.Success(Unit)
        }, EndpointIdentityProbe { endpoint, _ ->
            probes += endpoint
            if (endpoint == slow) delay(30_000)
            when (endpoint) {
                in offline -> Outcome.Failure(ProtocolFailure.Unavailable)
                in wrong -> Outcome.Success(ServerIdentity("other"))
                else -> Outcome.Success(server)
            }
        }, Logger("test", LogSink {}), monotonicMillis = { 0L })
    private suspend fun EndpointRouter.selected(state: NetworkState = network) =
        assertIs<RouteDecision.Use>(assertIs<Outcome.Success<RouteDecision>>(select(read, state)).value).route

    @Test fun twoStoppedTunnelsRecheckOldAddressAndRecoverReadsOnTheSameNetwork() = runTest {
        for (html in listOf(true, false)) {
            offline.clear()
            probes.clear()
            val router = router()
            val first = router.selected()
            assertEquals(tailcat, first.endpoint)
            offline += tailcat
            router.report(write, RouteFeedback(first, RequestObservation.CONNECTION_FAILED), network)
            val old = router.selected()
            assertEquals(zero, old.endpoint)
            offline += zero
            val failure = HttpStatusException(404, expectedJsonButReceivedHtml = html)
            failure.reportRpc(router, read, old, true, network)
            assertTrue(failure.canRetryRpc(ReplaySafety.READ_ONLY))
            assertFalse(failure.canRetryRpc(ReplaySafety.NON_REPLAYABLE))
            repeat(19) { assertEquals(ngrok, router.selected().endpoint) }
            // Concurrent stale replies cannot resurrect the disabled channel.
            router.report(read, RouteFeedback(old, RequestObservation.SUCCEEDED), network)
            HttpStatusException(404).reportRpc(router, read, old, true, network)
            assertEquals(ngrok, router.active.value.route?.endpoint)
            assertEquals(listOf(tailcat, zero, zero, ngrok), probes)
        }
    }

    @Test fun lostStopDoesNotReplayAndOnlyIndependentReadChoosesTheNextAddress() = runTest {
        val router = router()
        val old = router.selected()
        offline += zero
        val failure = HttpStatusException(404)
        failure.reportRpc(router, write, old, true, network)
        assertFalse(failure.canRetryRpc(write.replaySafety))
        assertFalse(failure.canRetryRpc(read.replaySafety))
        assertNull(router.active.value.route)
        assertEquals(listOf(tailcat, zero, zero), probes)
        assertEquals(ngrok, router.selected().endpoint)
        assertEquals(listOf(tailcat, zero, zero, ngrok), probes)
    }

    @Test fun aRealNas404AndFileOrAuthorizationRejectionsArePreserved() = runTest {
        val router = router()
        val old = router.selected()
        assertFalse(HttpStatusException(404).canRetryRpc(read.replaySafety))
        for (error in listOf(HttpStatusException(401), HttpStatusException(403),
            HttpStatusException(404, "60"), HttpStatusException(200, expectedJsonButReceivedHtml = true))) {
            error.reportRpc(router, read, old, true, network)
            assertFalse(error.canRetryRpc(read.replaySafety))
        }
        router.report(read, RouteFeedback(old, RequestObservation.BUSINESS_REJECTED), network)
        assertEquals(listOf(tailcat, zero), probes)
        val error = HttpStatusException(404)
        error.reportRpc(router, read, old, true, network)
        assertFalse(error.canRetryRpc(read.replaySafety))
        assertEquals(old, router.selected())
        assertEquals(listOf(tailcat, zero, zero), probes)
    }

    @Test fun noRetryWithoutASecondVerifiedDeviceMatch() = runTest {
        for (bad in listOf(offline, wrong)) {
            val router = router(listOf(zero, ngrok))
            val old = router.selected()
            bad.addAll(listOf(zero, ngrok))
            val error = HttpStatusException(404)
            error.reportRpc(router, read, old, true, network)
            assertFalse(error.canRetryRpc(read.replaySafety))
            assertNull(router.active.value.route)
            if (bad === wrong) assertEquals(RequestObservation.IDENTITY_MISMATCH, router.active.value.observation)
            bad.removeAll(listOf(zero, ngrok))
        }
    }

    @Test fun oldNetworkAndAnotherAccountCannotBeReclassified() = runTest {
        val a = router()
        val b = router()
        val old = a.selected()
        val other = b.selected()
        val next = network.copy(generation = "other")
        val fresh = a.selected(next)
        val count = probes.size
        offline += zero
        for (state in listOf(network, next)) {
            val error = HttpStatusException(404)
            error.reportRpc(a, read, old, true, state)
            assertFalse(error.canRetryRpc(read.replaySafety))
        }
        assertEquals(count, probes.size)
        assertEquals(fresh, a.active.value.route)
        HttpStatusException(404).reportRpc(a, read, fresh, true, next)
        assertEquals(ngrok, a.active.value.route?.endpoint)
        assertEquals(other, b.selected())
        assertFailsWith<IllegalArgumentException> {
            HttpStatusException(404).reportRpc(a, read.copy(server = ServerIdentity("other")), fresh, true, next)
        }
    }

    @Test fun localCustomAndNative404NeverTriggerProxyRecovery() = runTest {
        val wifi = network.copy(transport = NetworkTransport.WIFI, localNetworkAvailable = true)
        offline.clear()
        for (entry in listOf(tailcat, zero.copy(entry = zero.entry.copy(kind = AccessKind.LOCAL_NETWORK)),
            zero.copy(entry = zero.entry.copy(kind = AccessKind.CUSTOM)))) {
            val router = router(listOf(entry, ngrok))
            val route = router.selected(wifi)
            val error = HttpStatusException(404)
            error.reportRpc(router, read, route, true, wifi)
            assertFalse(error.canRetryRpc(read.replaySafety))
            assertEquals(route, router.selected(wifi))
        }
        assertEquals(3, probes.size)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun cancellationIsPropagatedAndBoundedProbeDoesNotHideTheAlternate() = runTest {
        val a = router()
        val route = a.selected()
        slow = zero
        assertNull(withTimeoutOrNull(100) { HttpStatusException(404).reportRpc(a, read, route, true, network) })
        assertTrue(ngrok !in probes)
        assertNull(a.active.value.route)
        slow = null
        val next = a.selected()
        slow = zero
        val error = HttpStatusException(404)
        error.reportRpc(a, read, next, true, network)
        assertTrue(error.canRetryRpc(read.replaySafety))
        assertEquals(ngrok, a.selected().endpoint)
        assertEquals(5100, testScheduler.currentTime)
    }

    @Test fun rateLimitAndTemporaryFailureKeepTheirExistingPolicy() = runTest {
        for (status in listOf(429, 503)) {
            val router = router()
            val route = router.selected()
            val held = HttpStatusException(status, "60")
            held.reportRpc(router, read, route, true, network)
            assertFalse(held.canRetryRpc(read.replaySafety))
            assertEquals(ngrok, router.selected().endpoint)
        }
        assertTrue(HttpStatusException(503).canRetryRpc(read.replaySafety))
        assertFalse(HttpStatusException(503).canRetryRpc(write.replaySafety))
    }
}
