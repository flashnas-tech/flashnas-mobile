@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hea.cli.mobile.client

import com.hea.cli.common.scope.*
import com.hea.cli.common.session.*
import com.hea.cli.fs.*
import com.hea.cli.mobile.app.*
import com.hea.cli.mobile.miniapp.*
import com.hea.cli.common.routing.ReplaySafety
import kotlinx.serialization.json.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.withLock
import platform.CoreGraphics.*
import platform.Foundation.*
import platform.UIKit.UIDevice
import platform.UIKit.UIImage

interface IosRecordingPresenter {
    fun show(source: IosVideoSource): Boolean
    fun showLive(source: IosCameraLiveSource): Boolean
    fun showLocal(path: String): Boolean
    fun closePlayer()
}

class IosVideoSource internal constructor(
    val original: RemoteContent,
    val mime: String,
    private val resolve: suspend (Boolean) -> RemoteContent,
) {
    @Throws(Exception::class)
    suspend fun content(compatible: Boolean): RemoteContent = resolve(compatible)
}

class IosCameraLiveSource internal constructor(
    val sessionId: String,
    private val load: suspend (String) -> NSData,
    private val release: suspend () -> Unit,
) {
    private var open = true
    internal val prepared = CompletableDeferred<Boolean>()
    fun playerReady() { if (open) prepared.complete(true) }

    @Throws(Exception::class)
    suspend fun read(name: String): NSData {
        check(open)
        return load(name).also { check(open) }
    }

    fun close() {
        if (!open) return
        open = false
        prepared.complete(false)
        CoroutineScope(Dispatchers.Main.immediate).launch {
            // A disconnected NAS expires its own viewing lease.
            try { release() } catch (_: Exception) { }
        }
    }
}

class IosTrashPage(val items: List<ClientTrashEntry>, val hasMore: Boolean)
class IosSystemTrashPage(val items: List<ClientSystemTrashEntry>, val hasMore: Boolean)

class IosClientImage(val image: UIImage, val offlineAvailable: Boolean)

/** A presentation lease: native image decoding retains the owning store until release. */
class IosContentFile
internal constructor(
    val path: String,
    val offlineAvailable: Boolean,
    val source: String,
    private val resource: FsResource,
    private val fs: IosFileSystem,
    private val owner: AppleFsStore,
    private val lease: AppleCacheLease,
) {
    @Throws(Exception::class)
    suspend fun release() = withContext(NonCancellable) { try {fs.release(resource)} finally {lease.close()} }
}

/**
 * iOS business SDK composition. Swift owns presentation; credentials never cross this boundary.
 * State and session transitions are confined to the main dispatcher, IO runs on native workers.
 */
class IosRemoteClient(
    private val storage: IosPlatformStorage,
    private val logs: IosDiagnosticLogs,
) {
    private val localDiscovery = (platform.Foundation.NSBundle.mainBundle.objectForInfoDictionaryKey("MobileClientBrand") as? Map<*, *>)?.get("id") == "flashnas"
    private val savedComputers = AppleSavedComputers(storage)
    private val localFiles = AppleLocalRemoval(storage)
    private var removingLocalData = false
    private val savedAccounts = PersistentAccountSessions(AppleSessionIndex(storage), AppleCredentialStore(), ::uuid)
    var recoveryState: SessionRecoveryState = SessionRecoveryState.NONE
        private set
    /** Identity of the exact failed restore; never credentials or a global last-login fallback. */
    private data class RecoverySnapshot(val account: ClientSession, val root: String?)
    private var recoverySnapshot: RecoverySnapshot? = null
    val recoveryAccount: ClientSession? get() = recoverySnapshot?.account
    private val authorization = AccountAuthorization(::nowMillis)
    private val lifecycle = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var protectedRequests: AuthorizedRequests? = null
    private var authorizationStatus: AuthorizationStatus? = null
    private var savedGrant: StoredAccount? = null
    private var tailcatRefresh: Job? = null
    private var tailcatMonitor: Job? = null
    private val connectionForeground = MutableStateFlow(true)
    private val connectionNetwork = MutableStateFlow(uuid())
    private val connectionFailures = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private var appCloud = ""
    val discovery = IosDiscovery(logs) { storage.legalNetwork.allowed }
    private var discoveryObserver: Job? = null
    fun configureConnectionMaintenance(cloudRPC: String, serviceType: String) {
        appCloud = cloudRPC; discovery.configure(serviceType)
    }
    var cachedSessionVerified: ((ClientSession) -> Unit)? = null
    var authorizationRequired: ((ClientSession, String) -> Unit)? = null
    var activeTailcatPath: TailcatPath = TailcatPath.UNKNOWN
        private set
    var connectionChanged: ((ClientSession?, ClientEndpoint?) -> Unit)? = null
    @Throws(Exception::class)
    suspend fun refreshConnection() = operation {
        remote?.refreshConnection()
        refreshTailcatConnection()
        Unit
    }
    private val accountContext = IosAccountContext()
    private val gate = RpcPriorityGate()
    private val wire = AppleNetwork(gate, logs) { storage.legalNetwork.allowed }
    private val protocol = ServerClientProtocol(wire)
    private val cloudEndpoint = RuntimeCloudEndpoint()
    var serverInfo: ClientServerInfo? = null
        private set(value) {
            field = value
            if (value != null) cloudEndpoint.accept(value)
        }
    var personalRoot: String? = null
        private set
    var needsPasswordChange: Boolean = false
        private set
    private val accountApi = ServerAccountApi { method, params, replay ->
        (remote ?: fail("unauthenticated")).authenticated(method, params, replay)
    }
    private var candidates = emptyList<ClientEndpoint>()
    private class FirstTarget(val found: DiscoveredServer, val checkCloud: () -> Unit, val imported: Boolean = false) { var verified = false }
    private var firstTarget: FirstTarget? = null
    private var discoveryGeneration = 0L
    private fun clearFirstTarget() { firstTarget = null; discoveryGeneration++ }
    private fun checkFirstTarget(target: FirstTarget) {
        if (firstTarget !== target) fail("session_closed")
        if (!target.verified) target.checkCloud()
    }
    private fun firstContact(target: FirstTarget) = AppleFirstContact(target.found, wire, gate, logs,
        { checkFirstTarget(target) }, { storage.legalNetwork.allowed })
    private var remote: AppleFsRemote? = null
    private var store: AppleFsStore? = null
    private var spaceCatalogOwner: SpaceCatalogSnapshots? = null
    private var recentDestination: ClientRecentDestination? = null
    private var fs: IosFileSystem? = null
    private var backupConfiguration: AppleBackupConfiguration? = null
    private var downloadTasks: AppleDownloadTasks? = null
    private var downloadsClosing: Deferred<Unit>? = null
    private val downloadsLock = kotlinx.coroutines.sync.Mutex()
    private var downloadsForeground = true
    internal var syncInteraction: AppleSyncInteraction? = null
    fun configureSyncPicker(picker: IosSyncPicker) {
        check(syncRuntime == null) { "sync_already_configured" }
        syncInteraction = AppleSyncPickerInteraction(picker)
        resumeSync()
    }
    private var syncRuntime: AppleSyncRuntime? = null
    private var syncClosing: Deferred<Unit>? = null
    private var syncResume: Job? = null

    private fun stopSync() {
        syncResume?.cancel(); syncResume = null
        val old = syncRuntime ?: return
        syncRuntime = null; old.detach()
        val previous = syncClosing
        syncClosing = lifecycle.async {
            // Even if a preceding close failed, still release this generation's local resources.
            try { previous?.await() } finally { old.close() }
        }
    }

    private suspend fun savedSyncTransport(
        saved: StoredAccount, reference: CredentialRef, ensureCurrent: () -> Unit, valid: () -> Boolean,
    ): Pair<AppleFsRemote, AuthorizedRequests> {
        val token = savedAccounts.token(saved, nowMillis())
        val status = authorization.bind(saved.scope, token, saved.session.expiresAtEpochMillis)
        val requests = AuthorizedRequests(AccountAuthorizationLease(status, authorization),
            { clientAuthorizationFailure(it as? ClientException, true) }) { state ->
            if (state == AuthorizationState.PASSWORD_CHANGE_REQUIRED) savedAccounts.restrictGrant(saved.scope, reference)
            else savedAccounts.invalidateGrant(saved.scope, reference)
        }
        val value = clientSession(saved, false)
        val candidates = savedAccounts.savedCard(saved.scope)?.let { cardEndpoints(it, value.deviceId, wire::origin) }.orEmpty()
        val transport = saved.tailcatCredential?.let {
            AppleTailcatAccount(saved.scope, value.candidate.address, gate, logs, ensureCurrent,
                { savedAccounts.tailcatConnection(saved.scope, reference, ensureCurrent) }, { storage.legalNetwork.allowed })
        }
        val owner = AppleFsRemote(value, token, wire, AppleFsStore(saved.scope, storage.durable), logs, gate,
            candidates, storage.temporary, requests, valid = valid, tailcat = transport, foreground = connectionForeground)
        return owner to requests
    }

    /** Use the confirmed login even after closing the foreground runtime. The normal
     * shared member channel is read-only and never receives this mutation capability. */
    private suspend fun disconnectRemovalSync(saved: StoredAccount, links: Set<RemovalSyncLink>) {
        val reference = saved.session.credential ?: fail("authentication_required")
        val generation = epoch
        fun valid() = removingLocalData && epoch == generation && storage.legalNetwork.allowed
        fun ensureCurrent() { check(valid()) { "session_closed" } }
        suspend fun validate() {
            ensureCurrent()
            val now = checkNotNull(savedAccounts.find(saved.scope))
            check(now.sameLogin(saved) && now.tailcatCredential == saved.tailcatCredential &&
                now.session.permits(nowMillis())) { "authentication_required" }
        }
        validate()
        val (owner, requests) = savedSyncTransport(saved, reference, ::ensureCurrent, ::valid)
        try {
            val removalWire = AccessWire { method, params, mutation ->
                check(if (mutation) method == "sync.revoke" else method == "sync.list" || method == "sync.status")
                validate()
                owner.authenticated(method, params, if (mutation) ReplaySafety.NON_REPLAYABLE else ReplaySafety.READ_ONLY)
                    .also { validate() }
            }
            checkNotNull(withTimeoutOrNull(30_000L) { removalWire.disconnectRemovalLinks(links) { uuid() } })
        } finally {
            try { requests.close() } finally { owner.close().join() }
        }
    }

    private fun syncOwner(): AppleSyncRuntime? {
        if (removingLocalData) fail("session_closed")
        syncRuntime?.let { return it }
        val interaction = syncInteraction ?: return null
        val current = session ?: fail("unauthenticated")
        val adapter = remote ?: fail("unauthenticated")
        val previous = syncClosing
        fun ensureCurrent() {
            if (session?.generation != current.generation || remote !== adapter || !downloadsForeground)
                fail("session_closed")
            if (needsPasswordChange || recoveryState == SessionRecoveryState.AUTHENTICATION_REQUIRED)
                fail("authentication_required")
            if (!storage.legalNetwork.allowed) fail("consent_required")
        }
        ensureCurrent()
        val syncWire = AccessWire { method, params, mutation ->
            ensureCurrent()
            if (current.offline || !adapter.hasVerifiedRoute()) fail("online_required")
            try {
                adapter.authenticated(method, params, if (mutation) ReplaySafety.NON_REPLAYABLE else ReplaySafety.READ_ONLY)
                    .also { ensureCurrent() }
            } catch (error: ClientException) {
                if (method == "sync.status" && error.detail == "1003" &&
                    params.keys == setOf("folderId", "enrollmentId", "serverDeviceId")) throw SyncSessionMemberMissing()
                if (error.detail == "1005") throw SyncRevisionConflict()
                throw error
            }
        }
        val active = AccountScope(ServerIdentity(current.deviceId), current.userId)
        fun nativeFor(scope: AccountScope) = AppleSyncNative(scope, storage.durable, interaction, ::ensureCurrent, logs,
            syncAccount = { if (scope == active) adapter.syncTransport() else null })
        suspend fun member(saved: StoredAccount): AppleSyncMember {
            val reference = saved.session.credential ?: fail("authentication_required")
            suspend fun validate() {
                ensureCurrent()
                val grant = savedAccounts.find(saved.scope)?.session ?: fail("session_closed")
                if (grant.credential != reference || !grant.permits(nowMillis())) fail("authentication_required")
            }
            validate()
            if (saved.scope == active) {
                check(reference == savedGrant?.session?.credential) { "session_closed" }
                return AppleSyncMember(adapter, null, ::validate)
            }
            val (owner, requests) = savedSyncTransport(saved, reference, ::ensureCurrent) {
                session?.generation == current.generation && downloadsForeground && storage.legalNetwork.allowed
            }
            return AppleSyncMember(owner, requests, ::validate)
        }
        val local = nativeFor(active)
        val native = if (local.available && !current.offline) AppleSharedSync(active, local, storage.durable,
            interaction, ::ensureCurrent, savedAccounts::accounts, ::nativeFor, ::member) else local
        return AppleSyncRuntime(syncWire, native, ::ensureCurrent, beforeOperation = { previous?.await() })
            .also { syncRuntime = it }
    }

    private fun resumeSync() {
        syncResume?.cancel()
        val current = session ?: return
        if (current.offline || !downloadsForeground || syncInteraction == null || needsPasswordChange ||
            recoveryState == SessionRecoveryState.AUTHENTICATION_REQUIRED || !storage.legalNetwork.allowed) return
        syncResume = lifecycle.launch {
            try { if (session?.generation == current.generation) syncOwner()?.resume() }
            catch (error: CancellationException) { throw error }
            catch (_: Exception) { logs.event("ios.sync.resume_failed", "WARN", emptyMap()) }
        }
    }
    private var backupBackgroundWindow = false
    var downloadFailed: ((String) -> Unit)? = null
    var downloadProblemsCleared: (() -> Unit)? = null
    var albumImportPublished: ((String, String, String) -> Unit)? = null
    var backgroundRecordingCompleted: ((String) -> Unit)? = null

    private fun stopDownloads(authentication: Boolean = false) {
        val old = downloadTasks ?: return
        downloadTasks = null
        val previous = downloadsClosing
        downloadsClosing = lifecycle.async {
            previous?.await()
            old.close(authentication)
        }
    }
    private suspend fun downloadsOwner(batchContext: FileMutationContext? = null): AppleDownloadTasks = downloadsLock.withLock {
        // A batch waiting for this lock must not initialize the newly selected account's owner.
        batchContext?.let { checkBatchCurrent(it) }
        val value = session ?: fail("unauthenticated")
        downloadsClosing?.await()
        if (session?.generation != value.generation) fail("session_closed")
        batchContext?.let { checkBatchCurrent(it) }
        downloadTasks?.let { return@withLock it }
        val owner = AppleDownloadTasks.open(AccountScope(ServerIdentity(value.deviceId),value.userId),
            storage.durable, fs ?: fail("unauthenticated"), store ?: fail("unauthenticated"),
            canExecute = { session?.generation == value.generation && !value.offline && !needsPasswordChange && recoveryState != SessionRecoveryState.AUTHENTICATION_REQUIRED },
            failed = { id -> if (session?.generation == value.generation) downloadFailed?.invoke(id) },
            problemsCleared = { if (session?.generation == value.generation) downloadProblemsCleared?.invoke() },
            albumPublished = { id, result ->
                if (session?.generation == value.generation)
                    albumImportPublished?.invoke(value.generation, id, result)
            },
            recordingPublished = {
                if (localDiscovery && !downloadsForeground && session?.generation == value.generation)
                    backgroundRecordingCompleted?.invoke(value.generation)
            },
            logger = com.hea.cli.common.logging.Logger("ios.tasks", logs),
            contentPublished = (albumSnapshots ?: fail("unauthenticated"))::contentChanged)
        try {
            currentCoroutineContext().ensureActive()
            if (session?.generation != value.generation || batchContext != null && !batchIsCurrent(batchContext))
                fail("session_closed")
        } catch (error: Exception) {
            // Until publication, stopDownloads cannot see this owner. Finish its cleanup even on cancellation.
            try { withContext(NonCancellable) { owner.close() } }
            catch (cleanup: Exception) { error.addSuppressed(cleanup) }
            throw error
        }
        owner.attachBackup(backupConfiguration ?: fail("unauthenticated"),remote ?: fail("unauthenticated")) {
            if(session?.generation!=value.generation) fail("session_closed")
        }
        downloadTasks = owner
        owner.setForeground(downloadsForeground)
        owner
    }
    fun setDownloadsForeground(active: Boolean) {
        downloadsForeground = active
        connectionForeground.value = active
        discovery.foreground(active)
        if (!active) { tailcatRefresh?.cancel(); tailcatRefresh = null }
        downloadTasks?.setForeground(active || backupBackgroundWindow)
        if (active) resumeSync() else stopSync()
    }
    fun downloadChanges(): Flow<Unit> = flow {
        val owner = downloadsOwner()
        owner.changes().collect { emit(Unit) }
    }.catch { error ->
        if (error is CancellationException) throw error
        logs.event("ios.tasks.observe_failed", "ERROR", emptyMap())
        emit(Unit)
    }.flowOn(Dispatchers.Main)
    @OptIn(kotlinx.coroutines.FlowPreview::class)
    fun uploadPublicationChanges(): Flow<IosUploadCompletion> = flow {
        val owner = downloadsOwner()
        owner.publicationChanges().collect { emit(it) }
    }.catch { error ->
        if (error is CancellationException) throw error
        logs.event("ios.uploads.observe_failed", "ERROR", emptyMap())
    }.flowOn(Dispatchers.Main)
    @Throws(Exception::class)
    suspend fun downloadReceipt(id: String): String = operation { downloadsOwner().receiptPhase(id) }
    @Throws(Exception::class)
    suspend fun downloadTasks(page: Int, filter: String, kind: String): IosDownloadPage = operation { downloadsOwner().page(page,filter,kind) }
    @Throws(Exception::class)
    suspend fun importAlbums(ids: List<String>, names: List<String>, expectedSession: String): String = operation {
        checkReadSession(expectedSession)
        require(ids.isNotEmpty() && ids.size == names.size)
        val owner = downloadsOwner()
        checkReadSession(expectedSession)
        if (IosPhotoBrowser.access() == "not_determined") IosPhotoBrowser.requestAccess()
        checkReadSession(expectedSession)
        if (IosPhotoBrowser.access() !in listOf("full","limited")) fail("photo_album_access_denied")
        val api = albumApi(requireRemote = true)
        owner.importAlbums(ids.zip(names)) { album, number ->
            checkReadSession(expectedSession)
            api.media(album, number, false).also { checkReadSession(expectedSession) }
        }
    }
    @Throws(Exception::class)
    suspend fun downloadAlbum(id: String, name: String): Int = operation {
        val value = session ?: fail("unauthenticated")
        val owner = downloadsOwner()
        if (session?.generation != value.generation) fail("session_closed")
        owner.enqueuePayload(albumArchiveDownload(id, name), uuid())
        1
    }
    @Throws(Exception::class)
    suspend fun enqueueDownload(path: String, directory: Boolean = false, fileName: String? = null): String = operation { downloadsOwner().enqueue(path,directory,fileName) }
    @Throws(Exception::class)
    suspend fun controlDownload(id: String, action: String, expectedSession: String) = operation {
        checkReadSession(expectedSession)
        val owner = downloadsOwner()
        checkReadSession(expectedSession)
        owner.control(id,action)
    }

    @Throws(Exception::class)
    suspend fun removeTaskHistory(ids: List<String>, filter: String, kind: String, expectedSession: String) = operation {
        checkReadSession(expectedSession)
        val owner = downloadsOwner()
        checkReadSession(expectedSession)
        owner.removeHistory(ids,filter,kind)
    }

    @Throws(Exception::class)
    suspend fun backupConfiguration():IosBackupConfiguration = operation {
        downloadsOwner().backup?.checkpoint()
        (backupConfiguration ?: fail("unauthenticated")).load()
    }
    @Throws(Exception::class)
    suspend fun selectBackupTag(tag:String):IosBackupConfiguration = operation {
        downloadsOwner().backup?.stopScanning()
        (backupConfiguration ?: fail("unauthenticated")).select(tag)
    }
    @Throws(Exception::class)
    suspend fun saveBackupConfiguration(root:String,albums:List<String>,automatic:Boolean,chargingOnly:Boolean):IosBackupConfiguration = operation {
        downloadsOwner().backup?.stopScanning()
        val value=(backupConfiguration ?: fail("unauthenticated")).save(root,albums,automatic,chargingOnly)
        downloadsOwner().backup?.configurationSaved()
        value
    }

    @Throws(Exception::class)
    suspend fun savePhotoBackupNetwork(wifiOnly: Boolean, expectedSession: String) = operation {
        checkReadSession(expectedSession)
        val backup = downloadsOwner().backup ?: fail("unauthenticated")
        checkReadSession(expectedSession)
        backup.saveNetwork(wifiOnly)
        checkReadSession(expectedSession)
    }

    @Throws(Exception::class)
    suspend fun startBackup() = operation {downloadsOwner().backup?.start();Unit}
    @Throws(Exception::class)
    suspend fun controlBackup(action:String) = operation {downloadsOwner().backup?.control(action);Unit}
    @Throws(Exception::class)
    suspend fun backupStatus():IosBackupStatus = operation {downloadsOwner().backup?.status() ?: fail("unauthenticated")}

    val backupScanning: Boolean get() = downloadTasks?.backup?.scanning == true
    val backupHeadline: String? get() = downloadTasks?.backup?.headline

    @Throws(Exception::class)
    suspend fun localBackupAutomatic(expectedSession: String): Boolean = operation {
        checkReadSession(expectedSession)
        val enabled = (backupConfiguration ?: fail("unauthenticated")).localAutomatic()
        checkReadSession(expectedSession)
        enabled
    }

    @Throws(Exception::class)
    suspend fun automaticBackupEnabled():Boolean = operation {
        val policy=backupConfiguration?.policy()
        policy!=null && com.hea.cli.mobile.backup.BackupTrigger.SYSTEM_BACKGROUND in policy.conditions.triggers
    }
    @Throws(Exception::class)
    suspend fun runBackupBackgroundWindow() = operation {
        val owner=downloadsOwner()
        backupBackgroundWindow=true;owner.setForeground(true)
        try {
            owner.backup?.automaticWindow()
            while(true) {
                currentCoroutineContext().ensureActive()
                val state=owner.backup?.status() ?: break
                if(state.paused || state.error!=null || state.completed+state.failed>=state.total) break
                delay(1000)
            }
        } finally {withContext(NonCancellable) {backupBackgroundWindow=false;owner.setForeground(downloadsForeground)}}
    }

    private val personalSetup = PersonalSetupProgress()
    private var session: ClientSession? = null
        set(value) {
            if (field?.generation != value?.generation) personalSetup.clear()
            field = value
        }
    val currentSession: ClientSession? get() = session
    private var contentSearch: ClientSearch? = null
    private val operations = mutableSetOf<Job>()
    private var epoch = 0L
    private val transitions = kotlinx.coroutines.sync.Mutex()
    private suspend fun <T> transition(block: suspend () -> T): T = operation { transitions.withLock { block() } }
    private var albumQueryID = ""
    private var albumQueryJob: Job? = null
    private var albumSnapshots: QuerySnapshots? = null
    private var galleryImports: GalleryImportMonitor? = null
    private var miniQueryCache: MiniQueryCache? = null
    private val miniBridges = mutableMapOf<String, MiniBridge>()
    private val miniRecordingPlayers = mutableMapOf<String, IosRecordingPresenter>()
    private fun closeMiniContainers() {
        galleryImports?.close(); galleryImports = null
        albumSnapshots = null
        miniQueryCache = null
        miniRecordingPlayers.values.forEach { it.closePlayer() }; miniRecordingPlayers.clear()
        miniBridges.values.forEach { it.close() }; miniBridges.clear()
    }
    // Ordinary 384px previews must not evict a whole year viewport. Keep the
    // combined 24 MiB budget and let iOS reclaim both pools on memory pressure.
    private val previews = NSCache().apply {
        totalCostLimit = 6uL * 1024uL * 1024uL
    }
    private val microTiles = NSCache().apply {
        countLimit = 4096uL
        totalCostLimit = 18uL * 1024uL * 1024uL
    }
    private fun thumbnailPool(tiny: Boolean) = if (tiny) microTiles else previews
    private var imageEpoch = 0L
    private val thumbnailPermits = kotlinx.coroutines.sync.Semaphore(IMAGE_DECODE_SLOTS)
    private fun newImageScope() = CoroutineScope(lifecycle.coroutineContext + SupervisorJob(lifecycle.coroutineContext.job))
    private var imageScope = newImageScope()
    private var timelineScope = newImageScope()
    private var timelines = AlbumTimelineCache(timelineScope)
    private var thumbnailRequests = com.hea.cli.common.storage.SharedRequests<String, UIImage>(imageScope)

    private fun closeAccountCaches() {
        timelineScope.cancel()
        timelineScope = newImageScope()
        timelines = AlbumTimelineCache(timelineScope)
        clearImages()
    }

    private fun clearImages(invalidateTimeline: Boolean = false) {
        if (invalidateTimeline) timelines.clear()
        imageEpoch++
        imageScope.cancel()
        imageScope = newImageScope()
        thumbnailRequests = com.hea.cli.common.storage.SharedRequests(imageScope)
        previews.removeAllObjects()
        microTiles.removeAllObjects()
    }

    private suspend fun <T> operation(block: suspend () -> T): T =
        withContext(Dispatchers.Main) {
            coroutineScope {
                val job = currentCoroutineContext().job
                operations.add(job)
                try {
                    block()
                } finally {
                    operations.remove(job)
                }
            }
        }

    // Synchronous lifecycle methods are called from the Swift @MainActor facade.
    fun cancelOperations() {
        clearFirstTarget()
        cloudEndpoint.cancelConnection()
        operations.toList().forEach { it.cancel() }
    }

    fun disconnect() {
        share = NasConnectionShare()
        epoch++
        discoveryObserver?.cancel(); discoveryObserver = null
        discovery.sessionActive(false)
        tailcatRefresh?.cancel(); tailcatRefresh = null
        tailcatMonitor?.cancel(); tailcatMonitor = null
        spaceCatalogOwner?.close(); spaceCatalogOwner = null
        recentDestination?.close(); recentDestination = null
        recoverySnapshot = null
        stopDownloads()
        stopSync()
        closeMiniContainers()
        closeAccountCaches()
        cancelOperations()
        protectedRequests?.let { group -> lifecycle.launch { group.close() } }; protectedRequests = null
        authorizationStatus = null; savedGrant = null
        backupConfiguration = null
        remote?.close()
        remote = null
        fs = null
        store = null
        session = null
        serverInfo = null
        activeTailcatPath = TailcatPath.UNKNOWN
        connectionChanged?.invoke(null, null)
        contentSearch = null
        personalRoot = null
        needsPasswordChange = false
        candidates = emptyList()
        accountContext.close()
        wire.reset()
        logs.event("ios.session.closed", "INFO", emptyMap())
    }

    fun close() {
        disconnect()
        discovery.close()
        wire.close()
    }

    private fun install(value: ClientSession, token: String, requests: AuthorizedRequests? = null, saved: StoredAccount? = null) {
        recoverySnapshot = null
        discoveryObserver?.cancel(); discoveryObserver = null
        discovery.sessionActive(false)
        tailcatRefresh?.cancel(); tailcatRefresh = null
        tailcatMonitor?.cancel(); tailcatMonitor = null
        stopDownloads()
        stopSync()
        if (!IosAccountContext().activate(value.deviceId, value.userId, value.userName))
            fail("invalid_response")
        closeMiniContainers()
        val local =
            AppleFsStore(
                AccountScope(ServerIdentity(value.deviceId), value.userId),
                storage.durable,
            )
        val adapter =
            AppleFsRemote(value, token, wire, local, logs, gate, candidates, storage.temporary, requests,
                valid = { session?.generation == value.generation },
                tailcat = saved?.takeIf { !value.offline && it.tailcatCredential != null }?.let { tailcatOwner(value, it) },
                networkChanged = {
                    if (session?.generation == value.generation) {
                        tailcatRefresh?.cancel(); tailcatRefresh = null
                        connectionNetwork.value = uuid()
                    }
                },
                connectionFailed = { if (session?.generation == value.generation) connectionFailures.tryEmit(Unit) },
                persistEndpoint = { endpoint ->
                    val captured = savedGrant ?: fail("session_closed")
                    val network = connectionNetwork.value
                    savedAccounts.rememberVerifiedServer(captured.scope, captured.session.credential ?: fail("session_closed"), endpoint = endpoint) {
                        if (session?.generation != value.generation || connectionNetwork.value != network)
                            throw CancellationException("session_closed")
                    }
                },
                foreground = connectionForeground,
                routeChanged = { endpoint, path ->
                    if (session?.generation == value.generation) {
                        activeTailcatPath = path
                        connectionChanged?.invoke(value, endpoint)
                    }
                },
                persistVerified = { result ->
                    val saved = savedGrant ?: fail("session_closed")
                    if (session?.generation != value.generation) fail("session_closed")
                    val verified = decodeAuthorizationVerification(result, saved.scope)
                    val root = result.obj("context").text("personalRoot").takeIf { it.isNotBlank() }?.let { SpacePaths.personalRoot(saved.scope.userId) }
                    val presentation = ClientAccountPresentation(result.obj("context").obj("user").text("nickname"),
                        result.obj("context").obj("server").text("displayName"))
                    if (!savedAccounts.renewGrant(saved.scope, saved.session.credential ?: fail("session_closed"), verified.expiresAt!!, root, presentation))
                        fail("session_closed")
                    if (session?.generation != value.generation) fail("session_closed")
                    serverInfo = decodeClientServerInfo(result.obj("context").obj("server"))
                    session = session?.copy(presentation = presentation)
                })
        protectedRequests?.let { group -> lifecycle.launch { group.close() } }
        protectedRequests = requests
        spaceCatalogOwner?.close(); spaceCatalogOwner = null
        recentDestination?.close(); recentDestination = null
        remote?.close()
        closeAccountCaches()
        accountContext.activate(value.deviceId, value.userId, value.userName)
        if (serverInfo?.deviceId != value.deviceId) serverInfo = null
        session = value
        activeTailcatPath = TailcatPath.UNKNOWN
        connectionChanged?.invoke(value, null)
        store = local
        recentDestination = local.recentDestination(value.generation)
        remote = adapter
        backupConfiguration = AppleBackupConfiguration(value,storage,adapter) {
            if(session?.generation != value.generation || remote !== adapter) fail("session_closed")
            if(value.offline) fail("online_required")
        }
        val scope = AccountScope(ServerIdentity(value.deviceId), value.userId)
        albumSnapshots = QuerySnapshots(AppleMiniQueryStore(scope, storage, albums = true)) {
            if (session?.generation != value.generation || remote !== adapter) fail("session_closed")
            if (needsPasswordChange || recoveryState == SessionRecoveryState.AUTHENTICATION_REQUIRED) fail("authentication_required")
        }
        spaceCatalogOwner = SpaceCatalogSnapshots(scope, value.generation, AppleSpaceCatalogStore(scope, storage)) {
            if (session?.generation != value.generation || remote !== adapter) fail("session_closed")
            if (value.offline) fail("authentication_required")
            ServerAccountApi { method, params, replay -> adapter.authenticated(method, params, replay) }.spaceCatalog()
        }
        fs = IosFileSystem(local, adapter, adapter, adapter, logs)
        fun checkSearchSession() {
            if (session?.generation != value.generation) fail("session_closed")
        }
        contentSearch = ClientSearch(ServerSearch(ServerAccountTransport { method, params, replay ->
            checkSearchSession()
            if (value.offline) fail("authentication_required")
            val result = try { adapter.authenticated(method, params, replay) }
            catch (error: ClientException) {
                when {
                    error.code == "unauthenticated" -> fail("authentication_required")
                    error.detail == "1002" -> fail("permission_denied")
                    else -> throw error
                }
            }
            checkSearchSession()
            result
        }), object : SearchHistoryStore {
            override suspend fun read(): List<String> {
                checkSearchSession()
                return local.searchHistory().also { checkSearchSession() }
            }
            override suspend fun write(values: List<String>) {
                checkSearchSession()
                local.saveSearchHistory(values)
                checkSearchSession()
            }
        })
    }

    private fun requireHttpCandidate(candidate: ClientEndpoint) {
        if (candidate.transport != com.hea.cli.protocol.common.EndpointTransport.HTTP) fail("connection_unavailable")
    }

    private fun tailcatOwner(value: ClientSession, saved: StoredAccount): AppleTailcatAccount {
        fun ensureCurrent() {
            if (session?.generation != value.generation) throw CancellationException("session_closed")
        }
        return AppleTailcatAccount(saved.scope, value.candidate.address, gate, logs, ::ensureCurrent,
            { savedAccounts.tailcatConnection(saved.scope, saved.session.credential, ::ensureCurrent) },
            { storage.legalNetwork.allowed })
    }

    @Throws(Exception::class)
    suspend fun addresses(refresh: Boolean): NasAddresses? = operation {
        val value = session ?: fail("session_closed")
        val scope = AccountScope(ServerIdentity(value.deviceId), value.userId)
        val adapter = remote
        val network = discovery.networkGeneration
        fun current() {
            if (session?.generation != value.generation || remote !== adapter) fail("session_closed")
            if (refresh && discovery.networkGeneration != network) fail("network_changed")
        }
        if (!refresh) return@operation savedAccounts.savedCard(scope)?.let(::addressDetails).also { current() }
        if (value.offline || adapter == null) fail("unavailable")
        val card = adapter.authenticated("remoteAccessor.connectionCard", fields())
        cardEndpoints(card, value.deviceId, wire::origin)
        val stored = savedAccounts.rememberCard(scope, card, ::current)
        current()
        adapter.replaceNasCandidates(cardEndpoints(stored, value.deviceId, wire::origin))
        addressDetails(stored)
    }

    @Throws(Exception::class)
    suspend fun editAddress(url: String, enabled: Boolean): NasAddresses = operation {
        val value = session ?: fail("session_closed")
        val adapter = remote ?: fail("session_closed")
        adapter.authenticated("remoteAccessor.setManualAddress", fields("url" to wire.origin(url, false), "enabled" to enabled), ReplaySafety.NON_REPLAYABLE)
        if (session?.generation != value.generation || remote !== adapter) fail("session_closed")
        addresses(true) ?: fail("unavailable")
    }

    private var share = NasConnectionShare()

    @Throws(Exception::class)
    suspend fun prepareShare(): NasShareResult = operation {
        val value = session ?: fail("authentication_required")
        val adapter = remote ?: fail("session_closed")
        val cache = share
        fun current() {
            if (session?.generation != value.generation || remote !== adapter || share !== cache) fail("session_closed")
            if (recoveryState == SessionRecoveryState.AUTHENTICATION_REQUIRED) fail("authentication_required")
        }
        current()
        if (value.offline) return@operation NasShareResult(cache.previous(value.generation) ?: fail("unavailable"), true)
        try {
            NasShareResult(cache.refresh(value.generation, value.deviceId, {
                adapter.authenticated("remoteAccessor.shareConnection", fields()).text("link")
            }, wire::origin, ::nowMillis, ::current) { card ->
                savedAccounts.rememberCard(AccountScope(ServerIdentity(value.deviceId), value.userId), card, ::current)
            }, false)
        } catch (e: Exception) {
            val unavailable = e is AppleTransportException ||
                (e is IllegalStateException && e.message in setOf("no_verified_endpoint", "network_changed")) ||
                (e is ClientException && e.code == "network_failed")
            if (!unavailable) throw e
            current()
            NasShareResult(cache.previous(value.generation) ?: throw e, true)
        }
    }

    fun p2pConnectionStates(expectedSession: String): Flow<P2pConnectionState> = flow {
        val value = session?.takeIf { it.generation == expectedSession } ?: return@flow
        emitAll(savedAccounts.connectionStates(ServerIdentity(value.deviceId))
            .takeWhile { session?.generation == expectedSession })
    }

    @Throws(Exception::class)
    suspend fun setP2pAuthorization(enabled: Boolean, expectedSession: String) = operation {
        checkReadSession(expectedSession)
        val value = session ?: fail("authentication_required")
        val saved = savedAccounts.find(AccountScope(ServerIdentity(value.deviceId), value.userId)) ?: fail("authentication_required")
        fun current() = checkReadSession(expectedSession)
        current()
        if (!enabled) {
            share = NasConnectionShare()
            tailcatRefresh?.cancel(); tailcatRefresh = null
            savedAccounts.clearServerConnection(saved.scope.server)
            current(); remote?.replaceTailcat(null)
            clearFirstTarget()
        } else {
            val adapter = remote ?: fail("authentication_required")
            savedAccounts.allowServerConnection(saved.scope.server, ::current)
            current()
            refreshTailcatConnection(saved, savedAccounts, ::current,
                { method, params -> adapter.authenticated(method, params) }, ::nowMillis) {
                current(); adapter.replaceTailcat(tailcatOwner(value, saved))
            }
        }
        current()
        savedAccounts.connectionState(saved.scope.server).also { current() }
    }

    /** Background optional metadata only; never component installation or activation. */
    private fun refreshTailcatConnection(): Job? {
        if (!connectionForeground.value) return null
        tailcatRefresh?.takeIf { it.isActive }?.let { return it }
        val value = session?.takeIf { !it.offline && !needsPasswordChange } ?: return null
        val saved = savedGrant ?: return null
        val adapter = remote ?: return null
        if (saved.session.credential == null) return null
        val network = connectionNetwork.value
        tailcatRefresh = lifecycle.launch {
            fun ensureCurrent() {
                if (!connectionForeground.value || !storage.legalNetwork.allowed || session?.generation != value.generation || remote !== adapter || connectionNetwork.value != network)
                    throw CancellationException("session_closed")
            }
            try {
                withTimeoutOrNull(1_500) {
                    // Recover a committed cache if a previous activation was cancelled.
                    if (!adapter.hasTailcat && savedAccounts.serverConnection(saved.scope.server) != null) {
                        ensureCurrent()
                        adapter.replaceTailcat(tailcatOwner(value, saved))
                    }
                    refreshTailcatConnection(saved, savedAccounts, ::ensureCurrent,
                        { method, params -> adapter.authenticated(method, params) }, ::nowMillis) {
                        adapter.replaceTailcat(tailcatOwner(value, saved))
                    }
                }
            } catch (error: CancellationException) { throw error }
            catch (_: Exception) {
                // Unsupported, disabled and temporary failures are not evidence to erase cached access.
                logs.event("ios.connection_material.unavailable", "DEBUG", emptyMap())
            }
            refreshNamedConnection(value, saved, adapter, ::ensureCurrent)
            if (recoveryState == SessionRecoveryState.CACHED) {
                try { withTimeoutOrNull(3_000) {
                    ensureCurrent()
                    val result = ServerAccountApi { method, params, replay ->
                        ensureCurrent(); adapter.authenticated(method, params, replay)
                    }.verifiedSession(saved.scope)
                    ensureCurrent()
                    acceptVerifiedRefresh(result)
                    ensureCurrent()
                    recoveryState = SessionRecoveryState.VERIFIED
                    cachedSessionVerified?.invoke(value)
                } } catch (error: CancellationException) { throw error }
                catch (_: Exception) { logs.event("ios.session.recovery_pending", "DEBUG", emptyMap()) }
            }
        }
        return tailcatRefresh
    }

    private suspend fun refreshNamedConnection(value: ClientSession, saved: StoredAccount,
        adapter: AppleFsRemote, ensureCurrent: () -> Unit) {
        try {
            withTimeoutOrNull(1_500) {
                ensureCurrent()
                val row = adapter.authenticated(ServerContract.BOOTSTRAP, fields())
                val info = decodeClientServerInfo(row.obj("server"))
                ensureCurrent()
                if (info.deviceId != value.deviceId) fail("identity_mismatch")
                savedAccounts.rememberVerifiedServer(saved.scope, saved.session.credential ?: fail("session_closed"),
                    info = info, ensureCurrent = ensureCurrent)
                ensureCurrent(); serverInfo = info
            }
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) { ensureCurrent() }
        try {
            ensureCurrent()
            if (localDiscovery || feedbackPlatform.usesLocalNasDiscovery()) {
                val card = adapter.authenticated("remoteAccessor.connectionCard", fields())
                cardEndpoints(card, value.deviceId, wire::origin)
                val stored = savedAccounts.rememberCard(saved.scope, card, ensureCurrent)
                val entries = cardEndpoints(stored, value.deviceId, wire::origin)
                ensureCurrent()
                adapter.replaceNasCandidates(entries)
                adapter.refreshConnection()
                return
            }
            val name = savedAccounts.accessName(saved.scope.server) ?: return
            val target = cloudEndpoint.capture(appCloud)
            if (target.address.isBlank()) return
            fun check() { ensureCurrent(); target.checkCurrent() }
            val candidates = withTimeoutOrNull(8_000) {
                ClientCloud(feedbackPlatform, target.address, feedbackPlatform.material(), ::check)
                    .resolve(name, value.deviceId, wire::origin)
            } ?: return
            check()
            adapter.mergeCandidates(candidates)
            adapter.refreshConnection()
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) { logs.event("ios.discovery.refresh_failed", "DEBUG", emptyMap()) }
    }

    private suspend fun installOnline(value: ClientSession, token: String, saved: StoredAccount, freshLogin: Boolean = false) {
        val status = authorization.activate(saved.scope, token, saved.session.expiresAtEpochMillis, saved.session.authorizationState)
        val requests = AuthorizedRequests(AccountAuthorizationLease(status, authorization), { error ->
            val failure = error as? ClientException
            clientAuthorizationFailure(failure, true)
        }) { state ->
            // Called after the common gate closes and other protected IO is cancelled.
            if (session?.generation == value.generation) {
                needsPasswordChange = state == AuthorizationState.PASSWORD_CHANGE_REQUIRED
                if (state == AuthorizationState.LOGIN_REQUIRED) {
                    recoveryState = SessionRecoveryState.AUTHENTICATION_REQUIRED
                }
                saved.session.credential?.let { reference ->
                    try {
                        if (state == AuthorizationState.PASSWORD_CHANGE_REQUIRED) savedAccounts.restrictGrant(saved.scope, reference)
                        else savedAccounts.invalidateGrant(saved.scope, reference)
                    } catch (_: Exception) { logs.event("ios.authorization.persist_failed", "ERROR", emptyMap()) }
                }
                if (session?.generation != value.generation) return@AuthorizedRequests
                stopDownloads(authentication = true)
                stopSync()
                miniRecordingPlayers.values.forEach { it.closePlayer() }; miniRecordingPlayers.clear()
                authorizationRequired?.invoke(value, state.name)
                logs.event("ios.authorization.required", "WARN", mapOf("state" to state.name))
            }
        }
        savedGrant = saved
        install(value, token, requests, saved)
        savedAccounts.savedCard(saved.scope)?.let { card ->
            remote?.replaceNasCandidates(cardEndpoints(card, value.deviceId, wire::origin))
        }
        authorizationStatus = status
        needsPasswordChange = saved.session.authorizationState == AuthorizationState.PASSWORD_CHANGE_REQUIRED
        if (freshLogin) {
            recoveryState = if (needsPasswordChange) SessionRecoveryState.PASSWORD_CHANGE_REQUIRED else SessionRecoveryState.VERIFIED
        }
        resumeSync()
        discovery.sessionActive(true)
        discoveryObserver?.cancel()
        discoveryObserver = lifecycle.launch {
            discovery.state.map { it.services }.distinctUntilChanged().collectLatest { services ->
                val network = discovery.networkGeneration
                fun check() {
                    ensureDiscoveryCurrent(value, network)
                }
                for (found in services.take(64)) {
                    try { withTimeoutOrNull(1_500) {
                        currentCoroutineContext().ensureActive(); check()
                        val info = decodeClientServerInfo(wire.rpc(found.candidate.address.trimEnd('/') + ServerContract.RPC,
                            ServerContract.BOOTSTRAP, fields()).obj("server"))
                        currentCoroutineContext().ensureActive(); check()
                        if (info.deviceId != value.deviceId) return@withTimeoutOrNull
                        val endpoint = found.candidate.copy(expectedDeviceId = value.deviceId)
                        savedAccounts.rememberVerifiedServer(saved.scope, saved.session.credential ?: fail("session_closed"),
                            info = info, endpoint = endpoint, ensureCurrent = ::check)
                        check(); serverInfo = info
                        remote?.mergeCandidates(listOf(endpoint))
                        remote?.refreshConnection()
                    } } catch (error: CancellationException) {
                        // A stale observation is not cancellation of the session observer.
                        // Actual collectLatest/session cancellation must still propagate.
                        currentCoroutineContext().ensureActive()
                    } catch (_: Exception) { logs.event("ios.discovery.probe_failed", "DEBUG", emptyMap()) }
                }
            }
        }
        tailcatMonitor = lifecycle.launch {
            monitorConnection(connectionForeground, connectionNetwork, connectionFailures) {
                if (session?.generation == value.generation) refreshTailcatConnection()?.join()
            }
        }
    }

    private fun ensureDiscoveryCurrent(value: ClientSession, network: String) {
        if (!connectionForeground.value || !storage.legalNetwork.allowed || session?.generation != value.generation ||
            discovery.networkGeneration != network) throw CancellationException("session_closed")
    }

    @Throws(Exception::class)
    fun openOffline(): ClientSession {
        if (removingLocalData) fail("session_changed")
        // A failed restore may have no active transport. Keep its root and identity together.
        // Never substitute another user's last login when a selected account lacks a root.
        val current = session
        val previous = current ?: recoveryAccount
        if (previous != null) {
            val previousRoot = (if (current != null) personalRoot else recoverySnapshot?.root)
                ?.takeIf { it.isNotBlank() } ?: fail("offline_account_missing")
            if (needsPasswordChange || previous.passwordChangeRequired) fail("password_change_required")
            ServerContract.target(previousRoot)
            storage.prepare()
            disconnect()
            val offline = previous.copy(generation = uuid(), offline = true, passwordChangeRequired = false)
            install(offline, "")
            personalRoot = previousRoot
            logs.event("ios.session.offline_opened", "INFO", emptyMap())
            return offline
        }
        // Only explicit, unscoped SDK callers can use the last verified login.
        disconnect()
        storage.prepare()
        val saved =
            AppleIO.readPlist("${storage.durable}/last-verified-account.plist")
                ?: fail("offline_account_missing")
        val candidate =
            ClientEndpoint(
                IosClientAddresses.origin(saved.text("address"), saved.bool("lan")),
                saved.bool("lan"),
                saved.text("deviceID"),
                transport = saved.text("transport").takeIf { it.isNotBlank() }
                    ?.let { com.hea.cli.protocol.common.EndpointTransport.valueOf(it) }
                    ?: com.hea.cli.protocol.common.EndpointTransport.HTTP,
            )
        val value =
            ClientSession(
                saved.text("deviceID"),
                saved.text("userID"),
                saved.text("userName"),
                candidate,
                uuid(),
                true,
                presentation = ClientAccountPresentation(saved.text("nickname"), saved.text("serverName")),
            )
        personalRoot = saved.text("personalRoot").takeIf { it.isNotEmpty() } ?: fail("offline_account_missing")
        ServerContract.target(personalRoot!!)
        install(value, "")
        logs.event("ios.session.offline_opened", "INFO", emptyMap())
        return value
    }

    @Throws(Exception::class)
    suspend fun accounts(): List<ClientSession> = operation {
        savedAccounts.accounts().map { clientSession(it, offline = true) }
    }

    @Throws(Exception::class)
    suspend fun savedDirectory(): IosSavedDirectory = transition {
        // Group and resolve names before the user filters the list. Never join separate reads.
        val (rows, names) = savedAccounts.directorySnapshot()
        val grouped = rows.groupBy { it.scope.server }
        val computers = savedComputers.all(rows).map { server ->
            val id = server.identity.deviceId
            val accounts = grouped[server.identity].orEmpty()
            val members = accounts.map { it.session.account }
            // A retained computer can have only a fallback ID. Never put it in parentheses.
            val device = accounts.firstNotNullOfOrNull { it.presentation.serverName?.trim()?.ifEmpty { null } }
                ?: server.displayName?.trim()?.takeUnless { it.isEmpty() || it == id }
            val service = names[id]?.trim()?.ifEmpty { null }
            val known = KnownComputer(server.copy(accessName = service, displayName = device), members)
            val labels = computerAccountRows(listOf(known), emptyMap(), null, null, "")
            IosSavedComputer(id, labels.firstOrNull()?.name ?: device ?: service ?: id,
                labels.mapNotNull { it.accountNumber }, service, device)
        }
        IosSavedDirectory(computers, rows.map { clientSession(it, offline = true) })
    }

    private fun ClientSession.scope() = AccountScope(ServerIdentity(deviceId), userId)

    private fun removal(copies: AppleRemovalCopies, stopping: suspend (AccountScope) -> Unit = { error("review_only") }) =
        LocalRemoval(savedAccounts, { device ->
            savedComputers.all(savedAccounts.accounts()).singleOrNull { it.identity == device }
        }, { scope -> localFiles.inspect(scope, copies) }, stopping,
            localFiles::erase, localFiles::eraseDevice, savedComputers::forget,
            disconnectSync = ::disconnectRemovalSync)

    private suspend fun review(device: ServerIdentity, scope: AccountScope?, copies: AppleRemovalCopies): IosRemovalReview {
        val start = epoch
        val plan = removal(copies).plan(device, scope)
        check(epoch == start)
        logs.event("ios.removal.review", "INFO", mapOf("reason" to plan.reviewCode(),
            "accounts" to plan.accounts.size.toString(), "whole" to plan.wholeDevice.toString()))
        return IosRemovalReview(plan, copies, start)
    }

    @Throws(Exception::class)
    suspend fun prepareRemoval(deviceId: String, userId: String?): IosRemovalReview = transition {
        val device = ServerIdentity(deviceId)
        review(device, userId?.let { AccountScope(device, it) }, AppleRemovalCopies())
    }

    @Throws(Exception::class)
    suspend fun saveRemovalFiles(request: IosRemovalReview, directory: NSURL): IosRemovalReview = transition {
        check(request.generation == epoch)
        val plan = request.plan
        val coordinator = removal(request.copies)
        for ((scope, files) in plan.reviews) {
            if (files.originals.none { it.verifiedCopy == null }) continue
            coordinator.checkForAction(plan, scope)
            localFiles.save(scope, files, request.copies, directory)
            check(request.generation == epoch)
        }
        review(plan.server.identity, plan.scopes.singleOrNull().takeUnless { plan.wholeDevice }, request.copies)
    }

    @Throws(Exception::class)
    suspend fun confirmRemoval(request: IosRemovalReview, stopPending: Boolean): IosRemovalOutcome = transition {
        val plan = request.plan
        check(request.generation == epoch && plan.canRemove && (!plan.needsTaskConsent || stopPending))
        val operation = currentCoroutineContext().job
        val coordinator = removal(request.copies) { scope ->
            // Keep the device visible until a whole-device removal commits, including partial failures.
            savedComputers.retain(plan.server)
            if (session?.scope() == scope || session == null && recoveryAccount?.scope() == scope) {
                val pending = operations.filterNot { it == operation }
                val readers = listOf(imageScope.coroutineContext.job, timelineScope.coroutineContext.job)
                operations.remove(operation)
                disconnect()
                recoveryState = SessionRecoveryState.NONE
                (pending + readers).joinAll()
            } else if (recoveryAccount?.scope() == scope) {
                recoverySnapshot = null
            }
            // Also drain a just-switched-out account before unlinking its task store or bookmarks.
            downloadsClosing?.await()
            syncClosing?.await()
        }
        removingLocalData = true
        // Inactive accounts can still participate in a shared root. Drain every live
        // member before erasing a registry entry or handing off the engine index.
        stopSync()
        try {
            syncClosing?.await()
            val result = coordinator.confirm(plan, stopPending)
            logs.event("ios.removal.finished", if (result.problem == null) "INFO" else "WARN",
                mapOf("reason" to (result.problem?.name ?: "ok"), "removed" to result.removed.size.toString(),
                    "forgotten" to (result.forgotten != null).toString()))
            IosRemovalOutcome(result)
        } finally { removingLocalData = false; resumeSync() }
    }

    @Throws(Exception::class)
    suspend fun selectedAccountPresentation(): ClientSession? = operation {
        savedAccounts.selected()?.let { clientSession(it, offline = true) }
    }

    private fun clientSession(stored: StoredAccount, offline: Boolean) = ClientSession(
        stored.scope.server.deviceId, stored.scope.userId, stored.session.account.user.userName,
        (stored.endpoint ?: fail("saved_address_missing")).let { it.copy(address = IosClientAddresses.origin(it.address, it.lan)) }, uuid(), offline,
        passwordChangeRequired = !offline && stored.session.authorizationState == AuthorizationState.PASSWORD_CHANGE_REQUIRED,
        presentation = stored.presentation)

    /** Caller must gate this on durable consent. Routes verify identity before sending a token. */
    @Throws(Exception::class)
    suspend fun restore(deviceId: String? = null, userId: String? = null): ClientSession? = transition {
        clearFirstTarget()
        recoverySnapshot = null
        val start = epoch
        val saved = if (deviceId != null && userId != null)
            savedAccounts.find(AccountScope(ServerIdentity(deviceId), userId)) else savedAccounts.selected()
        if (saved == null) { recoveryState = SessionRecoveryState.NONE; return@transition null }
        if (saved.session.authorizationState == AuthorizationState.PASSWORD_CHANGE_REQUIRED &&
            saved.session.permits(nowMillis(), passwordOperation = true)) {
            val token = savedAccounts.token(saved, nowMillis(), passwordOperation = true)
            currentCoroutineContext().ensureActive()
            if (epoch != start) throw CancellationException("session_changed")
            val current = currentCoroutineContext().job
            operations.filter { it != current }.forEach { it.cancel() }
            epoch++
            candidates = listOf(saved.endpoint ?: fail("saved_address_missing"))
            installOnline(clientSession(saved, false), token, saved)
            personalRoot = saved.personalRoot
            savedAccounts.select(saved.scope)
            recoveryState = SessionRecoveryState.PASSWORD_CHANGE_REQUIRED
            return@transition session
        }
        var installed = false
        fun clearAttempt() {
            if (!installed || epoch != start + 1) return
            discoveryObserver?.cancel(); discoveryObserver = null
            discovery.sessionActive(false)
            tailcatMonitor?.cancel(); tailcatMonitor = null
            tailcatRefresh?.cancel(); tailcatRefresh = null
            spaceCatalogOwner?.close(); spaceCatalogOwner = null
            recentDestination?.close(); recentDestination = null
            remote?.close(); remote = null; session = null; fs = null; store = null
            contentSearch = null; personalRoot = null; accountContext.close(); closeAccountCaches()
        }
        try {
            recoveryState = recoverSelectedSession(
                restoreGrant = {
                    val token = savedAccounts.token(saved, nowMillis())
                    currentCoroutineContext().ensureActive()
                    if (epoch != start) throw CancellationException("session_changed")
                    val current = currentCoroutineContext().job
                    operations.filter { it != current }.forEach { it.cancel() }
                    epoch++
                    candidates = listOf(saved.endpoint ?: fail("saved_address_missing"))
                    installOnline(clientSession(saved, false), token, saved)
                    installed = true
                    personalRoot = saved.personalRoot
                    true
                },
                refresh = {
                    val result = if (saved.personalRoot == null) verifiedCurrentSession(saved.scope)
                    else withTimeoutOrNull(3_000) { verifiedCurrentSession(saved.scope) } ?: fail("network_failed")
                    currentCoroutineContext().ensureActive()
                    acceptVerifiedRefresh(result)
                    savedAccounts.select(saved.scope)
                },
                classify = { error ->
                    val e = error as? ClientException
                    if (e?.code in setOf("credential_unavailable", "network_failed") || e?.remoteAccessFailure != null) SessionFailure.TEMPORARY
                    else sessionFailure(if (e?.code == "rpc_failed") e.detail else e?.code,
                        transportFailure = e == null)
                },
                invalidateGrant = {
                    if (!needsPasswordChange) saved.session.credential?.let { savedAccounts.invalidateGrant(saved.scope, it) }
                },
            )
            if (recoveryState == SessionRecoveryState.VERIFIED || installed && needsPasswordChange) {
                if (recoveryState == SessionRecoveryState.VERIFIED) refreshTailcatConnection()
                return@transition session
            }
            if (recoveryState == SessionRecoveryState.CACHED && installed && saved.personalRoot != null) {
                // A temporary outage is not the user's explicit offline choice. Keep the
                // scoped router/discovery alive while the file layer serves cached content.
                savedAccounts.select(saved.scope)
                currentCoroutineContext().ensureActive()
                if (epoch != start + 1) throw CancellationException("session_changed")
                refreshTailcatConnection()
                return@transition session
            }
            clearAttempt()
            if (recoveryState == SessionRecoveryState.AUTHENTICATION_REQUIRED)
                recoverySnapshot = RecoverySnapshot(clientSession(saved, offline = true), saved.personalRoot)
            if (recoveryState == SessionRecoveryState.CACHED && saved.personalRoot != null) {
                candidates = emptyList()
                install(clientSession(saved, true), "")
                personalRoot = saved.personalRoot
                return@transition session
            }
            fail(if (recoveryState == SessionRecoveryState.IDENTITY_REJECTED) "identity_mismatch" else "authentication_required")
        } catch (error: Exception) {
            clearAttempt()
            if (error !is CancellationException) logs.event("ios.session.restore_failed", "WARN",
                mapOf("code" to ((error as? ClientException)?.code ?: "operation_failed"),
                    "reason" to ((error as? ClientException)?.detail?.toIntOrNull()?.toString() ?: "redacted")))
            throw error
        }
    }

    @Throws(Exception::class)
    suspend fun signOut() = transition {
        val current = session
        val scope = current?.let { AccountScope(ServerIdentity(it.deviceId), it.userId) }
            ?: savedAccounts.selected()?.scope ?: return@transition
        val operation = currentCoroutineContext().job
        operations.filter { it != operation }.forEach { it.cancel() }
        try {
            savedAccounts.forgetGrant(scope)
            if (current != null && !current.offline) {
                try { withTimeout(3_000) { remote?.authenticated("users.logout", fields(), ReplaySafety.NON_REPLAYABLE) } }
                catch (_: Exception) { logs.event("ios.session.revoke_unconfirmed", "WARN", emptyMap()) }
            }
        } finally {
            operations.remove(operation)
            disconnect()
        }
    }

    @Throws(Exception::class)
    suspend fun resolve(cloudRPC: String, name: String, code: String): List<ClientEndpoint> =
        resolveWithPlatform(cloudRPC, name, feedbackPlatform)

    @Throws(Exception::class)
    suspend fun resolveImported(imported: NasConnectionImport): List<ClientEndpoint> = operation {
        clearFirstTarget()
        val found = importedServer(imported.raw, wire::origin, wire.uuid())
        firstTarget = FirstTarget(found, {}, imported = true)
        candidates = found.candidates
        candidates
    }

    internal suspend fun resolveWithPlatform(cloudRPC: String, name: String, platform: FeedbackPlatform): List<ClientEndpoint> = operation {
        clearFirstTarget()
        val attempt = discoveryGeneration
        // A display name is never a lookup key. Saved accounts have a separate scoped path.
        if (localDiscovery || platform.usesLocalNasDiscovery()) fail("invalid_qr")
        val target = cloudEndpoint.capture(cloudRPC)
        fun checkCurrent() {
            if (attempt != discoveryGeneration) fail("session_closed")
            target.checkCurrent()
        }
        if (target.address.isEmpty()) fail("no_candidates")
        val found = ClientCloud(platform, target.address, platform.material(), ::checkCurrent).discoverServer(name, wire::origin) { id -> savedAccounts.serverConnection(ServerIdentity(id)) }
        currentCoroutineContext().ensureActive(); checkCurrent()
        firstTarget = FirstTarget(found, target::checkCurrent)
        candidates = found.candidates
        logs.event("ios.access.resolved", "INFO", mapOf("records" to candidates.size.toString()))
        candidates
    }

    @Throws(Exception::class)
    suspend fun login(candidate: ClientEndpoint, name: String, password: String): ClientSession = transition {
        val start = epoch
        if (candidate.transport == com.hea.cli.protocol.common.EndpointTransport.TAILCAT) {
            if (firstTarget == null) {
            val id = candidate.expectedDeviceId
            val cached = id?.let { savedAccounts.serverConnection(ServerIdentity(it)) }
            if (id != null && cached != null) {
                val found = DiscoveredServer(id, listOf(candidate).filter { it.transport == com.hea.cli.protocol.common.EndpointTransport.HTTP }, cached, uuid())
                firstTarget = FirstTarget(found, {})
            }
        }
        val target = firstTarget?.takeIf { it.found.contains(candidate) || it.found.deviceId == candidate.expectedDeviceId && candidate.transport == com.hea.cli.protocol.common.EndpointTransport.TAILCAT } ?: fail("session_closed")
            val contact = firstContact(target)
            val authenticated = try {
                contact.use(candidate) { ServerClientProtocol(it).login(candidate, name, password, loginDeviceInfo()) }
            } finally { contact.close() }
            checkFirstTarget(target)
            val scope = AccountScope(ServerIdentity(authenticated.session.deviceId), authenticated.session.userId)
            completeLogin(authenticated, start, connection = target.found.native!!.bindAuthenticatedAccount(scope), stillCurrent = { firstTarget === target })
        } else {
            val imported = firstTarget?.takeIf { it.imported && it.found.contains(candidate) }
            if (imported == null) clearFirstTarget()
            val authenticated = protocol.login(
                candidate.copy(address = IosClientAddresses.origin(candidate.address, candidate.lan)),
                name, password, loginDeviceInfo())
            imported?.let(::checkFirstTarget)
            val scope = AccountScope(ServerIdentity(authenticated.session.deviceId), authenticated.session.userId)
            completeLogin(authenticated, start, connection = imported?.found?.native?.bindAuthenticatedAccount(scope),
                stillCurrent = { imported == null || firstTarget === imported })
        }
    }

    @Throws(Exception::class)
    suspend fun loginSavedAccount(deviceId: String, userId: String, candidate: ClientEndpoint, password: String): ClientSession = transition {
        clearFirstTarget()
        val start = epoch
        val scope = AccountScope(ServerIdentity(deviceId), userId)
        val saved = savedAccounts.find(scope) ?: fail("authentication_required")
        fun ensureCurrent() { if (epoch != start) throw CancellationException("session_changed") }
        currentCoroutineContext().ensureActive(); ensureCurrent()
        val target = candidate.copy(address = IosClientAddresses.origin(candidate.address, candidate.lan))
        if (target.expectedDeviceId != deviceId) fail("identity_mismatch")
        val authenticated = loginAppleSavedAccount(saved, target, password, loginDeviceInfo(), wire, gate, logs,
            { savedAccounts.tailcatConnection(scope, saved.session.credential, ::ensureCurrent) },
            ::ensureCurrent, { storage.legalNetwork.allowed })
        completeLogin(authenticated, start, saved)
    }

    private fun loginDeviceInfo(): Map<String, String> {
        val device = UIDevice.currentDevice
        return mapOf(
            "deviceName" to device.model, "deviceModelName" to device.model,
            "deviceId" to (device.identifierForVendor?.UUIDString ?: "ios-test-host"),
            "osType" to "ios", "osVersion" to device.systemVersion,
            "appVersion" to (NSBundle.mainBundle.objectForInfoDictionaryKey("CFBundleShortVersionString") as? String).orEmpty(),
        )
    }

    private suspend fun completeLogin(authenticated: AuthenticatedClient, start: Long, captured: StoredAccount? = null, connection: TailcatConnection? = null, stillCurrent: () -> Boolean = { true }): ClientSession {
        currentCoroutineContext().ensureActive()
        if (epoch != start || !stillCurrent()) throw CancellationException("session_changed")
        storage.prepare()
        val loginJob = currentCoroutineContext().job
        val saved = if (connection != null) savedAccounts.rememberWithConnection(authenticated, connection) { epoch == start && loginJob.isActive && stillCurrent() }
        else if (captured == null) savedAccounts.remember(authenticated) { epoch == start && loginJob.isActive && stillCurrent() }
        else savedAccounts.rememberReauthenticated(authenticated, captured) { epoch == start && loginJob.isActive && stillCurrent() }
        currentCoroutineContext().ensureActive()
        if (epoch != start || !stillCurrent()) throw CancellationException("session_changed")
        // Re-login invalidates older operations before publishing the new session.
        val current = currentCoroutineContext().job
        operations.filter { it != current }.forEach { it.cancel() }
        clearFirstTarget()
        epoch++
        installOnline(authenticated.session, authenticated.token, saved, freshLogin = true)
        serverInfo = authenticated.server
        personalRoot = authenticated.personalRoot?.let { SpacePaths.personalRoot(authenticated.session.userId) }
        needsPasswordChange = authenticated.session.passwordChangeRequired
        refreshTailcatConnection()
        val value = authenticated.session
        try {
            if (!needsPasswordChange && personalRoot != null) AppleIO.writePlist(
                "${storage.durable}/last-verified-account.plist",
                mapOf(
                    "deviceID" to value.deviceId,
                    "userID" to value.userId,
                    "userName" to value.userName,
                    "nickname" to value.presentation.nickname.orEmpty(),
                    "serverName" to value.presentation.serverName.orEmpty(),
                    "address" to authenticated.session.candidate.address,
                    "lan" to authenticated.session.candidate.lan,
                    "transport" to authenticated.session.candidate.transport.name,
                    "personalRoot" to personalRoot.orEmpty(),
                ),
            )
        } catch (_: Exception) {
            logs.event("ios.account_index.save_failed", "WARN", emptyMap())
        }
        logs.event("ios.login.completed", "INFO", emptyMap())
        return value
    }

    @Throws(Exception::class)
    suspend fun currentRole(expectedSession: String? = null): ClientAccountRole = onlineReadOperation {
        onlineReadApi(expectedSession).currentRole()
    }

    @Throws(Exception::class)
    suspend fun onlineSpaceCatalog(expectedSession: String? = null): ClientSpaceCatalog = operation {
        currentCoroutineContext().ensureActive(); checkReadSession(expectedSession)
        val owner = spaceCatalogOwner ?: fail("unauthenticated")
        val result = owner.online().catalog
        if (spaceCatalogOwner !== owner || session?.generation != owner.sessionId) fail("session_closed")
        result
    }

    @Throws(Exception::class)
    suspend fun offlineSpaceCatalog(expectedSession: String? = null): ClientSpaceCatalog? = operation {
        currentCoroutineContext().ensureActive(); checkReadSession(expectedSession)
        val owner = spaceCatalogOwner ?: fail("unauthenticated")
        val result = owner.offline()?.catalog
        if (spaceCatalogOwner !== owner || session?.generation != owner.sessionId) fail("session_closed")
        result
    }

    private fun fileSystem(path: String): IosFileSystem {
        if (session == null) fail("unauthenticated")
        if (needsPasswordChange) fail("password_change_required")
        if (personalRoot == null) fail("personal_space_required")
        if (!accountContext.acceptsPath(path))
            fail("invalid_path")
        return fs ?: fail("unauthenticated")
    }

    private fun checkReadSession(expectedSession: String?) {
        if (expectedSession != null && session?.generation != expectedSession) throw CancellationException("session_changed")
    }
    fun directory(path: String, page: Int, sortBy: String = "name", descending: Boolean = false,
                  includeHidden: Boolean = false, expectedSession: String? = null, foldersFirst: Boolean = true): Flow<IosDirectoryPage> {
        val requestedSession = expectedSession ?: session?.generation
        return flow {
                currentCoroutineContext().ensureActive()
                checkReadSession(requestedSession)
                val generation = session?.generation
                val job = currentCoroutineContext().job
                operations.add(job)
                try {
                    logs.event("ios.directory.started", "INFO", mapOf("page" to page.toString(),
                        "sort" to sortBy, "descending" to descending.toString(), "includeHidden" to includeHidden.toString(),
                        "foldersFirst" to foldersFirst.toString()))
                    val filesystem = fileSystem(path)
                    val localOnly = session?.offline == true || recoveryState == SessionRecoveryState.CACHED ||
                        remote?.hasVerifiedRoute() != true
                    checkReadSession(requestedSession)
                    filesystem.directory(path = path, page = page, sortBy = sortBy, descending = descending,
                        includeHidden = includeHidden, foldersFirst = foldersFirst, localOnly = localOnly).collect {
                        if (generation != session?.generation)
                            throw CancellationException("session_changed")
                        emit(it)
                    }
                } finally {
                    operations.remove(job)
                }
            }
            .catch { error ->
                if (error is CancellationException) throw error
                val code =
                    when (error) {
                        is ClientException -> error.code
                        is IosFsException -> error.code
                        else -> "storage_or_transport_failed"
                    }
                emit(IosDirectoryPage(null, false, false, false, code, false, 0))
            }
            .flowOn(Dispatchers.Main)
    }

    @Throws(Exception::class)
    suspend fun stat(path: String): FsNode = operation { fileSystem(path).stat(path, false) }

    @Throws(Exception::class)
    suspend fun media(path: String, motionVideo: Boolean = false): RemoteContent = operation {
        val files = fileSystem(path)
        if (motionVideo) (remote ?: fail("unauthenticated")).motionVideo(AccessPath(path))
        else files.open(path, false)
    }

    @Throws(Exception::class)
    suspend fun videoSource(path: String, motionVideo: Boolean): IosVideoSource = operation {
        val adapter = remote ?: fail("unauthenticated")
        val current = session ?: fail("unauthenticated")
        val files = fileSystem(path)
        val node = files.stat(path, false)
        fun checkOwner() {
            if (remote !== adapter || session?.generation != current.generation) fail("session_closed")
        }
        val original = media(path, motionVideo)
        checkOwner()
        IosVideoSource(original, original.mimeType ?: node.mimeType ?: "video/mp4") { compatible ->
            operation {
                checkOwner()
                val latest = files.stat(path, true)
                if (latest.id != node.id || latest.revision != node.revision) fail("revision_conflict")
                val result = if (compatible) adapter.compatibleVideo(AccessPath(path)) else media(path, motionVideo)
                checkOwner()
                result
            }
        }
    }

    @Throws(Exception::class)
    suspend fun contentFile(
        path: String,
        thumbnail: Boolean,
        localOnly: Boolean,
        refresh: Boolean,
    ): IosContentFile = operation { acquireContentFile(path,thumbnail,localOnly,refresh) }

    private suspend fun acquireContentFile(path: String, thumbnail: Boolean, localOnly: Boolean, refresh: Boolean,
                                           preview: Boolean = false, version: PreviewVersion? = null, source: FsNode? = null): IosContentFile {
        val filesystem = fileSystem(path)
        val local = store ?: fail("unauthenticated")
        val resource =
            if (source != null) filesystem.thumbnail(source, localOnly)
            else if (version != null) filesystem.previewOriginal(path, version, localOnly, refresh)
            else if (preview) filesystem.previewResource(path, localOnly)
            else if (localOnly) filesystem.cachedResource(path, thumbnail)
            else filesystem.resource(path, thumbnail, refresh)
        val leased = try { local.leasedFile(resource.ref) } catch (failure: Throwable) {
            withContext(NonCancellable) { filesystem.release(resource) }
            throw failure
        }
        return try {
            IosContentFile(
                leased.first,
                resource.offlineAvailable,
                resource.source.name,
                resource,
                filesystem,
                local,
                leased.second,
            )
        } catch (e: Exception) {
            leased.second.close()
            withContext(NonCancellable) { filesystem.release(resource) }
            throw e
        }
    }

    @Throws(Exception::class)
    suspend fun textPreview(path: String, name: String): String = operation {
        val resource=contentFile(path,false,false,false)
        try {
            require(AppleIO.size(resource.path) <= ClientDocumentPreview.maxBytes) { "preview_unavailable" }
            val handle=AppleIO.openRead(resource.path)
            try { ClientDocumentPreview.render(name,AppleIO.read(handle,ClientDocumentPreview.maxBytes + 1)) }
            finally { AppleIO.close(handle) }
        } finally { resource.release() }
    }

    @Throws(Exception::class)
    suspend fun download(path: String, refresh: Boolean, fileName: String? = null): String = operation {
        copyForViewer(path, fileName ?: path.substringAfterLast('/'), refresh, false, null)
    }

    @Throws(Exception::class)
    suspend fun previewCopy(path: String, name: String, bytes: Long?, modified: String?,
                            localOnly: Boolean, refresh: Boolean, expectedSession: String): String = operation {
        checkReadSession(expectedSession)
        val result = copyForViewer(path, name, refresh, localOnly, PreviewVersion(name, bytes, modified))
        try {
            checkReadSession(expectedSession)
            currentCoroutineContext().ensureActive()
            result
        } catch (failure: Throwable) {
            runCatching { AppleIO.remove(result.substringBeforeLast('/')) }
            throw failure
        }
    }

    @Throws(Exception::class)
    suspend fun previewEntries(path: String?, expectedSession: String): List<CachedPreview> = operation {
        checkReadSession(expectedSession)
        val owner = store ?: fail("unauthenticated")
        val result = PreviewFiles.entries(owner, path?.let(::AccessPath))
        checkReadSession(expectedSession)
        result
    }

    @Throws(Exception::class)
    suspend fun removePreview(entry: CachedPreview, expectedSession: String): Long = operation {
        checkReadSession(expectedSession)
        val owner = store ?: fail("unauthenticated")
        val amount = PreviewFiles.remove(owner, entry)
        checkReadSession(expectedSession)
        clearImages()
        amount
    }

    private suspend fun copyForViewer(path: String, name: String, refresh: Boolean, localOnly: Boolean,
                                      version: PreviewVersion?): String {
        if (refresh) clearImages()
        if (!com.hea.cli.mobile.task.TaskPayload.Download.validFileName(name)) fail("invalid_path")
        val resource = acquireContentFile(path, false, localOnly, refresh, version = version)
        val owner = session ?: fail("session_closed")
        val key = AccountScope(ServerIdentity(owner.deviceId), owner.userId).appleKey()
        val directory = "${storage.temporary}/accounts/$key/export-${uuid()}"
        var complete = false
        logs.event("fs.download.started", "INFO", emptyMap())
        return try {
            AppleIO.mkdir(directory)
            val destination = "$directory/$name"
            withContext(Dispatchers.Default) { AppleIO.copy(resource.path, destination) }
            currentCoroutineContext().ensureActive()
            complete = true
            logs.event("fs.download.completed", "INFO", emptyMap())
            destination
        } finally {
            resource.release()
            if (!complete) runCatching { AppleIO.remove(directory) }
        }
    }

    @Throws(Exception::class)
    suspend fun upload(file: String, fileName: String, destination: String, expectedSession: String) = operation {
        checkReadSession(expectedSession)
        fileSystem(destination)
        if (
            fileName.isEmpty() ||
                fileName in listOf(".", "..") ||
                fileName.any { it == '/' || it == '\\' || it.code < 32 }
        )
            fail("invalid_path")
        downloadsOwner().enqueueUpload(file, fileName, destination)
        Unit
    }

    @Throws(Exception::class)
    suspend fun uploadAlbum(file: String, fileName: String, albumId: String, expectedSession: String) = operation {
        val wire = accountSessionTransport(expectedSession)
        val owner = downloadsOwner()
        val destination = ServerAccountApi(wire).albumDirectory(albumId)
        checkReadSession(expectedSession)
        fileSystem(destination)
        owner.enqueueUpload(file, fileName, destination, albumId)
        Unit
    }

    @Throws(Exception::class)
    suspend fun removeFile(path: String, permanent: Boolean) = operation {
        val context = captureFileMutation()
        val captured = fileSystem(path)
        (albumSnapshots ?: fail("unauthenticated")).contentMutation { captured.delete(path, permanent) }
        if (isCurrent(context) && fs === captured) clearImages(invalidateTimeline = true)
    }

    private class FileMutationContext(val session: ClientSession, val remote: AppleFsRemote, val recentDestination: ClientRecentDestination) {
        val api = ServerAccountApi { method, params, replay -> remote.authenticated(method, params, replay) }
    }
    private fun captureFileMutation() = FileMutationContext(
        session ?: fail("unauthenticated"), remote ?: fail("unauthenticated"), recentDestination ?: fail("unauthenticated"),
    )
    private fun isCurrent(context: FileMutationContext): Boolean =
        session?.generation == context.session.generation && session?.deviceId == context.session.deviceId &&
            session?.userId == context.session.userId && remote === context.remote
    private suspend fun checkCurrent(context: FileMutationContext) {
        currentCoroutineContext().ensureActive()
        if (!isCurrent(context)) fail("session_closed")
    }
    private fun batchIsCurrent(context: FileMutationContext): Boolean =
        isCurrent(context) && session?.offline == false && !needsPasswordChange &&
            recoveryState != SessionRecoveryState.AUTHENTICATION_REQUIRED
    private suspend fun checkBatchCurrent(context: FileMutationContext) {
        currentCoroutineContext().ensureActive()
        if (!batchIsCurrent(context)) fail("session_closed")
    }
    private suspend fun fileMetadataMutation(
        context: FileMutationContext,
        paths: List<String>,
        resultPaths: () -> List<String> = { emptyList() },
        block: suspend (ServerAccountApi) -> Unit,
    ) {
        checkCurrent(context)
        paths.forEach { fileSystem(it) }
        val captured = fileSystem(paths.first())
        val subtrees = paths.map(::AccessPath).toMutableSet()
        val directories = paths.map { AccessPath(it.substringBeforeLast('/')) }.toMutableSet()
        val change = FsInvalidation(subtrees, directories)
        // The callback supplies validated receipt paths before the same mutation fence invalidates caches.
        // Invalidate even an uncertain write; never replay it merely to refresh the list.
        try {
            captured.mutateMetadata(change) {
                try {
                    checkCurrent(context)
                    (albumSnapshots ?: fail("unauthenticated")).contentMutation { block(context.api) }
                } finally {
                    resultPaths().forEach { actual ->
                        subtrees.add(AccessPath(actual))
                        directories.add(AccessPath(actual.substringBeforeLast('/')))
                    }
                }
            }
        } finally { if (isCurrent(context) && fs === captured) clearImages(invalidateTimeline = true) }
    }
    /** Only this local pre-callback rejection proves that the batch item never began its write. */
    private suspend fun fileBatchMetadataMutation(
        context: FileMutationContext,
        paths: List<String>,
        block: suspend (ServerAccountApi) -> Unit,
    ) {
        var callbackEntered = false
        try {
            checkBatchCurrent(context)
            fileMetadataMutation(context, paths) { api ->
                checkBatchCurrent(context)
                callbackEntered = true
                block(api)
            }
        } catch (error: ClientException) {
            if (!callbackEntered && error.code == "session_closed") throw FileBatchNotStarted(error.code)
            throw error
        }
    }
    @Throws(Exception::class)
    suspend fun createDirectory(parent: String, name: String): FsNode = operation { createDirectoryReceipt(parent, name) }

    private suspend fun createDirectoryReceipt(parent: String, name: String): FsNode {
        if (name.isBlank() || name in setOf(".","..") || name.any { it=='/' || it=='\\' || it.code<32 }) fail("invalid_file_name")
        val context = captureFileMutation()
        var result: FsNode? = null
        fileMetadataMutation(context, listOf(parent+"/"+name), resultPaths = { result?.let { listOf(it.path.value) } ?: emptyList() }) { api ->
            result = api.createDestination(parent, name)
        }
        return result ?: fail("invalid_response")
    }
    @Throws(Exception::class)
    suspend fun renameFile(path: String, name: String) = operation {
        if (name.isBlank() || name in setOf(".","..") || name.any { it=='/' || it=='\\' || it.code<32 }) fail("invalid_file_name")
        val destination = path.substringBeforeLast('/')+"/"+name
        val context = captureFileMutation()
        var result: FsNode? = null
        fileMetadataMutation(context, listOf(path,destination), resultPaths = { result?.let { listOf(it.path.value) } ?: emptyList() }) { api ->
            result = api.rename(path,name)
        }
        result ?: fail("invalid_response")
    }
    @Throws(Exception::class)
    suspend fun trash(directory: String, page: Int, expectedSession: String? = null): IosTrashPage = onlineReadOperation {
        val api = onlineReadApi(expectedSession)
        fileSystem(directory)
        val space=ServerContract.target(directory).text("spaceId")
        val result=api.trash(space,page)
        IosTrashPage(result.first,result.second)
    }
    private suspend fun rememberTransfer(context: FileMutationContext, destination: String, actual: String) {
        try {
            if (context.recentDestination.rememberCompleted(destination, actual) == RecentDestinationSave.UNAVAILABLE)
                logs.event("ios.file.recent_destination_unavailable", "WARN", emptyMap())
        } catch (error: CancellationException) {
            throw error
        } catch (_: ClientException) {
            // The server already confirmed the transfer. A retired owner cannot save a preference.
            if (isCurrent(context)) logs.event("ios.file.recent_destination_unavailable", "WARN", emptyMap())
        }
    }

    @Throws(Exception::class)
    suspend fun transferFile(source: String, destination: String, moving: Boolean, keepBoth: Boolean): String = operation {
        val context = captureFileMutation()
        var result = ""
        var enteredMutation = false
        try {
            fileMetadataMutation(context, listOf(source,destination)) { api ->
                enteredMutation = true
                result = api.transferFile(source,destination,moving,keepBoth)
                rememberTransfer(context, destination, result)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            logs.event("ios.file.transfer_failed", "WARN", mapOf(
                "operation" to if (moving) "move" else "copy",
                "stage" to if (enteredMutation) "mutation" else "admission",
                "code" to diagnosticCode((error as? ClientException)?.code ?: error::class.simpleName.orEmpty()),
            ))
            throw error
        }
        result
    }
    @Throws(Exception::class)
    suspend fun performFileBatch(paths: List<String>, action: String, destination: String, keepBoth: Boolean, expectedSession: String): FileBatchResult = operation {
        currentCoroutineContext().ensureActive()
        if (session?.generation != expectedSession || session?.offline != false || needsPasswordChange ||
            recoveryState == SessionRecoveryState.AUTHENTICATION_REQUIRED) fail("session_closed")
        if (action !in setOf("recycle", "delete", "copy", "move", "download")) fail("invalid_params")
        val context = captureFileMutation()
        FileBatchOperations.execute(paths,
            validSession = { batchIsCurrent(context) },
            failureCode = { (it as? ClientException)?.code ?: (it as? IosFsException)?.code ?: "operation_uncertain" },
            skipConflicts = action in setOf("copy", "move") && !keepBoth,
        ) { path ->
            when (action) {
                "recycle", "delete" -> {
                    // Preserve structured rejection codes and the existing metadata invalidation fence.
                    fileBatchMetadataMutation(context, listOf(path)) { api -> api.removeFile(path, action == "delete") }
                    ""
                }
                "copy", "move" -> {
                    var result = ""
                    fileBatchMetadataMutation(context, listOf(path, destination)) { api ->
                        result = api.transferFile(path, destination, action == "move", keepBoth)
                        rememberTransfer(context, destination, result)
                    }
                    result
                }
                else -> {
                    checkBatchCurrent(context)
                    val captured = fileSystem(path)
                    val node = captured.stat(path, true)
                    checkBatchCurrent(context)
                    val owner = downloadsOwner(batchContext = context)
                    checkBatchCurrent(context)
                    owner.enqueue(path,node.kind == com.hea.cli.fs.FsNodeKind.DIRECTORY)
                }
            }
        }
    }

    @Throws(Exception::class)
    suspend fun createDestination(parent: String, name: String): FsNode = operation { createDirectoryReceipt(parent, name) }
    @Throws(Exception::class)
    suspend fun trashKind(directory: String, expectedSession: String? = null): String = onlineReadOperation { onlineReadApi(expectedSession).trashKind(directory) }
    /** Null means first use; an empty stack means that the remembered location is unavailable. */
    @Throws(Exception::class)
    suspend fun recentTransferDestination(sources: List<String>, moving: Boolean, expectedSession: String): List<ClientSpaceRoot>? = operation {
        checkReadSession(expectedSession)
        val owner = recentDestination ?: fail("session_closed")
        val saved = owner.read()
        checkReadSession(expectedSession)
        when (saved.state) {
            RecentDestinationReadState.ABSENT -> null
            RecentDestinationReadState.UNAVAILABLE -> emptyList()
            RecentDestinationReadState.FOUND -> {
                val api = onlineReadApi(expectedSession)
                api.recentDestinationPath(saved.path ?: fail("invalid_response"), sources, moving)?.stack.orEmpty()
            }
        }
    }

    @Throws(Exception::class)
    suspend fun restoreDestinations(directory: String?, page: Int): IosRestoreDestinations = operation {
        val result = accountApi.restoreDestinations(directory, page)
        IosRestoreDestinations(result.first, result.second)
    }
    @Throws(Exception::class)
    suspend fun systemTrash(page: Int, expectedSession: String? = null): IosSystemTrashPage = onlineReadOperation {
        val result = onlineReadApi(expectedSession).systemTrash(page)
        IosSystemTrashPage(result.first, result.second)
    }
    private suspend fun trashWriteContext(expectedSession: String): FileMutationContext {
        currentCoroutineContext().ensureActive()
        checkReadSession(expectedSession)
        val context = captureFileMutation()
        checkBatchCurrent(context)
        return context
    }
    private fun trashWriteApi(context: FileMutationContext) = ServerAccountApi { method, params, replay ->
        checkBatchCurrent(context)
        try { context.remote.authenticated(method, params, replay).also { checkBatchCurrent(context) } }
        catch (error: CancellationException) { throw error }
        catch (error: Exception) { checkBatchCurrent(context); throw error }
    }
    private suspend fun trashMetadataMutation(context: FileMutationContext, paths: List<String>,
                                              block: suspend () -> Unit) {
        try { fileMetadataMutation(context, paths) { block() } }
        catch (error: CancellationException) { throw error }
        catch (error: Exception) { checkBatchCurrent(context); throw error }
    }
    @Throws(Exception::class)
    suspend fun performTrashBatch(directory: String, entries: List<ClientTrashEntry>, systemIds: List<String>,
                                  restore: Boolean, expectedSession: String, scopeActive: () -> Boolean): FileBatchResult = operation {
        val context = trashWriteContext(expectedSession)
        val byId = entries.associateBy { it.id }
        if (entries.any { it.systemTrash } || (entries.isNotEmpty() && systemIds.isNotEmpty())) fail("invalid_params")
        val ids = if (entries.isEmpty()) systemIds else entries.map { it.id }
        FileBatchOperations.execute(ids, validSession = { batchIsCurrent(context) && scopeActive() }) { id ->
            val entry = byId[id]
            when {
                entry != null && restore -> restoreTrash(directory, entry, expectedSession)
                entry != null -> { deleteTrash(directory, entry, expectedSession); "" }
                restore -> restoreSystemTrash(id, null, expectedSession).orEmpty()
                else -> { deleteSystemTrash(id, expectedSession); "" }
            }
        }
    }

    @Throws(Exception::class)
    suspend fun restoreSystemTrash(id: String, destination: String?, expectedSession: String) = operation {
        if (destination != null) fail("invalid_params")
        val context = trashWriteContext(expectedSession)
        val api = trashWriteApi(context)
        val roots = api.spaces().map { it.path }.distinct()
        checkBatchCurrent(context)
        if (roots.isEmpty()) fail("permission_denied")
        var restored: String? = null
        trashMetadataMutation(context, roots) { restored = api.restoreSystemTrash(id) }
        checkBatchCurrent(context)
        restored
    }
    @Throws(Exception::class)
    suspend fun deleteSystemTrash(id: String, expectedSession: String) = operation {
        trashWriteApi(trashWriteContext(expectedSession)).deleteSystemTrash(id)
    }
    @Throws(Exception::class)
    suspend fun restoreTrash(directory: String, entry: ClientTrashEntry, expectedSession: String) = operation {
        val context = trashWriteContext(expectedSession)
        val api = trashWriteApi(context)
        fileSystem(directory)
        if (entry.systemTrash) fail("invalid_trash_entry")
        val space=ServerContract.target(directory).text("spaceId")
        val original=ServerContract.path(fields("spaceId" to space,"path" to entry.path))
        var restored = original
        trashMetadataMutation(context, listOf(original)) { restored = api.restoreTrash(entry.id) }
        checkBatchCurrent(context)
        restored
    }
    @Throws(Exception::class)
    suspend fun deleteTrash(directory: String, entry: ClientTrashEntry, expectedSession: String) = operation {
        val context = trashWriteContext(expectedSession)
        fileSystem(directory)
        trashWriteApi(context).deleteTrash(entry)
    }

    private suspend fun verifiedCurrentSession(scope: AccountScope, api: ServerAccountApi = accountApi): JsonObject = try {
        api.verifiedSession(scope)
    } catch (error: ClientException) {
        if (error.code == "password_change_required") {
            authorizationStatus?.let { authorization.reject(it, passwordChange = true) }
            protectedRequests?.check()
        }
        throw error
    }

    private suspend fun acceptVerifiedRefresh(result: JsonObject) {
        val status = authorizationStatus ?: fail("authentication_required")
        val saved = savedGrant ?: fail("authentication_required")
        validateSessionContext(result.obj("context"), status.scope)
        val expiry = result.obj("session").number("expiresAt") ?: fail("invalid_response")
        if (expiry <= nowMillis()) fail("invalid_response")
        val root = result.obj("context").text("personalRoot").takeIf { it.isNotBlank() }
            ?.let { SpacePaths.personalRoot(status.scope.userId) }
        authorization.requireAccess(status)
        if (!savedAccounts.renewGrant(status.scope, saved.session.credential ?: fail("authentication_required"), expiry, root, ClientAccountPresentation(
                result.obj("context").obj("user").text("nickname"), result.obj("context").obj("server").text("displayName"))))
            fail("session_closed")
        authorization.requireAccess(status)
        authorization.renew(status, expiry)
        serverInfo = decodeClientServerInfo(result.obj("context").obj("server"))
        session = session?.copy(presentation = ClientAccountPresentation(
            result.obj("context").obj("user").text("nickname"), serverInfo?.displayName))
        personalRoot = root
    }

    @Throws(Exception::class)
    suspend fun priorityProbe() = operation {
        val current = session ?: fail("unauthenticated")
        val result = verifiedCurrentSession(AccountScope(ServerIdentity(current.deviceId), current.userId))
        acceptVerifiedRefresh(result)
    }

    @Throws(Exception::class)
    suspend fun image(path: String, original: Boolean): IosClientImage = operation {
        val current = session ?: fail("unauthenticated")
        val localOnly = current.offline || recoveryState == SessionRecoveryState.CACHED || remote?.hasVerifiedRoute() != true
        if (session?.generation != current.generation) throw CancellationException("session_changed")
        val pixels = if (original) 4096 else ServerContract.PREVIEW_EDGE
        try {
            loadImage(path, !original, pixels, localOnly, preview = !original)
        } catch (error: IosFsException) {
            if (!localOnly || original || error.code !in setOf("offline_not_cached", "local_content_missing")) throw error
            if (session?.generation != current.generation) throw CancellationException("session_changed")
            try { loadImage(path, true, pixels, true) } catch (missing: IosFsException) {
                if (missing.code !in setOf("offline_not_cached","local_content_missing")) throw missing
                loadImage(path, false, pixels, true)
            }
        }
    }

    @Throws(Exception::class)
    suspend fun originalCached(path: String): Boolean = operation {
        val resource = try { contentFile(path, false, true, false) }
        catch (e: IosFsException) {
            if (e.code in setOf("offline_not_cached", "local_content_missing")) return@operation false
            throw e
        }
        try { resource.offlineAvailable } finally { resource.release() }
    }

    @Throws(Exception::class)
    suspend fun setMediaFavorite(path: String, selected: Boolean) = operation { (albumSnapshots ?: fail("unauthenticated")).contentMutation { accountApi.favorite(path, selected) } }

    @Throws(Exception::class)
    suspend fun savedThumbnail(path: String): UIImage = operation {
        loadImage(path, true, 1024, true).image
    }

    /**
     * Discardable decoded pixels; durable representations and offline policy belong to common Fs.
     */
    @Throws(Exception::class)
    suspend fun thumbnail(path: String, modified: String, size: Long?): UIImage =
        thumbnailForSession(path, modified, size, null, null, false, null)

    private fun thumbnailKey(current: ClientSession, path: String, modified: String, size: Long?,
                             itemId: String?, revision: String?, edge: Int, cacheEpoch: Long): String =
            fields(
                    "deviceId" to current.deviceId,
                    "userId" to current.userId,
                    "generation" to current.generation,
                    "epoch" to cacheEpoch,
                    "itemId" to itemId,
                    "revision" to revision,
                    "edge" to edge,
                    "offline" to current.offline,
                    "path" to path,
                    "modified" to modified,
                    "size" to size,
                )
                .toString()

    private fun thumbnailEdge(tiny: Boolean) = if (tiny) MicroThumbnailKey.EDGE else 384

    private fun albumPixelReusable(itemId: String?, revision: String?, modified: String, size: Long?) =
        itemId == null || MicroThumbnailKey("", itemId, size, modified, revision).versioned

    // Main-thread only, like the Swift SDK. Returning pixels never opens a file or schedules a read.
    fun cachedThumbnail(path: String, modified: String, size: Long?, itemId: String?, revision: String?,
                        tiny: Boolean, expectedSession: String): UIImage? {
        val current = session?.takeIf { it.generation == expectedSession } ?: return null
        if (!albumPixelReusable(itemId, revision, modified, size)) return null
        val key = thumbnailKey(current, path, modified, size, itemId, revision, thumbnailEdge(tiny), imageEpoch)
        return thumbnailPool(tiny).objectForKey(key) as? UIImage
    }

    @Throws(Exception::class)
    suspend fun thumbnailForSession(path: String, modified: String, size: Long?, itemId: String?,
                                    revision: String?, tiny: Boolean, expectedSession: String?): UIImage =
        orderedThumbnail(path, modified, size, itemId, revision, tiny, expectedSession, Int.MAX_VALUE)

    @Throws(Exception::class)
    suspend fun orderedThumbnail(path: String, modified: String, size: Long?, itemId: String?,
                                 revision: String?, tiny: Boolean, expectedSession: String?, rank: Int): UIImage =
        readThumbnail(path, modified, size, itemId, revision, tiny, expectedSession, rank, false)

    @Throws(Exception::class)
    suspend fun localAlbumThumbnail(path: String, modified: String, size: Long?, itemId: String,
                                    revision: String?, tiny: Boolean, expectedSession: String, rank: Int): UIImage =
        readThumbnail(path, modified, size, itemId, revision, tiny, expectedSession, rank, true)

    private suspend fun readThumbnail(path: String, modified: String, size: Long?, itemId: String?,
                                      revision: String?, tiny: Boolean, expectedSession: String?, rank: Int,
                                      localOnly: Boolean): UIImage = operation {
        checkReadSession(expectedSession)
        val current = session ?: fail("unauthenticated")
        val source = if (!current.offline && !itemId.isNullOrBlank() && albumPixelReusable(itemId, revision, modified, size))
            FsNode(itemId, null, "", AccessPath(path), FsNodeKind.FILE, size, revision = revision, modifiedAt = modified.takeIf { it.isNotBlank() })
        else null
        val edge = thumbnailEdge(tiny)
        val cacheEpoch = imageEpoch
        val key = thumbnailKey(current, path, modified, size, itemId, revision, edge, cacheEpoch)
        val thumbnails = thumbnailPool(tiny).takeIf { albumPixelReusable(itemId, revision, modified, size) }
        (thumbnails?.objectForKey(key) as? UIImage)?.let {
            return@operation it
        }
        val image =
            try {
                thumbnailRequests.awaitOrdered(if (localOnly) "local:$key" else key, rank) {
                    if (session?.generation != current.generation || cacheEpoch != imageEpoch)
                        throw CancellationException("session_changed")
                    (thumbnails?.objectForKey(key) as? UIImage) ?: loadImage(path, true, edge, localOnly || current.offline, source = source).image.also { image ->
                        if (session?.generation != current.generation || cacheEpoch != imageEpoch)
                            throw CancellationException("session_changed")
                        val cost = image.CGImage?.let { CGImageGetBytesPerRow(it) * CGImageGetHeight(it) }
                            ?: (edge.toULong() * edge.toULong() * 4uL)
                        thumbnails?.setObject(image, key, cost)
                        if (tiny && source != null) {
                            val storage = store ?: throw CancellationException("session_changed")
                            val pixels = withContext(Dispatchers.Default) { AppleMicroTiles.crop(image) }
                            if (pixels != null && cacheEpoch == imageEpoch && storage === store)
                                storage.saveTile(MicroThumbnailKey.from(source), pixels)
                        }
                    }
                }
            } catch (error: Exception) {
                if (error !is CancellationException)
                    logs.event(
                        "fs.thumbnail.failed",
                        "WARN",
                        mapOf(
                            "code" to ((error as? ClientException)?.code ?: "content_read_failed"),
                            "sessionId" to current.generation,
                        ),
                    )
                throw error
            }
        currentCoroutineContext().ensureActive()
        if (current.generation != session?.generation)
            throw CancellationException("session_changed")
        if (cacheEpoch != imageEpoch) throw CancellationException("image_cache_changed")
        image
    }

    private suspend fun loadImage(
        path: String,
        thumbnail: Boolean,
        maxPixels: Int,
        localOnly: Boolean,
        preview: Boolean = false,
        source: FsNode? = null,
    ): IosClientImage {
        val generation = session?.generation
        val resource = acquireContentFile(path, thumbnail, localOnly, false, preview, source = source)
        try {
            currentCoroutineContext().ensureActive()
            if (session?.generation != generation) throw CancellationException("session_changed")
            val start = nowMillis()
            // Saved files reach decode directly; cold acquisition never holds a decode permit.
            val image = thumbnailPermits.withPermit {
                IosMediaPresentation.decodeImage(NSURL.fileURLWithPath(resource.path), maxPixels)
            }
            currentCoroutineContext().ensureActive()
            if (session?.generation != generation) throw CancellationException("session_changed")
            logs.event(
                "fs.image.decode.completed",
                "INFO",
                mapOf(
                    "durationMs" to (nowMillis() - start).toString(),
                    "variant" to if (preview) "PREVIEW" else if (thumbnail) "THUMBNAIL" else "ORIGINAL",
                    "source" to resource.source,
                ),
            )
            return IosClientImage(image, resource.offlineAvailable)
        } finally {
            resource.release()
        }
    }

    @Throws(Exception::class)
    suspend fun bootstrap(candidate: ClientEndpoint): ClientConnectionSetup = operation {
        val target = firstTarget?.takeIf { it.found.contains(candidate) }
        if (target != null) {
            val contact = firstContact(target)
            try {
                val setup = cloudEndpoint.connect { contact.bootstrap() }
                // connect accepts the verified NAS Cloud configuration; the attempt now belongs to that NAS.
                target.verified = true
                checkFirstTarget(target)
                setup
            } finally { contact.close() }
        } else {
            requireHttpCandidate(candidate)
            clearFirstTarget()
            cloudEndpoint.connect {
                protocol.bootstrap(candidate.copy(address = IosClientAddresses.origin(candidate.address, candidate.lan)))
            }
        }
    }

    @Throws(Exception::class)
    suspend fun register(candidate: ClientEndpoint, name: String, password: String, confirmation: String) = operation {
        candidate.requireRegistrationTransport()
        RegistrationInput.validate(name, password, confirmation)
        protocol.register(candidate.copy(address = IosClientAddresses.origin(candidate.address, candidate.lan)), name, password)
    }

    @Throws(Exception::class)
    suspend fun changePassword(old: String, replacement: String) = operation {
        if (old.isEmpty() || replacement.isEmpty()) fail("missing_credentials")
        val current = session ?: fail("unauthenticated")
        val adapter = remote ?: fail("unauthenticated")
        val c = adapter.authenticated(ServerContract.PRE_AUTH,
            fields("userName" to current.userName, "purpose" to "changePassword"), com.hea.cli.common.routing.ReplaySafety.NON_REPLAYABLE)
        if (c.text("algorithm") != "challenge_v1" || listOf("preAuthId", "challenge", "salt", "newSalt").any { c.text(it).isEmpty() })
            fail("invalid_response")
        adapter.authenticated(ServerContract.CHANGE_PASSWORD, fields("preAuthId" to c.text("preAuthId"),
            "oldPasswordProof" to wire.hash(c.text("challenge") + wire.hash(c.text("salt") + old)),
            "newPasswordVerifier" to wire.hash(c.text("newSalt") + replacement),
                    "smbCredential" to smbCredential(c,replacement,wire.hash(c.text("newSalt")+replacement),wire::hash)), com.hea.cli.common.routing.ReplaySafety.NON_REPLAYABLE)
        savedAccounts.forgetGrant(AccountScope(ServerIdentity(current.deviceId), current.userId))
        Unit // Caller closes runtime; never replay a password write.
    }

    @Throws(Exception::class)
    suspend fun browseDirectories(path: String?, offset: Int, expectedSession: String): ClientHostDirectories = onlineReadOperation {
        onlineReadApi(expectedSession).browseDirectories(path, offset)
    }

    private fun personalSetupScope(expectedSession: String): AccountScope? =
        session?.takeIf { it.generation == expectedSession }?.let { AccountScope(ServerIdentity(it.deviceId), it.userId) }

    fun personalSetupNeedsRefresh(expectedSession: String): Boolean =
        personalSetupScope(expectedSession)?.let { personalSetup.awaitingRefresh(it, expectedSession) } == true

    fun personalSetupTargetLocked(expectedSession: String): Boolean =
        personalSetupScope(expectedSession)?.let { personalSetup.lockedTarget(it, expectedSession) } != null

    @Throws(Exception::class)
    suspend fun initialize(parent: String, directoryName: String, nickname: String?, expectedSession: String) =
        configurePersonalSpace(expectedSession, PersonalSetupTarget.Create(parent, directoryName), nickname)

    @Throws(Exception::class)
    suspend fun initializeExisting(existingRoot: String, nickname: String?, expectedSession: String) =
        configurePersonalSpace(expectedSession, PersonalSetupTarget.Existing(existingRoot), nickname)

    private suspend fun configurePersonalSpace(expectedSession: String, target: PersonalSetupTarget, nickname: String?) = operation {
        val api = ServerAccountApi(accountSessionTransport(expectedSession, personalSetupRequest = true))
        val scope = personalSetupScope(expectedSession) ?: fail("session_closed")
        if (personalRoot != null) return@operation
        personalSetup.complete(scope, expectedSession, api, target, nickname) {
            readIosSetupContext(
                checkSession = { checkReadSession(expectedSession) },
                verify = { verifiedCurrentSession(scope, api) },
                accept = ::acceptVerifiedRefresh,
            )
        }
    }

    private fun albumApi(requireRemote: Boolean = false): ServerAccountApi {
        val current = session ?: fail("unauthenticated")
        val owner = remote ?: fail("unauthenticated")
        val cache = albumSnapshots ?: fail("unauthenticated")
        suspend fun reachable() = !current.offline && recoveryState != SessionRecoveryState.CACHED && owner.hasVerifiedRoute()
        return ServerAccountApi { method, params, replay ->
            if (requireRemote) {
                if (!reachable()) {
                    if (!current.offline && session == current) refreshTailcatConnection()
                    fail("online_required")
                }
                return@ServerAccountApi cache.read(method, params, QueryReadPolicy.REFRESH, { true }) {
                    owner.authenticated(method, params, replay)
                }
            }
            val online = reachable()
            val policy = if (online) QueryReadPolicy.REFRESH else QueryReadPolicy.CACHE_FIRST
            try {
                cache.read(method, params, policy, { online }) { owner.authenticated(method, params, replay) }
            } catch (failure: ClientException) {
                if (!online || failure.code !in setOf("network_failed", "connection_unavailable", "online_required")) throw failure
                cache.read(method, params, QueryReadPolicy.CACHE_FIRST, { false }) { throw failure }
            }
        }
    }

    @Throws(Exception::class)
    suspend fun albums(page: Int): ClientAlbums = operation { albumApi().albums(page) }

    @Throws(Exception::class)
    suspend fun reanalyzeMedia(reference: String?, albumId: String?, media: String,
                               recursive: Boolean, expectedSession: String): String = operation {
        checkReadSession(expectedSession)
        val context = captureFileMutation()
        val api = ServerAccountApi { method, params, replay ->
            checkBatchCurrent(context)
            context.remote.authenticated(method, params, replay)
        }
        val job = api.reanalyzeMedia(reference, albumId, media, recursive)
        checkBatchCurrent(context)
        job
    }

    @Throws(Exception::class)
    suspend fun createAlbum(name: String, expectedSession: String): ClientAlbum = operation {
        checkReadSession(expectedSession)
        val context = captureFileMutation()
        val api = ServerAccountApi { method, params, replay ->
            checkBatchCurrent(context)
            context.remote.authenticated(method, params, replay)
        }
        checkBatchCurrent(context)
        val result = (albumSnapshots ?: fail("unauthenticated")).contentMutation { api.createAlbum(name) }
        checkBatchCurrent(context)
        result
    }

    @Throws(Exception::class)
    suspend fun library(page: Int, loadedPages: Int, collectionId: String?, expectedSession: String): ClientLibrary = operation {
        checkReadSession(expectedSession)
        val api = albumApi(requireRemote = loadedPages > 0)
        val result = if (loadedPages > 0) api.refreshLibrary(loadedPages, collectionId) else api.library(page, collectionId)
        checkReadSession(expectedSession)
        result
    }

    @Throws(Exception::class)
    suspend fun albumChoices(expectedSession: String): List<ClientAlbum> = operation {
        checkReadSession(expectedSession)
        val result = albumApi(requireRemote = true).albumChoices()
        checkReadSession(expectedSession)
        result
    }

    private suspend fun <T> mutateLibrary(expectedSession: String, block: suspend (ServerAccountApi) -> T): T {
        checkReadSession(expectedSession)
        val context = captureFileMutation()
        val api = ServerAccountApi { method, params, replay ->
            checkBatchCurrent(context)
            context.remote.authenticated(method, params, replay)
        }
        val result = (albumSnapshots ?: fail("unauthenticated")).contentMutation { block(api) }
        checkBatchCurrent(context)
        return result
    }

    @Throws(Exception::class)
    suspend fun saveCollection(draft: CollectionDraft, expectedSession: String): ClientCollection = operation {
        mutateLibrary(expectedSession) { it.saveCollection(draft) }
    }
    @Throws(Exception::class)
    suspend fun removeCollection(collection: ClientCollection, expectedSession: String) = operation {
        mutateLibrary(expectedSession) { it.removeCollection(collection) }
    }
    @Throws(Exception::class)
    suspend fun importAlbumDirectory(path: String, merged: Boolean, track: Boolean, visible: Boolean,
        collectionId: String?, future: Boolean, expectedSession: String): String = operation {
        val owner = captureFileMutation()
        val snapshots = albumSnapshots ?: fail("unauthenticated")
        val job = mutateLibrary(expectedSession) { it.importFolder(path, merged, track, visible, collectionId, future) }
        checkBatchCurrent(owner)
        val monitor = galleryImports ?: GalleryImportMonitor(lifecycle, owner.api, { batchIsCurrent(owner) }) {
            if (batchIsCurrent(owner)) {
                try { snapshots.contentChanged() }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { /* An expired snapshot must not stop the remaining imports. */ }
            }
        }.also { galleryImports = it }
        monitor.track(job)
        job
    }

    @Throws(Exception::class)
    suspend fun refreshAlbums(loadedPages: Int): ClientAlbumWindow = operation { albumApi(requireRemote = true).refreshAlbums(loadedPages) }

    @Throws(Exception::class)
    suspend fun albumTimeline(id: String, filter: String, zone: String, expectedSession: String): AlbumTimeline =
        albumTimelineForRevision(id, filter, zone, expectedSession, "")

    private fun timelineReader(expectedSession: String): ServerAccountTransport {
        val owner = remote ?: fail("unauthenticated")
        return ServerAccountTransport { method, params, replay ->
            checkReadSession(expectedSession)
            if (session?.offline != false || !owner.hasVerifiedRoute()) fail("online_required")
            val value = owner.authenticated(method, params, replay)
            checkReadSession(expectedSession)
            value
        }
    }

    @Throws(Exception::class)
    suspend fun albumTimelineForRevision(id: String, filter: String, zone: String, expectedSession: String,
                                         revision: String): AlbumTimeline = operation {
        checkReadSession(expectedSession)
        val key = AlbumTimelineCache.Key(id.takeUnless { it == "*" }, ClientMediaFilter.parse(filter), zone, revision)
        timelines.obtain(key, timelineReader(expectedSession)).also { checkReadSession(expectedSession) }
    }

    @Throws(Exception::class)
    suspend fun openAlbumYears(id: String, filter: String, zone: String, expectedSession: String,
                               revision: String, online: Boolean): AlbumYearSelection? = operation {
        checkReadSession(expectedSession)
        if (needsPasswordChange) fail("password_change_required")
        val key = AlbumTimelineCache.Key(id.takeUnless { it == "*" }, ClientMediaFilter.parse(filter), zone, revision)
        val localZone = NSTimeZone.timeZoneWithName(zone) ?: fail("invalid_params")
        val format = NSDateFormatter().apply {
            locale = NSLocale(localeIdentifier = "en_US_POSIX")
            calendar = NSCalendar(calendarIdentifier = NSCalendarIdentifierGregorian)
            timeZone = localZone
            dateFormat = "yyyy-MM-dd"
        }
        val transport = if (online) timelineReader(expectedSession) else null
        timelines.openYears(key, transport) { millis ->
            format.stringFromDate(NSDate.dateWithTimeIntervalSince1970(millis / 1000.0))
        }.also { checkReadSession(expectedSession) }
    }

    fun cachedAlbumTimeline(id: String, filter: String, zone: String, expectedSession: String, revision: String): AlbumTimeline? {
        if (session?.generation != expectedSession || session?.offline != false) return null
        val media = runCatching { ClientMediaFilter.parse(filter) }.getOrNull() ?: return null
        return timelines.peek(AlbumTimelineCache.Key(id.takeUnless { it == "*" }, media, zone, revision))
    }

    // Called on Main, like the owner of the two decoded pools. Only the local store and
    // raw buffer construction run off Main. A hit never enters the image request queue.
    private suspend fun restoreTiles(nodes: List<FsNode>, current: ClientSession, epoch: Long): Boolean {
        val storage = store ?: throw CancellationException("session_changed")
        val pending = mutableMapOf<MicroThumbnailKey, String>()
        var warm = false
        for (node in nodes) {
            val identity = MicroThumbnailKey.from(node)
            if (!identity.versioned) continue
            val key = thumbnailKey(current, node.path.value, node.modifiedAt.orEmpty(), node.sizeBytes,
                node.id, node.revision, MicroThumbnailKey.EDGE, epoch)
            if (microTiles.objectForKey(key) is UIImage) warm = true else pending[identity] = key
        }
        if (pending.isEmpty()) return warm
        val raw = storage.readTiles(pending.keys.toList())
        if (raw.isEmpty()) return warm
        val images = withContext(Dispatchers.Default) {
            raw.mapNotNull { (identity, bytes) ->
                ensureActive()
                AppleMicroTiles.image(bytes)?.let { pending.getValue(identity) to it }
            }
        }
        if (storage !== store || epoch != imageEpoch || current.generation != session?.generation)
            throw CancellationException("session_changed")
        for ((key, image) in images) {
            val cg = image.CGImage ?: continue
            microTiles.setObject(image, key, CGImageGetBytesPerRow(cg) * CGImageGetHeight(cg))
            warm = true
        }
        return warm
    }

    @Throws(Exception::class)
    suspend fun restoreAlbumTiles(timeline: AlbumTimeline, expectedSession: String, page: Int) = operation {
        checkReadSession(expectedSession)
        if (!timeline.belongsTo(timelineScope)) throw CancellationException("timeline_changed")
        val current = session ?: fail("unauthenticated")
        val epoch = imageEpoch
        timeline.cachedWindow(page)?.let { nodes ->
            for (batch in nodes.chunked(192)) {
                if (epoch != imageEpoch || !timeline.belongsTo(timelineScope)) throw CancellationException("timeline_changed")
                restoreTiles(batch, current, epoch)
            }
        }
        checkReadSession(expectedSession)
        if (epoch != imageEpoch) throw CancellationException("image_cache_changed")
        Unit
    }

    fun discardPreviewImages() = clearImages()

    /** Prepare just the projected year viewport. Never acquire image bytes from the NAS here. */
    @Throws(Exception::class)
    suspend fun prepareAlbumYear(timeline: AlbumTimeline, expectedSession: String, anchor: Int, columns: Int,
                                 rowHeight: Int, headerHeight: Int, height: Int, anchorTop: Int) = operation {
        checkReadSession(expectedSession)
        val current = session ?: fail("unauthenticated")
        val epoch = imageEpoch
        fun verify() {
            checkReadSession(expectedSession)
            if (imageEpoch != epoch || !timeline.belongsTo(timelineScope)) throw CancellationException("timeline_changed")
        }
        verify()
        val bounds = timeline.initialYearRange(anchor, columns, rowHeight, headerHeight, height, anchorTop)
        timeline.stageYearTiles(anchor, bounds) { nodes ->
            verify()
            val warm = restoreTiles(nodes, current, epoch)
            verify()
            warm
        }
        verify()
    }

    @Throws(Exception::class)
    suspend fun albumMedia(id: String, page: Int, expectedSession: String? = null): ClientNodes = operation {
        currentCoroutineContext().ensureActive(); checkReadSession(expectedSession)
        val result = albumApi().media(id.takeUnless { it == "*" }, page)
        currentCoroutineContext().ensureActive(); checkReadSession(expectedSession)
        result
    }
    /** Invalidate before dispatch, so a delayed old Swift task cannot cancel a newer query. */
    fun beginAlbumQuery(requestID: String) {
        albumQueryID = requestID
        albumQueryJob?.cancel()
        albumQueryJob = null
    }
    @Throws(Exception::class)
    suspend fun filteredAlbumMedia(id: String, sourcePage: Int, filter: String, requestID: String, refreshLoadedPages: Int = 0): ClientMediaPage = operation {
        if (requestID != albumQueryID) throw CancellationException("Superseded album query")
        val owner = currentCoroutineContext().job
        albumQueryJob = owner
        try {
            val album = id.takeUnless { it == "*" }
            val kind = ClientMediaFilter.parse(filter)
            val result = if (refreshLoadedPages > 0) albumApi(requireRemote = true).refreshFilteredMedia(album, refreshLoadedPages, kind)
                else albumApi().filteredMedia(album, sourcePage, kind)
            currentCoroutineContext().ensureActive()
            if (requestID != albumQueryID) throw CancellationException("Superseded album query")
            result
        } finally {
            if (albumQueryJob === owner) albumQueryJob = null
        }
    }
    @Throws(Exception::class)
    suspend fun storageDevices(expectedSession: String? = null): List<ClientStorageDevice> = operation {
        currentCoroutineContext().ensureActive(); checkReadSession(expectedSession)
        accountApi.storageDevices()
    }

    /** Export one typed invalidation outcome; Swift must not display cancelled read failures. */
    private suspend fun <T> onlineReadOperation(block: suspend () -> T): T = try {
        operation(block)
    } catch(error: CancellationException) {
        // The coroutine stays cancelled; this only translates the exported failure, never retries IO.
        fail("session_closed")
    }
    private suspend fun onlineReadApi(expectedSession: String?): ServerAccountApi {
        currentCoroutineContext().ensureActive(); checkReadSession(expectedSession)
        val selected = session ?: fail("unauthenticated")
        if(selected.offline) fail("not_cached")
        val owner = remote ?: fail("unauthenticated")
        suspend fun checkOwner() {
            currentCoroutineContext().ensureActive()
            if(session?.generation != selected.generation || session?.offline != selected.offline || remote !== owner ||
                needsPasswordChange || recoveryState == SessionRecoveryState.AUTHENTICATION_REQUIRED)
                fail("session_closed")
        }
        checkOwner()
        return ServerAccountApi { method, params, replay ->
            checkOwner()
            try { owner.authenticated(method, params, replay).also { checkOwner() } }
            catch(error: CancellationException) { throw error }
            catch(error: Exception) { checkOwner(); throw error }
        }
    }
    private suspend fun licensingApi(expectedSession: String): ServerLicensingApi =
        ServerLicensingApi(session?.deviceId ?: fail("unauthenticated"), accountSessionTransport(expectedSession), localDiscovery || feedbackPlatform.usesLocalNasDiscovery())

    @Throws(Exception::class)
    suspend fun licenseController(expectedSession: String): ServerLicenseController {
        val wire = accountSessionTransport(expectedSession)
        val selected = session ?: fail("unauthenticated")
        return ServerLicenseController(ServerLicensingApi(selected.deviceId, wire, localDiscovery || feedbackPlatform.usesLocalNasDiscovery()),
            ServerAccountApi(wire).currentRole() == ClientAccountRole.ADMIN, ::uuid)
    }

    @Throws(Exception::class)
    suspend fun updateController(expectedSession: String): ServerUpdateController {
        val wire=accountSessionTransport(expectedSession)
        val selected=session ?: fail("unauthenticated")
        val scope=AccountScope(ServerIdentity(selected.deviceId),selected.userId)
        val account=ServerAccountApi(wire)
        return ServerUpdateController(ServerUpdatesApi(selected.deviceId,wire),account.currentRole()==ClientAccountRole.ADMIN, {
            decodeClientServerInfo(account.verifiedSession(scope).obj("context").obj("server")).serverVersion
        })
    }

    private suspend fun accountSessionTransport(
        expectedSession: String, personalSetupRequest: Boolean = false,
    ): ServerAccountTransport {
        currentCoroutineContext().ensureActive()
        if (expectedSession.isBlank()) fail("invalid_params")
        checkReadSession(expectedSession)
        val selected = session ?: fail("unauthenticated")
        val owner = remote ?: fail("unauthenticated")
        suspend fun checkOwner() {
            currentCoroutineContext().ensureActive()
            val active = session ?: fail("session_closed")
            val sameSession = if (personalSetupRequest) selected.sameSetupSession(active) else selected == active
            if (!sameSession || remote !== owner) fail("session_closed")
            if (selected.offline) fail("online_required")
            if (needsPasswordChange) fail("password_change_required")
            if (recoveryState == SessionRecoveryState.AUTHENTICATION_REQUIRED) fail("authentication_required")
        }
        checkOwner()
        return licenseSessionTransport(::checkOwner,
            ServerAccountTransport { method, params, replay -> owner.authenticated(method, params, replay) })
    }
    private val feedbackPlatform by lazy { IosFeedbackPlatform(storage,logs) }
    @Throws(Exception::class)
    suspend fun miniAppOrder(expectedSession: String, edited: List<String>?, available: List<String>): List<String> = transition {
        checkReadSession(expectedSession)
        val current = session ?: fail("unauthenticated")
        val scope = AccountScope(ServerIdentity(current.deviceId), current.userId)
        val root = "${storage.durable}/accounts/${sha256(AppleIO.json(listOf(scope.server.deviceId,scope.userId)).bytesArray())}"
        val path = "$root/mini-app-order.json"
        val text = withContext(Dispatchers.Default) {
            if (!AppleIO.fm.fileExistsAtPath(path)) null else {
                if (AppleIO.size(path) > 65536) "" else
                    (NSData.dataWithContentsOfFile(path) ?: fail("storage_read_failed")).bytesArray().decodeToString()
            }
        }
        currentCoroutineContext().ensureActive()
        checkReadSession(expectedSession)
        val saved = MiniAppOrder.decode(text, scope)
        val order = edited?.let { MiniAppOrder.merge(saved, it, available) } ?: saved
        if (edited != null) {
            // Tiny synchronous atomic commit on the same dispatcher as disconnect: no late
            // worker can recreate an account preference after its presentation is retired.
            AppleIO.mkdir(root)
            if (!MiniAppOrder.encode(order, scope).encodeToByteArray().data().writeToFile(path, true)) fail("storage_write_failed")
        }
        MiniAppOrder.visible(order, available)
    }


    fun miniOpenFailed(id: String, code: String) {
        logs.event("miniapp.open.failed", "WARN", mapOf("appId" to id.take(64), "code" to com.hea.cli.common.logging.businessCode(code)))
    }
    class MiniResources internal constructor(
        val installed: InstalledMiniApp,
        internal val generation: String,
        internal val backendChecked: Boolean,
    )

    @Throws(Exception::class)
    suspend fun miniResources(id: String, action: String): MiniResources {
        if (action != "open" || id !in MINI_APP_IDS) fail("invalid_params")
        val owner = session ?: fail("unauthenticated")
        fun check() {
            if (session != owner || needsPasswordChange) fail("session_closed")
            if (!storage.legalNetwork.allowed) fail("consent_required")
        }
        check()
        val app = withContext(Dispatchers.Default) { IosBundledMini.descriptor(id) }
        check()
        val checked = if (!owner.offline && recoveryState != SessionRecoveryState.CACHED && remote?.hasVerifiedRoute() == true) {
            val api = ServerUpdatesApi(owner.deviceId, accountSessionTransport(owner.generation))
            api.requireMiniBackend(app, allowDownloadStatus = localDiscovery && id == "download")
        } else false
        check()
        return MiniResources(app, owner.generation, checked)
    }

    @Throws(Exception::class)
    suspend fun feedback(appCloud: String): ClientFeedbackController {
        val selected = session
        val target = cloudEndpoint.capture(appCloud)
        suspend fun check() {
            target.checkCurrent()
            if (session != selected) fail("session_closed")
            if (!storage.legalNetwork.allowed) fail("consent_required")
        }
        check()
        val nas = if (selected != null && !selected.offline && !needsPasswordChange) ServerFeedbackApi(
            selected.deviceId, accountSessionTransport(selected.generation), target.serverCloudConfigured) else null
        return ClientFeedbackController(feedbackPlatform, target.address, nas,
            selected?.let { it.deviceId + ":" + it.userId }.orEmpty(), ::check)
    }
    @Throws(Exception::class)
    suspend fun licensingStatus(expectedSession: String): ClientLicenseStatus = operation {
        licensingApi(expectedSession).status()
    }
    @Throws(Exception::class)
    suspend fun licensingRefresh(expectedSession: String): ClientLicenseStatus = operation {
        licensingApi(expectedSession).refresh()
    }
    @Throws(Exception::class)
    suspend fun licensingActivate(expectedSession: String, operationId: String, expectedRevision: Long,
        activationCode: String): ClientLicenseOperation = operation {
        licensingApi(expectedSession).activate(operationId, expectedRevision, activationCode)
    }
    @Throws(Exception::class)
    suspend fun licensingStartTrial(expectedSession: String, operationId: String, expectedRevision: Long): ClientLicenseOperation = operation {
        licensingApi(expectedSession).startTrial(operationId, expectedRevision)
    }
    @Throws(Exception::class)
    suspend fun licensingOperation(expectedSession: String, operationId: String): ClientLicenseOperation = operation {
        licensingApi(expectedSession).operation(operationId)
    }
    @Throws(Exception::class)
    suspend fun directorySize(path: String, refresh: Boolean, expectedSession: String?): Long? = onlineReadOperation {
        onlineReadApi(expectedSession).directorySize(path, refresh)
    }
    @Throws(Exception::class)
    suspend fun fileFavorites(page: Int, expectedSession: String? = null): ClientNodes = onlineReadOperation {
        onlineReadApi(expectedSession).fileFavorites(page)
    }
    @Throws(Exception::class)
    suspend fun verifyFavoriteFile(reference: String, expectedSession: String) = onlineReadOperation {
        onlineReadApi(expectedSession).verifyFavoriteFile(reference)
    }
    @Throws(Exception::class)
    suspend fun favoriteDirectory(path: String, itemId: String, page: Int, expectedSession: String): ClientNodes = onlineReadOperation {
        onlineReadApi(expectedSession).favoriteDirectory(path, itemId, page)
    }
    @Throws(Exception::class)
    suspend fun refreshFileFavorites(loadedPages: Int, expectedSession: String? = null): ClientFileWindow = onlineReadOperation {
        onlineReadApi(expectedSession).refreshFileFavorites(loadedPages)
    }

    @Throws(Exception::class)
    suspend fun setFileFavorite(path: String, selected: Boolean) = operation { accountApi.setFileFavorite(path, selected) }

    @Throws(Exception::class)
    suspend fun search(text: String, scope: String?, page: Int, expectedSession: String? = null): List<ClientSearchGroup> = operation {
        currentCoroutineContext().ensureActive(); checkReadSession(expectedSession)
        (contentSearch ?: fail("unauthenticated")).query(text, scope?.let(ClientSearchScope::parse), page)
    }
    @Throws(Exception::class)
    suspend fun searchHistory(expectedSession: String? = null): List<String> = operation {
        currentCoroutineContext().ensureActive(); checkReadSession(expectedSession)
        (contentSearch ?: fail("unauthenticated")).history()
    }
    @Throws(Exception::class)
    suspend fun removeSearchHistory(term: String, expectedSession: String? = null) = operation {
        currentCoroutineContext().ensureActive(); checkReadSession(expectedSession)
        (contentSearch ?: fail("unauthenticated")).removeHistory(term)
    }
    @Throws(Exception::class)
    suspend fun clearSearchHistory(expectedSession: String? = null) = operation {
        currentCoroutineContext().ensureActive(); checkReadSession(expectedSession)
        (contentSearch ?: fail("unauthenticated")).clearHistory()
    }

    @Throws(Exception::class)
    fun openMini(id: String, locale: String, resources: MiniResources, recordings: IosRecordingPresenter? = null): String {
        require(id in MINI_APP_IDS) { "service_unavailable" }
        val current = session ?: fail("unauthenticated")
        if (current.generation != resources.generation || needsPasswordChange) fail("session_closed")
        if (!storage.legalNetwork.allowed) fail("consent_required")
        val app = resources.installed
        val backendChecked = resources.backendChecked
        val adapter = remote ?: fail("unauthenticated")
        require(app.release.app.id == id) { "identity_mismatch" }
        val handle = uuid()
        fun checkMiniSession() {
            if (handle !in miniBridges || id == "sync" && syncHandle != handle) fail("session_closed")
            if (session?.generation != current.generation || session?.offline != current.offline || remote !== adapter ||
                needsPasswordChange || recoveryState == SessionRecoveryState.AUTHENTICATION_REQUIRED) fail("session_closed")
        }
        suspend fun requireOnline() {
            checkMiniSession()
            if (current.offline || recoveryState == SessionRecoveryState.CACHED || !adapter.hasVerifiedRoute()) fail("online_required")
        }
        val transport = NvrWire { method, params, mutation ->
            requireOnline()
            try { adapter.authenticated(method, params, if (mutation) ReplaySafety.NON_REPLAYABLE else ReplaySafety.READ_ONLY) }
            catch (error: ClientException) {
                if (error.detail == "1014") fail("provider_authentication_failed") else throw error
            }
        }
        val componentUpdates=ServerUpdatesApi(current.deviceId){method,params,replay->
            requireOnline();adapter.authenticated(method,params,replay).also{checkMiniSession()}
        }
        val capabilityWire=AccessWire{method,params,mutation->
            checkMiniSession()
            try { transport.call(method,params,mutation).also{checkMiniSession()} }
            catch(error:ClientException) {
                if (method == "cloudDiscovery.configure" && error.detail in setOf("-32602","1001","1002","1005"))
                    throw com.hea.cli.mobile.miniapp.AccessWriteRejected(error.detail)
                if (error.code == "unauthenticated" || error.detail == "1001") fail("authentication_required")
                if (error.detail == "1002") fail("permission_denied")
                if(method in setOf("remoteAccessor.configure","remoteAccessor.disable") && error.detail in setOf("-32602","1003","1004","1005","1006","1007","1008","1009","1010","-32603")) throw RemoteAccessRejected()
                throw error
            }
        }
        fun queryCache() = miniQueryCache ?: MiniQueryCache(
            AppleMiniQueryStore(AccountScope(ServerIdentity(current.deviceId), current.userId), storage),
            online = { !current.offline && recoveryState != SessionRecoveryState.CACHED && adapter.hasVerifiedRoute() },
            checkSession = {
                if (session?.generation != current.generation || remote !== adapter) fail("session_closed")
                if (needsPasswordChange || recoveryState == SessionRecoveryState.AUTHENTICATION_REQUIRED) fail("authentication_required")
            },
        ).also { miniQueryCache = it }
        val host: MiniHost = when (id) {
            "management" -> ManagementHost(object : ManagementWire {
                override suspend fun call(method: String, params: JsonObject, mutation: Boolean) = capabilityWire.call(method, params, mutation)
                override fun sha256(value: String) = wire.hash(value)
            }).withOfflineOverview(queryCache()) { serverInfo?.displayName ?: current.presentation.serverName.orEmpty() }
            "sync" -> SyncHost(capabilityWire, AppleSyncDevice(owner = { checkMiniSession(); syncOwner()?.device ?: UnavailableSyncDevice }), componentUpdates)
                .withOfflineFolders(queryCache()) { current.presentation.serverName.orEmpty() }
            "network" -> NetworkHost(capabilityWire).withOfflineSharing(queryCache())
            "access" -> AccessHost(capabilityWire,componentUpdates,current.deviceId).withOfflineName(queryCache())
            "download" -> DownloadHost(transport, componentUpdates)
            "nvr" -> NvrHost(transport, media = MiniHost { op, args ->
                checkMiniSession()
                suspend fun file() = stat(nvrFilePath(args.getValue("target").jsonObject)).also { checkMiniSession() }
                val value = when (op) {
                    "media.play" -> {
                        val live = args["sessionId"]?.jsonPrimitive?.content
                        if (live != null) {
                            val params = buildJsonObject { put("sessionId", live) }
                            val lease = transport.call("nvr.live.keep", params, true)
                            checkMiniSession()
                            val path = nvrLivePath(lease.getValue("target").jsonObject)
                            require(path == nvrLivePath(args.getValue("target").jsonObject)) { "invalid_live_target" }
                            val source = IosCameraLiveSource(live, { name ->
                                checkMiniSession()
                                adapter.livePart(path, name).also { checkMiniSession() }
                            }, {
                                adapter.authenticated("nvr.live.close", params, ReplaySafety.NON_REPLAYABLE)
                            })
                            require(recordings?.showLive(source) == true) { "service_unavailable" }
                            var ready = false
                            try {
                                ready = withTimeoutOrNull(25_000) { source.prepared.await() } == true
                                require(ready) { "service_unavailable" }
                            } finally {
                                if (!ready) recordings.closePlayer()
                            }
                        } else {
                            val node = file()
                            val source = videoSource(node.path.value, false)
                            checkMiniSession()
                            require(recordings?.show(source) == true) { "service_unavailable" }
                        }
                        JsonNull
                    }
                    "recording.view" -> {
                        val defaults = NSUserDefaults.standardUserDefaults
                        args["view"]?.jsonPrimitive?.content?.let {
                            require(it in setOf("list", "grid"))
                            defaults.setObject(it, forKey = "flashnas.recordingView")
                        }
                        JsonPrimitive(defaults.stringForKey("flashnas.recordingView") ?: "grid")
                    }
                    "media.thumbnail" -> {
                        val node = file()
                        val image = thumbnail(node.path.value, node.modifiedAt.orEmpty(), node.sizeBytes)
                        checkMiniSession()
                        platform.UIKit.UIImageJPEGRepresentation(image, 0.78)?.let {
                            JsonPrimitive("data:image/jpeg;base64," + it.base64EncodedStringWithOptions(0u))
                        } ?: JsonNull
                    }
                    "transfer.downloadStates" -> {
                        val ids = args.getValue("recordingIds").jsonArray.map { it.jsonPrimitive.content }
                        val owner = downloadsOwner()
                        checkMiniSession()
                        owner.recordingStates(ids, args["details"]?.jsonPrimitive?.booleanOrNull == true)
                    }
                    "transfer.download" -> {
                        val recordingId = args.getValue("recordingId").jsonPrimitive.content
                        val owner = downloadsOwner()
                        checkMiniSession()
                        if (args["open"]?.jsonPrimitive?.booleanOrNull == true) {
                            require(args.keys == setOf("recordingId", "open"))
                            owner.openRecording(recordingId) { path ->
                                checkMiniSession()
                                recordings?.showLocal(path) == true
                            }
                        } else {
                            val state = owner.downloadRecording(recordingId, file())
                            buildJsonObject { put("state", state.name) }
                        }
                    }
                    else -> fail("capability_denied")
                }
                checkMiniSession()
                value
            }, updates = componentUpdates, tracksDownloads = recordings != null, recordingResults = recordings != null)
            else -> fail("capability_denied")
        }
        val guarded = if (backendChecked) host else deferredMiniHost(host,
            allowDownloadStatus = localDiscovery && id == "download") {
            requireOnline()
            componentUpdates.requireMiniBackend(app, allowDownloadStatus = localDiscovery && id == "download")
        }
        miniBridges[handle] = MiniBridge(id, current.generation, { session?.generation.orEmpty() }, guarded, locale = { locale }, serverPlatform = { serverInfo?.takeIf { it.deviceId == current.deviceId }?.platform },
            localServerName = localDiscovery,
            preparationServer = { serverInfo?.takeIf { it.deviceId == current.deviceId && session?.generation == current.generation } },
            readClipboardText = { withContext(Dispatchers.Main) {
                checkMiniSession()
                platform.UIKit.UIPasteboard.generalPasteboard.string
            } })
        if (id == "sync") {
            syncRuntime?.resetPicker()
            syncHandle = handle
        }
        if (id == "nvr" && recordings != null) miniRecordingPlayers[handle] = recordings
        return handle
    }
    @Throws(Exception::class)
    suspend fun miniRequest(handle: String, request: String): String = operation {
        (miniBridges[handle] ?: fail("session_closed")).handle(request)
    }
    private var syncHandle: String? = null
    fun closeMini(handle: String) {
        if (handle == syncHandle) { syncRuntime?.resetPicker(); syncHandle = null }
        miniRecordingPlayers.remove(handle)?.closePlayer()
        miniBridges.remove(handle)?.close()
    }

}

private const val IMAGE_DECODE_SLOTS = 4

data class IosRestoreDestinations(val items: List<ClientSpaceRoot>, val hasMore: Boolean)
