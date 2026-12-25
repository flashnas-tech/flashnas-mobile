package com.hea.cli.common.routing

import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.protocol.common.Outcome

interface EndpointCatalog {
    suspend fun list(server: ServerIdentity): Outcome<List<Endpoint>>
    /** Rejects entries bound to another server; endpoints contain no access codes/tokens. */
    suspend fun replace(server: ServerIdentity, entries: List<Endpoint>): Outcome<Unit>
}

interface NetworkMonitor {
    suspend fun current(): NetworkState
    /** Runs until cancellation; implementations must release platform observers on cancel. */
    suspend fun observe(onChange: suspend (NetworkState) -> Unit)
}

interface EndpointRouter {
    /** LAN preference is based on verified reachability, not merely the Wi-Fi flag. */
    suspend fun select(request: RouteRequest, network: NetworkState): Outcome<RouteDecision>
    /** Transport failures affect health; auth/business errors do not mark a route unreachable.
     * Non-replayable requests possibly delivered to the server require reconciliation.
     */
    suspend fun report(request: RouteRequest, feedback: RouteFeedback, network: NetworkState): Outcome<RouteDecision>
}
