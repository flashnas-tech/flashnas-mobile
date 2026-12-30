package com.hea.cli.mobile.app

import android.content.Context
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import com.hea.cli.mobile.client.*
import com.hea.cli.common.logging.AndroidDiagnosticLogs
import com.hea.cli.common.logging.Logger
import com.hea.cli.common.logging.businessOutcome
import com.hea.cli.common.logging.BusinessDiagnostics
import com.hea.cli.common.routing.RouteStatus
import com.hea.cli.common.routing.ReplaySafety
import com.hea.cli.common.scope.*
import com.hea.cli.common.session.*
import com.hea.cli.mobile.media.AndroidPlayback
import com.hea.cli.mobile.miniapp.AccessWire
import com.hea.cli.mobile.miniapp.RemovalSyncLink
import com.hea.cli.mobile.miniapp.disconnectRemovalLinks
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import com.hea.cli.mobile.miniapp.AndroidSharedSync
import com.hea.cli.mobile.miniapp.AndroidSyncNative
import com.hea.cli.mobile.miniapp.SyncCoordinator
import com.hea.cli.mobile.miniapp.SyncParticipant
import com.hea.cli.mobile.miniapp.runAndroidSyncWindow
import com.hea.cli.mobile.interaction.AndroidActivityGateway
import com.hea.cli.mobile.backup.*
import com.hea.cli.common.storage.*
import com.hea.cli.mobile.network.*
import com.hea.cli.mobile.storage.*
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID

/** Composition root. Constructing it performs no permission request, scan, discovery or network call. */
class AndroidClientRuntime(context: Context, private val legalRequirements: List<LegalRequirement>? = null, private val legalConfiguration: AndroidLegalConfiguration? = null) : SessionLifecycle, AndroidTaskHost, AndroidBackupHost {
    private val context = context.applicationContext
    internal val distributionIO by lazy { com.hea.cli.mobile.client.AndroidDistribution(context, this) }
    val cloudPlatform by lazy { com.hea.cli.mobile.client.AndroidFeedbackPlatform(context, this) }
    val clientDeviceId: String by lazy { AndroidClientIdentity.get(this.context) }
    val logs = AndroidDiagnosticLogs(this.context)
    val storage = AndroidPlatformStorage(this.context)
    val caches = AndroidCacheManager(storage)
    val appStore = AndroidAppStore(this.context)
    val consent = DefaultConsentGate(appStore)
    val legalNetwork = LegalNetworkPolicy()
    val legalPolicy: LegalPolicy? by lazy {
        legalConfiguration?.let { config ->
            val documents = kotlinx.serialization.json.Json.decodeFromString(MapSerializer(String.serializer(), LegalTexts.serializer()),
                context.assets.open("legal-documents.json").bufferedReader().use { it.readText() })
            LegalPolicy(appStore, AndroidLegalDocuments(this.context, Logger("mobile.legal", logs), config.timeoutMs),
                LegalPublication(config.productId, "mobile-client", config.version, documents),
                config.manifestUrl, config.timeoutMs, legalNetwork, Logger("mobile.legal", logs))
        }
    }
    suspend fun businessNetworkAllowed(): Boolean {
        val policy = legalPolicy?.start()
        val requirements = legalRequirements ?: if (policy == null) return true else policy.requirements
        val state = (appStore.load() as? Outcome.Success)?.value ?: return false
        return policy?.isAccepted(state.consent) ?: state.consent.evaluate(requirements).accepted
    }
    private suspend fun requireBusinessNetwork() {
        if (!businessNetworkAllowed()) throw java.io.IOException("consent_required")
    }
    val locale = AndroidAppLocale(this.context, appStore)
    val taskRoutes = AndroidTaskRoutes()
    private val lifetime = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val planningExecutions = MutableStateFlow<Map<String, AccountScope>>(emptyMap())
    val backupPlanning = planningExecutions.asStateFlow()

    val diagnostics = com.hea.cli.mobile.interaction.AndroidDiagnostics(this.context, checkScope = { currentAccount()?.session?.account?.scope == it })
    val credentials = AndroidCredentials(this.context, storage)
    val accountSessions = AndroidAccountSessions(this.context, credentials)
    val registry = accountSessions.registry
    val sessions = accountSessions.sessions
    fun clientVersion(): String = context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: error("app_version_unavailable")
    suspend fun saveCredential(scope: AccountScope, secret: String): Outcome<CredentialRef> = credentials.save(scope, secret)
    val endpoints = AndroidEndpointCatalog(this.context)
    val discovery = AndroidServiceDiscovery(this.context, Logger("mobile.discovery", logs), ::requireBusinessNetwork)
    val networks = AndroidNetworkMonitor(this.context, Logger("mobile.network", logs), ::requireBusinessNetwork)
    private val uploads = kotlinx.coroutines.flow.MutableSharedFlow<TaskRecord>(extraBufferCapacity = 16)
    val completedUploads: kotlinx.coroutines.flow.SharedFlow<TaskRecord> get() = uploads
    @Volatile private var foreground = false
    private var backupTimer: Job? = null
    private var discoveryController: AndroidDiscoveryController? = null
    @Synchronized fun configureDiscovery(config: com.hea.cli.common.routing.DiscoveryConfig, probe: () -> com.hea.cli.common.routing.EndpointIdentityProbe, summaryProbe: () -> com.hea.cli.mobile.client.ServerSummaryProbe? = { null }): AndroidDiscoveryController {
        // Runtime owns the browser; pages subscribe without stopping session recovery.
        discoveryController?.let { return it }
        return AndroidDiscoveryController(config.serviceType, discovery, networks, probe(), Logger("mobile.discovery", logs), onVerified = { found ->
            val registered = registry.servers()
            if (registered is Outcome.Success && registered.value.any { it.identity == found.server }) endpoints.mergeDiscovered(found.endpoint) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                check(foreground && networks.current().generation == found.networkGeneration) { "network_changed" }
                check(businessNetworkAllowed()) { "consent_required" }
                check(registry.servers().valueOrThrow().any { it.identity == found.server }) { "server_removed" }
            }.also { if(executableAccount()?.session?.account?.scope?.server == found.server) lifetime.launch { triggerBackup(BackupTrigger.SYSTEM_BACKGROUND) } }
        }, summaryProbe = summaryProbe()).also { discoveryController = it; it.foreground(foreground) }
    }
    private fun executableAccount(): AndroidAccountResources? = active?.takeIf {
        val scope = it.session.account.scope
        it.session.mode == SessionMode.ONLINE && !it.awaitingVerification && scope !in stoppedScopes &&
            authorization.states.value[scope]?.state == AuthorizationState.ALLOWED
    }
    @Synchronized fun foreground(active: Boolean) {
        foreground = active; discoveryController?.foreground(active)
        if(active) executableAccount()?.resumeSync()
        backupTimer?.cancel()
        if(active) backupTimer = lifetime.launch {
            while (isActive) {
                delay(60_000)
                val account = executableAccount() ?: continue
                account.resumeSync()
                triggerBackup(BackupTrigger.APP_FOREGROUND)
            }
        }
        if (active && executableAccount() != null) lifetime.launch { triggerBackup(BackupTrigger.APP_FOREGROUND) }
        if (!active) {
            val account = this.active
            lifetime.launch { account?.recorder?.cancel() }
        }
    }
    private val accounts = AndroidAccountStorageManager(storage, caches)
    private val backupScheduling by lazy { AndroidBackupScheduling(this.context, Logger("mobile.backup.schedule", logs)) }
    private val scheduler by lazy { AndroidTaskScheduler(this.context) }
    private val mutex = Mutex()
    private val backupControlMutex = Mutex()
    @Volatile private var active: AndroidAccountResources? = null
    private data class Execution(val scope: AccountScope, val job: Job, val resources: AndroidAccountResources, val planning: Boolean = false, val task: TaskRef? = null)
    private val executions = java.util.concurrent.ConcurrentHashMap<String, Execution>()
    private val stoppedScopes = java.util.concurrent.ConcurrentHashMap.newKeySet<AccountScope>()
    // Switching selection stops normal tasks but does not revoke a shared member.
    private val revokedSyncScopes = java.util.concurrent.ConcurrentHashMap.newKeySet<AccountScope>()
    @Volatile private var sharedWindow: SyncCoordinator? = null
    // An inactive account may still own the engine used by the foreground member.
    private val removingSyncScopes = java.util.concurrent.ConcurrentHashMap.newKeySet<AccountScope>()
    internal fun removingSyncMember(scope: AccountScope) = scope in removingSyncScopes
    private suspend fun revokeSyncMember(scope: AccountScope) {
        revokedSyncScopes.add(scope)
        invalidateSyncMember(scope)
    }
    private suspend fun invalidateSyncMember(scope: AccountScope) {
        val owners = listOfNotNull(active?.syncCoordinator, sharedWindow) +
            executions.values.filter { it.task == null && !it.planning }.map { it.resources.syncCoordinator }
        for (owner in owners.distinct()) {
            try { owner.invalidateMember(scope) }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { owner.suspendEngine() }
        }
    }
    val authorization = AccountAuthorization(System::currentTimeMillis)
    private val authenticationRequiredMutable = MutableStateFlow<AuthorizationStatus?>(null)
    val authenticationRequired = authenticationRequiredMutable.asStateFlow()

    private val taskNotices by lazy {
        AndroidTaskNotifications(context, Logger("mobile.notifications", logs), localizedContext = locale::context)
    }

    // Called on the main thread too. Never take the lifecycle mutex from a notification callback.
    internal fun ownsNotificationGrant(status: AuthorizationStatus): Boolean {
        val scope = status.scope
        return status.state == AuthorizationState.ALLOWED && authorization.states.value[scope] == status &&
            scope !in stoppedScopes && active?.let {
                it.session.account.scope != scope || it.awaitingVerification || it.session.mode != SessionMode.ONLINE
            } != true
    }

    private suspend fun withdrawTaskWindows(scope: AccountScope) {
        taskNotices.releaseAccount(scope)
        if (active?.session?.account?.scope == scope) {
            context.stopService(android.content.Intent(context, com.hea.cli.mobile.miniapp.AndroidSyncService::class.java))
        }
    }

    private suspend fun stopForAuthentication(status: AuthorizationStatus) = mutex.withLock {
        if (authorization.states.value[status.scope] != status) return@withLock
        val scope = status.scope
        stoppedScopes.add(scope)
        active?.takeIf { it.session.account.scope == scope }?.let {
            it.photoWall.clear()
            it.thumbnailCache.invalidate()
        }
        withdrawTaskWindows(scope)
        val selected = (registry.selected() as? Outcome.Success)?.value == scope
        if (active?.session?.account?.scope == scope || selected) authenticationRequiredMutable.value = status
        revokeSyncMember(scope)
        // Persist the grant restriction before cancellation, keeping its actual expiry.
        val saved = (sessions.load(scope) as? Outcome.Success)?.value
        if (saved != null) {
            val persisted = if (status.state == AuthorizationState.PASSWORD_CHANGE_REQUIRED)
                saved.credential?.let { accountSessions.restrictGrant(scope, it) } ?: Outcome.Success(Unit)
            else saved.credential?.let { accountSessions.invalidateGrant(scope, it) } ?: Outcome.Success(Unit)
            if (persisted is Outcome.Failure) {
                Logger("mobile.session", logs).error("session.authentication_persist_failed")
                // A revoked grant must not become usable after restart if metadata cannot be saved.
                if (credentials.remove(scope) is Outcome.Failure) Logger("mobile.session", logs).error("session.authentication_revoke_failed")
            }
        }
        val foreground = active?.takeIf { it.session.account.scope == scope }
        foreground?.lifetime?.cancel(); foreground?.cancelRequests()
        val running = executions.values.filter { it.scope == scope }
        running.forEach { it.job.cancel(CancellationException("authentication_required")); it.resources.interruptRequests() }
        running.map { it.job }.distinct().joinAll()
        scheduler.cancelAccount(scope)
        val resources = foreground ?: saved?.let { value ->
            (open(AccountSession(value.account, UUID.randomUUID().toString(), SessionMode.OFFLINE)) as? Outcome.Success)?.value
        }
        if (resources != null) {
            val result = waitForSessionAuthentication(resources.tasks)
            if (result is Outcome.Failure) Logger("mobile.session", logs).error("session.authentication_tasks_failed")
            val waiting = resources.tasks.list(PageRequest(perPage = 1), setOf(TaskState.WAITING_AUTHENTICATION))
            val needsLogin = selected && (waiting as? Outcome.Success)?.value?.items?.isNotEmpty() == true &&
                authorization.states.value[scope] == status
            taskNotices.releaseAccount(scope, needsLogin)
            resources.close()
            if (active === resources) active = null
        }
        // Selection, scan switch, cache, sources and checkpoints are deliberately retained.
    }
    private suspend fun executionAllowed(scope: AccountScope): Boolean {
        if (active?.let { it.session.account.scope == scope && (it.awaitingVerification || it.session.mode != SessionMode.ONLINE) } == true) return false
        if (authorization.states.value[scope]?.state?.let { it != AuthorizationState.ALLOWED } == true) return false
        if (!businessNetworkAllowed() || scope in stoppedScopes) return false
        if ((registry.selected() as? Outcome.Success)?.value != scope) return false
        val saved = (sessions.load(scope) as? Outcome.Success)?.value ?: return false
        return saved.permits(System.currentTimeMillis())
    }
    // Wire implementations are installed by the brand/application composition, not platform business classes.
    var routes: RouteStatus? = null
    var backupRemoteProbe: ((AndroidAccountResources) -> BackupRemoteProbe)? = null
    var taskExecutor: ((AndroidAccountResources) -> TaskExecutor)? = null
    fun activePlayback(): AndroidPlayback? = active?.activePlayback()
    internal fun isCurrentAccount(resources: AndroidAccountResources): Boolean = active === resources
    fun cachedThumbnail(session: com.hea.cli.common.session.AccountSession, node: com.hea.cli.fs.FsNode, tiny: Boolean): android.graphics.Bitmap? {
        val owner = active?.takeIf { it.session == session } ?: return null
        return owner.thumbnailCache.peek(node, tiny)?.takeIf { active === owner }
    }
    fun cachedYearEdge(session: com.hea.cli.common.session.AccountSession, wall: com.hea.cli.mobile.client.AlbumTimeline,
                       first: Int, count: Int, current: () -> Boolean): com.hea.cli.mobile.media.YearTilePreview? {
        val owner = executableAccount()?.takeIf { it.session == session } ?: return null
        val grant = authorization.states.value[session.account.scope] ?: return null
        return owner.thumbnailCache.peekEdge(wall, first, count) {
            executableAccount() === owner && authorization.states.value[session.account.scope] == grant && current()
        }
    }
    internal fun cachedWall(session: com.hea.cli.common.session.AccountSession, key: com.hea.cli.mobile.client.AlbumTimelineCache.Key): com.hea.cli.mobile.client.AlbumTimeline? {
        val owner = active?.takeIf { it.session == session } ?: return null
        return owner.photoWall.peek(key)?.takeIf { active === owner }
    }
    fun trimThumbnails(dropAll: Boolean) {
        // The bounded membership windows let the next frame rehydrate pixels without re-querying.
        active?.thumbnailCache?.trim(dropAll)
    }
    fun invalidateThumbnails(session: com.hea.cli.common.session.AccountSession?) {
        active?.takeIf { it.session == session }?.let { it.photoWall.clear(); it.thumbnailCache.invalidate() }
    }
    suspend fun currentAccount(): AndroidAccountResources? = mutex.withLock { active }
    /** Hold the session transition lock through the tiny atomic preference transaction. */
    suspend fun miniAppOrder(expected: String, edited: List<String>? = null, available: List<String> = com.hea.cli.mobile.miniapp.MiniAppOrder.defaults): List<String> = mutex.withLock {
        val owner = active ?: error("session_closed")
        check(owner.session.generation == expected) { "session_closed" }
        val scope = owner.session.account.scope
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val file = java.io.File(storage.accountRoot(scope), "mini-app-order.json")
            val saved = com.hea.cli.mobile.miniapp.MiniAppOrder.decode(
                com.hea.cli.mobile.storage.openAtomicReadOrNull(file)?.use { input ->
                    if (input.channel.size() > 65536) "" else input.readBytes().toString(Charsets.UTF_8)
                }, scope)
            val order = edited?.let { com.hea.cli.mobile.miniapp.MiniAppOrder.merge(saved, it, available) } ?: saved
            if (edited != null) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                check(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs()) { "storage_unavailable" }
                com.hea.cli.mobile.storage.atomicWrite(file, com.hea.cli.mobile.miniapp.MiniAppOrder.encode(order, scope).toByteArray())
            }
            com.hea.cli.mobile.miniapp.MiniAppOrder.visible(order, available)
        }
    }

    /** Called under mutex, only when there is no eligible selected runtime. No task queues,
     * session selection, mutation wire or UI is opened for a background group. */
    private suspend fun sharedOnlyWindow(): SyncCoordinator? {
        if (active != null || !businessNetworkAllowed()) return null
        val selected = (registry.selected() as? Outcome.Success)?.value
        if (selected != null && executionAllowed(selected)) return null
        val member = AndroidSharedSync.windowMember(context, this) ?: return null
        val locations = (storage.locate(member) as? Outcome.Success)?.value ?: return null
        lateinit var window: SyncCoordinator
        val validate: suspend () -> Unit = {
            check(sharedWindow === window && active == null) { "session_closed" }
            requireBusinessNetwork()
        }
        val native = AndroidSyncNative(context, locations, Logger("mobile.sync",logs), { error("capability_denied") }, validate)
        window = SyncCoordinator(AccessWire { _, _, _ -> error("capability_denied") },
            AndroidSharedSync(context, native, this, validate), validate)
        sharedWindow = window
        return window
    }
    private suspend fun closeSharedWindow() {
        val current = sharedWindow ?: return
        sharedWindow = null
        current.suspendEngine()
    }
    internal suspend fun runSyncWindow(scope:AccountScope):Boolean {
        active?.takeIf { it.session.account.scope == scope && ownsForegroundSync(it) }?.let {
            it.resumeSync()
            return true
        }
        val gate=com.hea.cli.mobile.miniapp.AndroidSyncWindows.window
        if(!gate.tryLock())return true
        var resources:AndroidAccountResources?=null
        var groupOnly:SyncCoordinator?=null
        var owned=false
        val executionId=UUID.randomUUID().toString()
        try {
            resources=mutex.withLock {
                if(!executionAllowed(scope)) {
                    groupOnly=sharedOnlyWindow()
                    return@withLock null
                }
                active?.takeIf{it.session.account.scope==scope}?.let{return@withLock it}
                val saved=(sessions.load(scope) as? Outcome.Success)?.value ?: return@withLock null
                val opened=(open(AccountSession(saved.account,UUID.randomUUID().toString(),SessionMode.ONLINE)) as? Outcome.Success)?.value ?: return@withLock null
                owned=true
                executions[executionId]=Execution(scope,currentCoroutineContext().job,opened)
                opened
            }
            groupOnly?.let { window ->
                repeat(4) {
                    if(sharedWindow !== window || !window.refreshSharedOnly()) return true
                    repeat(5) {
                        delay(3_000)
                        if(sharedWindow !== window) return true
                    }
                }
                return true
            }
            val account=resources ?: return true
            val reason = account.syncCoordinator.runAndroidSyncWindow(
                scheduled = true,
                isCurrent = { if (owned) executions[executionId]?.resources === account else active === account },
            )
            Logger("mobile.sync",logs).info("sync.window_closed", mapOf("reason" to reason, "phase" to "scheduled"))
            return true
        } catch(cancel:CancellationException){throw cancel}
          catch(error:Exception){Logger("mobile.sync",logs).warn("sync.background_failed",mapOf("type" to error.javaClass.simpleName));return false}
        finally {
            withContext(NonCancellable){
                val foregroundOwner = resources?.takeIf { !owned && ownsForegroundSync(it) }
                try {
                    groupOnly?.let { window ->
                        window.suspendEngine()
                        if(sharedWindow === window) sharedWindow = null
                    }
                    if(foregroundOwner == null) resources?.syncCoordinator?.suspendEngine()
                    if(owned)resources?.close()
                }
                finally {
                    executions.remove(executionId);gate.unlock()
                    // The service can acquire the window only after this worker releases it.
                    foregroundOwner?.resumeSync()
                }
            }
        }
    }
    internal fun currentSyncSession(): AccountSession? = executableAccount()?.session
    internal fun ownsSyncParticipant(actor: SyncParticipant): Boolean {
        val grant = actor.grant
        // Changing the selected account stops ordinary transfers, not an authorized shared member.
        return grant.scope !in revokedSyncScopes && grant.state == AuthorizationState.ALLOWED &&
            authorization.states.value[grant.scope] == grant
    }
    // Read only in the window's teardown. Do not load persisted credentials from a closing session.
    internal fun syncWindowInterruption(session: AccountSession): String? = when {
        active?.session != session -> "session_changed"
        authorization.states.value[session.account.scope]?.state != AuthorizationState.ALLOWED -> "authorization_inactive"
        currentSyncSession() != session -> "session_inactive"
        else -> null
    }
    internal fun ownsForegroundSync(account: AndroidAccountResources): Boolean = foreground && executableAccount() === account
    /** Foreground shells attach their Activity only while it is alive. */
    suspend fun attachActivity(gateway: AndroidActivityGateway): Outcome<Unit> = mutex.withLock {
        val account = active ?: return@withLock Outcome.Failure(ProtocolFailure.Unauthenticated)
        account.attachActivity(gateway)
        Outcome.Success(Unit)
    }
    suspend fun detachActivity(gateway: AndroidActivityGateway): Outcome<Unit> = mutex.withLock {
        active?.detachActivity(gateway)
        Outcome.Success(Unit)
    }
    /** Read-only member channel. Never opens the other account's task queues, caches or UI. */
    internal suspend fun syncMember(scope: AccountScope): com.hea.cli.mobile.miniapp.SyncMemberChannel {
        requireBusinessNetwork()
        check(scope !in revokedSyncScopes) { "authentication_required" }
        val stored = requireNotNull(accountSessions.common.find(scope))
        val saved = stored.session
        check(saved.permits(System.currentTimeMillis()))
        val login = requireNotNull(saved.credential)
        val token = requireNotNull((credentials.read(scope,login) as? Outcome.Success)?.value)
        val lease = AccountAuthorizationLease(authorization.bind(scope,token,saved.expiresAtEpochMillis),authorization)
        val route = AndroidRouteHttp(networks, reuseConnections = true)
        try {
            lease.requireAccess()
            route.installNative(nativeAccount(AccountSession(saved.account, UUID.randomUUID().toString(), SessionMode.ONLINE)))
            val wire = AndroidAccountWire(scope,token,accountRouter(route),networks,route,Logger("mobile.sync",logs),lease)
            val participant = SyncParticipant(lease.status, registeredServer(scope)?.notificationName(), saved.account.user.userName)
            return com.hea.cli.mobile.miniapp.SyncMemberChannel(route,wire,participant) {
                requireBusinessNetwork()
                lease.requireAccess()
                val current = requireNotNull(accountSessions.common.find(scope))
                check(scope !in revokedSyncScopes && current.session.credential == login && current.tailcatCredential == stored.tailcatCredential &&
                    current.session.permits(System.currentTimeMillis())) { "authentication_required" }
            }
        } catch(error:Throwable) {
            route.awaitClosed()
            throw error
        }
    }
    private suspend fun registeredServer(scope: AccountScope): ServerRecord? =
        (registry.servers() as? Outcome.Success)?.value?.firstOrNull { it.identity == scope.server }

    private fun ServerRecord.notificationName(): String? =
        listOfNotNull(displayName, accessName).firstOrNull { it.isNotBlank() && it != identity.deviceId }

    private fun accountRouter(routeHttp: AndroidRouteHttp): com.hea.cli.common.routing.EndpointRouter {
        val catalog = object : com.hea.cli.common.routing.EndpointCatalog {
            override suspend fun list(server: ServerIdentity): Outcome<List<com.hea.cli.common.routing.Endpoint>> =
                when (val http = endpoints.list(server)) {
                    is Outcome.Failure -> http
                    is Outcome.Success -> Outcome.Success(http.value.filter { it.entry.transport == EndpointTransport.HTTP } +
                        listOfNotNull(routeHttp.nativeCandidate?.takeIf { it.server == server }))
                }
            override suspend fun replace(server: ServerIdentity, entries: List<com.hea.cli.common.routing.Endpoint>) =
                Outcome.Failure(ProtocolFailure.InvalidInput)
        }
        return com.hea.cli.common.routing.DefaultEndpointRouter(
            catalog,
            AndroidAccountWire.identityProbe(routeHttp, Logger("mobile.route", logs)),
            Logger("mobile.route", logs),
        )
    }
    private suspend fun open(session: AccountSession): Outcome<AndroidAccountResources> = when (val handle = accounts.open(session)) {
        is Outcome.Failure -> handle
        is Outcome.Success -> {
            val routeHttp = AndroidRouteHttp(networks, reuseConnections = true)
            try {
                routeHttp.installNative(nativeAccount(session))
                val router = accountRouter(routeHttp)
                val token = if (session.mode == SessionMode.ONLINE) {
                    val saved = sessions.load(session.account.scope)
                    val stored = (saved as? Outcome.Success)?.value
                    val credential = stored?.credential?.let { credentials.read(session.account.scope, it) }
                    (credential as? Outcome.Success)?.value
                } else null
                val server = registeredServer(session.account.scope)
                Outcome.Success(AndroidAccountResources(context, session, handle.value, caches, logs, routes, router, token, routeHttp, networks, scheduler, taskRoutes, locale, canExecute = { executionAllowed(session.account.scope) }, syncRuntime = this,
                    isForeground = { foreground },
                    foregroundUpload = { record ->
                        val visible = foreground && active?.session?.account?.scope == record.ref.scope
                        if (visible) uploads.emit(record)
                        visible
                    }, scanControl = scanControl(session.account.scope), serverName = server?.displayName ?: server?.accessName ?: session.account.scope.server.deviceId,
                    notificationName = server?.notificationName(),
                    authorization = token?.let { AccountAuthorizationLease(authorization.bind(session.account.scope, it, (sessions.load(session.account.scope) as? Outcome.Success)?.value?.expiresAtEpochMillis), authorization) }, persistVerified = ::renewVerifiedGrant).also { resources ->
                        try { resources.localFiles.recoverStaging() }
                        catch (error: Throwable) { withContext(NonCancellable) { resources.close() }; throw error }
                    })
            }
            catch (error: Exception) { withContext(NonCancellable) {
                try { routeHttp.awaitClosed() } finally { handle.value.close() }
            }; throw error }
        }
    }
    private val nativeAccounts = AndroidNativeAccounts()
    private suspend fun nativeAccount(session: AccountSession): NativeAccountLease? {
        if (session.mode != SessionMode.ONLINE) return null
        val saved = accountSessions.common.find(session.account.scope) ?: return null
        val login = saved.session.credential ?: return null
        val reference = saved.tailcatCredential ?: return null
        val material = accountSessions.common.tailcatConnection(saved.scope,saved.session.credential) {} ?: return null
        return nativeAccounts.acquire(saved.scope, login, reference) {
            AndroidTailcatAccount(saved.scope, load = { accountSessions.common.tailcatConnection(saved.scope, login) {} },
                requireNetwork = ::requireBusinessNetwork, ensureCurrent = {}, materialReference = reference,
                syncPort = material.syncPort, defaultNetwork = networks::defaultPathIdentity,
                onNetworkChange = { Logger("mobile.connection", logs).info("tailcat.network_reconnect") })
        }
    }
    internal suspend fun clearServerP2p(expected: AndroidAccountResources) = mutex.withLock {
        if (active !== expected) throw CancellationException("session_changed")
        expected.checkOpen()
        val server = expected.session.account.scope.server
        accountSessions.common.clearServerConnection(server)
        for (account in accountSessions.common.accounts()) {
            if (account.scope.server == server) invalidateSyncMember(account.scope)
        }
        // Background transfers may own a different account on the same NAS.
        val owners = (listOfNotNull(active) + executions.values.map { it.resources }).distinct()
        for (owner in owners.filter { it.session.account.scope.server == server }) owner.replaceNative(null)
    }
    internal suspend fun refreshNativeTransport(resources: AndroidAccountResources) = mutex.withLock {
        resources.checkOpen()
        val saved = accountSessions.common.find(resources.session.account.scope)
        if (resources.nativeMaterialReference == saved?.tailcatCredential) return@withLock
        val native = nativeAccount(resources.session)
        try { resources.replaceNative(native) }
        catch (error: Throwable) { withContext(NonCancellable) { native?.release()?.close() }; throw error }
    }
    override suspend fun activate(session: SavedSession): Outcome<AccountSession> = mutex.withLock {
        if (session.account.scope in stoppedScopes && sessions.load(session.account.scope).valueOrThrow() != session)
            return@withLock Outcome.Failure(ProtocolFailure.Unauthenticated)
        activateLocked(session)
    }
    /** Credential + account + selection commit is KMP-owned; platform publishes runtime afterward. */
    internal suspend fun rememberAndActivate(client: com.hea.cli.mobile.client.AuthenticatedClient,
        connection: TailcatConnection? = null, canCommit: () -> Boolean = { true }, captured: StoredAccount? = null,
        persistServer: suspend () -> Unit = {}): Outcome<AccountSession> = mutex.withLock {
        if (!canCommit()) return@withLock Outcome.Failure(ProtocolFailure.Unavailable)
        if (captured != null && accountSessions.common.find(captured.scope)?.sameLogin(captured) != true)
            return@withLock Outcome.Failure(ProtocolFailure.Unauthenticated)
        val previous = when (val selected = registry.selected()) { is Outcome.Failure -> return@withLock selected; is Outcome.Success -> selected.value }
        if (!businessNetworkAllowed()) return@withLock Outcome.Failure(ProtocolFailure.PermissionDenied)
        // Stop the old runtime without changing its durable selection. A failed new login
        // commit keeps the previous account/token selected, even though its IO is quiesced.
        persistServer()
        (active?.session?.account?.scope ?: previous)?.let {
            when (val stopped = stopTasksLocked(it, clearSelection = false)) { is Outcome.Failure -> return@withLock stopped; is Outcome.Success -> Unit }
        }
        closeActive()
        val caller = currentCoroutineContext().job
        val saved = when (val result = accountSessions.remember(client, { caller.isActive && canCommit() }, connection, captured)) {
            is Outcome.Failure -> return@withLock result
            is Outcome.Success -> result.value
        }
        activateLocked(saved, alreadyCommitted = true)
    }
    internal suspend fun restoreSelected(session: SavedSession): Outcome<AccountSession> = mutex.withLock {
        if (active != null || registry.selected().valueOrThrow() != session.account.scope ||
            sessions.load(session.account.scope).valueOrThrow() != session) throw CancellationException("session_changed")
        activateLocked(session, deferExecution = true)
    }
    private suspend fun activateLocked(session: SavedSession, alreadyCommitted: Boolean = false,
        deferExecution: Boolean = false): Outcome<AccountSession> = run activation@{
        if (!businessNetworkAllowed()) return@activation Outcome.Failure(ProtocolFailure.PermissionDenied)
        if (!session.permits(System.currentTimeMillis(), passwordOperation = true)) return@activation Outcome.Failure(ProtocolFailure.Unauthenticated)
        val identity = when (val secret = credentials.read(session.account.scope, requireNotNull(session.credential))) {
            is Outcome.Failure -> return@activation secret
            is Outcome.Success -> secret.value ?: return@activation Outcome.Failure(ProtocolFailure.Unauthenticated)
        }
        val selected = when (val result = registry.selected()) { is Outcome.Failure -> return@activation result; is Outcome.Success -> result.value }
        // A normal process restore of the selected session keeps its background work.
        if (!alreadyCommitted && (active != null || selected != session.account.scope)) {
            (active?.session?.account?.scope ?: selected)?.let {
                when (val stopped = stopTasksLocked(it, clearSelection = false)) { is Outcome.Failure -> return@activation stopped; is Outcome.Success -> Unit }
            }
        }
        closeActive()
        if (!alreadyCommitted && !deferExecution) when (val committed = accountSessions.commitSelection(session)) { is Outcome.Failure -> return@activation committed; is Outcome.Success -> Unit }
        val status = if (deferExecution) authorization.bind(session.account.scope, identity, session.expiresAtEpochMillis)
            else authorization.activate(session.account.scope, identity, session.expiresAtEpochMillis, session.authorizationState)
        if (deferExecution && status.state != AuthorizationState.ALLOWED)
            return@activation Outcome.Failure(ProtocolFailure.Unauthenticated)
        if (session.authorizationState == AuthorizationState.PASSWORD_CHANGE_REQUIRED) {
            stoppedScopes.add(session.account.scope)
            authenticationRequiredMutable.value = status
            return@activation Outcome.Success(AccountSession(session.account, UUID.randomUUID().toString(), SessionMode.AUTHENTICATION_REQUIRED))
        }
        authenticationRequiredMutable.value = null
        taskNotices.clearLoginReminder(session.account.scope)
        stoppedScopes.remove(session.account.scope)
        revokedSyncScopes.remove(session.account.scope)
        val current = AccountSession(session.account, UUID.randomUUID().toString(), SessionMode.ONLINE)
        when (val opened = open(current)) { is Outcome.Failure -> opened; is Outcome.Success -> {
            val resources = opened.value
            resources.awaitingVerification = deferExecution
            resources.reachability.useCache(deferExecution)
            active = resources
            if (!deferExecution) {
                val result = resumeExecution(resources)
                if (result is Outcome.Failure) return@activation result
            }
            Outcome.Success(current)
        } }
    }
    private suspend fun resumeExecution(owner: AndroidAccountResources): Outcome<Unit> {
        // Settle an interrupted (or older, unacknowledged) bulk stop before a user can resume one row.
        val restored = restoreBackupStop(owner.tasks)
        if (restored is Outcome.Failure) return restored
        val resumed = resumeSessionAuthentication(owner.tasks)
        if (resumed is Outcome.Failure) return resumed
        currentCoroutineContext().ensureActive()
        owner.reachability.useCache(false)
        owner.awaitingVerification = false
        observeMedia(owner)
        owner.lifetime.launch { scheduler.wake(owner.session.account.scope) }
        return Outcome.Success(Unit)
    }
    /** Called only after verifiedSession has matched both identities and renewed this grant. */
    suspend fun finishRecovery(owner: AndroidAccountResources, networkGeneration: String): Outcome<Unit> = mutex.withLock {
        val scope = owner.session.account.scope
        if (active !== owner || !foreground || networks.current().generation != networkGeneration ||
            scope in stoppedScopes || authorization.states.value[scope]?.state != AuthorizationState.ALLOWED ||
            registry.selected().valueOrThrow() != scope) throw CancellationException("session_changed")
        if (owner.awaitingVerification) resumeExecution(owner) else Outcome.Success(Unit)
    }
    suspend fun requireAuthentication(scope: AccountScope, passwordChange: Boolean = false) {
        if (authorization.states.value[scope]?.state == AuthorizationState.LOGIN_REQUIRED) return
        val saved = (sessions.load(scope) as? Outcome.Success)?.value ?: return
        val secret = saved.credential?.let { (credentials.read(scope, it) as? Outcome.Success)?.value } ?: return
        authorization.reject(authorization.bind(scope, secret, saved.expiresAtEpochMillis), passwordChange)
    }
    internal suspend fun renewVerifiedGrant(grant: AuthorizationStatus, expiresAt: Long) = mutex.withLock {
        val current = authorization.states.value[grant.scope]
        if (current?.generation != grant.generation || current.state == AuthorizationState.LOGIN_REQUIRED)
            throw AuthorizationRequired(AuthorizationState.LOGIN_REQUIRED)
        // Updating the actual expiry never upgrades a persisted restriction.
        val saved = sessions.load(grant.scope).valueOrThrow() ?: return@withLock
        sessions.save(saved.copy(expiresAtEpochMillis = expiresAt)).valueOrThrow()
    }
    /** Password write succeeded. Revoke disk grant without cancelling the caller's replacement login. */
    internal suspend fun revokeForPasswordReplacement(grant: AuthorizationStatus) = mutex.withLock {
        val current = authorization.states.value[grant.scope]
        if (current?.generation != grant.generation || current.state != AuthorizationState.PASSWORD_CHANGE_REQUIRED)
            throw AuthorizationRequired(AuthorizationState.LOGIN_REQUIRED)
        val saved = sessions.load(grant.scope).valueOrThrow() ?: return@withLock
        saved.credential?.let { accountSessions.invalidateGrant(grant.scope, it).valueOrThrow() }
    }
    /** Back and sign-out on the required-password form are scoped to the displayed grant.
     * A stale form must never clear another selection or a newer grant for the same user. */
    internal suspend fun leavePasswordChange(grant: AuthorizationStatus) = mutex.withLock {
        val scope = grant.scope
        if (grant.state != AuthorizationState.PASSWORD_CHANGE_REQUIRED ||
            authorization.states.value[scope] != grant || registry.selected().valueOrThrow() != scope ||
            active?.session?.account?.scope?.let { it != scope } == true)
            throw AuthorizationRequired(AuthorizationState.LOGIN_REQUIRED)
        withContext(NonCancellable) {
            revokeSyncMember(scope)
            stopTasksLocked(scope, clearSelection = false).valueOrThrow()
            if (active?.session?.account?.scope == scope) closeActive()
            // Drop only this local grant and selection, retaining the NAS and account records.
            accountSessions.forgetGrant(scope).valueOrThrow()
            authorization.forget(scope)
            authenticationRequiredMutable.update { it?.takeUnless { status -> status == grant } }
        }
    }
    /** Refresh cannot overwrite the persistent invalidation or a replacement session. */
    suspend fun renewSession(session: AccountSession, expiresAt: Long?): Outcome<Unit> = mutex.withLock {
        val grant = authorization.states.value[session.account.scope]
        if (active?.session?.generation != session.generation || grant?.state != AuthorizationState.ALLOWED)
            return@withLock Outcome.Failure(ProtocolFailure.Unauthenticated)
        val saved = when (val result = sessions.load(session.account.scope)) {
            is Outcome.Failure -> return@withLock result
            is Outcome.Success -> result.value ?: return@withLock Outcome.Failure(ProtocolFailure.Unauthenticated)
        }
        val expiry = expiresAt ?: saved.expiresAtEpochMillis
        when (val result = sessions.save(saved.copy(expiresAtEpochMillis = expiry))) {
            is Outcome.Failure -> result
            is Outcome.Success -> { authorization.renew(grant, expiry); result }
        }
    }
    override suspend fun openOffline(scope: AccountScope): Outcome<AccountSession> = mutex.withLock {
        val identity = when (val loaded = com.hea.cli.mobile.client.savedOfflineAccount(sessions, scope)) { is Outcome.Failure -> return@withLock loaded; is Outcome.Success -> loaded.value ?: return@withLock Outcome.Failure(ProtocolFailure.NotFound) }
        (active?.session?.account?.scope ?: (registry.selected() as? Outcome.Success)?.value)?.let {
            when (val stopped = stopTasksLocked(it)) { is Outcome.Failure -> return@withLock stopped; is Outcome.Success -> Unit }
        }
        closeActive()
        val current = AccountSession(identity, UUID.randomUUID().toString(), SessionMode.OFFLINE)
        when (val opened = open(current)) { is Outcome.Failure -> opened; is Outcome.Success -> { active = opened.value; Outcome.Success(current) } }
    }
    /** Reuse session stopping, preserving identity and local content for explicit offline use. */
    suspend fun suspendForConsent(): Outcome<Unit> {
        discoveryController?.close()
        discoveryController = null
        val scope = currentAccount()?.session?.account?.scope ?: (registry.selected() as? Outcome.Success)?.value
            ?: return Outcome.Success(Unit)
        return when (val offline = openOffline(scope)) {
            is Outcome.Failure -> offline
            is Outcome.Success -> registry.select(scope)
        }
    }
    override suspend fun close(session: AccountSession): Outcome<Unit> = mutex.withLock {
        if (active?.session?.generation == session.generation) closeActive()
        Outcome.Success(Unit)
    }
    /** An unexpected identity on this connection is not a logout or proof of revocation.
     * Stop only the observed session. Keep the saved account and its other routes. */
    internal suspend fun stopMismatchedSession(owner: AndroidAccountResources) = mutex.withLock {
        if (active !== owner) throw CancellationException("session_changed")
        val scope = owner.session.account.scope
        withContext(NonCancellable) {
            try {
                revokeSyncMember(scope)
                stopTasksLocked(scope).valueOrThrow()
            } finally { closeActive() }
        }
    }
    internal suspend fun rollbackSwitch(target: AccountScope, attempt: AccountSession?, previous: SavedSession?): Boolean = mutex.withLock {
        val current = active?.session
        if (current != null && current != attempt) return@withLock false
        val selected = registry.selected().valueOrThrow()
        if (selected != null && selected != target && selected != previous?.account?.scope) return@withLock false
        if (selected == null && sessions.load(target).valueOrThrow() == null) return@withLock false
        if (current != null) closeActive()
        val prior = previous?.takeUnless { it.account.scope == target } ?: return@withLock false
        if (sessions.load(prior.account.scope).valueOrThrow() != prior) return@withLock false
        activateLocked(prior).valueOrThrow()
        true
    }
    private suspend fun closeActive() {
        closeSharedWindow()
        active?.let { resources ->
            // Rollback and an explicit close can bypass stopTasksLocked. Retire only the
            // closing sync session here. A separate, still-authorized transfer may own the slot.
            active = null
            withContext(NonCancellable) {
                try {
                    if (taskNotices.releaseSync(resources.session)) {
                        context.stopService(android.content.Intent(context, com.hea.cli.mobile.miniapp.AndroidSyncService::class.java))
                    }
                } finally { resources.close() }
            }
        }
    }
    /** Stop local execution before a potentially slow remote logout request. */
    suspend fun stopTasks(scope: AccountScope): Outcome<Unit> = mutex.withLock {
        revokeSyncMember(scope)
        stopTasksLocked(scope)
    }
    private suspend fun stopTasksLocked(scope: AccountScope, clearSelection: Boolean = true, removing: Boolean = false): Outcome<Unit> = withContext(NonCancellable) {
        stoppedScopes.add(scope)
        active?.takeIf { it.session.account.scope == scope }?.let {
            it.photoWall.clear()
            it.thumbnailCache.invalidate()
        }
        withdrawTaskWindows(scope)
        val selected = when (val result = registry.selected()) { is Outcome.Failure -> return@withContext result; is Outcome.Success -> result.value }
        if (clearSelection && selected == scope) when (val cleared = registry.select(null)) {
            is Outcome.Failure -> return@withContext cleared
            is Outcome.Success -> Unit
        }
        val foregroundAccount = active?.takeIf { it.session.account.scope == scope }
        // Stop media observers/root initialization before cancelling their scheduled work.
        foregroundAccount?.lifetime?.cancel()
        foregroundAccount?.cancelRequests()
        foregroundAccount?.lifetime?.coroutineContext?.get(Job)?.join()
        val running = executions.values.filter { it.scope == scope }
        val holdPersisted = !running.any { it.planning } || saveBackupHold(scope, TaskState.PAUSED)
        running.forEach { it.job.cancel(CancellationException("account_session_stopped")); it.resources.interruptRequests() }
        running.map { it.job }.distinct().joinAll()
        when (val cancelled = scheduler.cancelAccount(scope)) { is Outcome.Failure -> return@withContext cancelled; is Outcome.Success -> Unit }
        if (removing) return@withContext Outcome.Success(Unit)
        val resources = foregroundAccount ?: run {
            val saved = when (val result = sessions.load(scope)) { is Outcome.Failure -> return@withContext result; is Outcome.Success -> result.value }
                ?: return@withContext Outcome.Success(Unit)
            when (val result = open(AccountSession(saved.account, UUID.randomUUID().toString(), SessionMode.OFFLINE))) {
                is Outcome.Failure -> return@withContext result
                is Outcome.Success -> result.value
            }
        }
        try {
            val result = pauseSessionTasks(resources.tasks, resources.notifications)
            if (!holdPersisted && result is Outcome.Success) Outcome.Failure(ProtocolFailure.Unavailable) else result
        }
        finally { if (resources !== foregroundAccount) resources.close() }
    }
    override suspend fun logout(scope: AccountScope): Outcome<Unit> = mutex.withLock {
        revokeSyncMember(scope)
        when (val stopped = stopTasksLocked(scope)) { is Outcome.Failure -> return@withLock stopped; is Outcome.Success -> Unit }
        if (active?.session?.account?.scope == scope) closeActive()
        when (val selected = registry.selected()) {
            is Outcome.Failure -> return@withLock selected
            is Outcome.Success -> if (selected.value == scope) {
                when (val cleared = registry.select(null)) { is Outcome.Failure -> return@withLock cleared; is Outcome.Success -> Unit }
            }
        }
        scheduler.cancelAccount(scope)
        // Common index first removes authorization/selection, then the matching secret.
        accountSessions.forgetGrant(scope)
    }
    override suspend fun deleteLocalData(scope: AccountScope): Outcome<Unit> {
        when (val loggedOut = logout(scope)) { is Outcome.Failure -> return loggedOut; is Outcome.Success -> Unit }
        return mutex.withLock {
            // A cancelling worker still holds a lease. Return Conflict until it has actually closed.
            when (val deleted = accounts.delete(scope)) { is Outcome.Failure -> deleted; is Outcome.Success -> registry.removeAccount(scope) }
        }
    }

    /** A separate, short-lived transport for the exact account being removed. Shared
     * sync channels stay read-only and no foreground account has to be activated. */
    private suspend fun disconnectRemovalSync(old: StoredAccount, links: Set<RemovalSyncLink>) {
        val scope = old.scope
        val saved = old.session
        val login = requireNotNull(saved.credential)
        suspend fun current() {
            requireBusinessNetwork()
            check(scope in removingSyncScopes && scope in revokedSyncScopes)
            val now = requireNotNull(accountSessions.common.find(scope))
            check(now.sameLogin(old) && now.tailcatCredential == old.tailcatCredential &&
                now.session.permits(System.currentTimeMillis())) { "authentication_required" }
        }
        current()
        val token = requireNotNull((credentials.read(scope, login) as? Outcome.Success)?.value)
        val route = AndroidRouteHttp(networks, reuseConnections = true)
        try {
            val lease = AccountAuthorizationLease(authorization.bind(scope, token, saved.expiresAtEpochMillis), authorization)
            lease.requireAccess()
            route.installNative(nativeAccount(AccountSession(saved.account, UUID.randomUUID().toString(), SessionMode.ONLINE)))
            val wire = AndroidAccountWire(scope, token, accountRouter(route), networks, route, removalLog, lease)
            val transport = AccessWire { method, params, mutation ->
                check(if (mutation) method == "sync.revoke" else method == "sync.list" || method == "sync.status")
                current()
                val reply = wire.call(method, org.json.JSONObject(params.toString()),
                    if (mutation) ReplaySafety.NON_REPLAYABLE else ReplaySafety.READ_ONLY, beforeDispatch = ::current)
                current()
                Json.parseToJsonElement(reply.toString()).jsonObject
            }
            checkNotNull(withTimeoutOrNull(30_000L) {
                transport.disconnectRemovalLinks(links) { UUID.randomUUID().toString() }
            })
        } finally {
            try { route.awaitClosed() } finally { authorization.forget(scope) }
        }
    }

    private val privateRemoval = AndroidLocalRemoval(this.context, storage)
    private val removalLog = Logger("mobile.removal", logs)
    private val localRemoval = LocalRemoval(
        sessions = accountSessions.common,
        server = { id -> registry.servers().valueOrThrow().singleOrNull { it.identity == id } },
        inspect = { scope -> privateRemoval.inspect(scope) },
        stop = { scope ->
            removingSyncScopes.add(scope)
            revokeSyncMember(scope)
            stopTasksLocked(scope, removing = true).valueOrThrow()
            if (active?.session?.account?.scope == scope) closeActive()
            authorization.forget(scope)
            authenticationRequiredMutable.update { it?.takeUnless { status -> status.scope == scope } }
            withdrawTaskWindows(scope)
            taskRoutes.clearAccount(scope)
        },
        disconnectSync = ::disconnectRemovalSync,
        releaseBindings = privateRemoval::release,
        erase = { scope ->
            credentials.remove(scope).valueOrThrow()
            accounts.delete(scope).valueOrThrow()
            scanControls.remove(scope)
            val tag = AndroidTaskScheduler.scopeTag(scope)
            synchronized(systemStopFence) {
                check(backupControlStore.edit().remove(tag).remove(tag + "-notice").remove(tag + "-tasks-stopped")
                    .remove(tag + "-system-stop").commit())
                scheduler.finishSystemStop(scope)
            }
        },
        eraseDevice = { credentials.removeServer(it) },
        unlist = { record ->
            endpoints.forget(record.identity) { registry.forgetServer(record).valueOrThrow() }.valueOrThrow()
        },
    )

    suspend fun planLocalRemoval(device: ServerIdentity, account: AccountScope?): LocalRemovalPlan =
        withContext(Dispatchers.IO) {
            try {
                mutex.withLock { localRemoval.plan(device, account) }.also { plan ->
                    val method = if (plan.wholeDevice) "local.forget" else "local.remove"
                    removalLog.info("removal.review", mapOf("method" to method,
                        "accounts" to plan.accounts.size.toString(), "code" to plan.reviewCode()))
                    plan.counts.forEach { row ->
                        for ((kind, count) in row.diagnostics()) {
                            removalLog.info("removal.pending", mapOf("method" to method, "code" to kind, "count" to count.toString()))
                        }
                    }
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) {
                removalLog.warn("removal.review", mapOf("code" to "read_failed"))
                throw error
            }
        }

    suspend fun saveLocalOriginals(plan: LocalRemovalPlan, session: AccountSession) = withContext(Dispatchers.IO) {
        try {
            mutex.withLock {
                val scope = session.account.scope
                val owner = checkNotNull(active)
                check(owner.session == session && session.mode != SessionMode.AUTHENTICATION_REQUIRED && owner.lifetime.isActive)
                localRemoval.checkForAction(plan, scope)
                privateRemoval.save(owner, plan.reviews.getValue(scope))
            }
            removalLog.info("removal.export", mapOf("code" to "verified"))
        } catch (cancel: CancellationException) { throw cancel }
        catch (error: Exception) {
            removalLog.warn("removal.export", mapOf("code" to "not_verified"))
            throw error
        }
    }

    internal suspend fun confirmLocalRemoval(plan: LocalRemovalPlan, stopPending: Boolean): LocalRemovalResult =
        withContext(Dispatchers.IO) {
            // Backup control opens a second account handle and may persist hold/notification
            // state after releasing the lifecycle lock. Drain it first, in its own lock order.
            backupControlMutex.withLock {
                mutex.withLock {
                    try { localRemoval.confirm(plan, stopPending) }
                    finally {
                        val drained = removingSyncScopes.removeAll(plan.scopes)
                        if (drained && foreground) active?.takeIf { it.session.account.scope !in plan.scopes }?.resumeSync()
                    }
                }
            }.also {
                removalLog.info("removal.confirm", mapOf("method" to if (plan.wholeDevice) "local.forget" else "local.remove",
                    "code" to (it.problem?.name?.lowercase() ?: "removed"), "accounts" to it.removed.size.toString()))
            }
        }
    internal fun currentPhotoActivity(scope: AccountScope): PhotoBackupActivity? {
        val selected = active?.takeIf { it.session.account.scope == scope }
        return selected?.photoActivity?.value ?: executions.values.firstNotNullOfOrNull {
            if (it.scope == scope && (it.planning || it.task?.id == TASK_QUEUE_REF)) it.resources.photoActivity.value else null
        }
    }

    private fun observePhotoActivity(owner: AndroidAccountResources) {
        val scope = owner.session.account.scope
        owner.lifetime.launch {
            val logger = Logger("mobile.backup", logs)
            var previous: PhotoBackupStatus? = null
            owner.photoActivity.collect { activity ->
                if (activity != null && (active === owner || active == null)) {
                    if (activity.status != previous) {
                        previous = activity.status
                        logger.info("backup.photo.status", mapOf("photoStatus" to (activity.status?.name ?: "NONE")))
                    }
                    owner.notifications.refreshBackupActivity(scope)
                }
            }
        }
    }

    private fun observeMedia(account: AndroidAccountResources) {
        observePhotoActivity(account)
        if(foreground) account.resumeSync()
        account.lifetime.launch {
            if (account.session.mode == SessionMode.ONLINE) {
                val scope = account.session.account.scope
                if (backupHeld(scope) && backupControlStore.getString(AndroidTaskScheduler.scopeTag(scope) + "-notice", null) == TaskState.PAUSED.name)
                    account.notifications.planning(scope, TaskState.PAUSED)
                when (val initialized = account.backupRoots.initialize()) {
                    is Outcome.Failure -> Logger("mobile.backup.root", logs).warn("backup.root_initialization_failed",
                        mapOf("reason" to initialized.reason.toString()))
                    is Outcome.Success -> Unit
                }
                val policies = account.backupPolicies.list()
                if (policies is Outcome.Success) backupScheduling.synchronize(account.session.account.scope, policies.value)
                if (foreground) backupScheduling.trigger(account.session.account.scope, BackupTrigger.APP_FOREGROUND)
            }
        }
        account.lifetime.launch {
            val scope = account.session.account.scope
            account.networks.observe { state ->
                if ((state.internetAvailable || state.localNetworkAvailable) && executionAllowed(scope)) {
                    val changed = account.backupPolicies.photoNetwork.recheck()
                    if (changed is Outcome.Success && changed.value > 0) scheduler.wake(scope)
                }
                backupScheduling.trigger(scope, BackupTrigger.SYSTEM_BACKGROUND)
            }
        }
        account.lifetime.launch {
            val drain = BackupQueueDrain()
            account.tasks.observePendingPhotos().collect { pending ->
                if(drain.update(pending)) backupScheduling.trigger(account.session.account.scope, BackupTrigger.SYSTEM_BACKGROUND)
            }
        }
        account.lifetime.launch {
            account.mediaChanges.observe().collect {
                if (account.session.mode == SessionMode.ONLINE)
                    backupScheduling.trigger(account.session.account.scope, BackupTrigger.SYSTEM_BACKGROUND)
            }
        }
    }
    /** This switch is local. Never confirm a remote root, submit source drafts or start a scan here. */
    suspend fun savePhotoBackupNetwork(owner: AndroidAccountResources, wifiOnly: Boolean): Outcome<Unit> {
        if (currentAccount() !== owner) return Outcome.Failure(ProtocolFailure.Unauthenticated)
        val scope = owner.session.account.scope
        val network = if (wifiOnly) NetworkRequirement.WIFI_ONLY else NetworkRequirement.ANY
        val saved = owner.backupPolicies.photoNetwork.save(network)
        if (saved is Outcome.Failure) return saved
        if (currentAccount() === owner && executionAllowed(scope) && scheduler.wake(scope) is Outcome.Failure)
            Logger("mobile.backup", logs).warn("backup.network_wake_deferred")
        return saved
    }

    /** Explicit business entry; policy persistence and OS scheduling are updated together. */
    suspend fun saveBackupPolicy(policy: BackupPolicy): Outcome<Unit> = businessOutcome(Logger("mobile.backup", logs), "backup.settings",
        mapOf("count" to policy.sources.size.toString(), "enabled" to policy.enabled.toString())) { saveBackupPolicyObserved(policy, it) }
    private suspend fun saveBackupPolicyObserved(policy: BackupPolicy, trace: BusinessDiagnostics): Outcome<Unit> {
        val account = currentAccount() ?: return Outcome.Failure(ProtocolFailure.Unauthenticated)
        if (policy.scope != account.session.account.scope) return Outcome.Failure(ProtocolFailure.InvalidInput)
        trace.stage("location")
        when (val confirmed = account.verifyBackupDestination(policy.destination, policy.profile)) {
            is Outcome.Failure -> return confirmed
            is Outcome.Success -> Unit
        }
        trace.stage("save")
        when (val saved = account.backupPolicies.save(policy)) { is Outcome.Failure -> return saved; is Outcome.Success -> Unit }
        trace.event("saved")
        trace.stage("queue_policy")
        when (val updated = account.tasks.updatePendingBackupConcurrency(policy.id, policy.transferLimits.maxConcurrentJobs)) {
            is Outcome.Failure -> return updated
            is Outcome.Success -> Unit
        }
        trace.stage("schedule")
        return when (val all = account.backupPolicies.list()) { is Outcome.Failure -> all; is Outcome.Success -> { val scheduled = backupScheduling.synchronize(policy.scope, all.value); if(scheduled is Outcome.Failure) scheduled else backupScheduling.trigger(policy.scope, BackupTrigger.APP_FOREGROUND) } }
    }
    /** Call after login and before showing or saving the backup destination. */
    suspend fun initializeBackupRoot(): Outcome<BackupRootInitialization> {
        val account = currentAccount() ?: return Outcome.Failure(ProtocolFailure.Unauthenticated)
        return account.backupRoots.initialize()
    }
    suspend fun availableBackupTags(): Outcome<Map<String, BackupRoot>> = currentAccount()?.backupRoots?.available()
        ?: Outcome.Failure(ProtocolFailure.Unauthenticated)
    suspend fun selectBackupTag(tag: String): Outcome<BackupRootInitialization> = backupControlMutex.withLock {
        val account = currentAccount() ?: return@withLock Outcome.Failure(ProtocolFailure.Unauthenticated)
        val selected = when(val value = account.backupRoots.profile()) { is Outcome.Failure -> return@withLock value; is Outcome.Success -> value.value }
        if(selected.tag == normalizeBackupTag(tag)) return@withLock account.backupRoots.select(tag)
        scanControl(account.session.account.scope).changeProfile {
            selectPhotoBackupProfile(account.backupRoots, account.backupPolicies, tag) { policies ->
                backupScheduling.synchronize(account.session.account.scope, policies)
            }
        }
    }

    suspend fun loadBackupRoot(): Outcome<BackupRoot?> {
        val account = currentAccount() ?: return Outcome.Failure(ProtocolFailure.Unauthenticated)
        return account.backupRoots.load()
    }
    suspend fun confirmBackupRoot(root: BackupRoot): Outcome<BackupRoot> {
        val account = currentAccount() ?: return Outcome.Failure(ProtocolFailure.Unauthenticated)
        return account.backupRoots.confirm(root)
    }
    suspend fun defaultBackupRoot(): Outcome<BackupRoot> {
        val account = currentAccount() ?: return Outcome.Failure(ProtocolFailure.Unauthenticated)
        return Outcome.Success(account.backupRoots.suggestedRoot)
    }
    suspend fun triggerBackup(trigger: BackupTrigger = BackupTrigger.MANUAL): Outcome<Unit> = businessOutcome(
        Logger("mobile.backup", logs), "backup.trigger", mapOf("trigger" to trigger.name)) { triggerBackupObserved(trigger) }
    private suspend fun triggerBackupObserved(trigger: BackupTrigger): Outcome<Unit> = backupControlMutex.withLock {
        if (!businessNetworkAllowed()) return@withLock Outcome.Failure(ProtocolFailure.PermissionDenied)
        val account = executableAccount() ?: return@withLock Outcome.Failure(ProtocolFailure.Unauthenticated)
        if (!executionAllowed(account.session.account.scope) || account !== executableAccount())
            return@withLock Outcome.Failure(ProtocolFailure.Unauthenticated)
        if (trigger == BackupTrigger.MANUAL) {
            val changed = mutex.withLock change@{
                if (account !== executableAccount()) return@change Outcome.Failure(ProtocolFailure.Unauthenticated)
                val scope = account.session.account.scope
                scanControl(scope).switch { saveBackupHold(scope, null) }
            }
            if (changed is Outcome.Failure) return@withLock changed
            when (val resumed = account.taskCenter.resumePhotoBackup()) {
                is Outcome.Failure -> return@withLock resumed
                is Outcome.Success -> Unit
            }
        }
        return@withLock backupScheduling.trigger(account.session.account.scope, trigger)
    }
    private val scanControls = java.util.concurrent.ConcurrentHashMap<AccountScope, com.hea.cli.mobile.backup.BackupScanControl>()
    private fun scanControl(scope: AccountScope) = scanControls.getOrPut(scope) { com.hea.cli.mobile.backup.BackupScanControl { backupHeld(scope) } }
    private val backupControlStore = this.context.getSharedPreferences("backup-controls", Context.MODE_PRIVATE)
    private fun backupHeld(scope: AccountScope) = backupControlStore.getBoolean(AndroidTaskScheduler.scopeTag(scope), false)
    private fun saveBackupHold(scope: AccountScope, target: TaskState?): Boolean {
        val tag = AndroidTaskScheduler.scopeTag(scope)
        return backupControlStore.edit().putBoolean(tag, target != null).putString(tag + "-notice", target?.name)
            .remove(tag + "-tasks-stopped").commit()
    }
    private fun backupHold(scope: AccountScope): PhotoBackupHold {
        val tag = AndroidTaskScheduler.scopeTag(scope)
        if (!backupControlStore.getBoolean(tag, false)) return PhotoBackupHold(null, false)
        val target = if (backupControlStore.getString(tag + "-notice", null) == TaskState.CANCELLED.name)
            TaskState.CANCELLED else TaskState.PAUSED
        return PhotoBackupHold(target, backupControlStore.getBoolean(tag + "-tasks-stopped", false))
    }
    private fun acknowledgeBackupStop(scope: AccountScope): Boolean {
        val key = AndroidTaskScheduler.scopeTag(scope) + "-tasks-stopped"
        if (backupControlStore.edit().putBoolean(key, true).commit()) return true
        // SharedPreferences updates memory even if its disk write failed. Keep the stop pending.
        backupControlStore.edit().remove(key).apply()
        return false
    }

    // Backup controls are serialized by backupControlMutex. Only the final, post-drain update
    // may acknowledge an in-flight stop. Recovery and acknowledgement run under mutex.
    private var stoppingBackup: AccountScope? = null
    private suspend fun restoreBackupStop(store: TaskStore, hold: PhotoBackupHold = backupHold(store.scope)): Outcome<Unit> {
        val target = hold.pendingStop ?: return Outcome.Success(Unit)
        val result = hold.recover(store) { stoppingBackup == store.scope || acknowledgeBackupStop(store.scope) }
        if (result is Outcome.Success) Logger("mobile.tasks", logs).info("task.backup_stop_restored",
            mapOf("state" to target.name, "stage" to if (stoppingBackup == store.scope) "drain" else "recovery"))
        return result
    }
    private val systemStopFence = Any()
    internal fun stopTaskQueueFromSystem(scope: AccountScope, running: Job?) {
        val key = AndroidTaskScheduler.scopeTag(scope) + "-system-stop"
        synchronized(systemStopFence) {
            if (scope in stoppedScopes) { running?.cancel(); return }
            scheduler.blockAccount(scope)
            // Hold intent survives process recreation even if the subsequent Room batch is interrupted.
            backupControlStore.edit().putBoolean(key, true).commit()
        }
        lifetime.launch {
            try {
                scheduler.cancelAccount(scope)
                controlBackup(scope, "pause")
                running?.cancelAndJoin()
                val env = (openTaskEnvironment(TaskRef(scope, TASK_QUEUE_REF)) as? Outcome.Success)?.value
                if (env != null) try {
                    if (pauseSessionTasks(env.store, env.notifications) is Outcome.Success) {
                        backupControlStore.edit().remove(key).commit()
                        scheduler.finishSystemStop(scope)
                    }
                } finally { env.close() }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                Logger("mobile.tasks", logs).warn("task.system_stop_incomplete", mapOf("type" to error.javaClass.simpleName))
                // Keep persisted stop intent and admission fence for recovery; never crash the app.
            } finally { running?.cancel() }
        }
    }


    override suspend fun controlBackup(scope: AccountScope, command: String, noticeWindow: String?): Outcome<Unit> = businessOutcome(
        Logger("mobile.backup", logs), "backup.control", mapOf("action" to com.hea.cli.common.logging.businessCode(command))) { controlBackupObserved(scope, command, it, noticeWindow) }
    private suspend fun controlBackupObserved(scope: AccountScope, command: String, trace: BusinessDiagnostics,
        noticeWindow: String?): Outcome<Unit> = backupControlMutex.withLock control@ {
        if (command !in setOf("pause", "resume", "retry", "cancel")) return@control Outcome.Failure(ProtocolFailure.InvalidInput)
        trace.stage("control")
        val target = when (command) {
            "pause" -> TaskState.PAUSED
            "cancel" -> TaskState.CANCELLED
            else -> null
        }
        val held = target != null
        val resources = mutex.withLock {
            if (!executionAllowed(scope)) return@control Outcome.Failure(ProtocolFailure.Unauthenticated)
            // The command may have waited for an account switch or another backup control.
            if (noticeWindow != null && !AndroidTaskNotifications.ownsTransfer(scope, noticeWindow))
                return@control Outcome.Failure(ProtocolFailure.Unauthenticated)
            val changed = scanControl(scope).switch { saveBackupHold(scope, target) }
            if (changed is Outcome.Failure) return@control changed
            val saved = (sessions.load(scope) as? Outcome.Success)?.value ?: return@control Outcome.Failure(ProtocolFailure.Unauthenticated)
            when (val opened = open(AccountSession(saved.account, UUID.randomUUID().toString(), SessionMode.ONLINE))) {
                is Outcome.Failure -> return@control opened
                is Outcome.Success -> opened.value.also { if (held) stoppingBackup = scope }
            }
        }
        // The account runtime mutex is never held while waiting for WorkManager or draining workers.
        try {
            trace.stage("task_control")
            val result = resources.notifications.coalesceBackupUpdates {
                val controlled = controlPhotoBackup(resources.taskCenter, command)
                if (controlled is Outcome.Failure) return@coalesceBackupUpdates controlled
                if (held) {
                    // Every existing task has its durable stop intent before any join.
                    val backup = executions.values.filter { execution ->
                        execution.scope == scope && (execution.planning || execution.task?.let { ref ->
                            (resources.tasks.get(ref) as? Outcome.Success)?.value?.isPhotoBackupTask()
                        } == true)
                    }
                    trace.stage("drain", mapOf("count" to backup.size.toString()))
                    backup.forEach { it.job.cancel(); it.resources.interruptRequests() }
                    backup.map { it.job }.distinct().joinAll()
                    // A planner already inside enqueue may have committed after the first UPDATE.
                    // Admission is held and all producers have drained; persist those final rows too.
                    val drained = controlPhotoBackup(resources.taskCenter, command)
                    if (drained is Outcome.Failure) return@coalesceBackupUpdates drained
                    mutex.withLock {
                        if (scope !in stoppedScopes && backupHold(scope).target == target && !acknowledgeBackupStop(scope))
                            return@coalesceBackupUpdates Outcome.Failure(ProtocolFailure.Unavailable)
                    }
                }
                resources.notifications.reconcile(scope)
                resources.notifications.planning(scope, target)
                controlled
            }
            if (result is Outcome.Failure) return@control result
            if (!held) backupScheduling.trigger(scope, BackupTrigger.MANUAL) else Outcome.Success(Unit)
        } finally { withContext(NonCancellable) {
            if (held) mutex.withLock { stoppingBackup = null }
            resources.close()
        } }
    }
    override suspend fun runBackup(scope: AccountScope, trigger: BackupTrigger): Outcome<AndroidBackupSummary> = businessOutcome(
        Logger("mobile.backup", logs), "backup.window", mapOf("trigger" to trigger.name)) { runBackupObserved(scope, trigger, it) }
    private suspend fun runBackupObserved(scope: AccountScope, trigger: BackupTrigger, trace: BusinessDiagnostics): Outcome<AndroidBackupSummary> = coroutineScope {
        val executionId = UUID.randomUUID().toString()
        val job = currentCoroutineContext().job
        val resources = mutex.withLock {
            trace.stage("hold")
            if (backupHeld(scope)) return@coroutineScope Outcome.Failure(ProtocolFailure.Cancelled)
            trace.stage("session")
            if (!executionAllowed(scope)) return@coroutineScope Outcome.Failure(ProtocolFailure.Unauthenticated)
            val saved = when (val result = sessions.load(scope)) { is Outcome.Failure -> return@coroutineScope result; is Outcome.Success -> result.value ?: return@coroutineScope Outcome.Failure(ProtocolFailure.Unauthenticated) }
            val secret = saved.credential?.let { credentials.read(scope, it) }
            if (secret !is Outcome.Success || secret.value == null || !saved.permits(System.currentTimeMillis()))
                return@coroutineScope Outcome.Failure(ProtocolFailure.Unauthenticated)
            when (val result = open(AccountSession(saved.account, UUID.randomUUID().toString(), SessionMode.ONLINE))) { is Outcome.Failure -> return@coroutineScope result; is Outcome.Success -> result.value.also { executions[executionId] = Execution(scope, job, it, planning = true) } }
        }
        try {
            trace.stage("scan_admission")
            if (!scanControl(scope).start(job)) return@coroutineScope Outcome.Failure(ProtocolFailure.Cancelled)
            if (trigger != BackupTrigger.MANUAL) when (val paused = hasSessionPausedBackup(resources.tasks)) {
                is Outcome.Failure -> return@coroutineScope paused
                is Outcome.Success -> if (paused.value) return@coroutineScope Outcome.Failure(ProtocolFailure.Cancelled)
            }
            val remote = backupRemoteProbe?.invoke(resources) ?: resources.backupRemoteProbe(trigger = trigger, operationId = trace.id)
                ?: return@coroutineScope Outcome.Failure(ProtocolFailure.Unauthenticated)
            if (active == null) observePhotoActivity(resources)
            planningExecutions.update { it + (executionId to scope) }
            resources.notifications.planning(scope, TaskState.RUNNING)
            trace.stage("scan")
            val result = resources.backupCoordinator.run(trigger, remote, parentOperationId = trace.id)
            resources.notifications.planning(scope, when ((result as? Outcome.Failure)?.reason) {
                null -> null
                ProtocolFailure.PermissionDenied -> TaskState.WAITING_PERMISSION
                ProtocolFailure.Unauthenticated -> TaskState.WAITING_AUTHENTICATION
                ProtocolFailure.Unavailable -> TaskState.WAITING_NETWORK
                else -> TaskState.FAILED
            })
            return@coroutineScope result
        }
        finally { withContext(NonCancellable) {
            scanControl(scope).finished(job)
            planningExecutions.update { it - executionId }
            try { resources.notifications.endPlanning(scope) } finally {
                try { resources.close() } finally { executions.remove(executionId) }
            }
        } }
    }
    fun storagePressure() {
        lifetime.launch {
            val policy = caches.policy()
            if (policy is Outcome.Success && policy.value.trimOnLowStorage) {
                // OS pressure can evict rebuildable buckets, never work/offline/database/credentials.
                val result = caches.clear(ClearCacheRequest(CacheTarget.All))
                Logger("mobile.storage", logs).info("storage.pressure_trim", mapOf("success" to (result is Outcome.Success).toString()))
            }
        }
    }
    override suspend fun taskConcurrencyLimit(ref: TaskRef): Outcome<Int> = mutex.withLock {
        if (!executionAllowed(ref.scope)) return@withLock Outcome.Failure(ProtocolFailure.Unauthenticated)
        val current = active?.takeIf { it.session.account.scope == ref.scope }
        val loaded = if (current != null) current.tasks.get(ref) else {
            val saved = (sessions.load(ref.scope) as? Outcome.Success)?.value
                ?: return@withLock Outcome.Failure(ProtocolFailure.Unauthenticated)
            val session = AccountSession(saved.account, UUID.randomUUID().toString(), SessionMode.ONLINE)
            val handle = when (val opened = accounts.open(session)) {
                is Outcome.Failure -> return@withLock opened
                is Outcome.Success -> opened.value
            }
            try {
                val database = AccountDatabase.open(context, handle.locations)
                try { AndroidTaskStore(ref.scope, database, checkOpen = {}).get(ref) }
                finally { withContext(NonCancellable + Dispatchers.IO) { database.close() } }
            } finally { withContext(NonCancellable) { handle.close() } }
        }
        when (loaded) {
            is Outcome.Failure -> loaded
            is Outcome.Success -> {
                val task = loaded.value ?: return@withLock Outcome.Failure(ProtocolFailure.NotFound)
                if (task.isPhotoBackupTask() && backupHold(ref.scope).pendingStop != null) return@withLock Outcome.Failure(ProtocolFailure.Cancelled)
                if (task.state in setOf(TaskState.PAUSED, TaskState.CANCELLED, TaskState.SUCCEEDED, TaskState.FAILED,
                        TaskState.RECONCILIATION_REQUIRED, TaskState.ORPHANED)) return@withLock Outcome.Failure(ProtocolFailure.Cancelled)
                Outcome.Success(task.request.limits.maxConcurrentJobs)
            }
        }
    }
    override suspend fun openTaskEnvironment(ref: TaskRef): Outcome<AndroidTaskEnvironment> = mutex.withLock {
        if (!executionAllowed(ref.scope)) return@withLock Outcome.Failure(ProtocolFailure.Unauthenticated)
        val executionId = UUID.randomUUID().toString()
        val job = currentCoroutineContext().job
        val factory = taskExecutor
        val saved = when (val result = sessions.load(ref.scope)) { is Outcome.Failure -> return@withLock result; is Outcome.Success -> result.value ?: return@withLock Outcome.Failure(ProtocolFailure.Unauthenticated) }
        val validCredential = saved.credential?.let { credentials.read(ref.scope, it) }
        val online = validCredential is Outcome.Success && validCredential.value != null && saved.permits(System.currentTimeMillis())
        val session = AccountSession(saved.account, UUID.randomUUID().toString(), if (online) SessionMode.ONLINE else SessionMode.OFFLINE)
        val resources = when (val result = open(session)) { is Outcome.Failure -> return@withLock result; is Outcome.Success -> result.value }
        if (ref.id == TASK_QUEUE_REF && backupControlStore.getBoolean(AndroidTaskScheduler.scopeTag(ref.scope) + "-system-stop", false)) {
            val paused = pauseSessionTasks(resources.tasks, resources.notifications)
            if (paused is Outcome.Failure) { resources.close(); return@withLock paused }
            backupControlStore.edit().remove(AndroidTaskScheduler.scopeTag(ref.scope) + "-system-stop").commit()
        }
        val hold = backupHold(ref.scope)
        if (hold.pendingStop != null) {
            val stopped = if (ref.id != TASK_QUEUE_REF && stoppingBackup == ref.scope) {
                // A live stop owns the batch. Do not repeat it for each unrelated file.
                when (val row = resources.tasks.get(ref)) {
                    is Outcome.Failure -> row
                    is Outcome.Success -> if (row.value?.isPhotoBackupTask() == true)
                        Outcome.Failure(ProtocolFailure.Cancelled) else Outcome.Success(Unit)
                }
            } else restoreBackupStop(resources.tasks, hold)
            if (stopped is Outcome.Failure) { withContext(NonCancellable) { resources.close() }; return@withLock stopped }
        }
        val executor = try {
            if (online && factory != null) factory(resources) else if (online) resources.taskExecutor() ?: object : TaskExecutor {
                override suspend fun execute(record: TaskRecord, checkpoint: suspend (TaskCheckpoint, TransferProgress) -> Unit) =
                    TaskExecutionResult.Blocked(TaskState.WAITING_AUTHENTICATION, "authentication_required")
            } else object : TaskExecutor {
                override suspend fun execute(record: TaskRecord, checkpoint: suspend (TaskCheckpoint, TransferProgress) -> Unit) =
                    if (!online) TaskExecutionResult.Blocked(TaskState.WAITING_AUTHENTICATION, "authentication_required")
                    else TaskExecutionResult.Failed("protocol_adapter_not_configured", false)
            }
        } catch (error: Exception) { withContext(NonCancellable) { resources.close() }; throw error }
        val taskRoute = taskRoutes.status(ref)
        if (online && ref.id != TASK_QUEUE_REF) resources.lifetime.launch {
            observeTailcatPaths(ref.scope, taskRoute.active.map { it.route }, resources::tailcatPath).collect { sample ->
                if (taskRoutes.observePath(ref, sample)) resources.notifications.refreshBackupActivity(ref.scope)
            }
        }
        executions[executionId] = Execution(ref.scope, job, resources, task = ref)
        if (ref.id == TASK_QUEUE_REF && active == null) observePhotoActivity(resources)
        Outcome.Success(object : AndroidTaskEnvironment {
            override val store = resources.tasks
            override val center = resources.taskCenter
            override val executor = executor
            override val taskNetwork = resources.taskNetwork
            override val notifications = resources.notifications
            override val networks = resources.networks
            override val routes = taskRoute
            override val logger = Logger("mobile.tasks", logs)
            override suspend fun close() { try { resources.close() } finally { taskRoutes.clear(ref); executions.remove(executionId) } }
        })
    }
    // Start collectors only after every dependency and lock above has been initialized.
    init {
        lifetime.launch {
            var channelLanguage: String? = null
            appStore.observe()
                .catch { Logger("mobile.app", logs).warn("app.store_observe_failed") }
                .collect {
                    locale.apply(it.localeTag)
                    val context = locale.context()
                    val language = context.resources.configuration.locales.toLanguageTags()
                    if (channelLanguage != language) {
                        AndroidTaskNotifications.refreshChannelName(context, Logger("mobile.notifications", logs))
                        channelLanguage = language
                    }
                    currentAccount()?.let { account -> account.notifications.refreshLanguage(account.session.account.scope) }
                }
        }
    }
    init {
        lifetime.launch {
            val handled = mutableSetOf<AuthorizationStatus>()
            authorization.states.collect { states ->
                for (status in states.values) if (status.state != AuthorizationState.ALLOWED && handled.add(status)) {
                    try { stopForAuthentication(status) }
                    catch (cancel: CancellationException) { throw cancel }
                    catch (_: Exception) { Logger("mobile.session", logs).error("session.authentication_stop_failed") }
                }
            }
        }
    }
}
