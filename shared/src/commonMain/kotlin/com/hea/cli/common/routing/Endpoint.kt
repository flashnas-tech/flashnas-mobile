package com.hea.cli.common.routing

import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.protocol.common.ServiceEntry

data class Endpoint(val id: String, val server: ServerIdentity, val entry: ServiceEntry)

enum class NetworkTransport { WIFI, CELLULAR, ETHERNET, OTHER, NONE }

/** Internet reachability is independent of LAN availability. */
data class NetworkState(
    val generation: String,
    val transport: NetworkTransport,
    val internetAvailable: Boolean,
    val metered: Boolean,
    /** May coexist with cellular/VPN Internet; Wi-Fi need not have Internet validation. */
    val localNetworkAvailable: Boolean = transport == NetworkTransport.WIFI || transport == NetworkTransport.ETHERNET,
    /** Address families on the observed default network, not the route taken by business traffic. */
    val ipv4Available: Boolean? = null,
    val ipv6Available: Boolean? = null,
)

fun NetworkState.hasNoNetwork(): Boolean = transport == NetworkTransport.NONE && !localNetworkAvailable && !internetAvailable

enum class ReplaySafety { READ_ONLY, IDEMPOTENT, NON_REPLAYABLE }

data class RouteRequest(val server: ServerIdentity, val replaySafety: ReplaySafety)

/** Credentials may be sent only after endpoint identity verification. */
data class VerifiedRoute(val endpoint: Endpoint, val networkGeneration: String)

enum class RequestObservation {
    SUCCEEDED, CONNECTION_FAILED, TIMED_OUT, AUTHENTICATION_FAILED,
    PERMISSION_DENIED, BUSINESS_REJECTED, IDENTITY_MISMATCH, RATE_LIMITED,
    /** HTTP 404 at the public JSON-RPC endpoint, never a NAS error or a missing file. */
    RPC_NOT_FOUND,
}

data class RouteFeedback(
    val route: VerifiedRoute,
    val observation: RequestObservation,
    /** False permits retry of an unsent write; unknown delivery must be treated as sent. */
    val mayHaveReachedServer: Boolean = true,
    /** Relative monotonic cooldown, not wall-clock time. Only meaningful for RATE_LIMITED. */
    val retryAfterMillis: Long? = null,
)

sealed interface RouteDecision {
    data class Use(val route: VerifiedRoute) : RouteDecision
    data object WaitForNetwork : RouteDecision
    data object RequireAuthentication : RouteDecision
    data object Stop : RouteDecision
    data object ReconcileBeforeRetry : RouteDecision
    data class WaitForRetry(val delayMillis: Long) : RouteDecision
}
