package com.hea.cli.mobile.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.hea.cli.common.logging.Logger
import com.hea.cli.common.routing.NetworkMonitor
import com.hea.cli.common.routing.NetworkState
import com.hea.cli.common.routing.NetworkTransport
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.conflate

class AndroidNetworkMonitor(context: Context, private val logger: Logger,
    private val requireBusinessAccess: suspend () -> Unit = {}) : NetworkMonitor {
    suspend fun requireAccess() = requireBusinessAccess()

    private val appContext = context.applicationContext
    private val manager = context.getSystemService(ConnectivityManager::class.java)

    /** Permission-gated system lookup; never logs or persists the network name. */
    fun wifiName(): Pair<String?, String> {
        if (snapshot().transport != NetworkTransport.WIFI) return null to "unavailable"
        if (appContext.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED) return null to "permission"
        val location = appContext.getSystemService(android.location.LocationManager::class.java)
        val enabled = if(android.os.Build.VERSION.SDK_INT >= 28) location.isLocationEnabled else location.isProviderEnabled(android.location.LocationManager.GPS_PROVIDER) || location.isProviderEnabled(android.location.LocationManager.NETWORK_PROVIDER)
        if (!enabled) return null to "disabled"
        @Suppress("DEPRECATION")
        val raw = runCatching { appContext.getSystemService(android.net.wifi.WifiManager::class.java).connectionInfo?.ssid }.getOrNull()
        val name = raw?.removeSurrounding("\"")?.takeUnless { it.isBlank() || it == "<unknown ssid>" }
        return name to if(name == null) "unavailable" else "available"
    }

    override suspend fun current(): NetworkState = snapshot()
    internal fun currentGeneration(): String = snapshot().generation

    // A request or foreground entry can observe a changed network before the next OS callback.
    // Re-sample on the existing background observer. Never retain a raw network snapshot here.
    private val refreshSignals = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    fun requestRefresh() { refreshSignals.tryEmit(Unit) }

    /** Also observe unvalidated LANs; a cellular default does not hide reachable Wi-Fi. */
    private val observations by lazy {
        com.hea.cli.mobile.client.SharedNetworkObservation(
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default),
            merge(refreshSignals, callbackFlow<Unit> {
                fun publish() {
                    trySend(Unit)
                }
                val callback = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) = publish()
                    override fun onLost(network: Network) = publish()
                    override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) = publish()
                    override fun onLinkPropertiesChanged(network: Network, properties: android.net.LinkProperties) = publish()
                }
                val defaultCallback = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) = publish()
                    override fun onLost(network: Network) = publish()
                    override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) = publish()
                }
                manager.registerNetworkCallback(NetworkRequest.Builder().clearCapabilities().build(), callback)
                try {
                    manager.registerDefaultNetworkCallback(defaultCallback)
                } catch (error: Exception) {
                    manager.unregisterNetworkCallback(callback)
                    throw error
                }
                trySend(Unit)
                awaitClose {
                    manager.unregisterNetworkCallback(callback)
                    manager.unregisterNetworkCallback(defaultCallback)
                }
            }).conflate().map { snapshot() }) {
            logger.info("network.changed", mapOf("transport" to it.transport.name, "internet" to it.internetAvailable.toString(),
                "lan" to it.localNetworkAvailable.toString(), "metered" to it.metered.toString(), "ipv4Available" to (it.ipv4Available == true).toString(),
                "ipv6Available" to (it.ipv6Available == true).toString()))
        }
    }
    // Notification rendering runs on the main thread. Reuse the background OS observation.
    internal val observedGeneration get() = observations.latest?.generation
    override suspend fun observe(onChange: suspend (NetworkState) -> Unit) = observations.observe(onChange)

    fun localNetwork(): Network? = manager.allNetworks.firstOrNull { network ->
        manager.getNetworkCapabilities(network)?.let {
            !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                (it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
        } == true
    }

    fun hasWifi(): Boolean = manager.allNetworks.any { manager.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true } || AndroidLocalLink.available().any { it.wifi }
    internal fun localLink(host: String, wifiOnly: Boolean): AndroidLocalLink? =
        AndroidLocalLink.available().firstOrNull { (!wifiOnly || it.wifi) && it.contains(host) }
    fun wifiNetwork(): Network? = manager.allNetworks.firstOrNull {
        manager.getNetworkCapabilities(it)?.let { caps -> caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) } == true
    }
    fun defaultPathIdentity(): String {
        val active = manager.activeNetwork ?: return ""
        val link = manager.getLinkProperties(active)
        return listOf(active.toString(), link?.interfaceName, link?.linkAddresses?.map { it.toString() }?.sorted()).joinToString("|")
    }
    fun defaultNetwork(): Network? = manager.activeNetwork
    fun isWifiDefault(): Boolean = manager.activeNetwork?.let(manager::getNetworkCapabilities)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    fun isMetered(localRoute: Boolean): Boolean {
        val network = if (localRoute) localNetwork() else manager.activeNetwork
        return network?.let(manager::getNetworkCapabilities)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) != true
    }

    private fun snapshot(): NetworkState {
        val active = manager.activeNetwork
        val caps = active?.let(manager::getNetworkCapabilities)
        val addresses = active?.let(manager::getLinkProperties)?.linkAddresses.orEmpty()
            .map { it.address }.filterNot { it.isLoopbackAddress || it.isLinkLocalAddress || it.isAnyLocalAddress }
        val transport = when {
            caps == null -> NetworkTransport.NONE
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkTransport.WIFI
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkTransport.CELLULAR
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> NetworkTransport.ETHERNET
            else -> NetworkTransport.OTHER
        }
        // Include OS network identity so stale routes cannot survive an unobserved network change.
        val identities = manager.allNetworks.map { network ->
            val capabilities = manager.getNetworkCapabilities(network)
            val links = manager.getLinkProperties(network)
            listOf(network.toString(), capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
                capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
                links?.interfaceName, links?.linkAddresses?.map { it.toString() }?.sorted(),
                links?.dnsServers?.map { it.hostAddress }?.sortedBy { it ?: "" }, links?.routes?.map { it.toString() }?.sorted()).joinToString("|")
        }.sorted().joinToString(",")
        val localLinks = AndroidLocalLink.available()
        return NetworkState("$active:$identities:${localLinks.map { it.identity }.sorted()}", transport,
            caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true,
            manager.isActiveNetworkMetered, localNetwork() != null || localLinks.isNotEmpty(),
            ipv4Available = addresses.any { it is java.net.Inet4Address },
            ipv6Available = addresses.any { it is java.net.Inet6Address })
    }
}
