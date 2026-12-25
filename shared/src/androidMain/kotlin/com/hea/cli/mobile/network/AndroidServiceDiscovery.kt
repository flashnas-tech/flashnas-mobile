package com.hea.cli.mobile.network

import android.content.Context
import android.net.wifi.WifiManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import com.hea.cli.common.logging.Logger
import com.hea.cli.common.routing.DiscoveredService
import com.hea.cli.common.routing.ServiceDiscovery
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.IOException
import java.net.URI
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/** Uses Android's system NSD daemon; no custom multicast stack or Wi-Fi scanning. */
class AndroidServiceDiscovery(context: Context, private val logger: Logger,
    private val requireBusinessAccess: suspend () -> Unit = {}) : ServiceDiscovery {
    private val context = context.applicationContext
    private val manager = context.getSystemService(NsdManager::class.java)
    private val wifi = context.getSystemService(WifiManager::class.java)
    private val resolving = java.util.concurrent.Semaphore(1)

    override fun discover(serviceType: String): Flow<List<DiscoveredService>> = callbackFlow {
        requireBusinessAccess()
        // Android accepts both the DNS-SD wire spelling (`_svc._tcp`) and the
        // fully-qualified spelling (`_svc._tcp.`). Keep one canonical value in
        // route records so endpoint comparison is stable across OEM NSD stacks.
        val canonicalType = serviceType.trimEnd('.')
        require(canonicalType.matches(Regex("_[A-Za-z0-9-]+\\._tcp")))
        val closed = AtomicBoolean(false)
        val known = linkedMapOf<String, DiscoveredService>()
        val present = mutableSetOf<String>()
        val queue = Channel<NsdServiceInfo>(64)
        // Android's NSD daemon normally manages multicast itself, but several OEM
        // builds suspend multicast reception while the app is foregrounded unless
        // the app holds this short-lived lock. Keep it only for an active scan.
        val multicast = wifi?.createMulticastLock("hea-mdns")?.apply { setReferenceCounted(false) }
        val multicastHeld = AtomicBoolean(false)
        try {
            if (multicast != null) {
                multicast.acquire()
                multicastHeld.set(true)
            }
        } catch (error: SecurityException) {
            logger.warn("discovery.multicast_lock_unavailable", mapOf("type" to error.javaClass.simpleName))
        }
        fun releaseMulticast() {
            if (multicastHeld.compareAndSet(true, false)) {
                try { multicast?.release() } catch (_: RuntimeException) { }
            }
        }
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) { logger.info("discovery.started") }
            override fun onDiscoveryStopped(type: String) { }
            override fun onStartDiscoveryFailed(type: String, code: Int) { close(IOException("nsd.start.$code")) }
            override fun onStopDiscoveryFailed(type: String, code: Int) { logger.warn("discovery.stop_failed", mapOf("code" to code.toString())) }
            override fun onServiceFound(info: NsdServiceInfo) {
                if (closed.get()) return
                synchronized(known) { present.add(info.serviceName) }
                if (!queue.trySend(info).isSuccess) logger.warn("discovery.resolve_queue_full")
            }
            override fun onServiceLost(info: NsdServiceInfo) {
                synchronized(known) {
                    present.remove(info.serviceName)
                    known.remove(info.serviceName)
                    trySend(known.values.toList())
                }
            }
        }
        // Legacy resolveService only permits one outstanding resolution.
        val resolver = launch {
            for (info in queue) {
                val resolved = kotlinx.coroutines.withTimeoutOrNull(10_000) { resolve(info) } ?: continue
                val host = resolved.host?.hostAddress ?: continue
                val attrs = resolved.attributes.mapValues { it.value.toString(Charsets.UTF_8) }
                val scheme = attrs["http_type"] ?: "http"
                if (scheme !in setOf("http", "https") || resolved.port !in 1..65535) continue
                val address = URI(scheme, null, host, resolved.port, null, null, null).toASCIIString()
                synchronized(known) {
                    if (!closed.get() && info.serviceName in present) {
                        known[info.serviceName] = DiscoveredService(info.serviceName, canonicalType,
                            listOf(address), resolved.port, scheme, attrs)
                        trySend(known.values.toList())
                    }
                }
            }
        }
        try {
            manager.discoverServices(canonicalType, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (error: Exception) {
            resolver.cancel(); queue.close(); releaseMulticast(); throw error
        }
        awaitClose {
            closed.set(true)
            queue.close()
            resolver.cancel()
            try { manager.stopServiceDiscovery(listener) } catch (_: IllegalArgumentException) { }
            releaseMulticast()
            logger.info("discovery.stopped")
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun resolve(info: NsdServiceInfo): NsdServiceInfo? {
        if (!resolving.tryAcquire()) return null
        return suspendCancellableCoroutine { continuation ->
        val released = AtomicBoolean()
        fun release() { if (released.compareAndSet(false, true)) resolving.release() }
        val listener = object : NsdManager.ResolveListener {
            override fun onResolveFailed(service: NsdServiceInfo, code: Int) {
                release()
                if (continuation.isActive) continuation.resume(null)
                logger.debug("discovery.resolve_failed", mapOf("code" to code.toString()))
            }
            override fun onServiceResolved(service: NsdServiceInfo) {
                release()
                if (continuation.isActive) continuation.resume(service)
            }
        }
        try { manager.resolveService(info, listener) } catch (_: Exception) {
            release()
            if (continuation.isActive) continuation.resume(null)
        }
        continuation.invokeOnCancellation {
            if (android.os.Build.VERSION.SDK_INT >= 34) {
                // OEM NSD implementations may throw more than the documented
                // IllegalArgumentException while a resolver is being torn down.
                // The semaphore permit must be released even in that case;
                // otherwise every later discovery is permanently starved.
                try { manager.stopServiceResolution(listener) }
                catch (_: RuntimeException) { }
                finally { release() }
            }
            // Older Android cannot cancel resolve. Keep its permit until the late callback;
            // a new scan must never issue concurrent legacy resolutions.
        }
        }
    }
}
