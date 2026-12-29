package com.hea.cli.mobile.network

import com.hea.cli.mobile.client.ServerContract
import com.hea.cli.common.routing.VerifiedRoute
import com.hea.cli.protocol.common.AccessKind
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import kotlinx.coroutines.*
import com.hea.cli.protocol.common.EndpointTransport
import com.hea.cli.common.routing.Endpoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.Closeable
import java.net.URI
import java.util.concurrent.TimeUnit

/** Propagate the backup restriction through nested root, album and recovery RPCs only. */
internal class PhotoBackupRoutePolicy(val wifiOnly: suspend () -> Boolean) :
    kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<PhotoBackupRoutePolicy>
}

internal class PhotoBackupNetworkWait : java.io.IOException("wifi_required")

/** Each verified route gets an isolated pool/DNS/socket binding; never bindProcessToNetwork. */
class AndroidRouteHttp(private val networks: AndroidNetworkMonitor, private val reuseConnections: Boolean = false) : Closeable {
    internal val rpcPriority = com.hea.cli.fs.RpcPriorityGate()
    private val poolLock = Any()
    private val clients = mutableMapOf<Pair<String, String>, OkHttpClient>()
    @Volatile private var closed = false
    private val leases = mutableSetOf<RouteHttpClient>()
    private var nativeLease: NativeAccountLease? = null
    private val nativeAccount get() = nativeLease?.account
    private val nativeShutdown = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val nativeClosures = mutableListOf<Deferred<Unit>>()
    internal val nativeMaterialReference get() = synchronized(poolLock) { nativeAccount?.materialReference }
    internal val nativeCandidate: Endpoint? get() = synchronized(poolLock) { nativeAccount?.candidate }
    internal fun syncAccount(): AndroidTailcatAccount? = synchronized(poolLock) {
        if(closed)null else nativeAccount?.takeIf { it.syncPort!=null }
    }
    internal suspend fun probeNativePath(route: VerifiedRoute): com.hea.cli.mobile.client.TailcatPath {
        networks.requireAccess()
        if (networks.current().generation != route.networkGeneration) throw java.io.IOException("stale route")
        val account = synchronized(poolLock) { nativeAccount } ?: throw java.io.IOException("native_connection_unavailable")
        val path = account.probePath(route)
        if (networks.current().generation != route.networkGeneration) throw java.io.IOException("stale route")
        synchronized(poolLock) {
            if (closed || nativeAccount !== account)
                throw java.io.IOException("stale route")
        }
        return path
    }
    private fun retire(lease: NativeAccountLease) {
        val account = lease.release() ?: return
        nativeClosures.add(nativeShutdown.async { account.close() })
    }
    internal suspend fun replaceNative(account: AndroidTailcatAccount?) = installNative(account?.let { NativeAccountLease(it) })
    internal suspend fun installNative(lease: NativeAccountLease?) {
        synchronized(poolLock) {
            if (closed) { lease?.let(::retire); throw java.io.IOException("route HTTP closed") }
            nativeLease?.let(::retire)
            nativeLease = lease
            leases.filter { it.route.endpoint.entry.transport == EndpointTransport.TAILCAT }.toList().forEach { it.close() }
        }
    }
    internal suspend fun awaitClosed() = withContext(NonCancellable) {
        close()
        synchronized(poolLock) { nativeClosures.toList() }.awaitAll()
    }
    suspend fun open(route: VerifiedRoute, wifiOnly: Boolean = false): RouteHttpClient {
        // Evicting an old TLS pool sends close_notify. It is network I/O even
        // though request execution itself uses OkHttp's asynchronous dispatcher.
        var opened: RouteHttpClient? = null
        try {
            return withContext(Dispatchers.IO) {
                val policy = currentCoroutineContext()[PhotoBackupRoutePolicy]
                val restricted = wifiOnly || policy?.wifiOnly?.invoke() == true
                if (policy != null && restricted && (!networks.hasWifi() ||
                        route.endpoint.entry.transport == EndpointTransport.TAILCAT && !networks.isWifiDefault()))
                    throw PhotoBackupNetworkWait()
                openOnIo(route, restricted).also { opened = it }
            }
        } catch (cancelled: CancellationException) {
            // Cancellation at the dispatcher handoff must not leak a new lease.
            withContext(NonCancellable + Dispatchers.IO) { opened?.close() }
            throw cancelled
        }
    }

    private suspend fun openOnIo(route: VerifiedRoute, wifiOnly: Boolean): RouteHttpClient {
        networks.requireAccess()
        // Network callbacks may advance the generation after route selection.
        // Reject before opening sockets, but let the task retry on a fresh route.
        if (networks.current().generation != route.networkGeneration) throw java.io.IOException("stale route")
        if (route.endpoint.entry.transport == EndpointTransport.TAILCAT) {
            if (wifiOnly && (networks.wifiNetwork() == null || networks.defaultNetwork() != networks.wifiNetwork()))
                throw java.io.IOException("Wi-Fi lost")
            val account = synchronized(poolLock) { nativeAccount } ?: throw java.io.IOException("native_connection_unavailable")
            val native = account.client(route)
            return synchronized(poolLock) {
                if (closed || nativeAccount !== account) throw java.io.IOException("session_closed")
                lease(route, native.newBuilder().dispatcher(okhttp3.Dispatcher())
                    .connectionPool(okhttp3.ConnectionPool(0, 1, TimeUnit.NANOSECONDS)), true, wifiOnly)
            }
        }
        val builder = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS).writeTimeout(30, TimeUnit.SECONDS)
            // Cross-host redirects could expose authorization to an unverified host.
            .followRedirects(false).followSslRedirects(false)
        val local = route.endpoint.entry.kind == AccessKind.LOCAL_NETWORK
        val selected = if (wifiOnly) networks.wifiNetwork()
            else if (local) networks.localNetwork()
            else networks.defaultNetwork() ?: throw java.io.IOException("network lost")
        val downstream = if (selected == null && local) networks.localLink(URI(route.endpoint.entry.address).host, wifiOnly) else null
        if (selected == null && downstream == null) throw java.io.IOException(if (wifiOnly) "Wi-Fi lost" else "LAN lost")
        if (selected != null) {
            val network = selected
            builder.socketFactory(network.socketFactory).dns { host -> network.getAllByName(host).toList() }
        } else {
            val link = requireNotNull(downstream)
            builder.socketFactory(link.socketFactory()).dns { host ->
                if (!link.contains(host)) throw java.net.UnknownHostException("destination outside local link")
                listOf(java.net.InetAddress.getByName(host))
            }
        }
        val leaseBuilder = if (reuseConnections) synchronized(poolLock) {
            check(!closed) { "route HTTP closed" }
            // Reuse only the same verified origin on the same OS network generation.
            // Each lease retains its own dispatcher: closing one request cannot cancel another.
            val origin = URI(route.endpoint.entry.address).let { "${it.scheme}://${it.rawAuthority}" }
            val key = (route.networkGeneration + ":" + (selected?.toString() ?: downstream?.identity)) to origin
            clients.keys.filter { it.first != key.first }.forEach { clients.remove(it)?.connectionPool?.evictAll() }
            // OkHttp matches the whole Address, including DNS/socket/TLS factory identity.
            // Sharing only ConnectionPool while recreating these objects never reuses sockets.
            clients.getOrPut(key) { builder.build() }.newBuilder().dispatcher(okhttp3.Dispatcher())
        } else builder
        return lease(route, leaseBuilder, !reuseConnections, wifiOnly)
    }
    private fun lease(route: VerifiedRoute, leaseBuilder: OkHttpClient.Builder, ownsPool: Boolean, wifiOnly: Boolean): RouteHttpClient {
        val leaseClosed = java.util.concurrent.atomic.AtomicBoolean()
        // Dispatcher stops tracking an async Call after headers reach its callback. Keep
        // native calls until the body ends so closing a lease also cancels active media.
        val nativeCalls = java.util.concurrent.ConcurrentHashMap.newKeySet<okhttp3.Call>()
        if (route.endpoint.entry.transport == EndpointTransport.TAILCAT) {
            leaseBuilder.eventListener(object : okhttp3.EventListener() {
                override fun callStart(call: okhttp3.Call) {
                    nativeCalls.add(call)
                    if (closed || leaseClosed.get()) call.cancel()
                }
                override fun callEnd(call: okhttp3.Call) { nativeCalls.remove(call) }
                override fun callFailed(call: okhttp3.Call, ioe: java.io.IOException) { nativeCalls.remove(call) }
            })
        }
        leaseBuilder.addInterceptor { chain ->
            if (closed || leaseClosed.get()) throw java.io.IOException("route HTTP closed")
            kotlinx.coroutines.runBlocking { networks.requireAccess() }
            val request = chain.request()
            chain.proceed(request.newBuilder()
                .header(ServerContract.REQUESTED_WITH_HEADER, ServerContract.REQUESTED_WITH_VALUE)
                .header("Accept-Encoding", "identity")
                .build())
        }
        return synchronized(poolLock) {
            check(!closed) { "route HTTP closed" }
            RouteHttpClient(route, leaseBuilder.build(), ownsPool, wifiOnly = wifiOnly, closed = leaseClosed, onClose = { client ->
                synchronized(poolLock) { leases.remove(client) }
            }, cancelOpenBodies = { nativeCalls.toList().forEach { it.cancel() } }).also { leases.add(it) }
        }
    }
    fun cancelRequests() {
        val opened = synchronized(poolLock) { leases.toList() }
        opened.forEach { it.close() }
    }
    override fun close() {
        val opened = synchronized(poolLock) {
            closed = true
            nativeLease?.let(::retire); nativeLease = null
            leases.toList().also { leases.clear() }
        }
        opened.forEach { it.close() }
        synchronized(poolLock) { clients.values.forEach { it.connectionPool.evictAll() }; clients.clear() }
    }
}

class RouteHttpClient internal constructor(val route: VerifiedRoute, val native: OkHttpClient, private val ownsPool: Boolean = true,
    private val closed: java.util.concurrent.atomic.AtomicBoolean = java.util.concurrent.atomic.AtomicBoolean(),
    private val onClose: (RouteHttpClient) -> Unit = {},
    private val cancelOpenBodies: () -> Unit = {},
    internal val wifiOnly: Boolean = false) : Closeable {
    private val closeObservers = mutableListOf<() -> Unit>()
    /** Register task ownership without retaining completed leases until account disposal. */
    internal fun invokeOnClose(observer: () -> Unit) {
        val notify = synchronized(closeObservers) {
            if (closed.get()) true else { closeObservers.add(observer); false }
        }
        if (notify) observer()
    }
    // Most product RPC/content paths use native OkHttp. Do not construct a second
    // HTTP engine, dispatcher and plugin graph for each of those requests.
    private val ktor = lazy { HttpClient(OkHttp) {
        // Ktor owns/shuts down its preconfigured engine. Give it an isolated
        // lifecycle so closing a Ktor lease cannot evict another native lease.
        engine { preconfigured = if (ownsPool) native else native.newBuilder()
            .connectionPool(okhttp3.ConnectionPool()).dispatcher(okhttp3.Dispatcher()).build() }
        install(HttpTimeout) { connectTimeoutMillis = 15_000; socketTimeoutMillis = 120_000 }
    } }
    val client: HttpClient get() = synchronized(this) { check(!closed.get()) { "route HTTP closed" }; ktor.value }
    /** Wire adapters resolve only a relative path against the verified origin. */
    fun resolve(relativePath: String): String {
        val base = URI(route.endpoint.entry.address)
        require(base.scheme in setOf("http", "https") && base.host != null && base.userInfo == null)
        val relative = URI(relativePath)
        require(!relative.isAbsolute && relative.rawAuthority == null)
        val result = base.resolve(relative)
        require(result.scheme == base.scheme && result.rawAuthority == base.rawAuthority)
        return result.toASCIIString()
    }
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        val observers = synchronized(closeObservers) { closeObservers.toList().also { closeObservers.clear() } }
        observers.forEach { it() }
        cancelOpenBodies()
        onClose(this)
        synchronized(this) { if (ktor.isInitialized()) ktor.value.close() }
        native.dispatcher.cancelAll()
        if (ownsPool) native.connectionPool.evictAll()
        native.dispatcher.executorService.shutdown()
    }
}
