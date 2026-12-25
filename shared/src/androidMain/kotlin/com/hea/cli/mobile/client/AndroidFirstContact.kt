package com.hea.cli.mobile.client

import com.hea.cli.common.logging.Logger
import com.hea.cli.common.routing.*
import com.hea.cli.common.scope.*
import com.hea.cli.mobile.network.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject

/** One pre-login operation. Discovery contains no invented NAS user/account identity. */
internal class AndroidFirstContact(
    private val found: DiscoveredServer,
    private val http: ClientWire,
    private val networks: AndroidNetworkMonitor,
    private val logger: Logger,
    private val checkCurrent: () -> Unit,
    private val open: suspend (TailcatMaterial) -> TailcatByteClient = { openAndroidTailcat(it) },
    nativeCandidateOverride: ClientEndpoint? = null,
) {
    init { require(nativeCandidateOverride == null || (found.native != null &&
        nativeCandidateOverride.expectedDeviceId == found.deviceId &&
        nativeCandidateOverride.transport == EndpointTransport.TAILCAT && !nativeCandidateOverride.lan)) }
    private val candidates = found.candidates.filter { it.transport == EndpointTransport.HTTP } +
        listOfNotNull(nativeCandidateOverride ?: found.nativeCandidate)
    private val initialization = Mutex()
    @Volatile private var closed = false
    private var native: TailcatByteClient? = null
    private var nativeHttp: AndroidTailcatHttp? = null
    private fun check() { if (closed) fail("session_closed"); checkCurrent() }

    suspend fun <T> use(candidate: ClientEndpoint, block: suspend (ClientWire) -> T): T {
        currentCoroutineContext().ensureActive(); check()
        if (candidate !in candidates) fail("session_closed")
        val transport = if (candidate.transport == EndpointTransport.HTTP) null else {
            initialization.withLock {
                check(); networks.requireAccess()
                nativeHttp ?: run {
                    val client = open(found.native?.materialForTransport() ?: fail("connection_unavailable"))
                    native = client
                    currentCoroutineContext().ensureActive(); check()
                    AndroidTailcatHttp(candidate.address, client) {
                        check(); runBlocking { networks.requireAccess() }
                    }.also { nativeHttp = it }
                }
            }
        }
        val wire = object : ClientWire by http {
            override suspend fun rpc(endpoint: String, method: String, params: JsonObject, token: String?): JsonObject {
                currentCoroutineContext().ensureActive(); check()
                if (endpoint != candidate.address + ServerContract.RPC) fail("invalid_address")
                return (if (transport == null) http.rpc(endpoint, method, params, token)
                    else androidClientRpc(transport.native, endpoint, method, params, token, logger))
                    .also { currentCoroutineContext().ensureActive(); check() }
            }
        }
        return block(wire).also { currentCoroutineContext().ensureActive(); check() }
    }

    suspend fun bootstrap(savedLogin: Boolean = false): ClientConnectionSetup {
        val identity = ServerIdentity(found.deviceId)
        val entries = candidates.mapIndexed { i, c -> Endpoint("first-$i", identity,
            ServiceEntry(c.address, if (c.lan) AccessKind.LOCAL_NETWORK else if (c.transport == EndpointTransport.TAILCAT)
                AccessKind.CUSTOM else AccessKind.PUBLIC_NETWORK, c.connectionPath, c.transport)) }
        val catalog = object : EndpointCatalog {
            override suspend fun list(server: ServerIdentity) = Outcome.Success(entries.filter { it.server == server })
            override suspend fun replace(server: ServerIdentity, entries: List<Endpoint>) = Outcome.Failure(ProtocolFailure.InvalidInput)
        }
        fun candidate(entry: ServiceEntry) = candidates.single {
            it.address == entry.address && it.transport == entry.transport
        }
        val mismatched = java.util.concurrent.atomic.AtomicBoolean()
        val router = DefaultEndpointRouter(catalog, EndpointIdentityProbe { endpoint, _ ->
            try { Outcome.Success(ServerIdentity(use(candidate(endpoint.entry)) {
                ServerClientProtocol(it).bootstrap(candidate(endpoint.entry)).server.deviceId
            })) } catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) {
                if (error is ClientException && error.code == "identity_mismatch") mismatched.set(true)
                Outcome.Failure(ProtocolFailure.Unavailable)
            }
        }, logger)
        val network = networks.current()
        val selection = router.select(RouteRequest(identity, ReplaySafety.READ_ONLY), network)
        if (savedLogin && mismatched.get() && (selection as? Outcome.Success)?.value !is RouteDecision.Use) {
            currentCoroutineContext().ensureActive(); check()
            if (networks.current().generation != network.generation) fail("network_changed")
            fail("identity_mismatch")
        }
        val decision = selection.valueOrThrow()
        val route = (decision as? RouteDecision.Use)?.route ?: fail("no_reachable_candidates")
        val selected = candidate(route.endpoint.entry)
        val result = use(selected) { ServerClientProtocol(it).bootstrap(selected) }
        if (networks.current().generation != network.generation) fail("network_changed")
        return result.forSelectedRoute()
    }

    suspend fun close() = withContext(NonCancellable) {
        initialization.withLock {
            closed = true
            try { nativeHttp?.close() } finally { native?.close() }
            nativeHttp = null; native = null
        }
    }
}
