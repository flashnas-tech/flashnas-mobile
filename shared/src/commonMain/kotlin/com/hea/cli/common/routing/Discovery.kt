package com.hea.cli.common.routing

import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.protocol.common.Outcome
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** Advertised identity is untrusted until an identity probe succeeds. No credentials here. */
data class DiscoveredService(
    val instance: String,
    val serviceType: String,
    val addresses: List<String>,
    val port: Int,
    val scheme: String,
    val attributes: Map<String, String>,
)

interface ServiceDiscovery {
    /** Brand-owned DNS-SD service type; collect only while discovery is needed. */
    fun discover(serviceType: String): Flow<List<DiscoveredService>>
}

fun interface EndpointIdentityProbe {
    /** Unauthenticated identity request. Implementations must validate TLS normally. */
    suspend fun verify(endpoint: Endpoint, network: NetworkState): Outcome<ServerIdentity>
}

data class ActiveRoute(val route: VerifiedRoute?, val observation: RequestObservation? = null)

interface RouteStatus {
    /** Actual selected request route, never guessed from the phone's Wi-Fi flag. */
    val active: StateFlow<ActiveRoute>
}
