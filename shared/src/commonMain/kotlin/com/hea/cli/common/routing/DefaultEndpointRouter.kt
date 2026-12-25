package com.hea.cli.common.routing

import com.hea.cli.common.logging.Logger
import com.hea.cli.protocol.common.AccessKind
import com.hea.cli.protocol.common.Outcome
import com.hea.cli.protocol.common.EndpointTransport
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private val routingEpoch = kotlin.time.TimeSource.Monotonic.markNow()

/** Shared selection/replay policy. Probes own platform HTTP/network binding. */
class DefaultEndpointRouter(
    private val catalog: EndpointCatalog,
    private val probe: EndpointIdentityProbe,
    private val logger: Logger,
    private val monotonicMillis: () -> Long = { routingEpoch.elapsedNow().inWholeMilliseconds },
    private val failureCooldownMillis: Long = 15_000,
) : EndpointRouter, RouteStatus {
    init { require(failureCooldownMillis > 0) }
    private val mutex = Mutex()
    private var generation: String? = null
    private val failed = mutableMapOf<Endpoint, Long>()
    // A network change does not reset the provider's rate limit. No polling/probing while held.
    private val limitedUntil = mutableMapOf<Endpoint, Long>()
    private val mismatched = mutableSetOf<Endpoint>()
    private val verified = mutableSetOf<Endpoint>()
    private val state = MutableStateFlow(ActiveRoute(null))
    override val active = state.asStateFlow()

    /** The account verifier can retry transport failures on a user refresh. Keep identity
     * rejections and provider retry deadlines even during an explicit refresh. */
    suspend fun retryFailedConnections(networkGeneration: String) = mutex.withLock {
        if (generation == networkGeneration) failed.clear()
    }

    override suspend fun select(request: RouteRequest, network: NetworkState): Outcome<RouteDecision> =
        mutex.withLock { choose(request, network) }

    private suspend fun choose(request: RouteRequest, network: NetworkState): Outcome<RouteDecision> {
        if (generation != network.generation) {
            generation = network.generation
            failed.clear()
            mismatched.clear()
            verified.clear()
            state.value = ActiveRoute(null)
        }
        val entries = when (val result = catalog.list(request.server)) {
            is Outcome.Failure -> return result
            is Outcome.Success -> result.value
        }
        val now = monotonicMillis()
        limitedUntil.keys.retainAll(entries.toSet())
        limitedUntil.entries.removeAll { it.value <= now }
        val candidates = entries.filter { endpoint ->
            endpoint.server == request.server && endpoint !in mismatched &&
                endpoint !in limitedUntil &&
                (failed[endpoint]?.let { monotonicMillis() - it >= failureCooldownMillis } != false) && when (endpoint.entry.kind) {
                AccessKind.LOCAL_NETWORK -> network.localNetworkAvailable
                AccessKind.PUBLIC_NETWORK -> network.internetAvailable
                AccessKind.CUSTOM -> network.internetAvailable || network.localNetworkAvailable
            }
        }.sortedBy { endpoint ->
            when {
                endpoint.entry.kind == AccessKind.LOCAL_NETWORK -> 0
                endpoint.entry.transport == EndpointTransport.TAILCAT -> 1
                else -> 2
            }
        }
        val hasHttpAlternative = candidates.any { it.entry.kind != AccessKind.LOCAL_NETWORK && it.entry.transport == EndpointTransport.HTTP }
        for (endpoint in candidates) {
            if (endpoint !in verified) {
                val identity = if (endpoint.entry.transport == EndpointTransport.TAILCAT && hasHttpAlternative) {
                    withTimeoutOrNull(5_000) { probe.verify(endpoint, network) }
                } else probe.verify(endpoint, network)
                when (identity) {
                    is Outcome.Success -> if (identity.value == request.server) verified.add(endpoint) else {
                        mismatched.add(endpoint)
                        logger.warn("route.identity_mismatch", mapOf("endpointId" to endpoint.id))
                        continue
                    }
                    null, is Outcome.Failure -> { failed[endpoint] = monotonicMillis(); continue }
                }
            }
            val route = VerifiedRoute(endpoint, network.generation)
            state.value = ActiveRoute(route)
            logger.info("route.selected", mapOf("entryKind" to endpoint.entry.kind.name, "endpointTransport" to endpoint.entry.transport.name))
            return Outcome.Success(RouteDecision.Use(route))
        }
        val eligible = entries.filter { it.server == request.server && when (it.entry.kind) {
            AccessKind.LOCAL_NETWORK -> network.localNetworkAvailable
            AccessKind.PUBLIC_NETWORK -> network.internetAvailable
            AccessKind.CUSTOM -> network.internetAvailable || network.localNetworkAvailable
        } }
        val onlyWrongDevices = eligible.isNotEmpty() && eligible.all { it in mismatched }
        state.value = ActiveRoute(null, RequestObservation.IDENTITY_MISMATCH.takeIf { onlyWrongDevices })
        val earliestRetry = eligible.mapNotNull { limitedUntil[it] }.minOrNull()
        if (earliestRetry != null) return Outcome.Success(RouteDecision.WaitForRetry(earliestRetry - now))
        return Outcome.Success(RouteDecision.WaitForNetwork)
    }

    // Called under the account router's mutex. A proxy can keep serving 404 after its
    // tunnel is disabled. Recheck anonymously before discarding a real NAS rejection.
    private suspend fun checkRpcEndpoint(
        request: RouteRequest, feedback: RouteFeedback, network: NetworkState,
    ): Outcome<RouteDecision> {
        val endpoint = feedback.route.endpoint
        val stop = if (request.replaySafety != ReplaySafety.READ_ONLY && feedback.mayHaveReachedServer)
            RouteDecision.ReconcileBeforeRetry else RouteDecision.Stop
        if (feedback.route.networkGeneration != network.generation || generation != network.generation ||
            endpoint.entry.kind != AccessKind.PUBLIC_NETWORK || endpoint.entry.transport != EndpointTransport.HTTP ||
            feedback.retryAfterMillis != null) return Outcome.Success(stop)

        if (verified.remove(endpoint)) {
            if (state.value.route == feedback.route) state.value = ActiveRoute(null, feedback.observation)
            val identity = withTimeoutOrNull(5_000) { probe.verify(endpoint, network) }
            if (identity is Outcome.Success && identity.value == request.server) {
                verified.add(endpoint)
                state.value = ActiveRoute(feedback.route, RequestObservation.BUSINESS_REJECTED)
                return Outcome.Success(RouteDecision.Stop)
            }
            if (identity is Outcome.Success) mismatched.add(endpoint)
            else failed[endpoint] = monotonicMillis()
            // A previous verification of another tunnel can predate this change.
            verified.removeAll { it.server == request.server }
            state.value = ActiveRoute(null, feedback.observation)
            logger.info("route.rpc_endpoint_lost", mapOf("identityMismatch" to (identity is Outcome.Success).toString()))
        } else if (endpoint !in failed && endpoint !in mismatched) return Outcome.Success(stop)
        // A second caller may be reporting the same loss. Reuse the first caller's
        // fresh identity result. A write always leaves reconciliation to its owner.
        return if (request.replaySafety == ReplaySafety.READ_ONLY) choose(request, network)
        else Outcome.Success(stop)
    }

    override suspend fun report(request: RouteRequest, feedback: RouteFeedback, network: NetworkState): Outcome<RouteDecision> =
        mutex.withLock {
            require(feedback.route.endpoint.server == request.server)
            if (feedback.observation == RequestObservation.RPC_NOT_FOUND)
                return@withLock checkRpcEndpoint(request, feedback, network)
            if (feedback.observation == RequestObservation.SUCCEEDED &&
                (feedback.route.networkGeneration != generation || feedback.route.endpoint !in verified))
                return@withLock Outcome.Success(RouteDecision.Stop)
            // Late results must not revoke/reclassify the new network's verified route.
            if (feedback.route.networkGeneration != network.generation) {
                return@withLock if (request.replaySafety == ReplaySafety.NON_REPLAYABLE && feedback.mayHaveReachedServer &&
                    feedback.observation != RequestObservation.SUCCEEDED)
                    Outcome.Success(RouteDecision.ReconcileBeforeRetry)
                else choose(request, network)
            }
            when (feedback.observation) {
                RequestObservation.RATE_LIMITED -> {
                    val delay = feedback.retryAfterMillis ?: failureCooldownMillis
                    require(delay >= 0)
                    val now = monotonicMillis()
                    val deadline = if (now > Long.MAX_VALUE - delay) Long.MAX_VALUE else now + delay
                    limitedUntil[feedback.route.endpoint] = maxOf(limitedUntil[feedback.route.endpoint] ?: deadline, deadline)
                    verified.remove(feedback.route.endpoint)
                    state.value = ActiveRoute(null, feedback.observation)
                    if (request.replaySafety == ReplaySafety.NON_REPLAYABLE && feedback.mayHaveReachedServer)
                        Outcome.Success(RouteDecision.ReconcileBeforeRetry)
                    else choose(request, network)
                }
                RequestObservation.AUTHENTICATION_FAILED -> Outcome.Success(RouteDecision.RequireAuthentication)
                RequestObservation.PERMISSION_DENIED, RequestObservation.BUSINESS_REJECTED -> Outcome.Success(RouteDecision.Stop)
                RequestObservation.SUCCEEDED -> {
                    if (feedback.route.networkGeneration == network.generation) state.value = ActiveRoute(feedback.route, feedback.observation)
                    if (feedback.route.networkGeneration == network.generation) Outcome.Success(RouteDecision.Use(feedback.route))
                    else choose(request, network)
                }
                else -> {
                    if (feedback.route.networkGeneration == network.generation) {
                        if (feedback.observation == RequestObservation.IDENTITY_MISMATCH) mismatched.add(feedback.route.endpoint)
                        else failed[feedback.route.endpoint] = monotonicMillis()
                        verified.remove(feedback.route.endpoint)
                    }
                    state.value = ActiveRoute(null, feedback.observation)
                    if (request.replaySafety == ReplaySafety.NON_REPLAYABLE && feedback.mayHaveReachedServer) {
                        Outcome.Success(RouteDecision.ReconcileBeforeRetry)
                    } else choose(request, network)
                }
            }
        }
}
