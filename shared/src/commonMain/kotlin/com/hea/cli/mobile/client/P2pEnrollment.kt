package com.hea.cli.mobile.client

import com.hea.cli.common.routing.NetworkState
import com.hea.cli.common.routing.VerifiedRoute
import com.hea.cli.protocol.common.AccessKind
import com.hea.cli.protocol.common.EndpointTransport

/** Client admission only. NAS must still authenticate and verify the actual ingress. */
internal fun permitsP2pEnrollment(route: VerifiedRoute, network: NetworkState): Boolean =
    network.localNetworkAvailable && route.networkGeneration == network.generation &&
        route.endpoint.entry.kind == AccessKind.LOCAL_NETWORK &&
        route.endpoint.entry.transport == EndpointTransport.HTTP
