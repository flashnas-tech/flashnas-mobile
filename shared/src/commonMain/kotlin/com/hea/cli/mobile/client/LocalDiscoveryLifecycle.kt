package com.hea.cli.mobile.client

import com.hea.cli.common.routing.NetworkState
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/** Platform browser runs in bounded foreground windows, independent of navigation.
 * collectLatest joins the previous scan before starting on another network. */
suspend fun monitorLocalDiscovery(
    foreground: Flow<Boolean>,
    networks: Flow<NetworkState>,
    scan: suspend (NetworkState) -> Unit,
) {
    combine(foreground, networks) { visible, network -> visible to network }
        .distinctUntilChangedBy { (visible, network) -> Triple(visible, network.generation, network.localNetworkAvailable) }
        .collectLatest { (visible, network) ->
            if (visible && network.localNetworkAvailable) while (currentCoroutineContext().isActive) {
                try { withTimeoutOrNull(15_000) { scan(network) } }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { /* Retry observation; never invalidate saved addresses. */ }
                delay(10_000)
            }
        }
}
