package com.hea.cli.mobile.app

import com.hea.cli.mobile.network.NativeAccountLease

import android.content.Context
import com.hea.cli.common.logging.DiagnosticLogs
import com.hea.cli.common.logging.Logger
import com.hea.cli.common.routing.ReplaySafety
import com.hea.cli.common.routing.RouteStatus
import com.hea.cli.common.routing.EndpointRouter
import com.hea.cli.common.session.AccountSession
import com.hea.cli.common.storage.AccountStorageHandle
import com.hea.cli.fs.FileSystem
import com.hea.cli.fs.LocalOnlyFileSystem
import com.hea.cli.fs.DefaultFileSystem
import com.hea.cli.fs.FsRemoteSource
import com.hea.cli.fs.FsNetworkState
import com.hea.cli.mobile.backup.*
import com.hea.cli.mobile.fs.AndroidPhotoLibrary
import com.hea.cli.mobile.fs.AndroidLocalMediaInteractions
import com.hea.cli.mobile.interaction.AndroidFileExports
import com.hea.cli.mobile.interaction.AndroidDownloadDestinations
import com.hea.cli.mobile.interaction.AndroidActivityGateway
import com.hea.cli.mobile.interaction.AndroidCapability
import com.hea.cli.mobile.interaction.AndroidSystemActions
import com.hea.cli.mobile.media.*
import com.hea.cli.mobile.network.AndroidNetworkMonitor
import com.hea.cli.mobile.network.accountApi
import com.hea.cli.mobile.network.AndroidAccountWire
import com.hea.cli.mobile.network.AndroidRouteHttp
import com.hea.cli.mobile.network.AndroidFileCenterFsRemote
import com.hea.cli.mobile.storage.*
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean

/** Only created from a verified online session or explicitly reopened offline session. */
class AndroidAccountResources internal constructor(
    private val context: Context,
    val session: AccountSession,
    private val handle: AccountStorageHandle,
    val caches: AndroidCacheManager,
    val logs: DiagnosticLogs,
    val routes: RouteStatus?,
    private val routeRouter: EndpointRouter,
    private val authToken: String?,
    private val routeHttp: AndroidRouteHttp,
    private val networkMonitor: AndroidNetworkMonitor,
    private val scheduler: AndroidTaskScheduler,
    val taskRoutes: AndroidTaskRoutes,
    private val locale: AndroidAppLocale,
    private val canExecute: suspend () -> Boolean,
    private val serverName: String,
    private val scanControl: com.hea.cli.mobile.backup.BackupScanControl,
    private val authorization: com.hea.cli.common.session.AccountAuthorizationLease? = null,
    private val foregroundUpload: suspend (TaskRecord) -> Boolean = { false },
    private val persistVerified: suspend (com.hea.cli.common.session.AuthorizationStatus, Long) -> Unit = { _, _ -> },
    private val isForeground: () -> Boolean = { false },
    private val syncRuntime: AndroidClientRuntime? = null,
    private val notificationName: String? = serverName,
) {
    val reachability = com.hea.cli.mobile.client.NasReachability()
    // Unlike a temporary loss of network, a cold restore must not start work yet.
    @Volatile internal var awaitingVerification = false
    suspend fun requestConnectionCheck() {
        if (reachability.cacheOnly.value) {
            (routeRouter as? com.hea.cli.common.routing.DefaultEndpointRouter)?.retryFailedConnections(networkMonitor.current().generation)
        }
        reachability.requestCheck()
    }
    /** Status of this account's actual request router, not a global/injected task route. */
    val connectionStatus: RouteStatus? get() = routeRouter as? RouteStatus
    suspend fun tailcatPath(route: com.hea.cli.common.routing.VerifiedRoute): com.hea.cli.mobile.client.TailcatPath {
        checkOpen()
        require(route.endpoint.server == session.account.scope.server)
        authorization?.requireAccess()
        return routeHttp.probeNativePath(route).also { checkOpen() }
    }
    internal val syncCoordinator by lazy {
        val syncWire = com.hea.cli.mobile.miniapp.AccessWire { method, params, mutation ->
            checkOpen()
            val result=try { serverWire().call(method,org.json.JSONObject(params.toString()),if(mutation) ReplaySafety.NON_REPLAYABLE else ReplaySafety.READ_ONLY) }
            catch(error:com.hea.cli.mobile.network.RemoteRpcException) {
                if (method == "sync.status" && error.code == "1003" &&
                    params.keys == setOf("folderId", "enrollmentId", "serverDeviceId"))
                    throw com.hea.cli.mobile.miniapp.SyncSessionMemberMissing()
                if(error.code=="1005")throw com.hea.cli.mobile.miniapp.SyncRevisionConflict()
                throw error
            }
            checkOpen()
            kotlinx.serialization.json.Json.parseToJsonElement(result.toString()) as kotlinx.serialization.json.JsonObject
        }
        val validate: suspend () -> Unit = {
            checkOpen(); check(canExecute()) { "authentication_required" }; authorization?.requireAccess()
        }
        val local = com.hea.cli.mobile.miniapp.AndroidSyncNative(context,handle.locations,Logger("mobile.sync",logs),
            { activityGateway ?: error("foreground_activity_required") }, validate, syncAccount = routeHttp::syncAccount)
        val native = syncRuntime?.let {
            com.hea.cli.mobile.miniapp.AndroidSharedSync(context,local,it,validate)
        } ?: local
        com.hea.cli.mobile.miniapp.SyncCoordinator(syncWire,native) { checkOpen();check(canExecute()) { "authentication_required" } }
    }
    internal fun resumeSync() { lifetime.launch {
        try {
            if(canExecute() && syncCoordinator.hasEnabledFolders() && syncRuntime?.ownsForegroundSync(this@AndroidAccountResources) == true) {
                com.hea.cli.mobile.miniapp.AndroidSyncWindows.schedule(context,session.account.scope)
                com.hea.cli.mobile.miniapp.AndroidSyncService.start(context, session)
            }
        } catch(cancel:kotlinx.coroutines.CancellationException) {throw cancel}
          catch(error:Exception) {
            val window = com.hea.cli.mobile.miniapp.AndroidSyncWindows.window
            if (window.tryLock()) {
                try { syncCoordinator.suspendEngine() } finally { window.unlock() }
            }
            Logger("mobile.sync",logs).warn("sync.execution_window_unavailable",mapOf("type" to error.javaClass.simpleName))
          }
    } }
    private val closed = AtomicBoolean()
    private val closeMutex = Mutex()
    internal val p2pEnrollmentMutex = Mutex()
    val lifetime = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    internal val photoWall = com.hea.cli.mobile.client.AlbumTimelineCache(lifetime)
    val thumbnailCache = com.hea.cli.mobile.media.AndroidThumbnailCache(context, this)
    private val database = AccountDatabase.open(context, handle.locations)
    fun checkOpen() { check(!closed.get()) { "account resources closed" } }
    suspend fun withConnectionQr(bitmap: android.graphics.Bitmap, export: suspend (com.hea.cli.fs.ContentRef) -> Unit) {
        val file = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            java.io.File.createTempFile("connection-", ".png", java.io.File(handle.locations.cache.value))
        }
        try {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                file.outputStream().use { check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)) }
            }
            checkOpen()
            export(content.reference(file))
        } finally { file.delete() }
    }
    val content = AndroidContentAccess(context, handle.locations, ::checkOpen, caches::protect)
    internal val miniComputerName get() = serverName
    internal val syncParticipant get() = authorization?.let {
        com.hea.cli.mobile.miniapp.SyncParticipant(it.status, notificationName, session.account.user.userName)
    }
    suspend fun miniNasAvailable(): Boolean {
        checkOpen()
        val network = networkMonitor.current()
        return authToken != null && !reachability.cacheOnly.value &&
            (network.internetAvailable || network.localNetworkAvailable)
    }
    internal val miniQueryCache = com.hea.cli.mobile.miniapp.MiniQueryCache(
        AndroidQuerySnapshots(handle.locations, caches, miniApps = true),
        online = ::miniNasAvailable,
        checkSession = ::checkOpen,
    )
    val querySnapshots = com.hea.cli.mobile.client.QuerySnapshots(AndroidQuerySnapshots(handle.locations, caches), caches.queryState(session.account.scope), ::checkOpen)
    private val spaceCatalogOwner = com.hea.cli.mobile.client.SpaceCatalogSnapshots(
        session.account.scope, session.generation, AndroidSpaceCatalogStore(handle.locations, caches),
    ) { com.hea.cli.mobile.client.ServerAccountApi(queryTransport()).spaceCatalog() }
    internal val recentDestination = com.hea.cli.mobile.client.ClientRecentDestination(
        session.account.scope, session.generation, AndroidRecentDestinationStore(handle.locations, caches),
    )

    /** Foreground display facts; callers must still check their page/session before publishing. */
    suspend fun onlineSpaceCatalog(): com.hea.cli.mobile.client.ClientSpaceCatalog {
        checkOpen()
        return spaceCatalogOwner.online().catalog.also { checkOpen() }
    }

    suspend fun offlineSpaceCatalog(): com.hea.cli.mobile.client.ClientSpaceCatalog? {
        checkOpen()
        return spaceCatalogOwner.offline()?.catalog.also { checkOpen() }
    }
    fun queryTransport(policy: com.hea.cli.mobile.client.QueryReadPolicy = com.hea.cli.mobile.client.QueryReadPolicy.CACHE_FIRST,
        beforeDispatch: (suspend () -> Unit)? = null): com.hea.cli.mobile.client.ServerAccountTransport {
        val remote = com.hea.cli.mobile.client.ServerAccountTransport { method, params, replay ->
            checkOpen()
            val response = serverWire().call(method, org.json.JSONObject(params.toString()), replay, beforeDispatch = beforeDispatch)
            checkOpen()
            kotlinx.serialization.json.Json.parseToJsonElement(response.toString()) as kotlinx.serialization.json.JsonObject
        }
        return querySnapshots.transport(remote, {
            checkOpen(); val network=networkMonitor.current()
            authToken != null && reachability.permitsRequest() && (network.localNetworkAvailable || network.internetAvailable)
        }, policy)
    }
    val localFiles = AndroidFsLocalStore(handle.locations, database, content, caches, ::checkOpen, querySnapshots::invalidate)
    val localFileSystem: FileSystem = LocalOnlyFileSystem(local = localFiles, clock = System::currentTimeMillis, logger = Logger("mobile.fs", logs))
    /**
     * Builds the account's production local-first Fs facade after the brand shell
     * has supplied its route-bound protocol adapter. Keeping this on the account
     * resource prevents a remote source from being paired with another user's DB.
     */
    fun fileSystem(remote: FsRemoteSource, network: FsNetworkState): FileSystem {
        checkOpen()
        require(remote.scope == session.account.scope && localFiles.scope == session.account.scope)
        return DefaultFileSystem(
            scope = session.account.scope,
            local = localFiles,
            remote = remote,
            network = network,
            clock = System::currentTimeMillis,
            logger = Logger("mobile.fs", logs),
            nativeContent = localFiles.nativeContent(remote) { authorization?.requireAccess(); checkOpen() },
        )
    }
    internal fun serverWire(): AndroidAccountWire {
        checkOpen()
        return AndroidAccountWire(session.account.scope, authToken ?: throw com.hea.cli.mobile.network.AuthRequiredException(),
            routeRouter, networkMonitor, routeHttp, Logger("mobile.wire", logs), authorization, persistVerified, reachability)
    }
    /** Account-bound local-first remote filesystem. Offline sessions expose cached data only. */
    private val sharedFileSystem: FileSystem by lazy { createFileSystem() }
    fun fileSystem(): FileSystem { checkOpen(); return sharedFileSystem }
    private fun createFileSystem(): FileSystem {
        checkOpen()
        val token = authToken ?: return localFileSystem
        val wire = AndroidAccountWire(session.account.scope, token, routeRouter, networkMonitor, routeHttp, Logger("mobile.wire", logs), authorization, persistVerified, reachability)
        val remote = AndroidFileCenterFsRemote(session.account.scope, wire)
        return fileSystem(remote, object : FsNetworkState {
            override suspend fun isOnline(): Boolean {
                val current = networkMonitor.current()
                return reachability.permitsRequest() && (current.internetAvailable || current.localNetworkAvailable)
            }
        })
    }
    /** Remote playback stays streaming; only completed Fs content is considered by Media3 as cache. */
    fun streamingMediaResolver(nvrSession: String? = null): AndroidStreamingMediaResolver? {
        checkOpen()
        val token = authToken ?: return null
        return AndroidAccountWire(session.account.scope, token, routeRouter, networkMonitor, routeHttp,
            Logger("mobile.wire", logs), authorization, persistVerified, reachability).streamingMediaResolver(nvrSession)
    }
    /** Picker source facts are captured before copying into account work storage. */
    suspend fun enqueueUpload(uri: android.net.Uri, destination: RemotePath, albumId: String?): Outcome<TaskRecord> =
        com.hea.cli.common.logging.businessOutcome(Logger("mobile.upload", logs), "upload.selection") { trace ->
            enqueueUploadObserved(uri, destination, albumId, trace).also { result ->
                if (result is Outcome.Success) trace.event("task_registered", mapOf("taskId" to result.value.ref.id))
            }
        }
    private suspend fun enqueueUploadObserved(uri: android.net.Uri, destination: RemotePath, albumId: String?,
        trace: com.hea.cli.common.logging.BusinessDiagnostics): Outcome<TaskRecord> {
        trace.stage("source")
        checkOpen()
        val name = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            } ?: throw java.io.IOException("source_name_unavailable")
        }
        val original = com.hea.cli.fs.ContentRef(uri.toString())
        val pair = when (val resolved = motionSources.forImage(uri)) {
            is Outcome.Failure -> return resolved
            is Outcome.Success -> resolved.value
        }
        val stagedRefs = mutableListOf<com.hea.cli.fs.ContentRef>()
        try {
            if (pair != null) when (val valid = motionSources.validate(pair)) {
                is Outcome.Failure -> return valid
                is Outcome.Success -> Unit
            }
            trace.stage("metadata")
            val snapshot = AndroidUploadMetadata(context, motionPhotos, session.account.scope).read(original, name, System.currentTimeMillis())
            trace.stage("staging")
            val staged = content.stage(original).also { stagedRefs += it }
            val stagedPair = pair?.let {
                val video = requireNotNull(it.video)
                val stagedVideo = content.stage(video.content).also { ref -> stagedRefs += ref }
                when (val valid = motionSources.validate(it)) {
                    is Outcome.Failure -> return valid
                    is Outcome.Success -> Unit
                }
                it.copy(image = it.image.copy(content = staged), video = video.copy(content = stagedVideo))
            }
            trace.stage("enqueue")
            val result = taskCenter.enqueue(TaskRequest(session.account.scope,
                TaskPayload.Upload(staged, destination, if (stagedPair != null) motionPhotoFileName(name) else name,
                    motionPhoto = stagedPair?.let { MotionPhotoUpload(it) }, albumId = albumId,
                    sourceMetadata = kotlinx.serialization.json.Json.parseToJsonElement(snapshot.metadata.toString()) as kotlinx.serialization.json.JsonObject,
                    captureTimeEvidence = snapshot.captureTimeEvidence),
                java.util.UUID.randomUUID().toString(), limits = TransferLimits(allowMeteredNetwork = true)), userInitiated = true)
            if (result is Outcome.Success) stagedRefs.clear() // Durable task now owns these files.
            return result
        } finally { stagedRefs.forEach { content.privateFile(it)?.delete() } }
    }

    fun backupRemoteProbe(trigger: BackupTrigger = BackupTrigger.SYSTEM_BACKGROUND, operationId: String? = null): BackupRemoteProbe? {
        checkOpen()
        val token = authToken ?: return null
        val wire = AndroidAccountWire(session.account.scope, token, routeRouter, networkMonitor, routeHttp,
            Logger("mobile.wire", logs), authorization, persistVerified)
        return object : BackupRemoteProbe {
            // This probe is scoped to one planning run, never persisted across account switches.
            private val sourceAlbums = mutableMapOf<String, String>()
            override val scope = session.account.scope
            override suspend fun probe(policy: BackupPolicy, item: BackupItem): Outcome<RemoteBackupProbe> =
                when (val result = probeBatch(policy, listOf(item))) {
                    is Outcome.Failure -> result
                    is Outcome.Success -> Outcome.Success(result.value.single())
                }
            override suspend fun probeBatch(policy: BackupPolicy, items: List<BackupItem>): Outcome<List<RemoteBackupProbe>> {
                if (policy.scope != scope || items.any { it.source.id.isBlank() }) return Outcome.Failure(ProtocolFailure.InvalidInput)
                return try {
                    Logger("mobile.backup", logs).info("backup.verify_batch.started", mapOf("count" to items.size.toString()) +
                        (operationId?.let { mapOf("operationId" to it) } ?: emptyMap()))
                    val api = wire.accountApi()
                    val result = com.hea.cli.mobile.client.verifyBackupBatch(api, policy, items, backupCatalog) { item ->
                        if (policy.kind != BackupKind.PHOTO_BACKUP) null else {
                            val sourceAlbum = com.hea.cli.mobile.media.AndroidUploadMetadata(context, motionPhotos, session.account.scope).album(item.source)
                                ?: throw java.io.IOException("backup_source_album_unavailable")
                            val key = policy.id + "\n" + sourceAlbum.toString() + "\n" + policy.destinationFor(item).value
                            sourceAlbums[key] ?: api.syncSource(
                                kotlinx.serialization.json.Json.parseToJsonElement(sourceAlbum.toString()) as kotlinx.serialization.json.JsonObject,
                                policy.destinationFor(item).value, recreateRemoved = trigger.recreateRemovedSourceAlbum, profile = policy.profile
                            ).also { sourceAlbums[key] = it }
                        }
                    }
                    Logger("mobile.backup", logs).info(if (result is Outcome.Success) "backup.verify_batch.completed" else "backup.verify_batch.failed", mapOf("count" to items.size.toString()) +
                        (operationId?.let { mapOf("operationId" to it) } ?: emptyMap()))
                    result
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: com.hea.cli.mobile.network.RemoteRpcException) { Outcome.Failure(ProtocolFailure.Remote(e.code)) }
                catch (e: Exception) {
                    Logger("mobile.backup", logs).warn("backup.probe.failed", mapOf("type" to e.javaClass.simpleName) +
                        (operationId?.let { mapOf("operationId" to it) } ?: emptyMap()))
                    Outcome.Failure(ProtocolFailure.Unavailable)
                }
            }

        }
    }
    fun taskExecutor(): TaskExecutor? {
        checkOpen()
        val token = authToken ?: return null
        val wire = AndroidAccountWire(session.account.scope, token, routeRouter, networkMonitor, routeHttp,
            Logger("mobile.wire", logs), authorization, persistVerified)
        val delegate = AndroidCoreTaskExecutor(wire, token, routeRouter, networkMonitor, taskNetwork, content,
            downloads, traffic, backupCatalog, context.applicationInfo.loadLabel(context.packageManager).toString()
                .replace(Regex("[/\\\\\\u0000]"), "_").trim().take(120), Logger("mobile.transfer", logs), com.hea.cli.mobile.media.AndroidUploadMetadata(context, motionPhotos, session.account.scope), motionPhotos, motionSources,
            verifyBackupRoot = ::verifyBackupDestination, verifiedRoots = backupRoots::verifiedPhotoRoots,
            siblingReader = { AndroidBackupSourceReader(context, photos, grants, motionSources) })
        return object : TaskExecutor {
            override suspend fun execute(record: TaskRecord, checkpoint: suspend (TaskCheckpoint, com.hea.cli.protocol.common.TransferProgress) -> Unit): TaskExecutionResult =
                if (record.request.payload is TaskPayload.Upload || record.request.payload is TaskPayload.Backup)
                    querySnapshots.contentMutation { delegate.execute(record, checkpoint) }
                else delegate.execute(record, checkpoint)
        }
    }
    val tasks = AndroidTaskStore(session.account.scope, database, ::checkOpen, logger = Logger("mobile.task-store", logs))
    val grants = AndroidDocumentGrants(context, database, ::checkOpen)
    val photos = AndroidPhotoLibrary(context, logs)
    @Volatile private var activityGateway: AndroidActivityGateway? = null
    /** Bind the current foreground Activity for permission and picker prompts. */
    fun attachActivity(gateway: AndroidActivityGateway) { activityGateway = gateway }
    fun detachActivity(gateway: AndroidActivityGateway) { if (activityGateway === gateway) activityGateway = null }
    val localMedia = AndroidLocalMediaInteractions(photos, {
        val gateway = activityGateway ?: throw IllegalStateException("foreground_activity_required")
        gateway.request(AndroidCapability.PHOTO_BACKUP)
    }, ::checkOpen)
    val motionPhotos = AndroidMotionPhotoCodec(content, ::checkOpen)
    val motionSources = AndroidMotionPhotoSources(photos, motionPhotos)
    val backupSources = AndroidBackupSourceReader(context, photos, grants, motionSources, Logger("mobile.backup.source", logs))
    val backupPolicies = AndroidBackupPolicyStore(session.account.scope, database, ::checkOpen)
    val backupRoots = DefaultBackupRoots(
        scope = session.account.scope,
        deviceName = backupPolicies.deviceName,
        local = AndroidBackupRootStore(session.account.scope, database, ::checkOpen),
        remote = authToken?.let { token -> AndroidBackupRootRemote(account = session.account,
            wire = AndroidAccountWire(session.account.scope, token, routeRouter, networkMonitor, routeHttp, Logger("mobile.wire", logs), authorization, persistVerified),
            logger = Logger("mobile.backup.location", logs)) },
        logger = Logger("mobile.backup.root", logs),
    )
    fun backupRootPath(root: BackupRoot): RemotePath = RemotePath(com.hea.cli.mobile.client.SpacePaths.personalRoot(session.account.scope.userId) + "/${root.value}")
    suspend fun verifyBackupDestination(destination: RemotePath, profile: BackupProfile? = null): Outcome<Unit> {
        val key = profile ?: when(val selected = backupRoots.profile()) {
            is Outcome.Failure -> return selected
            is Outcome.Success -> selected.value.copy(tag = DEFAULT_BACKUP_TAG)
        }
        return when(val loaded = backupRoots.refresh(key)) {
            is Outcome.Failure -> loaded
            is Outcome.Success -> if(loaded.value != null && backupRootPath(loaded.value).value == destination.value.trimEnd('/'))
                Outcome.Success(Unit) else Outcome.Failure(ProtocolFailure.Conflict)
        }
    }
    val backupCatalog = AndroidBackupCatalog(session.account.scope, database, ::checkOpen)
    val albumMetadata = AndroidAlbumMetadataReader(photos, backupCatalog)
    val backupPlanner = DefaultBackupPlanner(session.account.scope, Logger("mobile.backup.planner", logs))
    val exports = AndroidFileExports(context, content, context.applicationInfo.loadLabel(context.packageManager).toString()
        .replace(Regex("[/\\\\\\u0000]"), "_").trim().take(120))
    val downloads = AndroidDownloadDestinations(context, database, ::checkOpen, mutex = caches.accountLock(session.account.scope))
    val actions = AndroidSystemActions(context, content)
    val thumbnails = AndroidThumbnails(context, content, caches)
    val motionPhotoDetector = AndroidMotionPhotoDetector(motionPhotos)
    /** Android OEM/native import is opt-in after a verified provider capability probe. */
    val motionPhotoMaterializer = AndroidMotionPhotoMaterializer(
        exports = exports,
        verifiedCapability = { MotionPhotoCapability(MotionPhotoPlatform.ANDROID, MotionPhotoImportLayout.MERGED_FILE_ONLY) },
        codec = motionPhotos,
    )
    val recorder = AndroidAudioRecorder(context, content, ::checkOpen)
    val networks = networkMonitor
    val taskNetwork = AndroidTaskNetwork(networks, taskRoutes, routeHttp, backupPolicies.photoNetwork)
    val photoActivity by lazy {
        observePhotoActivity(database, networks, backupPolicies.photoNetwork, taskRoutes,
            syncRuntime?.backupPlanning ?: flowOf(emptyMap()))
            .retryWhen { error, _ ->
                if (error is CancellationException) throw error
                Logger("mobile.backup", logs).warn("backup.status_read_failed", mapOf("type" to error.javaClass.simpleName))
                delay(1_000)
                true
            }.stateIn(lifetime, SharingStarted.WhileSubscribed(), null)
    }
    val traffic = DefaultTrafficController()
    val notifications = AndroidTaskNotifications(context, Logger("mobile.notifications", logs),
        localizedContext = locale::context, canExecute = canExecute, foregroundUpload = foregroundUpload,
        ownsGrant = { scope ->
            scope == session.account.scope && (syncRuntime == null ||
                authorization?.status?.let(syncRuntime::ownsNotificationGrant) == true)
        },
        currentRecord = { (tasks.get(it) as? Outcome.Success)?.value },
        isForeground = isForeground,
        backgroundRecordingReady = { record ->
            val id = record.checkpoint?.transferId
            id != null && !isForeground() && downloads.recordingCopy(id) != null && !isForeground()
        },
        targetName = { notificationName.orEmpty() }, connectionPath = { taskRoutes.route(it)?.endpoint?.entry?.connectionPath },
        accountName = { session.account.user.userName }, backupCounts = tasks::backupProgress,
        backupActivity = { syncRuntime?.currentPhotoActivity(session.account.scope) ?: photoActivity.value })
    val taskCenter = DefaultTaskCenter(tasks, scheduler, notifications, Logger("mobile.tasks", logs), canExecute = { !closed.get() && session.mode == com.hea.cli.common.session.SessionMode.ONLINE && canExecute() }, scanControl = scanControl)
    val backupCoordinator = DefaultBackupCoordinator(session.account.scope, backupPolicies, backupSources, backupPlanner, taskCenter, backupCatalog,
        Logger("mobile.backup", logs), ::checkOpen, now = System::currentTimeMillis, allowed = AndroidBackupConditions(context, networks, Logger("mobile.backup", logs))::allows,
        verifyLocation = { policy ->
            verifyBackupDestination(policy.destination, policy.profile)
        })
    val mediaChanges = AndroidMediaChanges(context)
    private val playbackLock = Mutex()
    @Volatile private var playback: AndroidPlayback? = null
    suspend fun player(files: FileSystem? = localFileSystem, streaming: AndroidStreamingMediaResolver? = null): AndroidPlayback = playbackLock.withLock {
        checkOpen()
        playback?.takeUnless { it.state.value.phase == com.hea.cli.mobile.media.PlaybackPhase.CLOSED } ?: AndroidPlayback(context, files, content, streaming, Logger("mobile.playback", logs), ::checkOpen).also { playback = it }
    }
    fun activePlayback(): AndroidPlayback? = playback
    internal val nativeMaterialReference get() = routeHttp.nativeMaterialReference
    internal suspend fun replaceNative(account: NativeAccountLease?) { checkOpen(); routeHttp.installNative(account) }
    internal fun cancelRequests() { routeHttp.cancelRequests(); taskNetwork.close() }
    internal fun interruptRequests() { routeHttp.close(); taskNetwork.close() }
    suspend fun close() = closeMutex.withLock {
        if (!closed.compareAndSet(false, true)) return@withLock
        recentDestination.close()
        spaceCatalogOwner.close()
        lifetime.cancel()
        interruptRequests()
        withContext(NonCancellable) {
            lifetime.coroutineContext[Job]?.join()
            if (playback != null) withContext(Dispatchers.Main.immediate) { context.stopService(android.content.Intent(context, AndroidPlaybackService::class.java)) }
            playbackLock.withLock { playback?.close(); playback = null }
            recorder.close()
            syncCoordinator.suspendEngine()
            interruptRequests()
            routeHttp.awaitClosed()
            activityGateway = null
            withContext(Dispatchers.IO) { database.close() }
            handle.close()
        }
    }
}
