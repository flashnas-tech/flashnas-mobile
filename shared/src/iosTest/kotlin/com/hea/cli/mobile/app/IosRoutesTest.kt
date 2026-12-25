@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
package com.hea.cli.mobile.app

import com.hea.cli.common.logging.LogSink
import com.hea.cli.common.routing.VerifiedRoute
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlin.test.*

class IosRoutesTest {
    @Test fun cellularPrefersAuthorizedTailcatAndFallsBackToVerifiedProxy() = runTest {
        val seen = mutableListOf<EndpointTransport>()
        val routes = IosRoutes("home", object : IosRouteProbe {
            override suspend fun identity(address: String) = error("typed_probe_required")
            override suspend fun identity(entry: ServiceEntry): String {
                seen += entry.transport
                return if (entry.address.contains("foreign")) "another-nas" else "home"
            }
        }, LogSink {})
        routes.add("https://foreign.invalid", false, ConnectionPath.RELAY)
        routes.add("https://proxy.invalid", false, ConnectionPath.RELAY)
        routes.add("https://native.invalid", false, transport = EndpointTransport.TAILCAT)
        routes.updateNetwork("cell", true, false, true)
        val native = routes.select()
        assertEquals(EndpointTransport.TAILCAT, native.endpoint.entry.transport)
        assertEquals(ConnectionPath.UNKNOWN, native.endpoint.entry.connectionPath)
        routes.failed(native, authentication = false, business = false,
            replay = com.hea.cli.common.routing.ReplaySafety.NON_REPLAYABLE)
        assertEquals(listOf(EndpointTransport.TAILCAT), seen)
        assertEquals("https://proxy.invalid", routes.select().endpoint.entry.address)
        assertEquals(listOf(EndpointTransport.TAILCAT, EndpointTransport.HTTP, EndpointTransport.HTTP), seen)
    }

    @Test fun newHttpCandidateRecoversSameNetworkButForeignIdentityIsRejected() = runTest {
        val seen = mutableListOf<String>()
        val routes = IosRoutes("server", object : IosRouteProbe {
            override suspend fun identity(address: String): String {
                seen += address
                return when (address) {
                    "http://old.example" -> error("gone")
                    "http://foreign.example" -> "foreign"
                    else -> "server"
                }
            }
        }, LogSink {})
        routes.add("http://old.example", true)
        routes.updateNetwork("same-wifi", true, true, false)
        assertFailsWith<IllegalStateException> { routes.select() }
        routes.mergeHttp(listOf(com.hea.cli.mobile.client.ClientEndpoint("http://foreign.example", true, "server")))
        assertFailsWith<IllegalStateException> { routes.select() }
        routes.mergeHttp(listOf(com.hea.cli.mobile.client.ClientEndpoint("http://new.example", true, "server")))
        val recovered = routes.select()
        assertEquals("http://new.example", recovered.endpoint.entry.address)
        assertEquals("same-wifi", recovered.networkGeneration)
        assertTrue("http://foreign.example" in seen)
        routes.mergeHttp(listOf(com.hea.cli.mobile.client.ClientEndpoint("http://must-not-probe.example", true, "different")))
        routes.select()
        assertFalse("http://must-not-probe.example" in seen)
    }

    @Test fun sameOriginKeepsNativeCandidateAndPrefersLanHttp() = runTest {
        var httpWorks = true
        val seen = mutableListOf<EndpointTransport>()
        val routes = IosRoutes("server", object : IosRouteProbe {
            override suspend fun identity(address: String) = error("typed_probe_required")
            override suspend fun identity(entry: ServiceEntry): String {
                seen += entry.transport
                if (entry.transport == EndpointTransport.HTTP && !httpWorks) error("unreachable")
                return "server"
            }
        }, LogSink {})
        routes.add("http://same.example", false, transport = EndpointTransport.TAILCAT)
        routes.add("http://same.example", true)
        routes.updateNetwork("wifi-1", true, true, false)
        assertEquals(EndpointTransport.HTTP, routes.select().endpoint.entry.transport)
        assertEquals(listOf(EndpointTransport.HTTP), seen)
        httpWorks = false
        routes.updateNetwork("wifi-2", true, true, false)
        val native = routes.select()
        assertEquals(EndpointTransport.TAILCAT, native.endpoint.entry.transport)
        assertEquals(ConnectionPath.UNKNOWN, native.endpoint.entry.connectionPath)
        assertNull(native.endpoint.entry.displayAddress)
        assertEquals(listOf(EndpointTransport.HTTP, EndpointTransport.HTTP, EndpointTransport.TAILCAT), seen)
        routes.removeTailcat()
        assertFailsWith<IllegalStateException> { routes.select() }
    }

    @Test fun nativeWrongIdentityNeverBecomesRoute() = runTest {
        val routes = IosRoutes("server", object : IosRouteProbe {
            override suspend fun identity(address: String) = error("must_not_use_http")
            override suspend fun identity(entry: ServiceEntry) = "different-server"
        }, LogSink {})
        routes.add("http://same.example", false, transport = EndpointTransport.TAILCAT)
        routes.updateNetwork("wifi", true, true, false)
        assertFailsWith<IllegalStateException> { routes.select() }
    }

    @Test fun providerCooldownSurvivesNetworkChangesWithoutProbingAgain() = runTest {
        var probes = 0
        val routes = IosRoutes("server", object : IosRouteProbe {
            override suspend fun identity(address: String): String { probes++; return "server" }
        }, LogSink {})
        routes.add("https://relay.example", false, ConnectionPath.RELAY)
        routes.updateNetwork("wifi", true, true, false)
        val route = routes.select()
        routes.rateLimited(route, com.hea.cli.common.routing.ReplaySafety.READ_ONLY, 60_000)
        assertFailsWith<IllegalStateException> { routes.select() }
        routes.updateNetwork("cellular", true, false, true)
        assertFailsWith<IllegalStateException> { routes.select() }
        assertEquals(1, probes)
    }

    @Test fun switchingNetworkClearsOldAddressAndPreservesRelay() = runTest {
        val routes = IosRoutes("server", object : IosRouteProbe {
            override suspend fun identity(address: String) = "server"
        }, LogSink {})
        routes.add("https://relay.example", false, ConnectionPath.RELAY)
        routes.updateNetwork("wifi", true, true, false)
        var visible: VerifiedRoute? = null
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { routes.changes().collect { visible = it } }
        routes.select(); runCurrent()
        assertEquals(ConnectionPath.RELAY, visible?.endpoint?.entry?.connectionPath)
        routes.updateNetwork("cellular", true, false, true); runCurrent()
        assertNull(visible)
        routes.select(); runCurrent()
        assertEquals("cellular", visible?.networkGeneration)
        routes.updateNetwork("offline", false, false, false); runCurrent()
        assertNull(visible)
    }

    @Test fun probeFinishingAfterNetworkChangeCannotPublishOldRoute() = runTest {
        val probeStarted = CompletableDeferred<Unit>()
        val finishProbe = CompletableDeferred<Unit>()
        val routes = IosRoutes("server", object : IosRouteProbe {
            override suspend fun identity(address: String): String {
                probeStarted.complete(Unit); finishProbe.await(); return "server"
            }
        }, LogSink {})
        routes.add("http://lan.example", true)
        routes.updateNetwork("wifi-1", true, true, false)
        var visible: VerifiedRoute? = null
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { routes.changes().collect { visible = it } }
        val request = async { runCatching { routes.select() } }
        probeStarted.await()
        routes.updateNetwork("wifi-2", true, true, false)
        finishProbe.complete(Unit)
        assertTrue(request.await().isFailure); runCurrent()
        assertNull(visible)
        assertEquals("wifi-2", routes.select().networkGeneration)
    }
}
