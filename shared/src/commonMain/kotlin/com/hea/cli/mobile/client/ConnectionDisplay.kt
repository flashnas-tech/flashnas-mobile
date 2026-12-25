package com.hea.cli.mobile.client

import com.hea.cli.common.routing.ActiveRoute
import com.hea.cli.common.routing.NetworkState
import com.hea.cli.common.routing.NetworkTransport
import com.hea.cli.common.routing.VerifiedRoute
import com.hea.cli.common.routing.hasNoNetwork
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.protocol.common.AccessKind
import com.hea.cli.protocol.common.ConnectionPath
import com.hea.cli.protocol.common.EndpointTransport

enum class ConnectionIndicator { OFFLINE, CHECKING, UNCONFIRMED, DIRECT, RELAY }

data class ConnectionDisplay(
    val indicator: ConnectionIndicator,
    val route: VerifiedRoute?,
    val tailcatPath: TailcatPath,
    val localNetworkOnly: Boolean,
) {
    val currentAddress: String? get() = route?.endpoint?.entry?.displayAddress?.takeIf { it.isNotBlank() }
}

/** Display only. Never grants network access, changes a route or carries an address across generations. */
fun accountConnectionDisplay(
    scope: AccountScope?, active: ActiveRoute?, network: NetworkState?, sample: TailcatPathSnapshot?,
    cacheOnly: Boolean, checking: Boolean,
): ConnectionDisplay {
    val lanOnly = network?.transport == NetworkTransport.NONE && network.localNetworkAvailable
    val offline = scope == null || network?.hasNoNetwork() == true || (cacheOnly && !checking)
    val route = if (offline || cacheOnly) null else currentAccountRoute(scope, active, network)?.takeIf {
        it.endpoint.entry.kind != AccessKind.LOCAL_NETWORK || network?.localNetworkAvailable == true
    }
    val path = currentTailcatPath(scope, route, sample)
    val indicator = when {
        offline -> ConnectionIndicator.OFFLINE
        route == null -> if (checking) ConnectionIndicator.CHECKING else ConnectionIndicator.UNCONFIRMED
        route.endpoint.entry.transport == EndpointTransport.TAILCAT -> when (path) {
            TailcatPath.DIRECT_IPV4, TailcatPath.DIRECT_IPV6 -> ConnectionIndicator.DIRECT
            TailcatPath.RELAY -> ConnectionIndicator.RELAY
            TailcatPath.UNKNOWN -> ConnectionIndicator.UNCONFIRMED
        }
        else -> when (route.endpoint.entry.connectionPath) {
            ConnectionPath.DIRECT -> ConnectionIndicator.DIRECT
            ConnectionPath.RELAY -> ConnectionIndicator.RELAY
            ConnectionPath.UNKNOWN -> ConnectionIndicator.UNCONFIRMED
        }
    }
    return ConnectionDisplay(indicator, route, path, lanOnly)
}
