package com.hea.cli

import com.hea.cli.common.routing.*
import com.hea.cli.common.scope.*
import com.hea.cli.mobile.client.*
import com.hea.cli.protocol.common.*
import kotlin.test.*

class ConnectionDisplayTest {
    private val scope = AccountScope(ServerIdentity("nas"), "alice")
    private val wifi = NetworkState("wifi", NetworkTransport.WIFI, internetAvailable = true, metered = false)
    private val lan = NetworkState("lan", NetworkTransport.NONE, false, true, localNetworkAvailable = true)
    private val offline = NetworkState("lost", NetworkTransport.NONE, false, true, localNetworkAvailable = false)
    private fun route(network: NetworkState, path: ConnectionPath = ConnectionPath.DIRECT,
                      transport: EndpointTransport = EndpointTransport.HTTP) =
        VerifiedRoute(Endpoint("local", scope.server, ServiceEntry("https://nas.invalid", AccessKind.LOCAL_NETWORK,
            path, transport)), network.generation)
    private fun display(network: NetworkState, route: VerifiedRoute?, cached: Boolean = false,
                        checking: Boolean = true, sample: TailcatPathSnapshot? = null) =
        accountConnectionDisplay(scope, ActiveRoute(route), network, sample, cached, checking)

    @Test fun wakeWithoutDefaultNetworkFollowsCurrentLanProofThenNewWifi() {
        val restored = wifi.copy(generation = "restored")
        val sequence = listOf(
            display(wifi, route(wifi)),
            display(lan, route(wifi), cached = true),
            display(lan, null),
            display(lan, route(lan)),
            display(restored, route(lan)),
            display(restored, route(restored)),
        )
        assertEquals(listOf("DIRECT", "CHECKING", "CHECKING", "DIRECT", "CHECKING", "DIRECT"),
            sequence.map { it.indicator.name })
        assertEquals(listOf(false, true, true, true, false, false), sequence.map { it.localNetworkOnly })
        assertTrue(sequence.filter { it.indicator == ConnectionIndicator.CHECKING }.all { it.route == null })
        assertEquals(ConnectionIndicator.DIRECT, display(wifi.copy(transport = NetworkTransport.CELLULAR), route(wifi)).indicator)
    }

    @Test fun currentAddressComesOnlyFromVerifiedHttpAndNeverFromNativeRoutes() {
        assertEquals("https://nas.invalid", display(wifi,route(wifi)).currentAddress)
        val native = route(wifi,ConnectionPath.UNKNOWN,EndpointTransport.TAILCAT)
        for (path in TailcatPath.entries) {
            assertNull(display(wifi,native,sample=TailcatPathSnapshot(scope,native,path)).currentAddress)
        }
        assertNull(display(lan,route(wifi)).currentAddress)
        assertNull(display(wifi,route(wifi),cached=true).currentAddress)
        assertNull(display(offline,route(wifi)).currentAddress)
    }

    @Test fun offlineAndFailedRecoveryNeverKeepAStaleRoute() {
        for (state in listOf(display(offline, route(offline)), display(wifi, route(wifi), cached = true, checking = false),
                accountConnectionDisplay(null, ActiveRoute(route(wifi)), wifi, null, false, true))) {
            assertEquals(ConnectionIndicator.OFFLINE, state.indicator)
            assertNull(state.route)
        }
        val otherServer = AccountScope(ServerIdentity("other"), "alice")
        assertNull(accountConnectionDisplay(otherServer, ActiveRoute(route(wifi)), wifi, null, false, false).route)
        assertNull(display(wifi.copy(localNetworkAvailable = false), route(wifi)).route)
        assertNull(display(wifi, route(wifi), cached = true).route)
    }

    @Test fun relayRequiresAnExplicitRouteOrTheSameAccountAndGenerationNativeObservation() {
        assertEquals(ConnectionIndicator.RELAY, display(wifi, route(wifi, ConnectionPath.RELAY)).indicator)
        assertEquals(ConnectionIndicator.UNCONFIRMED, display(wifi, route(wifi, ConnectionPath.UNKNOWN)).indicator)
        val selected = route(wifi, ConnectionPath.UNKNOWN, EndpointTransport.TAILCAT)
        val sample = TailcatPathSnapshot(scope, selected, TailcatPath.RELAY)
        assertEquals(ConnectionIndicator.RELAY, display(wifi, selected, sample = sample).indicator)
        assertEquals(ConnectionIndicator.DIRECT, display(wifi, selected, sample = sample.copy(path = TailcatPath.DIRECT_IPV6)).indicator)
        for (stale in listOf(null, sample.copy(scope = AccountScope(scope.server, "bob")),
                sample.copy(route = selected.copy(networkGeneration = "old")))) {
            assertEquals(ConnectionIndicator.UNCONFIRMED, display(wifi, selected, sample = stale).indicator)
        }
    }
}
