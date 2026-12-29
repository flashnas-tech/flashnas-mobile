@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hea.cli.mobile.client

import kotlinx.cinterop.*
import platform.posix.AF_INET
import platform.posix.AF_INET6
import platform.posix.NI_NUMERICHOST
import platform.posix.getnameinfo
import platform.posix.sockaddr
import platform.posix.sockaddr_in
import platform.posix.sockaddr_in6
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import platform.Foundation.*
import platform.Network.*
import platform.darwin.*

internal data class ApplePath(
    val online: Boolean,
    val lan: Boolean,
    val metered: Boolean,
    val label: String,
    val wifi: Boolean = label == "network.wifi",
)

internal class ApplePathMonitor(private val update: (ApplePath) -> Unit) {
    private var monitor: nw_path_monitor_t? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    fun start() {
        if (monitor != null) return
        val value = nw_path_monitor_create()
        monitor = value
        nw_path_monitor_set_update_handler(value) { path ->
            val online = nw_path_get_status(path) == nw_path_status_satisfied
            val wifi = nw_path_uses_interface_type(path, nw_interface_type_wifi)
            val wired = nw_path_uses_interface_type(path, nw_interface_type_wired)
            val lan = wifi || wired
            val mobile = nw_path_uses_interface_type(path, nw_interface_type_cellular)
            val metered = nw_path_is_expensive(path)
            scope.launch {
                if (monitor == value)
                    update(
                        ApplePath(
                            online,
                            lan,
                            metered,
                            if (!online) "network.offline"
                            else if (wifi) "network.wifi"
                            else if (mobile) "network.cellular"
                            else if (wired) "network.wired" else "network.available",
                            wifi = wifi,
                        )
                    )
            }
        }
        nw_path_monitor_set_queue(value, dispatch_queue_create("mobile.ios.network", null))
        nw_path_monitor_start(value)
    }

    fun close() {
        val value = monitor
        monitor = null
        value?.let {
            nw_path_monitor_set_update_handler(it, null)
            nw_path_monitor_cancel(it)
        }
        scope.coroutineContext.cancelChildren()
    }
}

data class IosDiscoveredService(val id: String, val name: String, val candidate: ClientEndpoint)

data class IosDiscoveryState(
    val services: List<IosDiscoveredService>,
    val browsing: Boolean,
    val status: String,
    val network: String,
    val networkGeneration: String,
)

/** Public Kotlin facade keeps the Objective-C delegate out of the Swift export surface. */
class IosDiscovery(logs: IosDiagnosticLogs, private val allowed: () -> Boolean = { true }) {
    private val delegate = AppleDiscoveryDelegate(logs)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val foreground = MutableStateFlow(true)
    private val page = MutableStateFlow(false)
    private val session = MutableStateFlow(false)
    private val type = MutableStateFlow<String?>(null)
    val state: Flow<IosDiscoveryState> get() = delegate.state
    internal val networkGeneration get() = delegate.network.value.generation
    private val maintenance = scope.launch {
        monitorLocalDiscovery(combine(foreground, page, session, type) { active, visible, signedIn, serviceType ->
            active && (visible || signedIn) && serviceType != null
        }, delegate.network) {
            if (allowed()) {
                try { delegate.start(requireNotNull(type.value)); awaitCancellation() }
                finally { delegate.stop() }
            }
        }
    }
    internal fun configure(serviceType: String) {
        require(serviceType.trimEnd('.').matches(Regex("_[A-Za-z0-9-]+\\._tcp")))
        type.value = serviceType.trimEnd('.')
    }
    internal fun sessionActive(active: Boolean) { session.value = active; if (active && foreground.value) observeNetwork() }
    internal fun foreground(active: Boolean) {
        foreground.value = active
        if (active) observeNetwork() else delegate.background()
    }
    fun current(): IosDiscoveryState = delegate.current()
    fun observeNetwork() { if (allowed() && foreground.value) delegate.observeNetwork() }
    fun start(serviceType: String) { configure(serviceType); page.value = true; foreground(true) }
    fun stop() { page.value = false }
    fun background() { foreground(false) }
    fun close() { maintenance.cancel(); scope.cancel(); delegate.close() }
}

private class AppleDiscoveryDelegate(private val logs: IosDiagnosticLogs) :
    NSObject(), NSNetServiceBrowserDelegateProtocol, NSNetServiceDelegateProtocol {
    private val mutable =
        MutableStateFlow(IosDiscoveryState(emptyList(), false, "discovery.idle", "network.unknown", "initial"))
    val state: Flow<IosDiscoveryState> = mutable.asStateFlow()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var browser: NSNetServiceBrowser? = null
    private val resolving = mutableMapOf<String, NSNetService>()
    private val retried = mutableSetOf<String>()
    private var stopJob: Job? = null
    val network = MutableStateFlow(com.hea.cli.common.routing.NetworkState("initial", com.hea.cli.common.routing.NetworkTransport.NONE, false, false, false))
    private val monitor = ApplePathMonitor { path ->
        network.value = com.hea.cli.common.routing.NetworkState(uuid(),
            if (path.lan) com.hea.cli.common.routing.NetworkTransport.WIFI else com.hea.cli.common.routing.NetworkTransport.OTHER,
            path.online, path.metered, path.lan)
        mutable.value = mutable.value.copy(network = path.label, networkGeneration = network.value.generation)
    }

    fun current() = mutable.value

    fun observeNetwork() = monitor.start()

    fun start(serviceType: String) {
        stop()
        mutable.value =
            mutable.value.copy(
                services = emptyList(),
                browsing = true,
                status = "discovery.searching",
            )
        browser =
            NSNetServiceBrowser().also {
                it.delegate = this
                it.searchForServicesOfType("${serviceType.trimEnd('.')}.", "local.")
            }
        logs.event("ios.discovery.started", "INFO", emptyMap())
        stopJob =
            scope.launch {
                delay(30000)
                stop()
            }
    }

    fun stop() {
        stopJob?.cancel()
        stopJob = null
        browser?.delegate = null
        browser?.stop()
        browser = null
        resolving.values.forEach {
            it.delegate = null
            it.stop()
        }
        resolving.clear()
        retried.clear()
        val value = mutable.value
        mutable.value =
            value.copy(
                browsing = false,
                status =
                    if (value.browsing)
                        if (value.services.isEmpty()) "discovery.empty" else "discovery.stopped"
                    else value.status,
            )
    }

    fun background() {
        stop()
        monitor.close()
    }

    fun close() {
        background()
        scope.cancel()
    }

    private fun key(service: NSNetService) = "${service.domain}|${service.type}|${service.name}"

    @ObjCSignatureOverride
    override fun netServiceBrowser(
        browser: NSNetServiceBrowser,
        didFindService: NSNetService,
        moreComing: Boolean,
    ) {
        if (browser != this.browser || resolving.size >= 128) return
        if (key(didFindService) in resolving) return
        resolving[key(didFindService)] = didFindService
        didFindService.delegate = this
        didFindService.resolveWithTimeout(8.0)
    }

    @ObjCSignatureOverride
    override fun netServiceBrowser(
        browser: NSNetServiceBrowser,
        didRemoveService: NSNetService,
        moreComing: Boolean,
    ) {
        if (browser != this.browser) return
        val id = key(didRemoveService)
        resolving.remove(id)?.let { it.delegate = null; it.stop() }
        retried.remove(id)
        mutable.value = mutable.value.copy(services = mutable.value.services.filter { it.id != id })
    }

    override fun netServiceDidResolveAddress(sender: NSNetService) {
        if (
            !mutable.value.browsing ||
                resolving[key(sender)] != sender ||
                sender.hostName == null ||
                sender.port !in 1..65535
        )
            return
        val txt = sender.TXTRecordData()?.let { NSNetService.dictionaryFromTXTRecordData(it) }.orEmpty()
        fun attribute(name: String) = (txt[name] as? NSData)?.bytesArray()?.decodeToString()?.takeIf { it.isNotBlank() }
        val scheme = attribute("http_type") ?: "http"
        if (scheme !in setOf("http", "https")) return
        val hosts = buildList {
            // Bonjour already resolved these addresses on the discovery interface.
            // HTTPS retains the advertised hostname for certificate verification.
            if (scheme == "http") {
                val resolved = sender.addresses.orEmpty().filterIsInstance<NSData>().mapNotNull(::numericLanHost)
                addAll(resolved.filterNot { ':' in it })
                addAll(resolved.filter { ':' in it })
            }
            sender.hostName?.let(::add)
        }
        val origin = hosts.firstNotNullOfOrNull { host ->
            val url = NSURLComponents().apply {
                this.scheme = scheme
                this.host = host
                port = NSNumber(long = sender.port)
            }
            url.URL?.absoluteString?.let { runCatching { IosClientAddresses.origin(it, true) }.getOrNull() }
        } ?: return
        val id = key(sender)
        val found = IosDiscoveredService(id, attribute("displayName") ?: sender.name,
            ClientEndpoint(origin, true, attribute("deviceId")))
        mutable.value =
            mutable.value.copy(
                services =
                    (mutable.value.services.filter { it.id != id } + found).sortedBy {
                        it.name.lowercase()
                    }
            )
        logs.event("ios.discovery.resolved", "INFO", emptyMap())
    }

    private fun numericLanHost(data: NSData): String? = memScoped {
        if (data.length < sizeOf<sockaddr>().toULong()) return null
        val address = data.bytes?.reinterpret<sockaddr>() ?: return null
        val length = when (address.pointed.sa_family.toInt()) {
            AF_INET -> sizeOf<sockaddr_in>()
            AF_INET6 -> sizeOf<sockaddr_in6>()
            else -> return null
        }
        if (data.length < length.toULong()) return null
        val buffer = allocArray<kotlinx.cinterop.ByteVar>(256)
        if (getnameinfo(address, length.toUInt(), buffer, 256u, null, 0u, NI_NUMERICHOST) != 0) return null
        buffer.toKString().takeIf(IosClientAddresses::localHost)
    }

    @ObjCSignatureOverride
    override fun netServiceBrowser(browser: NSNetServiceBrowser, didNotSearch: Map<Any?, *>) {
        if (browser == this.browser) {
            stop()
            mutable.value = mutable.value.copy(status = "error.discovery_failed")
        }
    }

    override fun netService(sender: NSNetService, didNotResolve: Map<Any?, *>) {
        val id = key(sender)
        if (!mutable.value.browsing || resolving[id] != sender) return
        val code = (didNotResolve[NSNetServicesErrorCode] as? NSNumber)?.intValue
        logs.event("ios.discovery.resolve_failed", "WARN", mapOf(
            "code" to (code?.toString() ?: "unknown"),
            "attempt" to if (id in retried) "2" else "1"))
        if (code == NSNetServicesTimeoutError.toInt() && retried.add(id)) {
            scope.launch {
                if (mutable.value.browsing && resolving[id] == sender) sender.resolveWithTimeout(8.0)
            }
        }
    }
}
