package com.hea.cli.mobile.network

import com.hea.cli.mobile.client.ClientServerInfo
import com.hea.cli.mobile.client.ServerSummaryProbe
import com.hea.cli.common.logging.Logger
import com.hea.cli.common.routing.*
import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import com.hea.cli.mobile.client.monitorLocalDiscovery

data class AndroidVerifiedService(val advertised: DiscoveredService, val server: ServerIdentity, val endpoint: Endpoint, val info: ClientServerInfo? = null, val networkGeneration: String = "")

/** Foreground-owned, bounded scan windows. Configure only after app-level consent.
 * Brand supplies serviceType; TXT/instance identity never authorizes credentials.
 */
class AndroidDiscoveryController(
    private val serviceType: String,
    private val discovery: ServiceDiscovery,
    private val networks: AndroidNetworkMonitor,
    private val probe: EndpointIdentityProbe,
    private val logger: Logger,
    private val onVerified: suspend (AndroidVerifiedService) -> Unit = {},
    private val summaryProbe: ServerSummaryProbe? = null,
) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val state = MutableStateFlow<List<AndroidVerifiedService>>(emptyList())
    val services = state.asStateFlow()
    private val visible = MutableStateFlow(false)
    private val job = scope.launch {
        val networkStates = flow { networks.observe { emit(it) } }
        var generation: String? = null
        var lastVerifiedAt = 0L
        monitorLocalDiscovery(visible, networkStates) { window ->
            if (generation != window.generation || android.os.SystemClock.elapsedRealtime() - lastVerifiedAt > 30_000) state.value = emptyList()
            generation = window.generation
            try {
                            discovery.discover(serviceType).collect { advertised ->
                                val verified = ArrayList<AndroidVerifiedService>()
                                for (service in advertised.take(64)) {
                                    for (address in service.addresses.take(4)) {
                                        val network = networks.current()
                                        val tentative = Endpoint("mdns:${com.hea.cli.mobile.storage.storageKey(address)}", ServerIdentity(service.instance), ServiceEntry(address, AccessKind.LOCAL_NETWORK))
                                        var info: ClientServerInfo? = null
                                        val identity = withTimeoutOrNull(3_000) {
                                            val details = summaryProbe
                                            if (details == null) probe.verify(tentative, network)
                                            else when (val result = details.verify(tentative, network)) {
                                                is Outcome.Success -> {
                                                    info = result.value
                                                    Outcome.Success(ServerIdentity(result.value.deviceId))
                                                }
                                                is Outcome.Failure -> result
                                            }
                                        } ?: continue
                                        if (identity is Outcome.Success && network.generation == window.generation && networks.current().generation == window.generation) {
                                            val item = AndroidVerifiedService(service, identity.value, tentative.copy(server = identity.value), info, window.generation)
                                            currentCoroutineContext().ensureActive()
                                            verified.add(item); onVerified(item)
                                        }
                                    }
                                }
                                currentCoroutineContext().ensureActive()
                                if (visible.value && networks.current().generation == window.generation) {
                                    state.value = verified
                                    lastVerifiedAt = android.os.SystemClock.elapsedRealtime()
                                }
                            }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { logger.warn("discovery.window_failed", mapOf("type" to error.javaClass.simpleName)) }
        }
    }
    fun foreground(active: Boolean) {
        visible.value = active
        if (!active) state.value = emptyList()
    }
    override fun close() { job.cancel(); scope.cancel(); state.value = emptyList() }
}
