package com.hea.cli.mobile.task

import com.hea.cli.common.routing.VerifiedRoute
import com.hea.cli.mobile.backup.AndroidPhotoBackupNetwork
import com.hea.cli.mobile.backup.effectiveNetwork
import com.hea.cli.protocol.common.Outcome
import kotlinx.coroutines.flow.emptyFlow
import com.hea.cli.mobile.network.AndroidNetworkMonitor
import com.hea.cli.mobile.network.AndroidRouteHttp
import com.hea.cli.mobile.network.RouteHttpClient
import com.hea.cli.protocol.common.AccessKind
import java.io.IOException

/** Wire adapters use this entry point so Wi-Fi-only is enforced on sockets, not just UI state. */
class AndroidTaskNetwork(private val networks: AndroidNetworkMonitor, private val routes: AndroidTaskRoutes,
    private val http: AndroidRouteHttp,
    private val photoNetwork: AndroidPhotoBackupNetwork? = null) {
    internal suspend fun requirement(record: TaskRecord): NetworkRequirement {
        if (!record.isPhotoBackupTask()) return record.request.constraints.network
        val policy = photoNetwork?.takeIf { it.scope == record.ref.scope }
        return record.effectiveNetwork((policy?.load() as? Outcome.Success)?.value)
    }

    internal fun policyChanges(record: TaskRecord) =
        if (record.isPhotoBackupTask() && record.ref.scope == photoNetwork?.scope)
            photoNetwork.changes() else emptyFlow()

    internal val photoWork get() = routes.photoWork
    internal fun beginPhotoWrite(ref: TaskRef) = routes.beginPhotoWrite(ref)

    internal fun hasUnrestrictedLease() = synchronized(lock) { leases.any { !it.wifiOnly } }

    private val lock = Any()
    private var generation = 0L
    private val leases = mutableSetOf<RouteHttpClient>()
    /** Interrupt this batch, but leave the account transport available for other requests and resume. */
    fun close() {
        val opened = synchronized(lock) { generation++; leases.toList().also { leases.clear() } }
        opened.forEach { it.close() }
    }
    suspend fun open(record: TaskRecord, route: VerifiedRoute): RouteHttpClient {
        val started = synchronized(lock) { generation }
        require(record.ref.scope.server == route.endpoint.server)
        val requirement = requirement(record)
        val wifiOnly = requirement == NetworkRequirement.WIFI_ONLY
        val local = route.endpoint.entry.kind == AccessKind.LOCAL_NETWORK || wifiOnly
        if ((requirement == NetworkRequirement.UNMETERED || !record.request.limits.allowMeteredNetwork) && networks.isMetered(local))
            throw IOException("metered_network_disallowed")
        val client = http.open(route, wifiOnly = wifiOnly)
        val accepted = synchronized(lock) {
            if (generation != started) false else {
                leases.add(client)
                client.invokeOnClose { synchronized(lock) { leases.remove(client) } }
                routes.publish(record.ref, route)
                true
            }
        }
        if (!accepted) { client.close(); throw IOException("task_network_interrupted") }
        return client
    }
}
