package com.hea.cli

import com.hea.cli.mobile.client.*
import com.hea.cli.common.routing.*
import com.hea.cli.common.scope.*
import com.hea.cli.protocol.common.*
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*

class TailcatPathTest {
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun foregroundSelectionCancelsStaleProbeAndFailuresStayUnknown() = runTest {
        val scope = AccountScope(ServerIdentity("nas"), "alice")
        val route = VerifiedRoute(Endpoint("native", scope.server,
            ServiceEntry("https://native.invalid", AccessKind.CUSTOM, ConnectionPath.UNKNOWN, EndpointTransport.TAILCAT)), "wifi")
        val selection = MutableStateFlow<VerifiedRoute?>(route)
        val samples = mutableListOf<TailcatPathSnapshot?>()
        var cancelled = false
        var calls = 0
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            observeTailcatPaths(scope, selection) { active ->
                calls++
                if (active.networkGeneration == "wifi") try { awaitCancellation() } finally { cancelled = true }
                else if (calls == 2) TailcatPath.RELAY else error("probe_failed")
            }.collect { samples.add(it) }
        }
        runCurrent()
        selection.value = route.copy(networkGeneration = "cellular")
        runCurrent()
        assertTrue(cancelled)
        assertEquals(TailcatPath.RELAY, samples.last()?.path)
        assertEquals("cellular", samples.last()?.route?.networkGeneration)
        advanceTimeBy(5_000); runCurrent()
        assertEquals(TailcatPath.UNKNOWN, samples.last()?.path)
        selection.value = null; runCurrent()
        assertNull(samples.last())
        val stoppedAt = calls
        advanceTimeBy(20_000); runCurrent()
        assertEquals(stoppedAt, calls)
        collector.cancel()
    }
    @Test fun directProbeWinsOverAvailableFallbackRelay() {
        assertEquals(TailcatPath.DIRECT_IPV6, decodeTailcatPath("""{"endpoint":"[2409:1234::2]:41641","derp_region_id":1}"""))
        assertEquals(TailcatPath.DIRECT_IPV4, decodeTailcatPath("""{"endpoint":"192.168.1.2:41641","derp_region_id":1}"""))
        assertEquals(TailcatPath.RELAY, decodeTailcatPath("""{"endpoint":"","derp_region_id":302}"""))
    }
    @Test fun unknownMalformedOrEmptyNeverMeansDirect() {
        for (value in listOf("{}", "null", "broken", """{"endpoint":"","derp_region_id":0}""",
            """{"endpoint":"secret.invalid:123","derp_region_id":1}""", """{"endpoint":"[not:ipv6]:12"}""",
            """{"endpoint":"999.1.1.1:123"}""", """{"endpoint":"[2409::1]:0"}""")) {
            assertEquals(TailcatPath.UNKNOWN, decodeTailcatPath(value))
        }
    }
    @Test fun lateResultsCannotCrossAccountsNetworksOrNativeInstances() {
        val scope = AccountScope(ServerIdentity("nas"), "alice")
        val route = VerifiedRoute(Endpoint("native-one", scope.server,
            ServiceEntry("https://native.invalid", AccessKind.CUSTOM, ConnectionPath.UNKNOWN, EndpointTransport.TAILCAT)), "wifi")
        val snapshot = TailcatPathSnapshot(scope, route, TailcatPath.DIRECT_IPV6)
        assertEquals(TailcatPath.DIRECT_IPV6, currentTailcatPath(scope, route, snapshot))
        assertEquals(TailcatPath.UNKNOWN, currentTailcatPath(scope.copy(userId = "bob"), route, snapshot))
        assertEquals(TailcatPath.UNKNOWN, currentTailcatPath(scope, route.copy(networkGeneration = "cellular"), snapshot))
        assertEquals(TailcatPath.UNKNOWN, currentTailcatPath(scope, route.copy(endpoint = route.endpoint.copy(id = "native-two")), snapshot))
        assertEquals(TailcatPath.UNKNOWN, currentTailcatPath(scope, null, snapshot))
    }
}
