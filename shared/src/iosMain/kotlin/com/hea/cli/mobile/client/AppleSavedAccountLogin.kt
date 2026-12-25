package com.hea.cli.mobile.client

import com.hea.cli.fs.RpcPriorityGate
import com.hea.cli.mobile.app.IosRouteProbe
import com.hea.cli.mobile.app.IosRoutes
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*

/** Temporary pre-authentication owner. Only the selected account's saved transport can be used. */
internal suspend fun loginAppleSavedAccount(
    saved: StoredAccount,
    candidate: ClientEndpoint,
    password: String,
    deviceInfo: Map<String, String>,
    http: AppleNetwork,
    gate: RpcPriorityGate,
    logs: IosDiagnosticLogs,
    load: suspend () -> TailcatConnection?,
    ensureCurrent: () -> Unit,
    networkAllowed: () -> Boolean,
): AuthenticatedClient {
    ensureCurrent()
    val native = saved.tailcatCredential?.let {
        AppleTailcatAccount(saved.scope, candidate.address, gate, logs, ensureCurrent, load, networkAllowed)
    }
    suspend fun <T : Any> use(entry: ServiceEntry, block: suspend (AppleNetwork) -> T): T {
        currentCoroutineContext().ensureActive(); ensureCurrent()
        return when (entry.transport) {
            EndpointTransport.HTTP -> block(http)
            EndpointTransport.TAILCAT -> native?.use(block) ?: fail("connection_unavailable")
        }.also { currentCoroutineContext().ensureActive(); ensureCurrent() }
    }
    val routes = IosRoutes(saved.scope.server.deviceId, object : IosRouteProbe {
        override suspend fun identity(address: String) = error("typed_probe_required")
        override suspend fun identity(entry: ServiceEntry): String = use(entry) { wire ->
            wire.rpc(entry.address.trimEnd('/') + ServerContract.RPC, ServerContract.BOOTSTRAP, fields())
                .obj("server").text("deviceId").ifEmpty { fail("invalid_response") }
        }
    }, logs)
    val monitor = ApplePathMonitor { state -> routes.updateNetwork(uuid(), state.online, state.lan, state.metered) }
    try {
        if (candidate.transport == EndpointTransport.HTTP) routes.add(candidate.address, candidate.lan, candidate.connectionPath)
        if (native != null) routes.add(candidate.address, false, transport = EndpointTransport.TAILCAT)
        monitor.start()
        val selected = routes.select()
        // Selection only probes anonymous identity. Once challenge/login starts, never switch/replay.
        return use(selected.endpoint.entry) { wire ->
            authenticateSavedAccount(saved, candidate, wire, password, deviceInfo, ensureCurrent)
        }
    } finally {
        monitor.close()
        withContext(NonCancellable) { native?.close() }
    }
}
