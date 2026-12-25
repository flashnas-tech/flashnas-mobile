package com.hea.cli.mobile.client

import com.hea.cli.fs.RpcPriorityGate
import com.hea.cli.mobile.app.IosRouteProbe
import com.hea.cli.mobile.app.IosRoutes
import com.hea.cli.protocol.common.EndpointTransport
import com.hea.cli.protocol.common.ServiceEntry
import kotlinx.coroutines.*

/** One pre-login operation owns its native resources, without inventing an account identity. */
internal class AppleFirstContact(
    private val found: DiscoveredServer,
    private val http: AppleNetwork,
    private val gate: RpcPriorityGate,
    private val logs: IosDiagnosticLogs,
    private val checkCurrent: () -> Unit,
    private val networkAllowed: () -> Boolean,
) {
    private var native: AppleTailcatClient? = null
    private var nativeWire: AppleNetwork? = null
    suspend fun <T> use(candidate: ClientEndpoint, block: suspend (AppleNetwork) -> T): T {
        currentCoroutineContext().ensureActive(); checkCurrent()
        if (!found.contains(candidate)) fail("session_closed")
        val wire = if (candidate.transport == EndpointTransport.HTTP) http else {
            if (!networkAllowed()) fail("consent_required")
            nativeWire ?: run {
                val material = found.native ?: fail("connection_unavailable")
                val client = openAppleTailcat(material.materialForTransport())
                native = client
                currentCoroutineContext().ensureActive(); checkCurrent()
                val transport = AppleTailcatHttp(candidate.address) {
                    checkCurrent()
                    if (!networkAllowed()) fail("consent_required")
                    client.dial(30_000)
                }
                AppleNetwork(gate, logs, transport, networkAllowed).also { nativeWire = it }
            }
        }
        return block(wire).also { currentCoroutineContext().ensureActive(); checkCurrent() }
    }
    suspend fun bootstrap(): ClientConnectionSetup {
        val routes = IosRoutes(found.deviceId, object : IosRouteProbe {
            override suspend fun identity(address: String): String = error("typed_probe_required")
            override suspend fun identity(entry: ServiceEntry): String {
                val candidate = found.candidates.single { it.address == entry.address && it.transport == entry.transport }
                return use(candidate) { ServerClientProtocol(it).bootstrap(candidate).server.deviceId }
            }
        }, logs)
        found.candidates.forEach { routes.add(it.address, it.lan, it.connectionPath, it.transport) }
        val monitor = ApplePathMonitor { state -> routes.updateNetwork(uuid(), state.online, state.lan, state.metered) }
        try {
            monitor.start()
            val entry = routes.select().endpoint.entry
            val candidate = found.candidates.single { it.address == entry.address && it.transport == entry.transport }
            return use(candidate) { ServerClientProtocol(it).bootstrap(candidate) }.forSelectedRoute()
        } finally { monitor.close() }
    }
    suspend fun close() = withContext(NonCancellable) {
        try { nativeWire?.close() } finally { native?.close() }
        nativeWire = null; native = null
    }
}
