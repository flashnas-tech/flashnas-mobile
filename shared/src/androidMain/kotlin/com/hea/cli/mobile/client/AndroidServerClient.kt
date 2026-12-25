package com.hea.cli.mobile.client

import com.hea.cli.mobile.app.AndroidClientRuntime
import com.hea.cli.mobile.app.AndroidAccountResources
import com.hea.cli.common.scope.*
import com.hea.cli.common.session.*
import com.hea.cli.common.routing.*
import com.hea.cli.protocol.common.*
import com.hea.cli.mobile.network.*
import com.hea.cli.fs.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.json.JSONObject
import java.net.URI
import java.security.MessageDigest
import java.util.UUID


private const val LOGOUT_REVOKE_TIMEOUT_MS = 3_000L

/** Only an absent timeline or window RPC permits switching to ordinary media pages. */
fun isTimelineMethodMissing(error: Throwable): Boolean = when (error) {
    is RemoteRpcException -> error.code == "-32601"
    is ClientException -> error.code == "rpc_failed" && error.detail == "-32601"
    else -> false
}

/** New-server boundary. UI never holds tokens or creates HTTP requests. */
class AndroidServerClient(private val runtime: AndroidClientRuntime, private val localDiscovery: Boolean = false) {
    private val personalSetup = PersonalSetupProgress()
    private var pending: AuthenticatedClient? = null
    private var pendingAuthorization: AccountAuthorizationLease? = null
    private var connectionCandidates: List<ClientEndpoint> = emptyList()
    private var connectionName: String? = null
    private val cloudEndpoint = RuntimeCloudEndpoint()
    private class FirstTarget(val found: DiscoveredServer, val checkCloud: () -> Unit, val imported: Boolean = false) { @Volatile var verified = false }
    @Volatile private var firstTarget: FirstTarget? = null
    @Volatile private var discoveryGeneration = 0L
    private fun clearFirstTarget() { firstTarget = null; discoveryGeneration++ }
    private fun checkFirstTarget(target: FirstTarget) {
        if (firstTarget !== target) fail("session_closed")
        if (!target.verified) target.checkCloud()
    }
    private fun firstContact(target: FirstTarget) = AndroidFirstContact(target.found, wire, runtime.networks,
        com.hea.cli.common.logging.Logger("mobile.connection", runtime.logs), { checkFirstTarget(target) })

    var serverInfo: ClientServerInfo? = null
        private set(value) {
            field = value
            if (value != null) cloudEndpoint.accept(value)
        }
    var personalRoot: String? = null
        private set
    var nickname: String? = null
        private set
    private val wire = object : ClientWire {
        override fun hash(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
            .joinToString("") { "%02x".format(it) }
        override fun uuid() = UUID.randomUUID().toString()
        override fun origin(address: String, local: Boolean) = validateOrigin(address).also {
            if (!local && URI(it).scheme != "https") fail("invalid_address")
        }
        override suspend fun rpc(endpoint: String, method: String, params: JsonObject, token: String?): JsonObject = withContext(Dispatchers.IO) {
            val uri = URI(endpoint)
            val origin = validateOrigin("${uri.scheme}://${uri.rawAuthority}")
            val kind = if (isLocalHost(URI(origin).host)) AccessKind.LOCAL_NETWORK else AccessKind.PUBLIC_NETWORK
            val candidate = Endpoint("bootstrap", ServerIdentity("bootstrap"), ServiceEntry(origin, kind))
            val route = VerifiedRoute(candidate, runtime.networks.current().generation)
            AndroidRouteHttp(runtime.networks).use { factory ->
                factory.open(route).use { http ->
                    androidClientRpc(http.native, endpoint, method, params, token,
                        com.hea.cli.common.logging.Logger("mobile.bootstrap", runtime.logs))
                }
            }

        }
    }
    private val protocol = ServerClientProtocol(wire)
    fun discover(brandId: String): AndroidDiscoveryController = runtime.configureDiscovery(
        DiscoveryConfig(brandId), { AndroidAccountWire.identityProbe(AndroidRouteHttp(runtime.networks),
            com.hea.cli.common.logging.Logger("mobile.discovery", runtime.logs)) },
        summaryProbe = { AndroidAccountWire.summaryProbe(AndroidRouteHttp(runtime.networks),
            com.hea.cli.common.logging.Logger("mobile.discovery", runtime.logs)) })


    suspend fun resolve(cloudRpc: String, name: String, code: String, imported: NasConnectionImport? = null): List<ClientEndpoint> {
        clearFirstTarget()
        val attempt = discoveryGeneration
        if (imported != null) {
            val found = importedServer(imported.raw, wire::origin, wire.uuid())
            currentCoroutineContext().ensureActive()
            if (attempt != discoveryGeneration) fail("session_closed")
            firstTarget = FirstTarget(found, {}, imported = true)
            return found.candidates
        }
        // Saved accounts reconnect via bootstrapSavedAccount, keyed by server and user.
        if (localDiscovery || runtime.cloudPlatform.usesLocalNasDiscovery()) fail("invalid_qr")
        val target = cloudEndpoint.capture(cloudRpc)
        fun checkCurrent() {
            if (attempt != discoveryGeneration) fail("session_closed")
            target.checkCurrent()
        }
        if (target.address.isEmpty()) fail("no_candidates")
        val found = ClientCloud(runtime.cloudPlatform, target.address, runtime.cloudPlatform.material(),
            ::checkCurrent).discoverServer(name, wire::origin) { id -> runtime.accountSessions.common.serverConnection(ServerIdentity(id)) }
        currentCoroutineContext().ensureActive(); checkCurrent()
        firstTarget = FirstTarget(found, target::checkCurrent)
        return found.candidates
    }

    private var shareOwner: com.hea.cli.mobile.app.AndroidAccountResources? = null
    private var share = NasConnectionShare()

    private suspend fun readAddresses(owner: com.hea.cli.mobile.app.AndroidAccountResources, check: suspend () -> Unit): NasAddresses {
        check()
        val scope = owner.session.account.scope
        val response = owner.queryTransport(QueryReadPolicy.REFRESH, beforeDispatch = check)
            .call("remoteAccessor.connectionCard", fields(), ReplaySafety.READ_ONLY)
        cardEndpoints(response, scope.server.deviceId, wire::origin)
        val card = runtime.accountSessions.common.rememberCard(scope, response, check)
        val entries = cardEndpoints(card, scope.server.deviceId, wire::origin).mapIndexed { i, item ->
            Endpoint("nas-$i", scope.server, ServiceEntry(item.address,
                if (item.lan) AccessKind.LOCAL_NETWORK else AccessKind.PUBLIC_NETWORK, item.connectionPath))
        }
        runtime.endpoints.mergeCloud(scope.server, entries, check, fromNas = true).valueOrThrow()
        check()
        return addressDetails(card)
    }

    suspend fun addresses(refresh: Boolean): NasAddresses? {
        val owner = runtime.currentAccount() ?: fail("session_closed")
        val network = if (refresh) runtime.networks.currentGeneration() else null
        suspend fun check() {
            currentCoroutineContext().ensureActive()
            if (!runtime.isCurrentAccount(owner)) fail("session_closed")
            if (network != null && runtime.networks.currentGeneration() != network) fail("network_changed")
        }
        if (refresh) return readAddresses(owner, ::check)
        return runtime.accountSessions.common.savedCard(owner.session.account.scope)?.let(::addressDetails).also { check() }
    }

    suspend fun editAddress(url: String, enabled: Boolean): NasAddresses {
        val owner = runtime.currentAccount() ?: fail("session_closed")
        suspend fun current() { if (!runtime.isCurrentAccount(owner)) fail("session_closed") }
        owner.queryTransport(beforeDispatch = ::current).call("remoteAccessor.setManualAddress",
            fields("url" to wire.origin(url, false), "enabled" to enabled), ReplaySafety.NON_REPLAYABLE)
        return readAddresses(owner, ::current)
    }

    suspend fun prepareShare(): NasShareResult {
        val owner = runtime.currentAccount() ?: fail("authentication_required")
        if (owner !== shareOwner) { shareOwner = owner; share = NasConnectionShare() }
        val cache = share
        val generation = owner.session.generation
        suspend fun current() {
            currentCoroutineContext().ensureActive()
            if (runtime.currentAccount() !== owner || share !== cache) fail("session_closed")
            val grant = runtime.authorization.states.value[owner.session.account.scope] ?: fail("authentication_required")
            runtime.authorization.requireAccess(grant)
        }
        try {
            val snapshot = cache.refresh(generation, owner.session.account.scope.server.deviceId, {
                owner.queryTransport(QueryReadPolicy.REFRESH, beforeDispatch = ::current)
                    .call("remoteAccessor.shareConnection", fields(), ReplaySafety.READ_ONLY).text("link")
            }, wire::origin, System::currentTimeMillis, ::current) { card ->
                runtime.accountSessions.common.rememberCard(owner.session.account.scope, card, ::current)
            }
            return NasShareResult(snapshot, false)
        } catch (e: java.io.IOException) {
            current()
            if (e is AuthRequiredException || e is RemoteRpcException || e is HttpStatusException) {
                cache.clear()
                throw e
            }
            return NasShareResult(cache.previous(generation) ?: throw e, true)
        }
    }

    fun p2pConnectionStates(server: ServerIdentity) = runtime.accountSessions.common.connectionStates(server)

    suspend fun setP2pAuthorization(enabled: Boolean, expectedSession: AccountSession) {
        val owner = runtime.currentAccount() ?: fail("authentication_required")
        if (owner.session != expectedSession) throw CancellationException("session_changed")
        if (!enabled) {
            runtime.clearServerP2p(owner)
            if (!runtime.isCurrentAccount(owner)) fail("session_changed")
            share = NasConnectionShare()
            clearFirstTarget()
        } else {
            try {
                runtime.acquireP2pConnection(owner, restore = true)
            } catch (cancel: CancellationException) {
                // A route change interrupted a manual request. Real job and account cancellations stay silent.
                currentCoroutineContext().ensureActive()
                if (cancel.message == "connection_changed" && runtime.isCurrentAccount(owner)) fail("network_changed")
                throw cancel
            }
        }
    }

    /** Only the shared heartbeat calls this. Provider errors and authentication failures
     * keep their own meaning. Only transport failure or its deadline switches to cache. */
    suspend fun probeConnection(owner: com.hea.cli.mobile.app.AndroidAccountResources, appCloud: String): Boolean =
        owner.reachability.verify {
            supervisorScope {
                val maintenance = launch {
                    try { withTimeoutOrNull(5_000) { refreshConnection(owner.session, appCloud) } }
                    catch (cancel: CancellationException) { throw cancel }
                    catch (_: Exception) { /* The saved routes remain usable. */ }
                }
                suspend fun read(): Boolean = try {
                    owner.queryTransport(QueryReadPolicy.REFRESH).call("users.me", fields(), ReplaySafety.READ_ONLY)
                    true
                } catch (error: java.io.IOException) {
                    if (error is AuthRequiredException || error is RemoteRpcException ||
                        error is HttpStatusException || error.message == "session_verification_pending") throw error
                    false
                }
                withTimeoutOrNull(12_000) {
                    read() || run { maintenance.join(); read() }
                } ?: false
            }
        }

    /** Called by the existing foreground/network monitor; never rebinds a saved account. */
    suspend fun refreshConnection(expected: AccountSession, appCloud: String) {
        val owner=runtime.currentAccount() ?: return
        if(owner.session != expected || expected.mode != SessionMode.ONLINE || !runtime.businessNetworkAllowed()) return
        val record=runtime.registry.servers().valueOrThrow().find { it.identity == expected.account.scope.server } ?: return
        suspend fun checkOwner() {
            currentCoroutineContext().ensureActive()
            if(!runtime.isCurrentAccount(owner) || owner.session != expected) fail("session_closed")
        }
        // LAN-authorized NAS material is shared by this App's accounts on the same device.
        runtime.acquireP2pConnection(owner)
        checkOwner()
        // A previous refresh may have committed its secret just before cancellation.
        runtime.refreshNativeTransport(owner)
        var name=record.accessName
        // Read the verified NAS snapshot, not the administrative Cloud configuration RPC.
        try { withTimeoutOrNull(1_500) {
            val result=owner.queryTransport(QueryReadPolicy.REFRESH, beforeDispatch = ::checkOwner)
                .call("facade.bootstrap",fields(),ReplaySafety.READ_ONLY)
            checkOwner()
            val info=decodeClientServerInfo(result.obj("server"))
            if(info.deviceId != expected.account.scope.server.deviceId) fail("identity_mismatch")
            serverInfo=info
            info.resolvedAccessName(name).let { refreshed ->
                if(refreshed != name) {
                    runtime.registry.refreshServer(record.copy(accessName=refreshed)) {
                        runtime.isCurrentAccount(owner) && owner.session == expected
                    }.valueOrThrow()
                    name=refreshed
                }
            }
        } } catch(e:CancellationException) {throw e}
        catch(e:Exception) { checkOwner() } // Existing pinned name can still recover an unreachable NAS.
        checkOwner()
        if (localDiscovery || runtime.cloudPlatform.usesLocalNasDiscovery()) {
            readAddresses(owner, ::checkOwner)
            return
        }
        val resolvedName=name?.takeIf { it.isNotBlank() } ?: return
        val target=cloudEndpoint.capture(appCloud)
        if(target.address.isBlank()) return
        suspend fun check() {
            currentCoroutineContext().ensureActive();target.checkCurrent()
            if(!runtime.isCurrentAccount(owner) || owner.session != expected) fail("session_closed")
        }
        try {
            val candidates=ClientCloud(runtime.cloudPlatform,target.address,runtime.cloudPlatform.material(),::check)
                .resolve(resolvedName,expected.account.scope.server.deviceId,wire::origin)
            check()
            val endpoints=candidates.mapIndexed { i,c -> Endpoint("cloud-$i",expected.account.scope.server,
                ServiceEntry(c.address,if(c.lan) AccessKind.LOCAL_NETWORK else AccessKind.PUBLIC_NETWORK,c.connectionPath)) }
            runtime.endpoints.mergeCloud(expected.account.scope.server,endpoints,::check).valueOrThrow()
            com.hea.cli.common.logging.Logger("mobile.connection",runtime.logs).info("connection.discovery_refreshed",mapOf("count" to endpoints.size.toString()))
        } catch(e:CancellationException) {throw e}
        catch(e:Exception) {com.hea.cli.common.logging.Logger("mobile.connection",runtime.logs).warn("connection.discovery_refresh_failed",mapOf("type" to e.javaClass.simpleName))}
    }

    private suspend fun distribution(state: com.hea.cli.mobile.app.AppState, mini: Boolean): StaticDistribution? {
        val policy = UpdateOrigins.policy ?: return null
        val owner = if (mini) runtime.currentAccount() else null
        return StaticDistribution(policy, runtime.distributionIO, state.miniTestUpdates, state.updateSource) {
            val latest = runtime.appStore.load().valueOrThrow()
            if (latest.miniTestUpdates != state.miniTestUpdates || latest.sourceGeneration != state.sourceGeneration ||
                latest.updateSource != state.updateSource) fail("operation_cancelled")
            if (!runtime.businessNetworkAllowed()) fail("consent_required")
            if (mini && runtime.currentAccount() !== owner) fail("session_closed")
        }
    }

    suspend fun appUpdates(appCloud: String): ClientAppUpdates {
        if (!runtime.businessNetworkAllowed()) fail("consent_required")
        val persisted = runtime.appStore.load().valueOrThrow()
        val test = persisted.miniTestUpdates
        distribution(persisted, mini = false)?.let { return ClientAppUpdates(runtime.cloudPlatform, null, test, it) {} }
        val target = cloudEndpoint.capture(appCloud)
        if (target.address.isEmpty()) fail("unavailable")
        return ClientAppUpdates(runtime.cloudPlatform, target, test) {
            if (runtime.appStore.load().valueOrThrow().miniTestUpdates != test) fail("operation_cancelled")
            if (!runtime.businessNetworkAllowed()) fail("consent_required")
        }
    }

    suspend fun miniUpdates(appCloud: String): ClientMiniUpdates? {
        if (!runtime.businessNetworkAllowed()) return null
        val persisted = runtime.appStore.load().valueOrThrow()
        distribution(persisted, mini = true)?.let { return ClientMiniUpdates(runtime.cloudPlatform, it) }
        val target = cloudEndpoint.capture(appCloud)
        if (target.address.isEmpty() || runtime.cloudPlatform.material().isBlank()) return null
        val testUpdates = persisted.miniTestUpdates
        com.hea.cli.common.logging.Logger("mobile.miniapp",runtime.logs).info("miniapp.channel_selected",mapOf("channel" to if(testUpdates) "test" else "main","revision" to persisted.revision.toString(),"targetHash" to runtime.cloudPlatform.sha256(target.address.encodeToByteArray()).take(16)))
        return ClientMiniUpdates(runtime.cloudPlatform, target, testUpdates = testUpdates) {
            if (runtime.appStore.load().valueOrThrow().miniTestUpdates != testUpdates) fail("operation_cancelled")
            if (!runtime.businessNetworkAllowed()) fail("consent_required")
        }
    }

    /** Reuse the shared router; every candidate is identity-checked before credentials. */
    suspend fun selectConnection(candidates: List<ClientEndpoint>): ClientConnectionSetup {
        if (firstTarget == null) {
            val id = candidates.firstOrNull()?.expectedDeviceId
            val cached = id?.let { runtime.accountSessions.common.serverConnection(ServerIdentity(it)) }
            if (id != null && cached != null) {
                clearFirstTarget()
                val found = DiscoveredServer(id, candidates.filter { it.transport == EndpointTransport.HTTP }, cached, UUID.randomUUID().toString())
                firstTarget = FirstTarget(found, {})
            }
        }
        val target = firstTarget?.takeIf { candidates.isNotEmpty() && candidates.all(it.found::contains) }
        if (target != null) {
            val contact = firstContact(target)
            try {
                val setup = cloudEndpoint.connect { contact.bootstrap() }
                target.verified = true
                checkFirstTarget(target)
                return setup
            } finally { contact.close() }
        }
        if (candidates.any { it.transport != EndpointTransport.HTTP }) fail("connection_unavailable")
        return cloudEndpoint.connect {
            val id = candidates.firstOrNull()?.expectedDeviceId ?: fail("no_candidates")
            val identity = ServerIdentity(id)
            val entries = candidates.mapIndexed { i, c ->
                if (c.expectedDeviceId != id) fail("identity_mismatch")
                Endpoint("candidate-$i", identity, ServiceEntry(c.address,
                    if (c.lan) AccessKind.LOCAL_NETWORK else AccessKind.PUBLIC_NETWORK, connectionPath = c.connectionPath))
            }
            val catalog = object : EndpointCatalog {
                override suspend fun list(server: ServerIdentity): Outcome<List<Endpoint>> = Outcome.Success(entries.filter { it.server == server })
                override suspend fun replace(server: ServerIdentity, entries: List<Endpoint>): Outcome<Unit> = Outcome.Failure(ProtocolFailure.InvalidInput)
            }
            val logger = com.hea.cli.common.logging.Logger("mobile.connection", runtime.logs)
            val router = DefaultEndpointRouter(catalog,
                AndroidAccountWire.identityProbe(AndroidRouteHttp(runtime.networks), logger), logger)
            val network = runtime.networks.current()
            val decision = router.select(RouteRequest(identity, ReplaySafety.READ_ONLY), network).valueOrThrow()
            val route = (decision as? RouteDecision.Use)?.route ?: fail("no_reachable_candidates")
            val setup = loadBootstrap(route.endpoint.entry.address, id)
            if (runtime.networks.currentGeneration() != network.generation) fail("network_changed")
            setup.copy(candidate = setup.candidate.copy(connectionPath = route.endpoint.entry.connectionPath))
        }
    }
    fun cancelConnectionSetup() { clearFirstTarget(); cloudEndpoint.cancelConnection() }
    suspend fun bootstrap(address: String, expectedDeviceId: String? = null): ClientConnectionSetup {
        clearFirstTarget()
        if (expectedDeviceId != null && runtime.accountSessions.common.serverConnection(ServerIdentity(expectedDeviceId)) != null) {
            val origin = validateOrigin(address)
            return selectConnection(listOf(ClientEndpoint(origin, isLocalHost(URI(origin).host), expectedDeviceId)))
        }
        return cloudEndpoint.connect { loadBootstrap(address, expectedDeviceId) }
    }
    private suspend fun loadBootstrap(address: String, expectedDeviceId: String?): ClientConnectionSetup {
        val origin = validateOrigin(address)
        return protocol.bootstrap(ClientEndpoint(origin, isLocalHost(URI(origin).host), expectedDeviceId))
    }

    suspend fun login(address: String, name: String, password: String, register: Boolean = false, expectedDeviceId: String? = null, personalRoot: String? = null, nickname: String? = null, candidates: List<ClientEndpoint> = emptyList(), connectionPath: ConnectionPath = ConnectionPath.DIRECT, accessName: String? = null, transport: EndpointTransport = EndpointTransport.HTTP): Boolean {
        val origin = validateOrigin(address)
        val candidate = ClientEndpoint(origin, transport == EndpointTransport.HTTP && isLocalHost(URI(origin).host), expectedDeviceId, connectionPath, transport)
        val target = firstTarget?.takeIf { it.found.contains(candidate) && (it.imported || transport == EndpointTransport.TAILCAT) }
        if (transport == EndpointTransport.TAILCAT && target == null) fail("session_closed")
        if (target == null) clearFirstTarget()
        val attempt = discoveryGeneration
        fun checkCurrent() {
            if (attempt != discoveryGeneration) fail("session_closed")
            target?.let(::checkFirstTarget)
        }
        val deviceInfo = mapOf("deviceId" to deviceIdentity(), "deviceName" to android.os.Build.MODEL,
            "osType" to "android", "osVersion" to android.os.Build.VERSION.RELEASE, "appVersion" to runtime.clientVersion())
        val verified = if (target != null && transport == EndpointTransport.TAILCAT) {
            if (register) fail("registration_disabled")
            val contact = firstContact(target)
            try { contact.use(candidate) { ServerClientProtocol(it).login(candidate, name, password, deviceInfo) } }
            finally { contact.close() }
        } else {
            if (register) protocol.register(candidate, name, password, null, nickname = nickname)
            protocol.login(candidate, name, password, deviceInfo)
        }
        currentCoroutineContext().ensureActive(); checkCurrent()
        target?.verified = true
        val connection = target?.found?.native?.bindAuthenticatedAccount(
            AccountScope(ServerIdentity(verified.session.deviceId), verified.session.userId))
        serverInfo = verified.server
        this.nickname = verified.nickname
        this.personalRoot = verified.personalRoot
        connectionCandidates = candidates.filter { it.expectedDeviceId == verified.session.deviceId }
        connectionName = accessName?.trim()?.takeIf { it.isNotEmpty() }
        pending = verified
        activate(verified, connection = connection, canCommit = { attempt == discoveryGeneration && (target == null || firstTarget === target) })
        clearFirstTarget()
        return verified.session.passwordChangeRequired
    }
    private suspend fun savedHttpCandidates(scope: AccountScope): List<ClientEndpoint> =
        runtime.endpoints.list(scope.server).valueOrThrow().map { ClientEndpoint(it.entry.address,
            it.entry.kind == AccessKind.LOCAL_NETWORK, scope.server.deviceId, it.entry.connectionPath, it.entry.transport) }

    suspend fun savedCandidate(scope: AccountScope): ClientEndpoint? =
        runtime.accountSessions.common.find(scope)?.endpoint ?: savedHttpCandidates(scope).firstOrNull()

    private suspend fun savedContact(saved: StoredAccount, checkCurrent: () -> Unit): AndroidFirstContact =
        androidSavedAccountContact(saved, savedHttpCandidates(saved.scope), wire, runtime.networks,
            com.hea.cli.common.logging.Logger("mobile.connection", runtime.logs),
            { runtime.accountSessions.common.tailcatConnection(saved.scope, saved.session.credential, checkCurrent) }, checkCurrent)

    // Translate only at the saved-login boundary. Other clients and session recovery
    // still use identity_mismatch, and no server detail reaches the presentation.
    private suspend fun <T> savedRequest(request: suspend () -> T): T =
        try { request() } catch (error: ClientException) { throw error.savedLoginIssue() }

    suspend fun bootstrapSavedAccount(scope: AccountScope): ClientConnectionSetup = savedRequest {
        clearFirstTarget()
        val attempt = discoveryGeneration
        fun checkCurrent() { if (attempt != discoveryGeneration) fail("session_closed") }
        val saved = runtime.accountSessions.common.find(scope) ?: fail("authentication_required")
        val contact = savedContact(saved, ::checkCurrent)
        try { cloudEndpoint.connect { contact.bootstrap(savedLogin = true) }.also { checkCurrent() } }
        finally { contact.close() }
    }

    suspend fun loginSavedAccount(scope: AccountScope, name: String, password: String): Boolean =
        loginAtKnownServer(scope, name, password, allowAnotherUser = false)

    /** Only an explicit submission on the editable login form may switch identities. */
    suspend fun loginOnSavedServer(scope: AccountScope, name: String, password: String): Boolean =
        loginAtKnownServer(scope, name, password, allowAnotherUser = true)

    private suspend fun loginAtKnownServer(scope: AccountScope, name: String, password: String,
        allowAnotherUser: Boolean): Boolean = savedRequest {
        clearFirstTarget()
        val attempt = discoveryGeneration
        fun checkCurrent() { if (attempt != discoveryGeneration) fail("session_closed") }
        val saved = runtime.accountSessions.common.find(scope) ?: fail("authentication_required")
        val anotherUser = name != saved.session.account.user.userName
        if (anotherUser && !allowAnotherUser) fail("saved_account_mismatch")
        // The contact provides anonymous, device-checked transport only. No saved NAS token
        // accompanies bootstrap, pre-authentication or login, including on native connections.
        val contact = savedContact(saved, ::checkCurrent)
        val deviceInfo = mapOf(
            "deviceId" to deviceIdentity(), "deviceName" to android.os.Build.MODEL, "osType" to "android",
            "osVersion" to android.os.Build.VERSION.RELEASE, "appVersion" to runtime.clientVersion())
        val authenticated = try {
            if (!anotherUser) contact.loginSaved(saved, password, deviceInfo, ::checkCurrent)
            else {
                val setup = contact.bootstrap(savedLogin = true)
                if (setup.step != ClientConnectionStep.LOGIN) fail("connection_not_checked")
                contact.use(setup.candidate) { bound ->
                    authenticateAnotherUser(saved.session.account, setup.candidate, bound, name, password, deviceInfo, ::checkCurrent)
                }
            }
        } finally { contact.close() }
        currentCoroutineContext().ensureActive(); checkCurrent()
        connectionCandidates = savedHttpCandidates(scope)
        connectionName = runtime.registry.servers().valueOrThrow().find { it.identity == scope.server }?.accessName
        checkCurrent()
        serverInfo = authenticated.server; nickname = authenticated.nickname; personalRoot = authenticated.personalRoot
        pending = authenticated
        activate(authenticated, canCommit = { attempt == discoveryGeneration },
            captured = saved.takeUnless { anotherUser }, source = saved)
        clearFirstTarget()
        authenticated.session.passwordChangeRequired
    }
    /** Keep the restricted credential for the existing change-password flow, never ordinary work. */
    suspend fun prepareRequiredPasswordChange(scope: AccountScope, setup: ClientConnectionSetup? = null): Boolean {
        val saved = runtime.sessions.load(scope).valueOrThrow() ?: return false
        if (!saved.permits(System.currentTimeMillis(), passwordOperation = true)) return false
        val secret = saved.credential?.let { runtime.credentials.read(scope, it).valueOrThrow() } ?: return false
        val endpoint = setup?.candidate ?: savedCandidate(scope) ?: return false
        if (endpoint.expectedDeviceId != scope.server.deviceId) fail("identity_mismatch")
        pending = AuthenticatedClient(ClientSession(scope.server.deviceId, scope.userId, saved.account.user.userName,
            endpoint, UUID.randomUUID().toString(), false, passwordChangeRequired = true), secret,
            expiresAt = saved.expiresAtEpochMillis, server = setup?.server)
        pendingAuthorization = AccountAuthorizationLease(runtime.authorization.bind(scope, secret, saved.expiresAtEpochMillis), runtime.authorization)
        return true
    }
    val requiredPasswordGeneration: Long?
        get() = pendingAuthorization?.status?.takeIf { it.state == AuthorizationState.PASSWORD_CHANGE_REQUIRED }?.generation

    suspend fun leavePasswordChange(generation: Long): Pair<AccountScope, ClientSession> {
        val grant = pendingAuthorization?.status ?: fail("authentication_required")
        val target = pending?.session ?: fail("authentication_required")
        if (grant.generation != generation || target.deviceId != grant.scope.server.deviceId ||
            target.userId != grant.scope.userId || !target.passwordChangeRequired) fail("authentication_required")
        try { runtime.leavePasswordChange(grant) }
        catch (_: AuthorizationRequired) { fail("authentication_required") }
        if (pendingAuthorization?.status != grant) fail("session_closed")
        clearLocalSession()
        recoveryState = SessionRecoveryState.NONE
        return grant.scope to target
    }

    suspend fun changePassword(old: String, replacement: String): Boolean {
        val auth = pending ?: fail("unauthenticated")
        val grant = pendingAuthorization ?: fail("unauthenticated")
        suspend fun checkGrant() {
            try { grant.requireAccess(passwordOperation = true) }
            catch (_: AuthorizationRequired) { fail("authentication_required") }
            catch (_: AuthorizationVerificationPending) { fail("network_failed") }
        }
        checkGrant()
        val attempt = discoveryGeneration
        fun checkCurrent() { if (pending !== auth || attempt != discoveryGeneration) fail("session_closed") }
        val saved = runtime.accountSessions.common.find(grant.status.scope) ?: fail("authentication_required")
        if (saved.session.credential == null || runtime.credentials.read(saved.scope, saved.session.credential).valueOrThrow() != auth.token)
            fail("authentication_required")
        val contact = savedContact(saved, ::checkCurrent)
        try {
            val verified = contact.bootstrap()
            contact.use(verified.candidate) { bound ->
                val endpoint = verified.candidate.address + ServerContract.RPC
                try {
                    checkGrant()
                    val c = bound.rpc(endpoint, ServerContract.PRE_AUTH,
                        fields("userName" to auth.session.userName, "purpose" to "changePassword"), auth.token)
                    checkGrant()
                    try {
                        bound.rpc(endpoint, ServerContract.CHANGE_PASSWORD, fields("preAuthId" to c.text("preAuthId"),
                            "oldPasswordProof" to wire.hash(c.text("challenge") + wire.hash(c.text("salt") + old)),
                            "newPasswordVerifier" to wire.hash(c.text("newSalt") + replacement),
                            "smbCredential" to smbCredential(c,replacement,wire.hash(c.text("newSalt")+replacement),wire::hash)), auth.token)
                    } catch (error: ClientException) {
                        if (authorizationFailure(error.code, true, credentialVerification = true) != AuthorizationFailure.VERIFY_SESSION) throw error
                        try {
                            grant.verifySession {
                                try {
                                    grant.requireVerificationAccess()
                                    val response = bound.rpc(endpoint, ServerContract.REFRESH_SESSION, fields(), auth.token)
                                    grant.requireVerificationAccess()
                                    val result = decodeAuthorizationVerification(response, grant.status.scope)
                                    runtime.renewVerifiedGrant(grant.status, result.expiresAt!!)
                                    result
                                } catch (failure: ClientException) {
                                    when (authorizationFailure(failure.code, true)) {
                                        AuthorizationFailure.LOGIN_REQUIRED -> AuthorizationVerification(AuthorizationState.LOGIN_REQUIRED)
                                        AuthorizationFailure.PASSWORD_CHANGE_REQUIRED -> AuthorizationVerification(AuthorizationState.PASSWORD_CHANGE_REQUIRED)
                                        else -> throw failure
                                    }
                                }
                            }
                        } catch (_: AuthorizationRequired) { fail("authentication_required") }
                        catch (_: AuthorizationVerificationPending) { fail("network_failed") }
                        fail("invalid_password")
                    }
                } catch (error: ClientException) {
                    if (authorizationFailure(error.code, true) == AuthorizationFailure.LOGIN_REQUIRED) {
                        grant.reject(); fail("authentication_required")
                    }
                    throw error
                }
            }
        } finally { contact.close() }
        withContext(NonCancellable) { runtime.revokeForPasswordReplacement(grant.status) }
        currentCoroutineContext().ensureActive(); checkCurrent()
        pending = null; pendingAuthorization = null
        return try {
            loginSavedAccount(grant.status.scope, auth.session.userName, replacement)
        } catch (e: CancellationException) { withContext(NonCancellable) { grant.reject() }; throw e }
        catch (_: Exception) { grant.reject(); fail("password_changed_login_required") }
    }
    private suspend fun deviceIdentity(): String {
        // Scope of client device metadata only; never used as the NAS identity.
        return withContext(Dispatchers.IO) { runtime.clientDeviceId }
    }
    private suspend fun activate(auth: AuthenticatedClient, connection: TailcatConnection? = null, canCommit: () -> Boolean = { true },
        captured: StoredAccount? = null, source: StoredAccount? = captured) {
        suspend fun checkCurrent() { currentCoroutineContext().ensureActive(); if (!canCommit()) fail("session_closed") }
        checkCurrent()
        val s = auth.session
        val identity = ServerIdentity(s.deviceId)
        val scope = AccountScope(identity, s.userId)
        val account = AccountRecord(scope, UserIdentity(s.userId, s.userName))
        val previousName = runtime.registry.servers().valueOrThrow().find { it.identity == identity }?.accessName
        val accessName = auth.server?.let { it.resolvedAccessName(connectionName ?: previousName) }
            ?: (connectionName ?: previousName).takeUnless { auth.server?.accessEnabled == false }
        checkCurrent()
        val record = ServerRecord(identity, accessName, auth.server?.displayName?.takeIf { it.isNotBlank() }
            ?: if (s.candidate.transport == EndpointTransport.HTTP) URI(s.candidate.address).host else accessName)
        val endpoints = (listOf(s.candidate) + connectionCandidates).filter { it.transport == EndpointTransport.HTTP }
            .distinctBy { it.address }.mapIndexed { i, candidate ->
            Endpoint(if(connectionName != null) "cloud-$i" else "entry-$i", identity, ServiceEntry(candidate.address,
                if (candidate.lan) AccessKind.LOCAL_NETWORK else AccessKind.PUBLIC_NETWORK, connectionPath = candidate.connectionPath))
        }
        checkCurrent()
        runtime.rememberAndActivate(auth, connection = connection, canCommit = canCommit, captured = captured) {
            if (source != null && runtime.accountSessions.common.find(source.scope)?.sameLogin(source) != true)
                fail("session_changed")
            checkCurrent()
            runtime.registry.saveServer(record).valueOrThrow()
            if (connectionName != null) runtime.endpoints.mergeCloud(identity, endpoints, ::checkCurrent).valueOrThrow()
            else if (source == null) runtime.endpoints.replace(identity, endpoints).valueOrThrow()
            checkCurrent()
        }.valueOrThrow()
        if (s.passwordChangeRequired) {
            pendingAuthorization = AccountAuthorizationLease(requireNotNull(runtime.authorization.states.value[scope]), runtime.authorization)
        } else {
            pending = null; pendingAuthorization = null
            runtime.currentAccount()?.let { owner ->
                owner.lifetime.launch { runtime.acquireP2pConnection(owner) }
            }
        }
    }
    private fun clearLocalSession() {
        personalSetup.clear()
        shareOwner = null
        share = NasConnectionShare()
        cancelConnectionSetup()
        pending = null; pendingAuthorization = null
        connectionCandidates = emptyList()
        connectionName = null
        serverInfo = null
        nickname = null
        personalRoot = null
    }

    suspend fun removeLocally(plan: LocalRemovalPlan, stopPending: Boolean = false): LocalRemovalResult {
        // Invalidate any login waiting to commit before the runtime can release its lock.
        cancelConnectionSetup()
        val current = runtime.currentAccount()?.session?.account?.scope
        val selected = runtime.registry.selected().valueOrThrow()
        val result = runtime.confirmLocalRemoval(plan, stopPending)
        result.forgotten?.let { cloudEndpoint.forget(it.deviceId) }
        if (current in result.disconnected || (current == null && (selected in result.disconnected ||
                pendingAuthorization?.status?.scope in result.disconnected ||
                (result.forgotten != null && serverInfo?.deviceId == result.forgotten.deviceId)))) {
            clearLocalSession()
            recoveryState = SessionRecoveryState.NONE
        } else if (result.forgotten != null || result.removed.isNotEmpty()) {
            connectionCandidates = emptyList()
            connectionName = null
        }
        return result
    }

    suspend fun logout() {
        clearLocalSession()
        val account = runtime.currentAccount()
        if (account == null) {
            runtime.registry.selected().valueOrThrow()?.let { runtime.logout(it).valueOrThrow() }
            return
        }
        try {
            runtime.stopTasks(account.session.account.scope).valueOrThrow()
            withTimeoutOrNull(LOGOUT_REVOKE_TIMEOUT_MS) {
                try { account.serverWire().call("users.logout", JSONObject(), ReplaySafety.NON_REPLAYABLE) }
                catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { com.hea.cli.common.logging.Logger("mobile.session", runtime.logs).warn("session.server_revoke_unconfirmed") }
            }
        }
        finally { withContext(NonCancellable) { runtime.logout(account.session.account.scope).valueOrThrow() } }
    }
    private val accountApi = ServerAccountApi { method, params, replay ->
        try { (runtime.currentAccount() ?: fail("unauthenticated")).queryTransport().call(method, params, replay) }
        catch (error: com.hea.cli.mobile.network.RemoteRpcException) { throw clientRpcFailure(error.code, error.reason) }
    }
    var recoveryState = SessionRecoveryState.NONE
        private set

    /** Restore only the explicitly selected account. Network failure keeps its resources usable. */
    suspend fun restore(retryTemporaryFailures: Boolean = false, localFirst: Boolean = false): Boolean {
        val selected = runtime.currentAccount()?.session?.account?.scope
            ?: runtime.registry.selected().valueOrThrow()
        if (selected == null) { recoveryState = SessionRecoveryState.NONE; return false }
        val stored = runtime.sessions.load(selected).valueOrThrow()
        if (stored?.authorizationState == AuthorizationState.PASSWORD_CHANGE_REQUIRED &&
            stored.permits(System.currentTimeMillis(), passwordOperation = true)) {
            runtime.activate(stored).valueOrThrow()
            if (!prepareRequiredPasswordChange(selected)) fail("authentication_required")
            recoveryState = SessionRecoveryState.PASSWORD_CHANGE_REQUIRED
            return false
        }
        var rejected: ClientException? = null
        var verifying: AndroidAccountResources? = null
        recoveryState = recoverSelectedSession(
            restoreGrant = {
                if (runtime.currentAccount()?.session?.account?.scope?.let { it != selected } == true)
                    throw CancellationException("session_changed")
                if (runtime.currentAccount()?.session?.mode != SessionMode.ONLINE) {
                    val saved = savedAccountAccess(runtime.sessions, selected, System.currentTimeMillis()).valueOrThrow()
                        ?: fail("authentication_required")
                    if (runtime.credentials.read(selected, requireNotNull(saved.credential)).valueOrThrow() == null)
                        fail("authentication_required")
                    if (localFirst) runtime.restoreSelected(saved).valueOrThrow()
                    else runtime.activate(saved).valueOrThrow()
                }
                true
            },
            refresh = {
                val owner = runtime.currentAccount() ?: fail("unauthenticated")
                if (owner.session.account.scope != selected || verifying?.let { it !== owner } == true)
                    throw CancellationException("session_changed")
                verifying = owner
                owner.reachability.verify { refreshContext(owner, boundAccountApi(owner)) }
            },
            classify = { error -> when (error) {
                is AuthRequiredException -> SessionFailure.AUTHENTICATION
                is RemoteRpcException -> sessionFailure(error.code)
                is HttpStatusException -> SessionFailure.TEMPORARY
                is ClientException -> if (error.remoteAccessFailure != null) SessionFailure.TEMPORARY else
                    sessionFailure(error.code).also { if (it == SessionFailure.IDENTITY) rejected = error }
                else -> sessionFailure(null, error is java.io.IOException)
            } },
            invalidateGrant = { runtime.requireAuthentication(selected,
                passwordChange = runtime.authorization.states.value[selected]?.state == AuthorizationState.PASSWORD_CHANGE_REQUIRED &&
                    (runtime.sessions.load(selected).valueOrThrow()?.expiresAtEpochMillis ?: 0) > System.currentTimeMillis()) },
            deferRefreshToMonitor = localFirst,
            retryTemporaryRefresh = retryTemporaryFailures && runtime.networks.current().let { it.localNetworkAvailable || it.internetAvailable },
        )
        if (recoveryState == SessionRecoveryState.IDENTITY_REJECTED) {
            verifying?.let { if (runtime.isCurrentAccount(it)) runtime.stopMismatchedSession(it) }
            throw (rejected ?: ClientException("identity_mismatch")).savedLoginIssue()
        }
        return recoveryState == SessionRecoveryState.VERIFIED || recoveryState == SessionRecoveryState.CACHED
    }
    /** Returning a setup leaves the existing account active until a new login succeeds. */
    suspend fun switchAccount(scope: AccountScope): ClientConnectionSetup? {
        if(runtime.currentAccount()?.session?.let { it.account.scope == scope && it.mode == com.hea.cli.common.session.SessionMode.ONLINE } == true) {
            restore()
            if(recoveryState == SessionRecoveryState.AUTHENTICATION_REQUIRED) fail("authentication_required")
            return null
        }
        val restricted = runtime.sessions.load(scope).valueOrThrow()
        if (restricted?.authorizationState == AuthorizationState.PASSWORD_CHANGE_REQUIRED &&
            restricted.permits(System.currentTimeMillis(), passwordOperation = true)) {
            runtime.activate(restricted).valueOrThrow()
            if (!prepareRequiredPasswordChange(scope)) fail("authentication_required")
            recoveryState = SessionRecoveryState.PASSWORD_CHANGE_REQUIRED
            return null
        }
        val saved = savedAccountAccess(runtime.sessions, scope, System.currentTimeMillis()).valueOrThrow()
        val secret = saved?.credential?.let { runtime.credentials.read(scope, it).valueOrThrow() }
        suspend fun setup(): ClientConnectionSetup = bootstrapSavedAccount(scope)
        if(saved == null || secret == null) return setup()
        val previous = runtime.currentAccount()?.session?.account?.scope?.let { runtime.sessions.load(it).valueOrThrow() }
        val previousInfo = serverInfo; val previousRoot = personalRoot; val previousNickname = nickname
        var switched: AccountSession? = null
        try {
            switched = runtime.activate(saved).valueOrThrow()
            // Selection is local. An unreachable NAS must not undo it or discard its caches.
            serverInfo = null; personalRoot = null; nickname = null
            restore()
            if(recoveryState == SessionRecoveryState.AUTHENTICATION_REQUIRED) fail("authentication_required")
            return null
        } catch(error: Exception) {
            withContext(NonCancellable) {
                // A later selection or removal must win over a failing refresh.
                if (runtime.rollbackSwitch(scope, switched, previous)) {
                    serverInfo = previousInfo; personalRoot = previousRoot; nickname = previousNickname
                }
            }
            if(error is CancellationException) throw error
            if(error is AuthRequiredException || error is RemoteRpcException && error.code == "1001" ||
                error is ClientException && error.code == "authentication_required") return setup()
            throw error
        }
    }
    suspend fun refreshContext() {
        val resources = runtime.currentAccount() ?: fail("unauthenticated")
        savedRequest { refreshContext(resources, boundAccountApi(resources)) }
    }

    private suspend fun refreshContext(resources: AndroidAccountResources, api: ServerAccountApi): JsonObject {
        val scope = resources.session.account.scope
        val refreshed = try { api.verifiedSession(scope) }
        catch (error: ClientException) {
            if (runtime.currentAccount() !== resources) throw CancellationException("session_changed")
            if (error.code == "identity_mismatch" && error.remoteAccessFailure == null)
                runtime.stopMismatchedSession(resources)
            if (error.code == "password_change_required") runtime.requireAuthentication(scope, passwordChange = true)
            throw error
        }
        val context = refreshed.obj("context")
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        if (runtime.currentAccount() !== resources) throw CancellationException("session_changed")
        runtime.renewSession(resources.session, refreshed.obj("session").number("expiresAt")).valueOrThrow()
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        if (runtime.currentAccount() !== resources) throw CancellationException("session_changed")
        serverInfo = decodeClientServerInfo(context.obj("server"))
        personalRoot = (context["personalRoot"] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() }?.content
        nickname = context.obj("user").text("nickname").takeIf { it.isNotEmpty() }
        return context
    }
    private fun boundAccountApi(owner: AndroidAccountResources): ServerAccountApi {
        suspend fun checkOwner() {
            currentCoroutineContext().ensureActive()
            if (runtime.currentAccount() !== owner) throw CancellationException("session_changed")
            owner.checkOpen()
        }
        val transport = owner.queryTransport(QueryReadPolicy.REFRESH, beforeDispatch = ::checkOwner)
        return ServerAccountApi { method, params, replay ->
            checkOwner()
            try { transport.call(method, params, replay).also { checkOwner() } }
            catch (error: RemoteRpcException) {
                checkOwner()
                if (error.canReselectPersonalSpace) throw PersonalSpaceWriteRefused()
                throw clientRpcFailure(error.code, error.reason)
            }
        }
    }
    fun pendingSetup(session: AccountSession): PersonalSetupStatus? =
        personalSetup.status(session.account.scope, session.generation)

    suspend fun personalSpaceSuggestion(expectedSession: AccountSession): PersonalSpaceSuggestion {
        val owner = runtime.currentAccount() ?: fail("unauthenticated")
        fun current() = expectedSession.mode == SessionMode.ONLINE && owner.session == expectedSession &&
            personalRoot == null && pendingSetup(expectedSession) == null
        if (!current()) return PersonalSpaceSuggestion.Unknown
        val suggestion = boundAccountApi(owner).personalSpaceSuggestion()
        return if (current()) suggestion else PersonalSpaceSuggestion.Unknown
    }

    suspend fun initialize(parent: String, directoryName: String, nickname: String?,
                           existing: Boolean = false, expectedSession: AccountSession? = null, refreshOnly: Boolean = false) {
        val owner = runtime.currentAccount() ?: fail("unauthenticated")
        val session = owner.session
        if (expectedSession != null && session != expectedSession) throw CancellationException("session_changed")
        if (session.mode != SessionMode.ONLINE) fail("unauthenticated")
        val target = if (existing) PersonalSetupTarget.Existing(parent) else PersonalSetupTarget.Create(parent, directoryName)
        val api = boundAccountApi(owner)
        if (personalRoot != null) return
        personalSetup.complete(session.account.scope, session.generation, api, target,
            nickname?.takeUnless { it.trim() == this.nickname }, refreshOnly) {
            refreshContext(owner, api)
        }
    }
    suspend fun browseDirectories(path: String?, offset: Int = 0, expectedSession: AccountSession? = null): ClientHostDirectories {
        val owner = runtime.currentAccount() ?: fail("unauthenticated")
        if (expectedSession != null && owner.session != expectedSession) throw CancellationException("session_changed")
        return boundAccountApi(owner).browseDirectories(path, offset)
    }
    suspend fun spaces() = accountApi.spaces()
    suspend fun storageDevices() = accountApi.storageDevices()
    suspend fun favorite(path: String, selected: Boolean) = accountApi.favorite(path, selected)
    private suspend fun queryApi(refresh: Boolean = false): ServerAccountApi = ServerAccountApi((runtime.currentAccount() ?: fail("unauthenticated")).queryTransport(
        if(refresh) QueryReadPolicy.REFRESH else QueryReadPolicy.CACHE_FIRST))
    fun cachedTimeline(session: AccountSession, albumId: String?, filter: Int, zone: String, revision: Long): AlbumTimeline? =
        runtime.cachedWall(session, AlbumTimelineCache.Key(albumId, ClientMediaFilter.entries[filter], zone, revision.toString()))

    suspend fun openAlbumYears(session: AccountSession, albumId: String?, filter: Int, zone: String,
                               revision: Long, online: Boolean): AlbumYearSelection? {
        val owner = runtime.currentAccount()?.takeIf { it.session == session } ?: fail("session_closed")
        val key = AlbumTimelineCache.Key(albumId, ClientMediaFilter.entries[filter], zone, revision.toString())
        val clock = java.time.ZoneId.of(zone)
        val wire = if (online) sessionTransport(session) else null
        return owner.photoWall.openYears(key, wire) { stamp ->
            java.time.Instant.ofEpochMilli(stamp).atZone(clock).toLocalDate().toString()
        }
    }

    suspend fun refreshTimeline(session: AccountSession, albumId: String?, filter: Int, zone: String, revision: Long,
                                visible: IntRange): AlbumTimeline {
        val owner = runtime.currentAccount()?.takeIf { it.session == session } ?: fail("session_closed")
        val key = AlbumTimelineCache.Key(albumId, ClientMediaFilter.entries[filter], zone, revision.toString())
        return owner.photoWall.refresh(key, (revision + 1).toString(), visible, sessionTransport(session))
    }

    suspend fun timeline(session: AccountSession, albumId: String?, filter: Int, zone: String, revision: Long): AlbumTimeline {
        val owner = runtime.currentAccount()?.takeIf { it.session == session } ?: fail("session_closed")
        val key = AlbumTimelineCache.Key(albumId, ClientMediaFilter.entries[filter], zone, revision.toString())
        return owner.photoWall.obtain(key, sessionTransport(session))
    }

    suspend fun albums(page: Int, refresh: Boolean = false) = queryApi(refresh).albums(page)
    suspend fun media(albumId: String?, page: Int, favoritesOnly: Boolean = false, refresh: Boolean = false): ClientNodes {
        val resources = runtime.currentAccount() ?: fail("unauthenticated")
        val api = ServerAccountApi(resources.queryTransport(if(refresh) QueryReadPolicy.REFRESH else QueryReadPolicy.CACHE_FIRST))
        val result = api.media(albumId, page, favoritesOnly)
        resources.checkOpen()
        resources.localFiles.saveNodes(result.items, System.currentTimeMillis())
        return result
    }
    suspend fun searchNames(term: String, directory: String?, albumId: String?) = accountApi.searchNames(term, directory, albumId)
    suspend fun documents(directory: String, page: Int,
                          options: com.hea.cli.fs.FsListOptions = com.hea.cli.fs.FsListOptions(page = page, pageSize = 100)) =
        accountApi.documents(directory, page, options = options)
    /** Capture one account wire for a multi-step UI operation; never switch scope between awaits. */
    suspend fun fileOperations(): ServerAccountApi = queryApi()
    /** Mandatory expected session prevents a stale page from activating the newly selected NAS. */
    suspend fun licensing(expectedSession: AccountSession): ServerLicensingApi =
        ServerLicensingApi(expectedSession.account.scope.server.deviceId, sessionTransport(expectedSession), localDiscovery || runtime.cloudPlatform.usesLocalNasDiscovery())

    suspend fun licenseController(expectedSession: AccountSession): ServerLicenseController {
        val wire = sessionTransport(expectedSession)
        val role = ServerAccountApi(wire).currentRole()
        return ServerLicenseController(ServerLicensingApi(expectedSession.account.scope.server.deviceId, wire, localDiscovery || runtime.cloudPlatform.usesLocalNasDiscovery()),
            role == ClientAccountRole.ADMIN, { java.util.UUID.randomUUID().toString() })
    }

    suspend fun miniPreflight(id:String,appCloud:String): NasUpdateCheck? {
        val owner = runtime.currentAccount() ?: fail("unauthenticated")
        if (!owner.miniNasAvailable()) return null
        val directory=miniUpdates(appCloud) ?: return null
        val entry=try {directory.detail(id)} catch(e:java.io.IOException) {return null}
            catch(e:ClientException) {if(e.miniCandidateUnavailable()) return null else throw e}
        if (runtime.currentAccount() !== owner) fail("session_closed")
        if (!owner.miniNasAvailable()) return null
        return ServerUpdatesApi(owner.session.account.scope.server.deviceId,sessionTransport(owner.session)).checkMiniApp(entry.releaseId)
    }
    suspend fun miniBackend(expected:AccountSession,app:com.hea.cli.mobile.miniapp.InstalledMiniApp,
        allowDownloadStatus: Boolean = false): Boolean {
        return ServerUpdatesApi(expected.account.scope.server.deviceId) { method, params, replay ->
            sessionTransport(expected).call(method, params, replay)
        }.requireMiniBackend(app, allowDownloadStatus && localDiscovery)
    }
    suspend fun updateController(expectedSession: AccountSession): ServerUpdateController {
        val wire=sessionTransport(expectedSession)
        val account=ServerAccountApi(wire)
        return ServerUpdateController(ServerUpdatesApi(expectedSession.account.scope.server.deviceId,wire),
            account.currentRole()==ClientAccountRole.ADMIN, {
                decodeClientServerInfo(account.verifiedSession(expectedSession.account.scope).obj("context").obj("server")).serverVersion
            })
    }

    private suspend fun sessionTransport(expectedSession: AccountSession): ServerAccountTransport {
        val owner = runtime.currentAccount() ?: fail("unauthenticated")
        suspend fun checkOwner() {
            currentCoroutineContext().ensureActive()
            if (owner.session != expectedSession || runtime.currentAccount() !== owner) fail("session_closed")
            if (owner.session.mode != SessionMode.ONLINE) fail("online_required")
            owner.checkOpen()
        }
        checkOwner()
        val wire = owner.serverWire()
        return licenseSessionTransport(::checkOwner, ServerAccountTransport { method, params, replay ->
            val result = try {
                wire.call(method, org.json.JSONObject(params.toString()), replay, beforeDispatch = ::checkOwner)
            } catch (error: RemoteRpcException) {
                if (!method.startsWith("licensing.")) throw error
                throw clientRpcFailure(error.code, error.reason)
            }
            Json.parseToJsonElement(result.toString()) as? JsonObject ?: fail("invalid_response")
        })
    }
    suspend fun feedback(platform: FeedbackPlatform, appCloud: String): ClientFeedbackController {
        val selected = runtime.currentAccount()
        val expected = selected?.session
        val target = cloudEndpoint.capture(appCloud)
        suspend fun check() {
            target.checkCurrent()
            if (!runtime.businessNetworkAllowed()) fail("consent_required")
            if (runtime.currentAccount() !== selected) fail("session_closed")
        }
        val nas = if (expected?.mode == SessionMode.ONLINE) ServerFeedbackApi(
            expected.account.scope.server.deviceId, sessionTransport(expected), target.serverCloudConfigured) else null
        return ClientFeedbackController(platform, target.address, nas,
            expected?.account?.scope?.let { it.server.deviceId + ":" + it.userId }.orEmpty(), ::check)
    }
    suspend fun trash(spaceId: String, page: Int) = accountApi.trash(spaceId, page)
    suspend fun restoreTrash(id: String) = accountApi.restoreTrash(id)
    suspend fun trashDeletionSnapshot(spaceId: String) = accountApi.trashDeletionSnapshot(spaceId)
    suspend fun deleteTrash(entry: ClientTrashEntry) = accountApi.deleteTrash(entry)
    suspend fun albumDirectory(id: String) = accountApi.albumDirectory(id)
    suspend fun setAlbumVisibility(id: String, show: Boolean) = accountApi.setAlbumVisibility(id, show)
    suspend fun renameAlbum(id: String, name: String) = accountApi.renameAlbum(id, name)
    suspend fun removeAlbum(id: String) = accountApi.removeAlbum(id)
    suspend fun createAlbum(name: String) = accountApi.createAlbum(name)
    suspend fun rename(path: String, name: String) = accountApi.rename(path, name)
    suspend fun mkdir(path: String) = accountApi.mkdir(path)
    suspend fun createDirectory(parent: String, name: String, expectedSession: AccountSession? = null): FsNode {
        val resources = runtime.currentAccount() ?: fail("unauthenticated")
        if (expectedSession != null && resources.session != expectedSession) fail("session_closed")
        return try {
            ServerAccountApi(resources.queryTransport()).createDestination(parent, name)
        } catch (error: RemoteRpcException) {
            resources.checkOpen()
            throw clientRpcFailure(error.code, error.reason)
        }
    }
    private suspend fun accountWire() = (runtime.currentAccount() ?: fail("unauthenticated")).serverWire()

    companion object {
        private fun isLocalHost(value: String): Boolean {
            val host = value.trim('[', ']').lowercase()
            if (host == "localhost" || host.endsWith(".local") || host == "::1") return true
            if (':' in host) return host.startsWith("fc") || host.startsWith("fd") || host.startsWith("fe80:")
            val parts = host.split('.')
            if (parts.size != 4) return false
            val octets = parts.map { it.toIntOrNull() ?: return false }
            if (octets.any { it !in 0..255 }) return false
            return octets[0] in setOf(10, 127) || octets[0] == 192 && octets[1] == 168 ||
                octets[0] == 172 && octets[1] in 16..31 || octets[0] == 169 && octets[1] == 254
        }
        fun validateOrigin(address: String): String {
            val uri = URI(address.trim())
            val host = uri.host?.lowercase() ?: fail("invalid_address")
            val local = isLocalHost(host)
            if (uri.rawUserInfo != null || uri.rawQuery != null || uri.fragment != null || uri.path !in listOf("", "/") ||
                (uri.scheme != "https" && !(uri.scheme == "http" && local))) fail("invalid_address")
            return "${uri.scheme}://${uri.rawAuthority}"
        }
    }
}

fun <T> Outcome<T>.valueOrThrow(): T = when (this) {
    is Outcome.Success -> value
    is Outcome.Failure -> throw ClientException(reason.entitlementCode() ?: reason.toString())
}
