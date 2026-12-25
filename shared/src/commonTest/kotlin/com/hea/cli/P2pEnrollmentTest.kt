package com.hea.cli

import com.hea.cli.common.routing.*
import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.mobile.client.permitsP2pEnrollment
import com.hea.cli.protocol.common.*
import kotlin.test.*

class P2pEnrollmentTest {
    @Test fun enrollmentRequiresVerifiedLanHttpAndCurrentNetwork() {
        val network = NetworkState("wifi-1", NetworkTransport.WIFI, true, false)
        val route = VerifiedRoute(Endpoint("lan", ServerIdentity("nas"),
            ServiceEntry("http://192.168.1.2:38080", AccessKind.LOCAL_NETWORK)), "wifi-1")
        assertTrue(permitsP2pEnrollment(route, network))
        assertFalse(permitsP2pEnrollment(route, network.copy(generation = "wifi-2")))
        assertFalse(permitsP2pEnrollment(route, network.copy(transport = NetworkTransport.CELLULAR, localNetworkAvailable = false)))
        for (kind in AccessKind.entries.filter { it != AccessKind.LOCAL_NETWORK }) {
            assertFalse(permitsP2pEnrollment(route.copy(endpoint = route.endpoint.copy(entry = route.endpoint.entry.copy(kind = kind))), network))
        }
        assertFalse(permitsP2pEnrollment(route.copy(endpoint = route.endpoint.copy(entry = route.endpoint.entry.copy(transport = EndpointTransport.TAILCAT))), network))
    }
}
