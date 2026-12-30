package com.hea.cli.mobile.ui

import com.hea.cli.common.routing.hasNoNetwork

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.hea.cli.common.session.AccountSession
import com.hea.cli.common.scope.AccountRecord
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.fs.*
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.app.LegalDocument
import com.hea.cli.mobile.app.OnlineLegalLinks
import com.hea.cli.mobile.testhost.BuildConfig
import com.hea.cli.mobile.testhost.R
import com.hea.cli.mobile.app.LegalOnboarding
import com.hea.cli.mobile.backup.*
import com.hea.cli.mobile.client.*
import com.hea.cli.mobile.interaction.*
import com.hea.cli.mobile.media.*
import com.hea.cli.mobile.network.AndroidVerifiedService
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import com.hea.cli.protocol.filecenter.*
import kotlinx.serialization.json.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Native presentation state. Shared SDK owns protocol, files, backup decisions and durable tasks. */
enum class PreviewOrigin { MEDIA, FILES, SEARCH, FAVORITES }

internal sealed interface ThumbnailResult {
    data object Loading : ThumbnailResult
    data class Ready(val bitmap: Bitmap) : ThumbnailResult
    data object Unavailable : ThumbnailResult
    data object Failed : ThumbnailResult
}

class AppModel(application: Application, private val savedState: androidx.lifecycle.SavedStateHandle) : AndroidViewModel(application) {
    data class CreatedDirectoryNotice(val id: String, val session: com.hea.cli.common.session.AccountSession, val parent: String, val node: FsNode)
    private val runtime = (application as AndroidClientApplication).client
    internal val languageTag = runtime.locale.selectedTag
    internal suspend fun selectLanguage(tag: String?) =
        isFlashNas && runtime.locale.select(tag) is Outcome.Success

    internal val miniDiagnosticSink: com.hea.cli.common.logging.LogSink get() = runtime.logs
    val miniPackages by lazy { com.hea.cli.mobile.miniapp.AndroidMiniPackages(application, runtime.networks,
        allowPreview = com.hea.cli.mobile.testhost.BuildConfig.DEBUG,
        cloudUpdates = { server.miniUpdates(BuildConfig.CLOUD_RPC_URL) }, diagnosticSink=runtime.logs) }
    suspend fun downloadHost() = com.hea.cli.mobile.miniapp.androidDownloadHost(runtime)
    suspend fun nvrHost(onPlay: suspend (com.hea.cli.mobile.media.AndroidPlayback, String?) -> Unit): com.hea.cli.mobile.miniapp.MiniHost {
        val resources = account()
        return com.hea.cli.mobile.miniapp.androidNvrHost(runtime, com.hea.cli.mobile.miniapp.MiniHost { operation, params ->
            check(account() === resources) { "session_closed" }
            val session = (params["sessionId"] as? kotlinx.serialization.json.JsonPrimitive)?.content
            if(operation == "media.play") {
                val path = if(session != null) com.hea.cli.fs.AccessPath(com.hea.cli.mobile.miniapp.nvrLivePath(params.getValue("target") as kotlinx.serialization.json.JsonObject))
                    else com.hea.cli.fs.AccessPath(com.hea.cli.mobile.miniapp.nvrFilePath(params.getValue("target") as kotlinx.serialization.json.JsonObject))
                resources.activePlayback()?.close()
                val player = resources.player(if(session != null) null else resources.fileSystem(), resources.streamingMediaResolver(session))
                try {
                    player.load(PlaybackRequest(PlaybackSource.File(path))).valueOrThrow()
                    onPlay(player, session)
                } catch(error: Throwable) {
                    withContext(NonCancellable) { player.close() }
                    throw error
                }
            } else if (operation == "recording.view") {
                val prefs = getApplication<Application>().getSharedPreferences("camera-replay", android.content.Context.MODE_PRIVATE)
                params["view"]?.jsonPrimitive?.content?.let { view ->
                    require(view == "list" || view == "grid")
                    prefs.edit().putString("view", view).apply()
                }
                return@MiniHost JsonPrimitive(prefs.getString("view", "grid") ?: "grid")
            } else if (operation == "media.thumbnail") {
                val target = params.getValue("target").jsonObject
                val path = AccessPath(com.hea.cli.mobile.miniapp.nvrFilePath(target))
                val stat = resources.fileSystem().stat(path)
                val node = (stat as? FsResult.Success)?.value?.value ?: return@MiniHost JsonNull
                val result = thumbnail(resources, node) as? ThumbnailResult.Ready ?: return@MiniHost JsonNull
                val encoded = withContext(Dispatchers.Default) {
                    val bytes = java.io.ByteArrayOutputStream()
                    if (!result.bitmap.compress(Bitmap.CompressFormat.JPEG, 78, bytes)) return@withContext null
                    android.util.Base64.encodeToString(bytes.toByteArray(), android.util.Base64.NO_WRAP)
                }
                check(account() === resources) { "session_closed" }
                return@MiniHost encoded?.let { JsonPrimitive("data:image/jpeg;base64,$it") } ?: JsonNull
            } else if (operation == "transfer.downloadStates") {
                val ids = params.getValue("recordingIds").jsonArray
                require(ids.size <= 100)
                val details = isFlashNas && params["details"]?.jsonPrimitive?.booleanOrNull == true
                val states = ids.map { it.jsonPrimitive.content }.distinct().associateWith { id ->
                    val row = resources.tasks.recordingDownload(id).record
                    when {
                        row == null -> JsonNull
                        !details -> JsonPrimitive(row.state.name)
                        row.state != TaskState.SUCCEEDED -> row.recordingStatus()
                        else -> try {
                            val copy = resources.downloads.recordingCopy(requireNotNull(row.checkpoint?.transferId))
                            row.recordingStatus(readable = copy != null, missing = copy == null, label = copy?.label)
                        } catch (cancel: CancellationException) { throw cancel }
                          catch (_: Exception) { row.recordingStatus() }
                    }
                }
                check(account() === resources) { "session_closed" }
                return@MiniHost JsonObject(states)
            } else if(operation == "transfer.download") {
                val recordingId = params["recordingId"]?.jsonPrimitive?.content
                val attempt = recordingId?.let { resources.tasks.recordingDownload(it) }
                val row = attempt?.record
                val copy = if (row?.state == TaskState.SUCCEEDED)
                    resources.downloads.recordingCopy(requireNotNull(row.checkpoint?.transferId)) else null
                check(account() === resources) { "session_closed" }
                if (isFlashNas && params["open"]?.jsonPrimitive?.booleanOrNull == true) {
                    require(params.keys == setOf("recordingId", "open"))
                    if (copy == null) return@MiniHost buildJsonObject { put("state",
                        if (row?.state == TaskState.SUCCEEDED) "MISSING" else "UNAVAILABLE") }
                    resources.activePlayback()?.close()
                    val player = resources.player(files = null)
                    try {
                        player.load(PlaybackRequest(PlaybackSource.Local(copy.ref))).valueOrThrow()
                        check(account() === resources) { "session_closed" }
                        onPlay(player, null)
                    } catch (error: Throwable) {
                        withContext(NonCancellable) { player.close() }
                        throw error
                    }
                    return@MiniHost buildJsonObject { put("opened", true) }
                }
                if (attempt != null && !attempt.mayEnqueue(missing = copy == null))
                    return@MiniHost buildJsonObject { put("state", requireNotNull(row).state.name) }
                offerTransferNotifications()
                check(account() === resources) { "session_closed" }
                val path = AccessPath(com.hea.cli.mobile.miniapp.nvrFilePath(params.getValue("target").jsonObject))
                val stat = resources.fileSystem().stat(path)
                val node = (stat as? FsResult.Success)?.value?.value ?: error("service_unavailable")
                check(account() === resources) { "session_closed" }
                val task = resources.taskCenter.enqueue(TaskRequest(resources.session.account.scope,
                    TaskPayload.Download(DownloadRequest(DownloadSource.File(RemotePath(path.value)), null), node.id, node.revision),
                    attempt?.nextKey ?: java.util.UUID.randomUUID().toString(), limits = TransferLimits(allowMeteredNetwork = true)), userInitiated = true).valueOrThrow()
                check(account() === resources) { "session_closed" }
                return@MiniHost buildJsonObject { put("state", task.state.name) }
            } else error("capability_denied")
            kotlinx.serialization.json.JsonObject(emptyMap())
        }, recordingResults = isFlashNas)
    }
    suspend fun managementHost() = com.hea.cli.mobile.miniapp.androidManagementHost(runtime)
    suspend fun syncHost() = com.hea.cli.mobile.miniapp.androidSyncHost(runtime)
    suspend fun networkHost() = com.hea.cli.mobile.miniapp.androidNetworkHost(runtime)
    suspend fun accessHost() = com.hea.cli.mobile.miniapp.androidAccessHost(runtime)
    suspend fun miniAppOrder(expected: String, edited: List<String>? = null): List<String> {
        return runtime.miniAppOrder(expected, edited).also {
            if (edited != null) miniDirectory.refresh()
        }
    }
    val miniDirectory = com.hea.cli.mobile.miniapp.LocalMiniDirectory(viewModelScope) { session ->
        val trace = com.hea.cli.common.logging.BusinessDiagnostics(
            com.hea.cli.common.logging.Logger("mobile.miniapp", runtime.logs), "miniapp.directory")
        try {
            val available = com.hea.cli.mobile.miniapp.MiniAppOrder.defaults
            val versions = available.mapNotNull { id -> miniLocalVersion(id)?.let { id to it } }.toMap()
            val order = if (session == null) available else runtime.miniAppOrder(session, available = available)
            trace.completed(mapOf("count" to order.size.toString()))
            com.hea.cli.mobile.miniapp.MiniDirectorySnapshot(order, versions)
        } catch (e: Exception) { trace.exception(e); throw e }
    }
    suspend fun searchMiniApps(query:String)= (server.miniUpdates(BuildConfig.CLOUD_RPC_URL) ?: throw ClientException("unavailable")).search(query,perPage=100)
    suspend fun miniLocalVersion(id: String): com.hea.cli.mobile.miniapp.MiniLocalVersion? {
        val installed = miniPackages.presentationRecord(id)
        val app = installed ?: miniPackages.bundled(id) ?: return null
        return com.hea.cli.mobile.miniapp.MiniLocalVersion(app.release.app.version, app.cloud?.label, installed == null)
    }
    suspend fun miniAppDetail(id:String)= (server.miniUpdates(BuildConfig.CLOUD_RPC_URL) ?: throw ClientException("unavailable")).detail(id)
    internal fun recordMiniOpenFailure(id: String, stage: String, error: Exception) {
        val code=when(error) {
            is ClientException -> error.detail.takeIf { it.matches(Regex("[A-Z][A-Z0-9_]{0,80}")) } ?: error.code.takeIf { it.matches(Regex("[a-z][a-z0-9_]{0,80}")) } ?: "operation_failed"
            is com.hea.cli.mobile.miniapp.MiniRepositoryUnavailable -> "repository_unavailable"
            else -> error.message?.takeIf { it in setOf("version_conflict","repair_would_downgrade","invalid_digest","identity_mismatch","preview_not_allowed","bridge_incompatible","mini_backend_required") } ?: "operation_failed"
        }
        com.hea.cli.common.logging.Logger("mobile.miniapp",runtime.logs).warn(if(stage=="background_update") "miniapp.update_check_failed" else "miniapp.open_failed",
            mapOf("miniAppId" to id,"stage" to stage, "code" to code))
    }
    suspend fun miniPreflight(id:String)=server.miniPreflight(id,BuildConfig.CLOUD_RPC_URL)
    private val miniOpenLock=Mutex()
    suspend fun openMiniResources(id:String, redownload:Boolean = false, update:Boolean = false,
        cachedOpen: ((suspend () -> Boolean) -> Unit)? = null):com.hea.cli.mobile.miniapp.InstalledMiniApp = miniOpenLock.withLock {
        val owner = account()
        val log=com.hea.cli.common.logging.Logger("mobile.miniapp",runtime.logs)
        val requestId=java.util.UUID.randomUUID().toString()
        val started=android.os.SystemClock.elapsedRealtime()
        val context=mapOf("requestId" to requestId,"miniAppId" to id,"action" to if(redownload) "redownload" else if(update) "update" else "open","channel" to if(runtime.appStore.load().valueOrThrow().miniTestUpdates) "test" else "main")
        log.info("miniapp.resources_started",context)
        var failureStage = "resources"
        try {
            val downloadStatus = id == "download" && !redownload && !update && cachedOpen != null
            var deferBackend = false
            val loader = com.hea.cli.mobile.miniapp.MiniAppLoader(miniPackages) { app ->
                if (runtime.currentAccount() !== owner) throw ClientException("session_closed")
                deferBackend = !owner.miniNasAvailable()
                if (deferBackend) return@MiniAppLoader
                failureStage = "backend"
                log.info("miniapp.backend_check_started",context+mapOf("version" to app.release.app.version))
                deferBackend = !server.miniBackend(owner.session, app,
                    allowDownloadStatus = downloadStatus)
                log.info("miniapp.backend_check_completed",context)
                failureStage = "activation"
            }
            (if(redownload) loader.redownload(id) else if(update) loader.update(id) else loader.open(id)).also { app ->
                if (deferBackend) cachedOpen?.invoke { server.miniBackend(owner.session, app, allowDownloadStatus = downloadStatus) }
                miniDirectory.refresh()
                log.info("miniapp.resources_completed",context+mapOf("version" to app.release.app.version,"durationMs" to (android.os.SystemClock.elapsedRealtime()-started).toString())+listOfNotNull(app.cloud?.label?.let { "resultChannel" to it }).toMap())
            }
        } catch(error:Exception) {
            if (error is kotlinx.coroutines.CancellationException) throw error
            val code = when (error) {
                is ClientException -> error.code
                is com.hea.cli.mobile.miniapp.MiniRepositoryUnavailable -> "repository_unavailable"
                else -> error.message?.takeIf { it in setOf("version_conflict", "repair_would_downgrade",
                    "invalid_digest", "identity_mismatch", "preview_not_allowed", "bridge_incompatible") } ?: "operation_failed"
            }
            log.warn("miniapp.resources_failed",context+mapOf("stage" to failureStage, "code" to code,
                "type" to error.javaClass.simpleName));throw error
        }
    }
    private val server = AndroidServerClient(runtime, isFlashNas)
    val appUpdates = com.hea.cli.mobile.client.AndroidAppUpdates(application, runtime, viewModelScope, BuildConfig.UPDATE_CHECK_INTERVAL_MS) {
        server.appUpdates(BuildConfig.CLOUD_RPC_URL)
    }
    private val overview = AccountOverview(runtime.registry, runtime.caches)
    private val savedDirectory = SavedComputerDirectory(viewModelScope,
        { overview.computers().valueOrThrow() },
        { runtime.accountSessions.presentations().valueOrThrow() }) { event, fields ->
        com.hea.cli.common.logging.Logger("mobile.accounts", runtime.logs).info(event, fields)
    }
    private var connectionObserver: Job? = null
    fun recordWindowLayout(fields: Map<String, String>) {
        viewModelScope.launch(Dispatchers.IO) {
            com.hea.cli.common.logging.Logger("mobile.window", runtime.logs).info("window.layout", fields)
        }
    }
    fun recordConnectionIndicator(
        network: com.hea.cli.common.routing.NetworkTransport?,
        display: com.hea.cli.mobile.client.ConnectionDisplay,
    ) {
        val route = display.route
        com.hea.cli.common.logging.Logger("mobile.connection", runtime.logs).info("indicator.displayed", mapOf(
            "networkTransport" to (network?.name ?: "UNKNOWN"),
            "entryKind" to (route?.endpoint?.entry?.kind?.name ?: "NONE"),
            "endpointTransport" to (route?.endpoint?.entry?.transport?.name ?: "NONE"),
            "connectionPath" to (route?.endpoint?.entry?.connectionPath?.name ?: "UNKNOWN"),
            "tailcatPath" to display.tailcatPath.name,
            "indicator" to display.indicator.name.lowercase(),
        ))
    }
    private val foreground = MutableStateFlow(false)
    fun foreground(visible: Boolean) {
        if (visible && !foreground.value) {
            mutable.update { state ->
                if (state.activeSession?.mode == com.hea.cli.common.session.SessionMode.ONLINE && !state.offlineBrowsing &&
                    state.network?.hasNoNetwork() != true)
                    state.copy(checkingConnection = true) else state
            }
            runtime.networks.requestRefresh()
        }
        foreground.value = visible
        if (!visible) mutable.update { it.copy(tailcatPath = null, checkingConnection = false, reconnecting = false) }
        if (visible) appUpdates.check(false)
    }
    private var overviewJob: Job? = null
    private var overviewRevision = 0L
    private var overviewSession: com.hea.cli.common.session.AccountSession? = null
    private var overviewScope: com.hea.cli.common.scope.AccountScope? = null
    private var storageJob: Job? = null
    private val qr = AndroidConnectionQr(application)
    private var importedConnection: NasConnectionImport? = null
    var incomingConnection by mutableStateOf<ClientAccessFields?>(null)
        private set

    fun receiveConnection(intent: android.content.Intent?) {
        if (intent?.action != android.content.Intent.ACTION_VIEW) return
        val raw = intent.dataString ?: return
        if (!isNasConnectionLink(raw)) return
        intent.data = null
        incomingConnection = parseQr(raw)
        traceConnectionImport("received_by_activity", incomingConnection != null)
    }

    fun traceConnectionImport(stage: String, hasTarget: Boolean) {
        com.hea.cli.common.logging.Logger("mobile.connection", runtime.logs)
            .info("import.navigation", mapOf("stage" to stage, "hasTarget" to hasTarget.toString()))
    }

    var importedLoginTarget by mutableStateOf<String?>(null)
        private set

    fun showImportedLogin(target: String?) { importedLoginTarget = target }

    fun acceptImportedConnection(fields: ClientAccessFields) {
        incomingConnection = null
        editDeviceCode(fields.accessName, fields.accessCode, fields.imported)
    }

    private val deviceConnection = DeviceConnection(viewModelScope,
        { name, code -> server.resolve(BuildConfig.CLOUD_RPC_URL, name, code, importedConnection) }, server::selectConnection)
    val deviceState = deviceConnection.state
    var accessName by mutableStateOf("")
        private set
    var accessCode by mutableStateOf("")
        private set
    private var deviceNetworkObserver: Job? = null
    private var qrGeneration = 0L
    private var qrWork: Job? = null
    private val decoder = AndroidFileImages(application)
    private fun clearThumbnailMemory() = runtime.invalidateThumbnails(mutable.value.activeSession)
    private val memoryCallbacks = object : android.content.ComponentCallbacks2 {
        override fun onConfigurationChanged(config: android.content.res.Configuration) {}
        override fun onLowMemory() { runtime.trimThumbnails(true) }
        override fun onTrimMemory(level: Int) {
            if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) runtime.trimThumbnails(true)
            else if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
                runtime.trimThumbnails(false)
            }
        }
    }
    init { application.registerComponentCallbacks(memoryCallbacks) }
    private var activity: AndroidActivityGateway? = null
    private var operation: Job? = null
    private var completionRefresh: Job? = null
    enum class ContentView { FILES, MEDIA, ALBUMS }
    private var visibleContent: ContentView? = null
    private var immediateContentRefresh = false
    private val dirtyContent = mutableSetOf<ContentView>()
    internal val automaticRefreshRunning: Boolean get() = completionRefresh?.isActive == true
    internal var directoryRefreshGeneration = 0L
        private set
    fun visibleContent(view: ContentView?) {
        if(visibleContent == view) return
        completionRefresh?.cancel()
        completionRefresh = null
        visibleContent = view
        scheduleContentRefresh()
    }
    private var directoryRead: Job? = null
    private var photoPreviewRead: Job? = null
    private var originalReader: Job? = null
    private suspend fun releasePreview() {
        photoPreviewRead?.cancelAndJoin()
        mutable.value.player?.close()
        originalReader?.cancelAndJoin()
        originalReader = null
    }
    private var navigationRead: Job? = null
    private val fileBackMutex = Mutex()
    private var connectionOperation = false
    private var taskObserver: Job? = null
    private var discoveryObserver: Job? = null
    private var discovery: com.hea.cli.mobile.network.AndroidDiscoveryController? = null
    private var epoch = 0L
    private var loginTarget: String? = null
    private var reauthenticationContent: State? = null
    private var connectionGeneration = 0L
    var savedLogin by mutableStateOf<Pair<ClientConnectionSetup, String>?>(null)
        private set
    var savedLoginScope by mutableStateOf<AccountScope?>(null)
        private set
    private var nativeReauthenticationScope: AccountScope? = null
    internal var removal by mutableStateOf<RemovalPrompt?>(null)
        private set
    private var removalRead: Job? = null
    private var removalReturn: Pair<RemovalPrompt, AccountSession>? = null
    var loginPassword by mutableStateOf("")
        private set
    fun updateLoginPassword(value: String) { loginPassword = value }
    var confirmPassword by mutableStateOf("")
        private set
    fun updateConfirmPassword(value: String) { confirmPassword = value }
    fun clearLoginPassword() { loginPassword = ""; confirmPassword = "" }
    fun bindLoginTarget(target: String) {
        if (target != loginTarget) { loginTarget = target; clearLoginPassword() }
    }
    /** Presentation ownership only; path validation and grant intersection remain in common. */
    class FileNavigation(val session: com.hea.cli.common.session.AccountSession, val local: Boolean,
        val target: ClientAuthorizedPath?, val identity: java.util.UUID = java.util.UUID.randomUUID())
    class NavigationCatalog(val session: com.hea.cli.common.session.AccountSession, val local: Boolean,
        val catalog: ClientSpaceCatalog?)

    /** One accepted notification click; not task state or a durable navigation history. */
    class TaskNoticeNavigation(val session: com.hea.cli.common.session.AccountSession,
        val backup: Boolean, val record: TaskRecord?, val sync: Boolean = false, val ticket: String? = null)
    private var noticeRequestIdentity = java.util.UUID.randomUUID()
    private var noticeResolution = java.util.UUID.randomUUID()

    class TrashPresentation(val origin: State, val followsNavigation: Boolean, val isPresented: () -> Boolean) {
        val identity: java.util.UUID = java.util.UUID.randomUUID()
    }
    class TrashConfirmation(val presentation: TrashPresentation, val range: java.util.UUID,
        val entries: List<ClientTrashEntry> = emptyList(), val systemEntry: ClientSystemTrashEntry? = null) {
        val identity: java.util.UUID = java.util.UUID.randomUUID()
    }

    enum class FileReadIssue { NO_SNAPSHOT, FAILED }

    data class State(
        val knownComputers: List<KnownComputer> = emptyList(),
        val accountPresentations: Map<com.hea.cli.common.scope.AccountScope, ClientAccountPresentation> = emptyMap(),
        val computersLoaded: Boolean = false, val computersLoading: Boolean = false, val computersFailed: Boolean = false,
        val wifiName: String? = null,
        val wifiNameStatus: String = "unavailable",
        val network: com.hea.cli.common.routing.NetworkState? = null,
        val activeRoute: com.hea.cli.common.routing.ActiveRoute? = null,
        val tailcatPath: TailcatPathSnapshot? = null,
        val p2pConnection: P2pConnectionState? = null,
        val p2pWorking: P2pConnectionState? = null,
        val appStorageUsage: com.hea.cli.common.storage.AppStorageUsage? = null,
        val storageClearedBytes: Long? = null,
        val storageReview: com.hea.cli.common.storage.CacheCleanupReview? = null,
        val storagePartial: Boolean = false,
        val cacheLoading: Boolean = false, val cacheFailed: Boolean = false,
        val refreshing: Boolean = false, val refreshCompleted: Long = 0, val refreshFailed: Boolean = false, val refreshHandled: Long = 0, val refreshTarget: String? = null,
        val account: AccountRecord? = null, val computer: String = "", val serverInfo: ClientServerInfo? = null, val busy: Boolean = false, val error: String? = null,
        val needsPassword: Boolean = false, val devices: List<AndroidVerifiedService> = emptyList(), val discovering: Boolean = false,
        val connectionSetup: ClientConnectionSetup? = null,
        val nickname: String? = null,
        val personalRoot: String? = null,
        val hostDirectories: ClientHostDirectories? = null,
        val pendingSetup: PersonalSetupStatus? = null,
        val hostLoadFailed: Boolean = false, val hostAppending: Boolean = false, val hostRequestedPath: String? = null,
        val legalReady: Boolean = false, val consentAccepted: Boolean = false,
        val onboardingShown: Boolean = false, val consentSaving: Boolean = false,
        val loginNavigation: Long = 0,
        val authenticationNavigation: Long = 0,
        val removalNavigation: Long = 0,
        val cachedSession: Boolean = false,
        val reconnecting: Boolean = false,
        val checkingConnection: Boolean = false,
        val offlineAccount: AccountRecord? = null,
        val offlineBrowsing: Boolean = false,
        val activeSession: com.hea.cli.common.session.AccountSession? = null,
        val appearance: com.hea.cli.mobile.app.Appearance = com.hea.cli.mobile.app.Appearance.SYSTEM,
        val miniTestUpdates: Boolean = false,
        val updateSource: String = "auto",
        val sourceGeneration: Long = 0,
        val roots: List<ClientSpaceRoot> = emptyList(), val root: String = "", val directory: String = "",
        val fileNavigation: FileNavigation? = null, val navigationCatalog: NavigationCatalog? = null,
        val navigationLoading: Boolean = false, val navigationFailed: Boolean = false,
        val navigationRequest: java.util.UUID? = null,
        val createdDirectory: CreatedDirectoryNotice? = null,
        val storageDevices: List<ClientStorageDevice>? = null, val storageDevicesFailed: Boolean = false, val storageDevicesLoading: Boolean = false,
        val documentsOnly: Boolean = false, val trash: List<ClientTrashEntry> = emptyList(), val trashPage: Int = 1, val trashMore: Boolean = false,
        val trashLoadFailed: Boolean = false, val trashAppending: Boolean = false,
        val systemTrashSelected: Boolean = false, val systemTrash: List<ClientSystemTrashEntry> = emptyList(),
        val systemTrashDeletion: ClientSystemTrashEntry? = null,
        val restoredPath: String? = null,
        val trashDeletion: List<ClientTrashEntry>? = null, val trashDeletionRoot: String? = null,
        val filePages: DirectoryPages = DirectoryPages(), val filesLoading: Boolean = false, val fileReadIssue: FileReadIssue? = null, val fileAppending: Boolean = false, val stale: Boolean = false,
        val sort: String = "name", val descending: Boolean = false, val hidden: Boolean = false,
        val mediaLoading: Boolean = false, val mediaLoadFailed: Boolean = false, val mediaAppending: Boolean = false,
        val albumsLoading: Boolean = false, val albumsLoadFailed: Boolean = false, val albumsAppending: Boolean = false,
        val mediaFilter: Int = 0, val searchResults: List<FsNode> = emptyList(), val media: List<FsNode> = emptyList(), val mediaPage: Int = 0, val mediaMore: Boolean = false,
        val collection: ClientCollection? = null, val collections: List<ClientCollection> = emptyList(),
        val collectionsSupported: Boolean = false,
        val album: ClientAlbum? = null, val albums: List<ClientAlbum> = emptyList(), val albumPage: Int = 0, val albumMore: Boolean = false,
        val noticeRequest: TaskRef? = null, val noticeTarget: String = "", val noticeTask: TaskRecord? = null,
        val noticeNeedsAccount: Boolean = false, val noticeNavigation: TaskNoticeNavigation? = null,
        val downloadReceipts: List<TaskRef> = emptyList(),
        val receiptOwner: com.hea.cli.common.session.AccountSession? = null,
        val preparingFile: Boolean = false,
        val tasks: List<TaskRecord> = emptyList(), val tasksLoaded: Boolean = false, val policy: BackupPolicy? = null,
        val localAlbums: List<LocalAlbum> = emptyList(), val limited: Boolean = false,
        val backupWifiOnly: Boolean = true,
        val photoActivity: PhotoBackupActivity? = null,
        val backupProfile: BackupProfile? = null, val backupTags: Map<String, BackupRoot> = emptyMap(), val backupTagRequired: Boolean = false,
        val backupRoot: String? = null, val suggestedRoot: String = "", val backupReady: Boolean = false, val backupScanning: Boolean = false,
        val previewWall: com.hea.cli.mobile.client.AlbumTimeline? = null,
        val wallPosition: com.hea.cli.mobile.client.PhotoPosition? = null,
        val previewOrigin: PreviewOrigin = PreviewOrigin.MEDIA, val previewMore: Boolean = false, val previewOriginal: Boolean = false, val previewOffline: Boolean = false,
        val previewImageLoading: Boolean = false,
        val previewDocument: java.io.File? = null,
        val cachedPreviews: List<CachedPreview> = emptyList(),
        val previewHtml: String? = null, val previewItems: List<FsNode> = emptyList(), val preview: FsNode? = null, val previewImage: Bitmap? = null, val player: AndroidPlayback? = null,
        val foldersFirst: Boolean = true,
        val previousApplication: ClientAuthorizedPath? = null,
        val trashPresentation: TrashPresentation? = null, val trashRange: java.util.UUID? = null,
        val accountRole: ClientAccountRole? = null,
        val roleSession: com.hea.cli.common.session.AccountSession? = null,
        val roleLoading: Boolean = false, val roleFailed: Boolean = false,
        val trashScope: ClientTrashScope? = null, val trashBusy: Boolean = false,
        val trashScopeFailed: Boolean = false, val trashConfirmation: TrashConfirmation? = null,
        val timelineRevision: Long = 0,
        // A windowed filter has no ordinary page. Avoid a second, unfiltered read while
        // the KMP timeline is in flight, including when the composable is recreated.
        val timelineFilterOnly: Boolean = false,
    ) {
        fun fileListOptions(page: Int = 1) = FsListOptions(page = page, pageSize = 100,
            includeHidden = hidden, sortBy = sort, descending = descending, foldersFirst = foldersFirst)
        fun sameFileQuery(other: State) = documentsOnly == other.documentsOnly && fileListOptions() == other.fileListOptions()
        val localFileSource: Boolean get() = cachedSession || offlineBrowsing || activeSession?.mode == com.hea.cli.common.session.SessionMode.OFFLINE
        internal val p2pOwner get() = activeSession?.takeIf {
            it.account.scope == account?.scope && !needsPassword && it.mode != com.hea.cli.common.session.SessionMode.AUTHENTICATION_REQUIRED
        }
        internal fun acceptsP2p(presented: State) = p2pOwner != null && p2pOwner == presented.p2pOwner &&
            p2pConnection != null && p2pConnection == presented.p2pConnection &&
            p2pWorking == null && presented.p2pWorking == null

        internal val canUseAlbumTimeline get() = !localFileSource && !needsPassword &&
            activeSession?.mode == com.hea.cli.common.session.SessionMode.ONLINE && activeSession.account.scope == account?.scope
        internal fun sameTimeline(presented: State) = canUseAlbumTimeline && presented.canUseAlbumTimeline &&
            activeSession == presented.activeSession && album?.id == presented.album?.id &&
            mediaFilter == presented.mediaFilter && timelineRevision == presented.timelineRevision
        internal fun withMediaFilter(filter: Int): State {
            if (busy || mediaFilter == filter || filter !in ClientMediaFilter.entries.indices) return this
            return copy(mediaFilter = filter, media = emptyList(), mediaPage = 0, mediaMore = false,
                mediaLoading = false, mediaLoadFailed = false, mediaAppending = false, timelineFilterOnly = canUseAlbumTimeline)
        }
        internal fun removableHistory(session: AccountSession, kind: String, filter: String, confirmed: Set<TaskRef>): List<TaskRef> {
            if (activeSession != session || account?.scope != session.account.scope) return emptyList()
            val visible = ClientTaskPresentation.filtered(tasks, kind, filter)
            return historyForRemoval(visible, confirmed).map { it.ref }.filter { it.scope == session.account.scope }
        }
        val fileBoundary: ClientAuthorizedPath? get() = fileNavigation?.takeIf {
            it.session == activeSession && it.local == localFileSource && !needsPassword && it.target?.authorizedRoot == root
        }?.target
        val navigationRoot: String get() = fileBoundary?.authorizedRoot ?: directory
        val currentNavigationCatalog: ClientSpaceCatalog? get() = navigationCatalog?.takeIf {
            it.session == activeSession && it.local == localFileSource && !needsPassword && !navigationLoading && !navigationFailed
        }?.catalog
        fun rootTarget(path: String): ClientAuthorizedPath? = currentNavigationCatalog?.let { SpacePaths.navigationPath(path, path, it) }
        val currentRole: ClientAccountRole? get() = accountRole.takeIf { roleSession == activeSession && !localFileSource && !needsPassword && !roleLoading && !roleFailed }
        val setupSession: AccountSession? get() = activeSession?.takeIf {
            it.mode == com.hea.cli.common.session.SessionMode.ONLINE && it.account.scope == account?.scope &&
                currentRole == ClientAccountRole.ADMIN && personalRoot == null
        }
        fun trashEntryScope(origin: State = this): ClientTrashScope? {
            val role = currentRole ?: return null
            val catalog = currentNavigationCatalog ?: return null
            val source = SpacePaths.navigationPath(origin.directory, origin.fileBoundary?.authorizedRoot ?: origin.directory, catalog) ?: return null
            return ClientTrashScopes.resolve(source, origin.previousApplication, catalog, role)
        }
        val files: List<FsNode> get() = filePages.entries
        val showDirectoryCacheLabel: Boolean get() = localFileSource && stale && filePages.completedPage > 0
        val recoveringFiles: Boolean get() = cachedSession && !offlineBrowsing && !needsPassword &&
            activeSession?.mode == com.hea.cli.common.session.SessionMode.ONLINE && activeSession.account.scope == account?.scope
        val recoveryInProgress: Boolean get() = recoveringFiles && (reconnecting || checkingConnection)
        // With no cached grant, keep category selection local until the catalog arrives.
        val missingLocalRoot: Boolean get() = recoveringFiles && directory.isEmpty() && !navigationLoading &&
            !navigationFailed && navigationCatalog?.let { it.local && it.session == activeSession } == true
        val missingOfflinePage: Boolean get() = recoveringFiles && !filesLoading && !fileAppending &&
            filePage == 0 && files.isEmpty() && (fileReadIssue == FileReadIssue.NO_SNAPSHOT ||
                fileReadIssue == null && missingLocalRoot)
        val fileLoadFailed: Boolean get() = fileReadIssue != null && !missingOfflinePage
        val filePage: Int get() = filePages.completedPage
        val fileMore: Boolean get() = filePages.hasMore

        // A delayed footer click or viewport emission belongs to this exact directory window.
        internal fun acceptsFilePage(presented: State, retry: Boolean): Boolean =
            !busy && !filesLoading && !needsPassword && directory.isNotEmpty() &&
                activeSession != null && activeSession == presented.activeSession && activeSession.account.scope == account?.scope &&
                activeSession.account.scope == presented.account?.scope && localFileSource == presented.localFileSource &&
                fileNavigation != null && fileNavigation.session == activeSession && fileNavigation.local == localFileSource &&
                fileNavigation.identity == presented.fileNavigation?.identity &&
                directory == presented.directory && sameFileQuery(presented) && filePages === presented.filePages &&
                (if (retry) fileLoadFailed && presented.fileLoadFailed && fileAppending == presented.fileAppending
                else !fileLoadFailed && !presented.fileLoadFailed && filePage > 0 && fileMore)

        internal fun acceptsConnectionRetry(presented: State): Boolean =
            activeSession == presented.activeSession && account?.scope == presented.account?.scope &&
                activeSession?.account?.scope == account?.scope && !needsPassword && !presented.needsPassword &&
                cachedSession == presented.cachedSession && offlineBrowsing == presented.offlineBrowsing &&
                network?.generation == presented.network?.generation && !recoveryInProgress && !presented.recoveryInProgress &&
                (!presented.missingOfflinePage || missingOfflinePage && directory == presented.directory &&
                    fileNavigation?.identity == presented.fileNavigation?.identity && sameFileQuery(presented))
    }
    private val mutable = MutableStateFlow(State())
    val state = mutable.asStateFlow()
    internal val syncRemovals by lazy { SyncRemovalPresentation(this, runtime, viewModelScope) }
    val legalLinks = OnlineLegalLinks(BuildConfig.PRIVACY_URL, BuildConfig.TERMS_URL)
    val legalUpdated: Boolean get() = runtime.legalPolicy?.updatedConsentRequired == true
    val legalVersion: String get() = runtime.legalPolicy?.version ?: legalLinks.version
    fun legalReading(document: LegalDocument, language: String) =
        runtime.legalPolicy?.publication?.reading(language, document)
    private var legalOnboarding: LegalOnboarding? = null
    private var initialRestoreJob: Job? = null
    private var legalJob: Job? = null
    var restoreAttempted by mutableStateOf(false)
        private set
    var restoreFailed by mutableStateOf(false)
        private set
    var restoringAccount by mutableStateOf(false)
        private set
    var startupIdentityLoaded by mutableStateOf(false)
        private set
    var consentRequested by mutableStateOf(false)
        private set
    var restoringIdentity by mutableStateOf<Pair<String, String>?>(null)
        private set
    suspend fun connectionAddresses(refresh: Boolean) = server.addresses(refresh)
    suspend fun editConnectionAddress(url: String, enabled: Boolean) = server.editAddress(url, enabled)
    suspend fun prepareConnectionShare() = server.prepareShare()
    suspend fun exportConnectionQr(bitmap: android.graphics.Bitmap, save: Boolean) {
        val owner = account()
        val gateway = activity ?: throw ClientException("foreground_activity_required")
        if (save) gateway.request(AndroidCapability.LEGACY_MEDIA_EXPORT)
        owner.withConnectionQr(bitmap) { ref ->
            if (account() !== owner) throw ClientException("session_closed")
            if (save) owner.exports.media(ref, "FlashNAS-connection.png", "image/png").valueOrThrow()
            else {
                val intent = owner.exports.share(ref, "FlashNAS-connection.png", "image/png").valueOrThrow()
                if (account() !== owner) throw ClientException("session_closed")
                gateway.share(intent)
            }
        }
    }

    fun retryCurrentConnection(presented: State) {
        val session = presented.activeSession
        fun current() = foreground.value && mutable.value.acceptsConnectionRetry(presented)
        if (!current()) return
        if (session == null || presented.offlineBrowsing || session.mode != com.hea.cli.common.session.SessionMode.ONLINE) {
            restoreAccount()
            return
        }
        viewModelScope.launch {
            val owner = runtime.currentAccount()?.takeIf { it.session == session && current() } ?: return@launch
            val network = runtime.networks.current()
            if (!current()) return@launch
            if (network.hasNoNetwork() || presented.network?.let { it.generation != network.generation } == true) {
                runtime.networks.requestRefresh()
                return@launch
            }
            // Reserve the retry before resetting the router. The monitor owns the probe and
            // clears this flag, including a failed probe, backgrounding or network replacement.
            if (presented.recoveringFiles) mutable.update { it.copy(reconnecting = true) }
            owner.requestConnectionCheck()
        }
    }
    fun retryRestore() {
        if (mutable.value.busy) return
        if (!mutable.value.legalReady) {
            if (legalJob?.isActive == true) return
            restoreFailed = false
            observeLegal()
        } else restoreAccount()
    }
    fun restoreAccount(retryTemporaryFailures: Boolean = true, localFirst: Boolean = false) {
        if(mutable.value.busy) return
        restoreFailed = false
        run {
            restoringAccount = true
            val trace = com.hea.cli.common.logging.BusinessDiagnostics(com.hea.cli.common.logging.Logger("mobile.accounts", runtime.logs), "restore.session")
            try {
                invalidateNavigationCatalog()
                val restored = try { server.restore(retryTemporaryFailures, localFirst = localFirst) }
                catch(e: CancellationException) { trace.cancelled(); throw e }
                catch(e: Exception) { restoreFailed = true; trace.exception(e); throw e }
                com.hea.cli.common.logging.Logger("mobile.accounts", runtime.logs)
                    .info("restore.completed", mapOf("state" to server.recoveryState.toString()))
                trace.completed(mapOf("state" to server.recoveryState.toString()))
                if(restored) {
                    if(server.recoveryState == SessionRecoveryState.CACHED) connectCached()
                    else connected(refreshContext = false, preserveLocation = true)
                } else if(server.recoveryState == SessionRecoveryState.PASSWORD_CHANGE_REQUIRED) {
                    showPasswordChange()
                } else if(server.recoveryState == SessionRecoveryState.AUTHENTICATION_REQUIRED) {
                    val selected = runtime.registry.selected().valueOrThrow()
                    val offline = selected?.let { savedOfflineAccount(runtime.sessions, it).valueOrThrow() }
                    // A persisted revoked grant may not emit a new authorization event on cold start.
                    // Restore its login target before navigation, using only the selected account.
                    val endpoint = selected?.let { server.savedCandidate(it) }
                    currentCoroutineContext().ensureActive()
                    if (selected != runtime.registry.selected().valueOrThrow()) return@run
                    if (offline != null && endpoint != null && savedLogin == null && savedReauthentication == null) {
                        savedLoginScope = selected
                        savedReauthentication = endpoint to offline.user.userName
                    }
                    mutable.update { it.copy(error = "authentication_required", offlineAccount = offline,
                        authenticationNavigation = it.authenticationNavigation.coerceAtLeast(1)) }
                }
            }
            finally { restoringAccount = false }
        }
    }
    private fun State.withSavedDirectory(): State = savedDirectory.state.value.let { directory ->
        copy(knownComputers = directory.computers, accountPresentations = directory.presentations,
            computersLoaded = directory.loaded, computersLoading = directory.loading, computersFailed = directory.failed)
    }
    init {
        viewModelScope.launch {
            runtime.completedUploads.collect { record ->
                val state = mutable.value
                val payload = record.request.payload as? TaskPayload.Upload ?: return@collect
                if (state.account?.scope != record.ref.scope) return@collect
                android.widget.Toast.makeText(runtime.locale.context(),
                    com.hea.cli.mobile.shared.R.string.hea_upload_done, android.widget.Toast.LENGTH_SHORT).show()
                if (state.directory.trimEnd('/') == payload.destination.value.trimEnd('/') ||
                    visibleContent == ContentView.MEDIA && (state.album == null || state.album.id == payload.albumId)) {
                    dirtyContent.addAll(ContentView.entries)
                    immediateContentRefresh = true
                    completionRefresh?.cancelAndJoin()
                    scheduleContentRefresh()
                }
            }
        }
        viewModelScope.launch {
            state.map { it.activeSession?.generation }.distinctUntilChanged().collect { miniDirectory.select(it) }
        }
        // Identity is presentation only: no session activation or legal/network bypass.
        viewModelScope.launch {
            val started = epoch
            val trace = com.hea.cli.common.logging.BusinessDiagnostics(com.hea.cli.common.logging.Logger("mobile.accounts", runtime.logs), "restore.identity")
            try {
                val selected = runtime.registry.selected().valueOrThrow()
                val stored = selected?.let { runtime.sessions.load(it).valueOrThrow() }
                val info = selected?.let { target -> runtime.registry.servers().valueOrThrow().firstOrNull { it.identity == target.server } }
                if (started == epoch && mutable.value.account == null && selected == runtime.registry.selected().valueOrThrow()) {
                    restoringIdentity = stored?.account?.let { (info?.displayName.orEmpty()) to it.user.userName }
                    if(!restoreAttempted) restoringAccount = stored != null
                }
                trace.completed()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                trace.exception(e)
            }
            finally { startupIdentityLoaded = true }
        }
        viewModelScope.launch {
            savedDirectory.state.collect { mutable.update { current -> current.withSavedDirectory() } }
        }
        savedDirectory.refresh()
        // FlashNAS selects its own signed source independently of the active NAS.
        if (!isFlashNas) viewModelScope.launch {
            state.map { it.serverInfo?.cloudRpcUrl }.distinctUntilChanged().drop(1).collect {
                appUpdates.invalidate()
                if (foreground.value) appUpdates.check(false)
            }
        }
        viewModelScope.launch {
            var handled: com.hea.cli.common.session.AuthorizationStatus? = null
            runtime.authorization.states.collect { states ->
                val selected = (runtime.registry.selected() as? Outcome.Success)?.value ?: return@collect
                val status = states[selected] ?: return@collect
                if (status.state == com.hea.cli.common.session.AuthorizationState.ALLOWED || status == handled) return@collect
                // Activation publishes before the caller finishes installing the restricted
                // session. Let the sign-in/restore own that transition and its error.
                if (mutable.value.needsPassword || mutable.value.account?.scope != selected) operation?.join()
                if (runtime.authorization.states.value[selected] != status ||
                    (runtime.registry.selected() as? Outcome.Success)?.value != selected) return@collect
                handled = status
                if (mutable.value.needsPassword && mutable.value.authenticationNavigation == status.generation &&
                    status.state == com.hea.cli.common.session.AuthorizationState.PASSWORD_CHANGE_REQUIRED) return@collect
                val identity = mutable.value.account?.takeIf { it.scope == selected }
                    ?: (runtime.sessions.load(status.scope) as? Outcome.Success)?.value?.account ?: return@collect
                if (runtime.authorization.states.value[status.scope] != status || identity.scope != status.scope) return@collect
                invalidateNavigationCatalog()
                val old = mutable.value
                if (old.account?.scope == status.scope) reauthenticationContent = old.copy(player = null, previewImage = null,
                    previewDocument = null, previewHtml = null, cachedPreviews = emptyList(), preview = null)
                epoch++; operation?.cancel(); completionRefresh?.cancel(); directoryRead?.cancel()
                originalReader?.cancel(); photoPreviewRead?.cancel(); storageJob?.cancel()
                taskObserver?.cancel(); connectionObserver?.cancel(); overviewJob?.cancel()
                clearLoginPassword()
                val endpoint = try { server.savedCandidate(status.scope) }
                    catch (cancel: CancellationException) { throw cancel }
                    catch (_: Exception) { null }
                val info = old.serverInfo?.takeIf { it.deviceId == status.scope.server.deviceId }
                if (runtime.authorization.states.value[status.scope] != status ||
                    (runtime.registry.selected() as? Outcome.Success)?.value != selected) return@collect
                val setup = if (endpoint != null && info != null) ClientConnectionSetup(endpoint, info, ClientConnectionStep.LOGIN) else null
                val restricted = status.state == com.hea.cli.common.session.AuthorizationState.PASSWORD_CHANGE_REQUIRED &&
                    server.prepareRequiredPasswordChange(status.scope, setup)
                if (restricted) {
                    showPasswordChange()
                    return@collect
                }
                consumeSavedLogin()
                savedLoginScope = status.scope
                if (setup != null) savedLogin = setup to identity.user.userName
                else if (endpoint != null) savedReauthentication = endpoint to identity.user.userName
                mutable.value = State(legalReady = old.legalReady, consentAccepted = old.consentAccepted,
                    onboardingShown = old.onboardingShown, miniTestUpdates = old.miniTestUpdates, updateSource = old.updateSource, sourceGeneration = old.sourceGeneration, appearance = old.appearance, computer = old.computer,
                    serverInfo = info, connectionSetup = setup,
                    error = old.error?.takeIf { it == "password_changed_login_required" } ?: "authentication_required",
                    authenticationNavigation = status.generation, offlineAccount = identity).withSavedDirectory()
            }
        }
        viewModelScope.launch {
            runtime.backupPlanning.collect { planners ->
                mutable.update { it.copy(backupScanning = it.account?.scope?.let { scope -> scope in planners.values } == true) }
            }
        }
        resolveTaskNotice()
        observeLegal()
    }
    private fun observeLegal() {
        legalJob = viewModelScope.launch {
            try {
                val policy = runtime.legalPolicy?.start()
                val requirements = policy?.requirements ?: legalLinks.requirements
                legalOnboarding = LegalOnboarding(runtime.appStore, requirements)
                var channelObserved=false
                runtime.appStore.observe().collect { app ->
                    if(!channelObserved || mutable.value.miniTestUpdates!=app.miniTestUpdates) {
                        com.hea.cli.common.logging.Logger("mobile.settings",runtime.logs).info("updates.channel_loaded",mapOf("channel" to if(app.miniTestUpdates) "test" else "main","revision" to app.revision.toString(),"stage" to if(channelObserved) "save" else "restore"))
                        channelObserved=true
                    }
                    val accepted = policy?.isAccepted(app.consent) ?: app.consent.evaluate(requirements).accepted
                    val previous = mutable.value
                    val sourceChanged = app.sourceGeneration != previous.sourceGeneration || previous.updateSource != app.updateSource
                    val changed = sourceChanged || previous.miniTestUpdates != app.miniTestUpdates
                    if (changed || previous.consentAccepted != accepted) appUpdates.invalidate()
                    if (accepted && foreground.value && (!previous.legalReady || !previous.consentAccepted || changed))
                        appUpdates.check(manual = previous.legalReady && sourceChanged)
                    mutable.update { it.copy(legalReady = true,
                    consentAccepted = accepted, onboardingShown = app.onboardingCompleted, miniTestUpdates = app.miniTestUpdates,
                    updateSource = app.updateSource, sourceGeneration = app.sourceGeneration, appearance = app.appearance) }
                    scheduleInitialRestore()
                }
            } catch(e: CancellationException) { throw e }
            catch(e: Exception) {
                restoreFailed = true; restoringAccount = false
                mutable.update { it.copy(error = "legal_documents_unavailable") }
                com.hea.cli.common.logging.Logger("mobile.accounts", runtime.logs).warn("restore.legal_failed", mapOf("type" to e.javaClass.simpleName))
            }
        }
    }
    private fun scheduleInitialRestore() {
        if (restoreAttempted || initialRestoreJob?.isActive == true) return
        val started = epoch
        val session = mutable.value.activeSession
        initialRestoreJob = viewModelScope.launch {
            try {
                val selected = runtime.registry.selected().valueOrThrow()
                val owner = runtime.currentAccount()
                val saved = selected?.let { runtime.sessions.load(it).valueOrThrow() }
                if (saved == null && owner == null) {
                    com.hea.cli.common.logging.Logger("mobile.accounts", runtime.logs).info(
                        "restore.skipped", mapOf("reason" to if (selected == null) "no_selection" else "no_saved_session"))
                    restoreAttempted = true
                    restoringAccount = false
                    return@launch
                }
                restoringAccount = true
                if (mutable.value.busy) com.hea.cli.common.logging.Logger("mobile.accounts", runtime.logs)
                    .info("restore.waiting", emptyMap())
                while (true) {
                    state.first { !it.busy }
                    val currentSelection = runtime.registry.selected().valueOrThrow()
                    val currentOwner = runtime.currentAccount()
                    ensureActive()
                    if (started != epoch || session != mutable.value.activeSession || selected != currentSelection || owner !== currentOwner) {
                        restoreAttempted = true
                        restoringAccount = false
                        com.hea.cli.common.logging.Logger("mobile.accounts", runtime.logs).info("restore.superseded", emptyMap())
                        return@launch
                    }
                    // The storage checks may suspend while another UI operation starts.
                    if (!mutable.value.busy) break
                }
                restoreAttempted = true
                if (mutable.value.consentAccepted) restoreAccount(retryTemporaryFailures = false, localFirst = true)
                else this@AppModel.run { try { connectOffline() } finally { restoringAccount = false } }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                restoreFailed = true
                restoringAccount = false
                com.hea.cli.common.logging.Logger("mobile.accounts", runtime.logs)
                    .warn("restore.failed", mapOf("type" to e.javaClass.simpleName))
            } finally {
                initialRestoreJob = null
            }
        }
    }
    fun acceptConsent(continueAction: () -> Unit) {
        val onboarding = legalOnboarding ?: return
        if(mutable.value.consentSaving) return
        mutable.update { it.copy(consentSaving = true) }
        viewModelScope.launch {
            try {
                (runtime.legalPolicy?.accept() ?: onboarding.accept(System.currentTimeMillis())).valueOrThrow()
                consentRequested = false
                mutable.update { it.copy(consentAccepted = true, onboardingShown = true) }
                val offline = runtime.currentAccount()?.takeIf { it.session.mode == com.hea.cli.common.session.SessionMode.OFFLINE }
                if (offline != null) {
                    runtime.sessions.load(offline.session.account.scope).valueOrThrow()?.let { saved ->
                        runtime.activate(saved).valueOrThrow()
                        connected()
                    }
                }
                mutable.update { it.copy(consentSaving = false) }
                continueAction()
            } catch(e: CancellationException) { throw e }
            catch(_: Exception) { mutable.update { it.copy(consentSaving = false, error = "consent_save_failed") } }
        }
    }
    fun photoAccess(): com.hea.cli.mobile.media.MediaLibraryAccess = AndroidPermissions(getApplication()).mediaAccess()

    fun notificationAccess() = activity?.notificationAccess()
    suspend fun manageNotifications() = checkNotNull(activity).manageNotifications()

    private suspend fun offerTransferNotifications() {
        val before = mutable.value.activeSession
        val started = epoch
        val gateway = activity ?: return
        gateway.offerTransferNotifications()
        currentCoroutineContext().ensureActive()
        if (started != epoch || before != mutable.value.activeSession || activity !== gateway)
            throw CancellationException("notification_action_owner_changed")
    }

    fun requestPhotoPermission(onComplete: (Boolean) -> Unit) = run {
        val result = activity?.request(AndroidCapability.PHOTO_BACKUP, reselectMedia = true) ?: return@run
        onComplete(!result.granted && !result.needsRationale)
    }
    fun openPermissionSettings() { activity?.openAppSettings() }
    fun selectSavedAccount(record: AccountRecord, signIn: () -> Unit) = switchSavedAccount(record, signIn) {}

    private fun switchSavedAccount(record: AccountRecord, signIn: () -> Unit, selected: () -> Unit) = run(operationName = "account_switch") {
        val previous = mutable.value
        invalidateNavigationCatalog()
        taskObserver?.cancelAndJoin(); connectionObserver?.cancelAndJoin(); overviewJob?.cancelAndJoin()
        try {
            val setup = server.switchAccount(record.scope)
            if (setup == null && server.recoveryState == SessionRecoveryState.PASSWORD_CHANGE_REQUIRED) {
                showPasswordChange()
                return@run
            }
            if(setup != null) {
                if(previous.account != null && runtime.currentAccount()?.session?.account?.scope == previous.account.scope) {
                    if(previous.localFileSource) connectCached()
                    else connected(refreshContext = false, preserveLocation = true)
                }
                savedLogin = setup to record.user.userName
                savedLoginScope = record.scope
                signIn()
            } else {
                clearThumbnailMemory()
                com.hea.cli.common.logging.Logger("mobile.accounts", runtime.logs)
                    .info("switch.completed", mapOf("stage" to server.recoveryState.toString()))
                if(server.recoveryState == SessionRecoveryState.CACHED) connectCached()
                else connected(refreshContext = false, preserveLocation = true)
                if (mutable.value.effectiveScope == record.scope) selected()
            }
        } catch(cancel: CancellationException) { throw cancel }
        catch(error: Exception) {
            // Only a real rollback restores the previous presentation; never fabricate online success.
            if(previous.account != null && runtime.currentAccount()?.session?.account?.scope == previous.account.scope) {
                if(previous.localFileSource) connectCached()
                else connected(refreshContext = false, preserveLocation = true)
            }
            throw error
        }
    }
    var savedReauthentication by mutableStateOf<Pair<ClientEndpoint, String>?>(null)
        private set
    fun consumeSavedLogin() { savedLogin = null; savedReauthentication = null; savedLoginScope = null }
    fun mineOverview() {
        savedDirectory.refresh()
        val requestSession = mutable.value.activeSession
        val selected = mutable.value.account?.scope
        if (overviewJob?.isActive == true && overviewSession == requestSession && overviewScope == selected) return
        val revision = ++overviewRevision
        overviewJob?.cancel()
        overviewSession = requestSession; overviewScope = selected
        overviewJob = viewModelScope.launch {
            // Backup overview failure must not discard a successfully read account list.
            try {
                val resources = runtime.currentAccount()?.takeIf { it.session.account.scope == selected }
                val profile = resources?.backupRoots?.profile()?.valueOrThrow()
                val policy = resources?.backupPolicies?.list()?.valueOrThrow()?.firstOrNull { it.id == profile?.policyId }
                val wifiOnly = resources?.backupPolicies?.photoNetwork?.load()?.valueOrThrow() != NetworkRequirement.ANY
                ensureActive()
                if(revision == overviewRevision && requestSession == mutable.value.activeSession && mutable.value.account?.scope == selected) mutable.update { it.copy(policy = policy, backupWifiOnly = wifiOnly) }
            } catch(e: CancellationException) { throw e }
            catch(_: Exception) { if(revision == overviewRevision && requestSession == mutable.value.activeSession && mutable.value.account?.scope == selected) mutable.update { it.copy(error = "operation_failed") } }
        }
    }
    fun storageUsage() {
        storageJob?.cancel()
        mutable.update { it.copy(cacheLoading = true, cacheFailed = false) }
        storageJob = viewModelScope.launch {
            val session = mutable.value.activeSession
            try {
                val usage = com.hea.cli.mobile.storage.AndroidAppStorageUsage(getApplication(), runtime.caches).read().valueOrThrow()
                val owner = runtime.currentAccount()?.takeIf { it.session == session }
                val previews = owner?.let { PreviewFiles.entries(it.localFiles) }.orEmpty()
                ensureActive()
                if (mutable.value.activeSession == session && runtime.currentAccount() === owner)
                    mutable.update { it.copy(appStorageUsage = usage, cachedPreviews = previews, cacheLoading = false) }
            } catch(e: CancellationException) { throw e }
            catch(_: Exception) { mutable.update { it.copy(cacheLoading = false, cacheFailed = true) } }
        }
    }
    fun removeCachedPreview(item: CachedPreview) = run {
        val owner = account()
        if (owner.session != mutable.value.activeSession || item !in mutable.value.cachedPreviews) return@run
        val removed = PreviewFiles.remove(owner.localFiles, item)
        if (runtime.currentAccount() !== owner || owner.session != mutable.value.activeSession) return@run
        clearThumbnailMemory()
        mutable.update { it.copy(storageClearedBytes = removed, storagePartial = removed < item.bytes) }
        storageUsage()
    }
    fun clearVisiblePreview() {
        val expected = mutable.value
        val node = expected.preview ?: return
        run(readOnlyNavigation = true) {
            val owner = previewResources(expected)
            val started = epoch
            releasePreview()
            checkPreviewOwner(owner, expected, started) { mutable.value.preview?.path == node.path }
            val items = PreviewFiles.entries(owner.localFiles, node.path)
            var skipped = false
            for (entry in items) {
                if (PreviewFiles.remove(owner.localFiles, entry) < entry.bytes) skipped = true
            }
            checkPreviewOwner(owner, expected, started) { mutable.value.preview?.path == node.path }
            clearThumbnailMemory()
            mutable.update { it.copy(preview = null, previewItems = emptyList(), previewDocument = null,
                previewImage = null, previewHtml = null, player = null, storagePartial = skipped) }
        }
    }
    private fun reviewedCache() = runtime.caches as com.hea.cli.mobile.storage.AndroidCacheManager
    fun prepareAppCache() = run {
        val review=reviewedCache().prepareCleanup()
        mutable.update {it.copy(storageReview=review)}
    }
    fun cancelAppCache() {
        val review=mutable.value.storageReview ?: return
        mutable.update {it.copy(storageReview=null)}
        viewModelScope.launch {reviewedCache().cancelCleanup(review.id)}
    }
    fun clearAppCache() = run {
        val review=mutable.value.storageReview ?: return@run
        mutable.update {it.copy(storageReview=null,storageClearedBytes=null,storagePartial=false)}
        storageJob?.cancelAndJoin()
        try {
            val result=reviewedCache().executeCleanup(review.id)
            mutable.update {it.copy(storageClearedBytes=result.removedBytes,storagePartial=result.skippedFiles>0 || result.failedFiles>0)}
        } finally {clearThumbnailMemory();storageUsage()}
    }
    private val feedbackPlatform by lazy {
        AndroidFeedbackPlatform(getApplication<Application>(), runtime)
    }
    suspend fun openFeedback(): ClientFeedbackController = server.feedback(
        feedbackPlatform, com.hea.cli.mobile.testhost.BuildConfig.CLOUD_RPC_URL)

    suspend fun openUpdates(session: com.hea.cli.common.session.AccountSession) = server.updateController(session)
    suspend fun openLicensing(session: com.hea.cli.common.session.AccountSession) = server.licenseController(session)

    fun exportDiagnostics(onSaved: () -> Unit) = run {
        val session = mutable.value.activeSession
        val bundle = runtime.diagnostics.exportAppLogs(session?.account?.scope).valueOrThrow()
            ?: throw ClientException("diagnostics_empty")
        try {
            if (mutable.value.activeSession == session && activity?.saveDiagnosticBundle(bundle) == true) onSaved()
        } finally {
            // The picker owns its destination. Only remove the exact temporary FileProvider URI we just issued.
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                runCatching { getApplication<Application>().contentResolver.delete(android.net.Uri.parse(bundle.contentId), null, null) }
            }
        }
    }
    fun chooseUpdateSource(test: Boolean, source: String) = run {
        repeat(8) {
            val current = runtime.appStore.load().valueOrThrow()
            if (current.miniTestUpdates != test || current.updateSource == source) return@run
            appUpdates.invalidate()
            when (val saved = runtime.appStore.save(current.selectingSource(source), current.revision)) {
                is Outcome.Success -> return@run
                is Outcome.Failure -> if (saved.reason != ProtocolFailure.Conflict) saved.valueOrThrow()
            }
        }
        throw ClientException("operation_failed")
    }
    fun miniTestUpdates(value: Boolean, afterSaved: () -> Unit = {}) = run {
        val requestId=java.util.UUID.randomUUID().toString()
        val log=com.hea.cli.common.logging.Logger("mobile.settings",runtime.logs)
        val fields=mapOf("requestId" to requestId,"channel" to if(value) "test" else "main","previousChannel" to if(mutable.value.miniTestUpdates) "test" else "main")
        log.info("updates.channel_save_started",fields)
        try {
        appUpdates.invalidate()
        repeat(8) {
            val current = runtime.appStore.load().valueOrThrow()
            when (val saved = runtime.appStore.save(current.copy(miniTestUpdates = value, sourceGeneration = current.sourceGeneration + 1), current.revision)) {
                is Outcome.Success -> {
                    log.info("updates.channel_saved",fields+mapOf("revision" to saved.value.revision.toString()))
                    currentCoroutineContext().ensureActive()
                    afterSaved()
                    return@run
                }
                is Outcome.Failure -> if (saved.reason != ProtocolFailure.Conflict) saved.valueOrThrow()
            }
        }
        throw ClientException("operation_failed")
        } catch(error:Exception) {
            log.warn("updates.channel_save_failed",fields+mapOf("code" to "settings_save_failed","type" to error.javaClass.simpleName));throw error
        }
    }
    fun appearance(value: com.hea.cli.mobile.app.Appearance) = run {
        repeat(8) {
            val current = runtime.appStore.load().valueOrThrow()
            when (val saved = runtime.appStore.save(current.copy(appearance = value), current.revision)) {
                is Outcome.Success -> return@run
                is Outcome.Failure -> if (saved.reason != ProtocolFailure.Conflict) saved.valueOrThrow()
            }
        }
        throw ClientException("operation_failed")
    }
    fun revokeConsent() = run {
        invalidateNavigationCatalog()
        (runtime.legalPolicy?.revoke() ?: legalOnboarding?.revoke())?.valueOrThrow()
        stopDiscovery(); cancelDeviceConnection()
        taskObserver?.cancelAndJoin(); connectionObserver?.cancelAndJoin(); overviewJob?.cancelAndJoin(); storageJob?.cancelAndJoin()
        releasePreview()
        mutable.update { it.copy(previewItems = emptyList(), preview = null, previewImage = null, previewDocument = null, previewHtml = null, cachedPreviews = emptyList(), player = null) }
        runtime.suspendForConsent().valueOrThrow()
        connectOffline()
    }
    private fun resetAccountPresentation(scope: com.hea.cli.common.scope.AccountScope) {
        endFileFavorites()
        invalidateNavigationCatalog()
        if(mutable.value.account?.scope == scope) return
        taskObserver?.cancel(); connectionObserver?.cancel(); overviewJob?.cancel()
        completionRefresh?.cancel(); completionRefresh = null
        immediateContentRefresh = false
        dirtyContent.clear(); clearThumbnailMemory()
        clearDeviceOrigin()
        val old = mutable.value
        mutable.value = State(busy = old.busy, legalReady = old.legalReady, consentAccepted = old.consentAccepted,
            onboardingShown = old.onboardingShown, miniTestUpdates = old.miniTestUpdates, updateSource = old.updateSource, sourceGeneration = old.sourceGeneration, appearance = old.appearance).withSavedDirectory()
    }
    /** Keep an authenticated account open during an outage; do not convert it to user-paused offline mode. */
    private fun observeAccountTasks(resources: com.hea.cli.mobile.app.AndroidAccountResources) {
        taskObserver?.cancel()
        taskObserver = viewModelScope.launch {
            launch {
                resources.photoActivity.collect { activity ->
                    mutable.update { state ->
                        if (state.activeSession == resources.session) state.copy(photoActivity = activity) else state
                    }
                }
            }
            var completed: Set<String>? = null
            resources.tasks.presentationChanges().catch {
                if (mutable.value.activeSession == resources.session) mutable.update { it.copy(error = "task_observation_failed") }
            }.collect { records ->
                val next = records.filter { it.state == TaskState.SUCCEEDED }.map { it.ref.id }.toSet()
                val changed = completed?.let { (next - it).isNotEmpty() } ?: false
                completed = next
                if(mutable.value.activeSession == resources.session) {
                    mutable.update { it.copy(tasks = records, tasksLoaded = true, noticeTask = it.noticeTask?.let { selected -> records.firstOrNull { row -> row.ref == selected.ref } ?: selected }) }
                    if(changed) {
                        refreshAfterTaskCompletion()
                    }
                }
            }
        }
    }
    private suspend fun connectCached() {
        val started = epoch
        val previous = mutable.value
        val resources = account()
        val scope = resources.session.account.scope
        val info = runtime.registry.servers().valueOrThrow().firstOrNull { it.identity == scope.server }
        val owner = runtime.currentAccount()
        currentCoroutineContext().ensureActive()
        if(owner !== resources || resources.session.account.scope != scope || started != epoch) throw CancellationException("session_changed")
        activity?.let { runtime.attachActivity(it).valueOrThrow() }
        resources.reachability.useCache(true)
        resetAccountPresentation(scope)
        clearDeviceOrigin()
        mutable.update { it.copy(account = resources.session.account, activeSession = resources.session, previousApplication = it.previousApplication.takeIf { _ -> it.activeSession == resources.session && it.localFileSource },
            fileNavigation = null, navigationCatalog = null, cachedSession = true, offlineBrowsing = false,
            reconnecting = foreground.value && !runtime.networks.current().hasNoNetwork(),
            computer = info?.displayName ?: it.computer, nickname = it.nickname ?: resources.session.account.user.userName,
            personalRoot = it.personalRoot ?: com.hea.cli.mobile.client.SpacePaths.personalRoot(scope.userId),
            activeRoute = null) }
        prepareNavigation(resources, previous, keepLocation = previous.account?.scope == scope)
        startInitialDirectory(resources, local = true)
        if(previous.account?.scope != scope || previous.mediaPage == 0 && previous.album == null) startInitialMedia(resources)
        startNavigationCatalog()
        observeAccountTasks(resources)
        observeConnection(resources)
        mineOverview()
    }
    fun browseCachedContent() = run {
        val target = mutable.value.offlineAccount ?: return@run
        openRetainedAccount(target)
    }
    private suspend fun openRetainedAccount(target: AccountRecord) {
        // A stale login page must not open a different account after selection changes.
        check(runtime.registry.selected().valueOrThrow() == target.scope) { "authentication_required" }
        check(savedOfflineAccount(runtime.sessions, target.scope).valueOrThrow() == target) { "authentication_required" }
        stopDiscovery(); cancelDeviceConnection(); clearLoginPassword(); consumeSavedLogin()
        reauthenticationContent = null
        connectionObserver?.cancelAndJoin(); overviewJob?.cancelAndJoin()
        connectOffline(target.scope)
    }
    private suspend fun connectOffline(explicitScope: com.hea.cli.common.scope.AccountScope? = null) {
        val started = epoch
        val previous = mutable.value
        val scope = explicitScope ?: runtime.currentAccount()?.session?.account?.scope ?: runtime.registry.selected().valueOrThrow() ?: return
        if (runtime.currentAccount()?.session?.mode != com.hea.cli.common.session.SessionMode.OFFLINE ||
            runtime.currentAccount()?.session?.account?.scope != scope) {
            runtime.openOffline(scope).valueOrThrow()
            runtime.registry.select(scope).valueOrThrow()
        }
        val resources = account()
        val root = com.hea.cli.mobile.client.SpacePaths.personalRoot(scope.userId)
        val info = runtime.registry.servers().valueOrThrow().firstOrNull { it.identity == scope.server }
        val owner = runtime.currentAccount()
        currentCoroutineContext().ensureActive()
        if(owner !== resources || resources.session.account.scope != scope || started != epoch) throw CancellationException("session_changed")
        resetAccountPresentation(scope)
        clearDeviceOrigin()
        mutable.update { it.copy(account = resources.session.account, activeSession = resources.session, previousApplication = it.previousApplication.takeIf { _ -> it.activeSession == resources.session && it.localFileSource },
            fileNavigation = null, navigationCatalog = null, cachedSession = true, offlineBrowsing = true, offlineAccount = null, error = null, backupScanning = false, nickname = it.nickname ?: resources.session.account.user.userName,
            computer = info?.displayName ?: it.computer, personalRoot = it.personalRoot ?: root,
            activeRoute = null) }
        prepareNavigation(resources, previous, keepLocation = previous.account?.scope == scope)
        startInitialDirectory(resources, local = true)
        startNavigationCatalog()
        activity?.let { runtime.attachActivity(it).valueOrThrow() }
        taskObserver?.cancel()
        taskObserver = viewModelScope.launch {
            resources.tasks.presentationChanges().catch { if(mutable.value.activeSession == resources.session) mutable.update { it.copy(error = "task_observation_failed") } }.collect { rows ->
                if (mutable.value.activeSession == resources.session) mutable.update { it.copy(tasks = rows, tasksLoaded = true) }
            }
        }
        if(previous.account?.scope != scope || previous.mediaPage == 0 && previous.album == null) startInitialMedia(resources)
    }

    private var navigationJob: Job? = null
    private var initialDirectoryJob: Job? = null
    private var initialMediaJob: Job? = null
    internal var visibleTimeline: (() -> Pair<AlbumTimeline, IntRange>)? = null
    private fun invalidateNavigationCatalog() {
        navigationJob?.cancel(); navigationJob = null
        initialDirectoryJob?.cancel(); initialDirectoryJob = null
        initialMediaJob?.cancel(); initialMediaJob = null
        mutable.update { it.copy(navigationRequest = null, navigationCatalog = null,
            navigationLoading = false, navigationFailed = false) }
    }
    private fun prepareNavigation(resources: com.hea.cli.mobile.app.AndroidAccountResources, previous: State, keepLocation: Boolean) {
        val keep = keepLocation && previous.account?.scope == resources.session.account.scope && previous.directory.isNotEmpty()
        mutable.update { current -> current.copy(roots = emptyList(), root = if(keep) previous.navigationRoot else "",
            directory = if(keep) previous.directory else "", filePages = if(keep) previous.filePages else DirectoryPages(),
            fileNavigation = FileNavigation(resources.session, current.localFileSource, null),
            previousApplication = previous.previousApplication.takeIf { keep && previous.activeSession == resources.session && previous.localFileSource == current.localFileSource },
            filesLoading = false, fileAppending = false, fileReadIssue = null) }
    }
    fun retryNavigationCatalog(presented: State) {
        val current = mutable.value
        if(!current.navigationFailed || current.navigationLoading || current.needsPassword ||
            current.navigationRequest != presented.navigationRequest || current.activeSession != presented.activeSession ||
            current.localFileSource != presented.localFileSource || current.fileNavigation?.identity != presented.fileNavigation?.identity ||
            current.directory != presented.directory) return
        startNavigationCatalog()
    }
    private fun startNavigationCatalog() {
        val before = mutable.value
        val session = before.activeSession ?: return
        if(before.needsPassword || before.navigationLoading) return
        val request = java.util.UUID.randomUUID()
        navigationJob?.cancel()
        mutable.update { it.copy(navigationRequest = request, navigationLoading = true, navigationFailed = false) }
        fun current() = mutable.value.navigationRequest == request && mutable.value.activeSession == session &&
            mutable.value.localFileSource == before.localFileSource && !mutable.value.needsPassword
        navigationJob = viewModelScope.launch {
            var firstDirectory: FileNavigation? = null
            var resources: com.hea.cli.mobile.app.AndroidAccountResources? = null
            try {
                resources = runtime.currentAccount()
                currentCoroutineContext().ensureActive()
                if(resources?.session != session || !current()) return@launch
                val loaded = readLocationCatalog(session, ::current)
                if(!locationCatalogIsCurrent(loaded) || !current()) return@launch
                val catalog = loaded.catalog
                val roots = catalog?.roots().orEmpty()
                val now = mutable.value
                // Only the initial unresolved presentation receives facts. A menu retry never widens a frozen grant.
                val resolve = now.fileNavigation?.identity == before.fileNavigation?.identity && now.directory == before.directory && now.fileNavigation?.target == null
                val initial = resolve && now.directory.isEmpty()
                val target = if(initial) roots.mapNotNull { catalog?.let { value -> SpacePaths.navigationPath(it.path, it.path, value) } }
                    .let { values -> values.firstOrNull { it.kind == ClientSpaceKind.PERSONAL } ?: values.firstOrNull() }
                else if(resolve) catalog?.let { SpacePaths.navigationPath(now.directory, now.root, it) } else null
                mutable.update { state ->
                    val navigation = if(resolve && target != null) FileNavigation(session, loaded.local, target,
                        requireNotNull(state.fileNavigation).identity) else state.fileNavigation
                    if(initial && target != null) firstDirectory = navigation
                    state.copy(roots = roots, navigationCatalog = NavigationCatalog(session, loaded.local, catalog),
                        previousApplication = if(resolve && target != null) ClientTrashScopes.rememberApplication(target, state.previousApplication) else state.previousApplication,
                        fileNavigation = navigation, root = if(resolve && target != null) target.authorizedRoot else state.root,
                        directory = if(initial && target != null) target.path else state.directory)
                }
                if(firstDirectory != null) startInitialDirectory(loaded.resources, loaded.local)
            } catch(e: CancellationException) { throw e }
            catch(_: Exception) {
                if(readOwnerIsCurrent(resources, ::current)) mutable.update { it.copy(navigationFailed = true) }
            } finally {
                if(current()) mutable.update { it.copy(navigationLoading = false) }
            }

        }
    }
    private fun startInitialMedia(resources: com.hea.cli.mobile.app.AndroidAccountResources) {
        val previous = initialMediaJob
        previous?.cancel()
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            previous?.join()
            if(mutable.value.activeSession != resources.session) return@launch
            try { readMedia(null, false) }
            catch(e: CancellationException) { throw e }
            catch(_: Exception) { /* The media page owns its failure and retry state. */ }
        }
        initialMediaJob = job; job.start()
    }
    private fun startInitialDirectory(resources: com.hea.cli.mobile.app.AndroidAccountResources, local: Boolean, preserveWindow: Boolean = false) {
        val before = mutable.value
        if(before.activeSession != resources.session || before.localFileSource != local || before.directory.isEmpty()) return
        val previous = initialDirectoryJob
        previous?.cancel()
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            previous?.join()
            if(mutable.value.activeSession != before.activeSession || mutable.value.localFileSource != local ||
                mutable.value.fileNavigation?.identity != before.fileNavigation?.identity || mutable.value.directory != before.directory ||
                !mutable.value.sameFileQuery(before)) return@launch
            if(!local) {
                var completed = false
                if(preserveWindow) mutable.update { it.copy(filesLoading = true, fileReadIssue = null) }
                try {
                    if(preserveWindow) refreshContentWindow(files = true, albumList = false, silent = true) else readFiles(false)
                    completed = true
                } catch(e: CancellationException) { throw e }
                catch(_: Exception) { /* The directory retains its own error and retry state. */ }
                finally {
                    if(preserveWindow && readOwnerIsCurrent(resources) { mutable.value.activeSession == before.activeSession &&
                        mutable.value.fileNavigation?.identity == before.fileNavigation?.identity && mutable.value.directory == before.directory &&
                        mutable.value.sameFileQuery(before) })
                        mutable.update { it.copy(filesLoading = false, fileReadIssue = if(completed) null else FileReadIssue.FAILED) }
                }
                return@launch
            }
            fun belongs() = mutable.value.activeSession == before.activeSession && mutable.value.localFileSource &&
                mutable.value.fileNavigation?.identity == before.fileNavigation?.identity && mutable.value.directory == before.directory &&
                mutable.value.sameFileQuery(before)
            var issue: FileReadIssue? = FileReadIssue.FAILED
            mutable.update { it.copy(filesLoading = true, fileReadIssue = null, fileAppending = false) }
            try {
                // Never substitute ordinary directory entries for an uncached documents query.
                val result = if(before.documentsOnly) FsResult.Failure(FsError.OfflineNotCached)
                else resources.fileSystem().list(AccessPath(before.directory),
                    before.fileListOptions(), ReadPolicy.LOCAL_ONLY)
                currentCoroutineContext().ensureActive()
                if(!readOwnerIsCurrent(resources, ::belongs)) return@launch
                if(result is FsResult.Success) {
                    mutable.update { it.copy(filePages = it.filePages.replace(1, result.value.value.entries, result.value.value.hasMore, complete = true), stale = true) }
                    issue = null
                } else if(result is FsResult.Failure && result.error == FsError.OfflineNotCached) {
                    issue = FileReadIssue.NO_SNAPSHOT
                }
            } catch(e: CancellationException) { throw e }
            catch(_: Exception) { /* The directory owns the local IO failure. */ }
            finally {
                if(readOwnerIsCurrent(resources, ::belongs)) mutable.update { it.copy(filesLoading = false, fileReadIssue = issue, stale = true) }
            }
        }
        initialDirectoryJob = job; job.start()
    }
    fun dismissConsent() {
        consentRequested = false
        val onboarding = legalOnboarding ?: return
        viewModelScope.launch { onboarding.dismiss() }
    }
    fun networkPermitted(): Boolean {
        if(mutable.value.legalReady && mutable.value.consentAccepted) return true
        requestConsent()
        return false
    }
    private fun requestConsent() {
        consentRequested = true
        mutable.update { it.copy(error = null) }
    }
    /** UI recovery only; the shared runtime remains the network authorization authority. */
    fun handleConsentRequired(error: Exception): Boolean = handleConsentRequired((error as? ClientException)?.code)
    fun handleConsentRequired(code: String?): Boolean {
        if(code != "consent_required") return false
        requestConsent()
        return true
    }
    fun refreshWifiName(request: Boolean = false) { viewModelScope.launch {
        if(request && mutable.value.network?.transport == com.hea.cli.common.routing.NetworkTransport.WIFI) {
            activity?.request(AndroidCapability.WIFI_NAME)
        }
        val (name,status)=runtime.networks.wifiName()
        mutable.update { it.copy(wifiName=name,wifiNameStatus=status) }
    } }
    fun attach(gateway: AndroidActivityGateway) { activity = gateway; viewModelScope.launch { runtime.attachActivity(gateway) } }
    fun detach(gateway: AndroidActivityGateway) { if(activity === gateway) activity = null; viewModelScope.launch { runtime.detachActivity(gateway) } }
    private suspend fun readOwnerIsCurrent(resources: com.hea.cli.mobile.app.AndroidAccountResources?, belongs: () -> Boolean): Boolean {
        // Cancellation still has to finish its owner check before publishing UI cleanup.
        val current = withContext(NonCancellable) { runtime.currentAccount() }
        return resources != null && current === resources && belongs()
    }
    private fun run(readOnlyNavigation: Boolean = false, operationName: String? = null, diagnosticFields: Map<String, String> = emptyMap(), block: suspend () -> Unit) {
        val trace = operationName?.let { com.hea.cli.common.logging.BusinessDiagnostics(
            com.hea.cli.common.logging.Logger("mobile.ui", runtime.logs), "ui.$it", diagnosticFields) }
        if(mutable.value.busy) { trace?.event("rejected", mapOf("code" to "ui_busy")); return }
        val before = mutable.value
        val started = epoch
        mutable.update { it.copy(busy = true, error = null,
            preparingFile = operationName in setOf("file_handoff", "download", "download_album")) }
        operation = viewModelScope.launch {
            val running = currentCoroutineContext()[Job]
            if(readOnlyNavigation) navigationRead = running
            var readOwner: com.hea.cli.mobile.app.AndroidAccountResources? = null
            fun belongs() = started == epoch && before.activeSession == mutable.value.activeSession &&
                localSource(before) == localSource(mutable.value) && before.fileNavigation?.identity == mutable.value.fileNavigation?.identity
            try {
                if(readOnlyNavigation) {
                    readOwner = runtime.currentAccount()
                    currentCoroutineContext().ensureActive()
                    if(!belongs() || readOwner?.session != before.activeSession || readOwner == null) return@launch
                }
                // Automatic content reads must never steal a user action or keep its button disabled.
                completionRefresh?.cancelAndJoin()
                if(started != epoch) { trace?.cancelled(); return@launch }
                block()
                trace?.completed()
            }
            catch(e: CancellationException) { trace?.cancelled(); throw e }
            catch(e: Exception) {
                trace?.failed((e as? ClientException)?.code ?: "operation_failed", e.javaClass.simpleName)
                val current = if(readOnlyNavigation) readOwnerIsCurrent(readOwner) { belongs() && readOwner?.session == before.activeSession } else started == epoch
                if(current && !handleConsentRequired(e)) {
                    val code = (e as? ClientException)?.code ?: e.message ?: "operation_failed"
                    val networkError = e is java.io.IOException || code.lowercase() in setOf("network_failed", "no_reachable_candidates", "network_changed", "transport_failed")
                    val shown = if (networkError && runtime.networks.current().hasNoNetwork()) "network_unavailable" else code
                    if (!endMismatchedSession(before.activeSession, shown)) mutable.update { it.copy(error = shown) }
                }
            }
            finally {
                val current = if(readOnlyNavigation) readOwnerIsCurrent(readOwner) { belongs() && readOwner?.session == before.activeSession } else started == epoch
                if(navigationRead === running) navigationRead = null
                if(current) { mutable.update { it.copy(busy = false, preparingFile = false) }; scheduleContentRefresh() }
            }
        }
    }
    fun dismissError() { mutable.update { it.copy(error = null) } }
    fun discover() {
        if(!networkPermitted() || discovery != null) return
        try {
            val controller = server.discover(com.hea.cli.mobile.testhost.BuildConfig.DISCOVERY_BRAND_ID)
            discovery = controller
            mutable.update { it.copy(discovering = true) }
            discoveryObserver = viewModelScope.launch { controller.services.collect { devices ->
                mutable.update { it.copy(devices = devices.distinctBy { d -> d.server.deviceId }) }
            } }
        } catch(_: Exception) { mutable.update { it.copy(error = "discovery_unavailable") } }
    }
    fun stopDiscovery() { discoveryObserver?.cancel(); discovery = null; mutable.update { it.copy(discovering = false, devices = emptyList()) } }
    private val p2pReads = MutableStateFlow(0L)
    fun changeP2p(presented: State) {
        val selected = presented.p2pOwner ?: return
        val from = presented.p2pConnection ?: return
        if (mutable.value.busy || !mutable.value.acceptsP2p(presented)) return
        if (from == P2pConnectionState.UNAVAILABLE) {
            mutable.update { it.copy(p2pConnection = null) }
            p2pReads.update { it + 1 }
            return
        }
        run {
            if (!mutable.value.acceptsP2p(presented)) return@run
            mutable.update { it.copy(p2pWorking = from) }
            try { server.setP2pAuthorization(from != P2pConnectionState.SAVED, selected) }
            finally { mutable.update { if (it.activeSession == selected) it.copy(p2pWorking = null) else it } }
        }
    }
    fun clearConnectionSetup() { nativeReauthenticationScope = null; connectionGeneration++; server.cancelConnectionSetup(); mutable.update { it.copy(connectionSetup = null, error = null) } }
    fun editDeviceCode(name: String, code: String, imported: NasConnectionImport? = null) {
        importedLoginTarget = imported?.deviceId
        importedConnection = imported
        accessName = name; accessCode = code
        clearConnectionSetup(); clearLoginPassword()
        deviceConnection.edit(name, code, mutable.value.consentAccepted)
    }
    fun observeDeviceNetwork() {
        if (deviceNetworkObserver != null) return
        deviceNetworkObserver = viewModelScope.launch {
            var previous: String? = null
            runtime.networks.observe { network ->
                if (previous != null && previous != network.generation) {
                    clearConnectionSetup()
                    deviceConnection.edit(accessName, accessCode, mutable.value.consentAccepted)
                }
                previous = network.generation
            }
        }
    }
    fun cancelDeviceConnection() {
        connectionGeneration++
        server.cancelConnectionSetup()
        if (connectionOperation) operation?.cancel()
        deviceNetworkObserver?.cancel(); deviceNetworkObserver = null
        deviceConnection.cancel()
        cancelQr()
    }
    fun cancelQr() { qrGeneration++; qrWork?.cancel(); qrWork = null }
    fun checkDeviceCode() {
        if (!networkPermitted()) return
        viewModelScope.launch {
            try { deviceConnection.ready() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* Shared state renders the error beside the form. */ }
        }
    }
    fun refreshDeviceCode() {
        deviceConnection.edit(accessName, accessCode, false)
        checkDeviceCode()
    }
    fun parsePastedConnection(text: String?): ClientAccessFields? {
        if (text != null) return parseQr(text)
        mutable.update { it.copy(error = "connection_clipboard") }
        return null
    }
    fun parseQr(text: String): ClientAccessFields? = try {
        if (isFlashNas) NasConnectionLinks.parse(text) else qr.parse(text)
    }
        catch (_: Exception) { mutable.update { it.copy(error = "invalid_qr") }; null }
    fun readQrImage(onResult: (ClientAccessFields) -> Unit) {
        val host = activity ?: return
        val session = mutable.value.activeSession
        val generation = ++qrGeneration
        fun current() = generation == qrGeneration && host === activity && mutable.value.activeSession == session
        qrWork?.cancel()
        qrWork = viewModelScope.launch {
            try {
                val uri = host.openDocument(arrayOf("image/*")) ?: return@launch
                if (!current()) return@launch
                val text = qr.readImage(uri)
                if (current()) parseQr(text)?.let(onResult)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { if (current()) mutable.update { it.copy(error = (e as? ClientException)?.code ?: "invalid_qr_image") } }
        }
    }
    suspend fun requestCamera(): Boolean = activity?.request(AndroidCapability.CAMERA)?.granted == true

    fun prepareSavedConnection(scope: AccountScope) {
        if (mutable.value.busy || !networkPermitted()) return
        clearConnectionSetup()
        nativeReauthenticationScope = scope
        val generation = connectionGeneration
        runConnection {
            val setup = server.bootstrapSavedAccount(scope)
            if (generation == connectionGeneration && nativeReauthenticationScope == scope)
                mutable.update { it.copy(connectionSetup = setup) }
        }
    }
    fun prepareConnection(host: String, port: String, secure: Boolean, expectedId: String?) {
        if (mutable.value.busy || !networkPermitted()) return
        clearConnectionSetup()
        val address = try { DirectServerAddress.origin(host, port, secure) }
        catch (_: IllegalArgumentException) { mutable.update { it.copy(error = "invalid_address") }; return }
        val generation = connectionGeneration
        runConnection {
            val setup = server.bootstrap(address, expectedDeviceId = expectedId)
            if(generation == connectionGeneration) mutable.update { it.copy(connectionSetup = setup) }
        }
    }
    fun connect(name: String, password: String, personalRoot: String? = null, nickname: String? = null) = run {
        authenticate(name, password, personalRoot, nickname)
    }
    fun connectOnSavedServer(scope: AccountScope, name: String, password: String) = runConnection {
        if (scope != nativeReauthenticationScope || mutable.value.connectionSetup?.server?.deviceId != scope.server.deviceId)
            throw ClientException("connection_not_checked")
        authenticate(name, password, null, null, allowAnotherUser = true)
    }
    private fun runConnection(block: suspend () -> Unit) = run {
        connectionOperation = true
        try { block() } finally { connectionOperation = false }
    }
    fun connectAddress(host: String, port: String, secure: Boolean, expectedId: String?, name: String, password: String, personalRoot: String?, nickname: String?) = runConnection {
        if (!networkPermitted()) throw ClientException("consent_required")
        val address = DirectServerAddress.origin(host, port, secure)
        val shown = mutable.value.connectionSetup?.takeIf { it.candidate.address == address }
        val setup = server.bootstrap(address, expectedDeviceId = expectedId ?: shown?.server?.deviceId)
        mutable.update { it.copy(connectionSetup = setup) }
        if (shown == null || shown.step != setup.step || shown.server.deviceId != setup.server.deviceId) {
            clearLoginPassword()
            return@runConnection
        }
        authenticate(name, password, personalRoot, nickname)
    }
    fun connectDeviceCode(name: String, password: String, personalRoot: String?, nickname: String?) = runConnection {
        if (accessName.isBlank()) throw ClientException("missing_access")
        if (!networkPermitted()) throw ClientException("consent_required")
        val shown = deviceConnection.state.value.setup
        val setup = deviceConnection.refresh()
        mutable.update { it.copy(connectionSetup = setup) }
        if (shown == null || shown.step != setup.step || shown.server.deviceId != setup.server.deviceId) {
            clearLoginPassword()
            return@runConnection
        }
        authenticate(name, password, personalRoot, nickname, deviceConnection.state.value.candidates)
    }
    private suspend fun authenticate(name: String, password: String, personalRoot: String?, nickname: String?,
        candidates: List<ClientEndpoint> = emptyList(), allowAnotherUser: Boolean = false) {
        if (!networkPermitted()) throw ClientException("consent_required")
        val setup = mutable.value.connectionSetup ?: throw ClientException("connection_not_checked")
        if (setup.step == ClientConnectionStep.SETUP_UNAVAILABLE) throw ClientException("registration_disabled")
        val registering = setup.step == ClientConnectionStep.REGISTER
        if (registering) RegistrationInput.validate(name, password, confirmPassword)
        val candidate = setup.candidate
        val loginTrace = com.hea.cli.common.logging.BusinessDiagnostics(
            com.hea.cli.common.logging.Logger("mobile.connection", runtime.logs), "login.presentation")
        loginTrace.stage("authenticate")
        val change = try {
            val savedScope = nativeReauthenticationScope
            if (savedScope != null && allowAnotherUser) server.loginOnSavedServer(savedScope, name.trim(), password)
            else if (savedScope != null) server.loginSavedAccount(savedScope, name.trim(), password)
            else server.login(candidate.address, name.trim(), password, registering,
                expectedDeviceId = candidate.expectedDeviceId, personalRoot = personalRoot, nickname = nickname, candidates = candidates, connectionPath = candidate.connectionPath, accessName = accessName.takeIf { candidates.isNotEmpty() }, transport = candidate.transport)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            loginTrace.failed((e as? ClientException)?.code ?: "authentication_failed", e.javaClass.simpleName)
            // Registration may already be committed, or another client may have won setup.
            // Refresh the next step without replaying registration or automatically logging in.
            if (registering) {
                mutable.update { it.copy(connectionSetup = null) }
                try {
                    val refreshed = if (candidates.isNotEmpty()) deviceConnection.refresh()
                        else server.bootstrap(candidate.address, expectedDeviceId = candidate.expectedDeviceId)
                    mutable.update { it.copy(connectionSetup = refreshed) }
                } catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { /* Keep the original error and require an explicit recheck. */ }
            }
            throw e
        }
        // Leaving the login form may cancel pre-login work, but the activated session owns its initial reads.
        connectionOperation = false
        loginTrace.stage("activated")
        clearLoginPassword()
        invalidateNavigationCatalog()
        nativeReauthenticationScope = null
        deviceConnection.clear(); importedConnection = null; accessCode = ""
        if (change) showPasswordChange()
        else {
            mutable.update { it.copy(needsPassword = false, connectionSetup = null, computer = server.serverInfo?.displayName?.takeIf { n -> n.isNotBlank() } ?: setup.server.displayName, serverInfo = server.serverInfo) }
            val preserved = reauthenticationContent?.takeIf { it.account?.scope == runtime.currentAccount()?.session?.account?.scope }
            reauthenticationContent = null
            if (preserved != null) mutable.value = preserved.copy(busy = false, error = null, refreshing = false, preview = null)
            mutable.update { it.copy(loginNavigation = it.loginNavigation + 1) }
            loginTrace.stage("presenting")
            connected(refreshContext = false, preserveLocation = preserved != null)
        }
        loginTrace.completed()
    }
    private fun showPasswordChange() {
        val generation = server.requiredPasswordGeneration ?: throw ClientException("authentication_required")
        reauthenticationContent = null
        consumeSavedLogin()
        clearLoginPassword()
        nativeReauthenticationScope = null
        importedConnection = null; importedLoginTarget = null; accessCode = ""
        clearThumbnailMemory()
        mutable.value = mutable.value.signedOut().copy(needsPassword = true, authenticationNavigation = generation)
    }

    fun leavePasswordChange(generation: Long) {
        val previous = mutable.value
        if (previous.busy || !previous.needsPassword || previous.authenticationNavigation != generation) return
        run {
            val (scope, target) = server.leavePasswordChange(generation)
            consumeSavedLogin(); clearLoginPassword()
            nativeReauthenticationScope = null
            incomingConnection = null; importedLoginTarget = null; importedConnection = null
            accessCode = ""; accessName = ""; loginTarget = null; deviceConnection.clear()
            if (target.candidate.expectedDeviceId == scope.server.deviceId) {
                savedLoginScope = scope
                savedReauthentication = target.candidate to target.userName
            }
            mutable.value = previous.signedOut().copy(authenticationNavigation = generation + 1)
            savedDirectory.refresh()
        }
    }

    fun changePassword(old: String, replacement: String, generation: Long = mutable.value.authenticationNavigation) = run {
        if (!mutable.value.needsPassword || mutable.value.authenticationNavigation != generation ||
            server.requiredPasswordGeneration != generation) return@run
        val stillRequired = try { server.changePassword(old, replacement) }
        catch (e: ClientException) {
            if (e.code in setOf("password_changed_login_required", "authentication_required")) {
                mutable.update { it.copy(needsPassword = false, connectionSetup = null, error = e.code) }
            }
            throw e
        }
        if (stillRequired) {
            showPasswordChange()
            return@run
        }
        // Authentication is complete even if loading the first business page subsequently fails.
        mutable.update { it.copy(needsPassword = false) }
        connected()
        mutable.update { it.copy(loginNavigation = it.loginNavigation + 1) }
    }
    private suspend fun account() = runtime.currentAccount() ?: throw ClientException("unauthenticated")
    private fun releaseNavigationRead() {
        navigationRead?.let { read ->
            if (operation === read) {
                read.cancel()
                mutable.update { it.copy(busy = false, refreshing = false) }
            }
        }
    }

    private fun observeConnection(resources: com.hea.cli.mobile.app.AndroidAccountResources) {
        // Keep known NAS addresses fresh even when the nearby page is never opened.
        if (networkPermitted()) server.discover(com.hea.cli.mobile.testhost.BuildConfig.DISCOVERY_BRAND_ID)
        connectionObserver?.cancel()
        mutable.update { it.copy(tailcatPath = null, p2pConnection = null, p2pWorking = null) }
        connectionObserver = viewModelScope.launch {
            launch {
                p2pReads.collectLatest {
                    server.p2pConnectionStates(resources.session.account.scope.server).collect { status ->
                        if (mutable.value.activeSession == resources.session && runtime.currentAccount() === resources)
                            mutable.update { it.copy(p2pConnection = status) }
                    }
                }
            }
            val reachability = resources.reachability
            fun enterCache() {
                if (mutable.value.activeSession != resources.session || mutable.value.offlineBrowsing) return
                // An unfinished setup has no cached file root. Keep refresh and sign-out reachable.
                if (mutable.value.personalRoot == null) return
                reachability.useCache(true)
                if (mutable.value.cachedSession) return
                releaseNavigationRead()
                completionRefresh?.cancel()
                invalidateNavigationCatalog()
                mutable.update { it.copy(cachedSession = true, activeRoute = null,
                    fileNavigation = FileNavigation(resources.session, true, it.fileNavigation?.target),
                    filesLoading = false, fileAppending = it.fileAppending && it.filePage > 0 && it.fileLoadFailed,
                    mediaLoading = false, mediaAppending = false,
                    albumsLoading = false, albumsAppending = false, refreshing = false) }
                if (mutable.value.filePage == 0) startInitialDirectory(resources, local = true)
                startNavigationCatalog()
            }
            val generations = MutableStateFlow(runtime.networks.current().generation)
            launch {
                val routes = resources.connectionStatus?.active ?: return@launch
                val selection = combine(foreground, routes, generations) { visible, active, generation ->
                    active.route?.takeIf { visible && it.networkGeneration == generation }
                }
                observeTailcatPaths(resources.session.account.scope, selection, resources::tailcatPath).collect { sample ->
                    if (mutable.value.activeSession == resources.session) {
                        if (mutable.value.tailcatPath?.path != sample?.path) {
                            com.hea.cli.common.logging.Logger("mobile.connection", runtime.logs).info(
                                "connection.tailcat_path", mapOf("tailcatPath" to (sample?.path?.name ?: "UNKNOWN"), "transport" to runtime.networks.current().transport.name))
                        }
                        mutable.update { it.copy(tailcatPath = sample) }
                    }
                }
            }
            launch { resources.connectionStatus?.active?.collect { route ->
                if (mutable.value.activeSession == resources.session && runtime.currentAccount() === resources) {
                    // Binder callbacks can lag behind the network actually seen by a foreground request.
                    val selected = route.route
                    if (selected != null && selected.networkGeneration != mutable.value.network?.generation)
                        runtime.networks.requestRefresh()
                    if (!reachability.cacheOnly.value) mutable.update { it.copy(activeRoute = route) }
                    if(route.route == null && route.observation in setOf(
                        com.hea.cli.common.routing.RequestObservation.CONNECTION_FAILED,
                        com.hea.cli.common.routing.RequestObservation.TIMED_OUT)) reachability.requestCheck()
                }
            } }
            var defaultPath = runtime.networks.defaultPathIdentity()
            launch { runtime.networks.observe { network ->
                val nextPath = runtime.networks.defaultPathIdentity()
                val changed = defaultPath != nextPath
                defaultPath = nextPath
                if (mutable.value.activeSession != resources.session || runtime.currentAccount() !== resources) return@observe
                val offline = network.hasNoNetwork()
                val needsCheck = !offline && foreground.value && resources.session.mode == com.hea.cli.common.session.SessionMode.ONLINE
                mutable.update { state ->
                    val generationChanged = generations.value != network.generation
                    state.copy(network = network,
                        checkingConnection = needsCheck && (generationChanged || state.checkingConnection),
                        reconnecting = state.reconnecting && !changed && !offline,
                        error = if (!offline && state.error == "network_unavailable") null else state.error)
                }
                if (changed || offline) enterCache()
                generations.value = network.generation
            } }
            monitorConnection(foreground, generations, reachability.requests) {
                val network = runtime.networks.current()
                suspend fun current(): Boolean {
                    if (runtime.currentAccount() !== resources || mutable.value.activeSession != resources.session ||
                        mutable.value.offlineBrowsing) return false
                    if (runtime.networks.current().generation != network.generation || generations.value != network.generation) {
                        runtime.networks.requestRefresh()
                        return false
                    }
                    return true
                }
                if (!current() || resources.session.mode != com.hea.cli.common.session.SessionMode.ONLINE ||
                    network.hasNoNetwork()) return@monitorConnection
                // The compact indicator can check a live session; only a genuine cache recovery gets a notice.
                mutable.update { it.copy(checkingConnection = true, reconnecting = it.cachedSession) }
                try {
                    val reachable = server.probeConnection(resources, BuildConfig.CLOUD_RPC_URL)
                    currentCoroutineContext().ensureActive()
                    if (!current()) return@monitorConnection
                    if (!reachable) { enterCache(); return@monitorConnection }
                    if (mutable.value.cachedSession) {
                        // Recover the context once, then replace cached navigation ownership.
                        // Merely flipping the flag leaves old local targets disabled or opens setup.
                        reachability.verify { server.refreshContext() }
                        currentCoroutineContext().ensureActive()
                        if (!current()) return@monitorConnection
                        runtime.finishRecovery(resources, network.generation).valueOrThrow()
                        if (!current()) return@monitorConnection
                        reachability.useCache(false)
                        releaseNavigationRead()
                        invalidateNavigationCatalog()
                        mutable.update { it.copy(cachedSession = false, reconnecting = false, checkingConnection = false,
                            fileReadIssue = null, activeRoute = resources.connectionStatus?.active?.value, personalRoot = server.personalRoot,
                            nickname = server.nickname, serverInfo = server.serverInfo,
                            computer = server.serverInfo?.displayName.orEmpty(), pendingSetup = server.pendingSetup(resources.session),
                            fileNavigation = FileNavigation(resources.session, false, it.fileNavigation?.target),
                            filesLoading = false, fileAppending = false, mediaLoading = false, mediaAppending = false,
                            albumsLoading = false, albumsAppending = false, refreshing = false, navigationCatalog = null) }
                        if (server.personalRoot == null) return@monitorConnection
                        resolveTaskNotice()
                        // The catalog starts the first read itself when it resolves an unknown root.
                        // Otherwise refresh the existing window once, including its loaded pages.
                        dirtyContent.remove(ContentView.FILES)
                        startInitialDirectory(resources, local = false, preserveWindow = true)
                        startNavigationCatalog()
                        startStorageDevicesRead()
                        mineOverview()
                        invalidateGalleryViews(immediate = false)
                    }
                } catch (error: ClientException) {
                    if (!endMismatchedSession(resources.session, error.code)) throw error
                } finally {
                    mutable.update { state ->
                        if (state.activeSession == resources.session && generations.value == network.generation)
                            state.copy(reconnecting = false, checkingConnection = false) else state
                    }
                }
            }
        }
    }
    private suspend fun connected(refreshContext: Boolean = true, preserveLocation: Boolean = false) {
        val started = epoch
        val previous = mutable.value
        val resources = account()
        suspend fun checkCurrent() {
            val current = runtime.currentAccount()
            currentCoroutineContext().ensureActive()
            if (epoch != started || current !== resources) throw CancellationException("session_changed")
        }
        checkCurrent()
        val keepLocation = preserveLocation && previous.account?.scope == resources.session.account.scope
        resetAccountPresentation(resources.session.account.scope)
        activity?.let { runtime.attachActivity(it).valueOrThrow() }
        if (refreshContext) resources.reachability.verify { server.refreshContext() }
        checkCurrent()
        resources.reachability.useCache(false)
        clearDeviceOrigin()
        mutable.update { it.copy(account = resources.session.account, activeSession = resources.session, previousApplication = it.previousApplication.takeIf { _ -> it.activeSession == resources.session && it.localFileSource == (resources.session.mode == com.hea.cli.common.session.SessionMode.OFFLINE) },
            fileNavigation = null, navigationCatalog = null, cachedSession = false, offlineBrowsing = false, offlineAccount = null, backupScanning = resources.session.account.scope in runtime.backupPlanning.value.values, nickname = server.nickname, personalRoot = server.personalRoot, serverInfo = server.serverInfo,
            computer = server.serverInfo?.displayName.orEmpty(), needsPassword = false,
            pendingSetup = server.pendingSetup(resources.session), hostDirectories = null,
            hostRequestedPath = null, hostLoadFailed = false, hostAppending = false) }
        observeConnection(resources)
        mineOverview()
        if (server.personalRoot == null) return
        prepareNavigation(resources, previous, keepLocation)
        resolveTaskNotice()
        checkCurrent()
        observeAccountTasks(resources)
        startInitialDirectory(resources, local = false, preserveWindow = keepLocation)
        if(!keepLocation) startInitialMedia(resources)
        startNavigationCatalog()
        startStorageDevicesRead()
    }
    /** Read-only automatic refresh: independent of the user's operation/busy lifecycle. */
    internal fun refreshAfterTaskCompletion(): Boolean {
        dirtyContent.addAll(ContentView.entries)
        scheduleContentRefresh()
        return true
    }
    internal fun invalidateFilesContent() {
        dirtyContent.add(ContentView.FILES)
        scheduleContentRefresh()
    }
    private fun filesRestored() {
        fileFavorites?.invalidateOriginFiles()
        invalidateFilesContent()
    }
    private fun scheduleContentRefresh() {
        val view = visibleContent ?: return
        if(view !in dirtyContent || mutable.value.busy || mutable.value.localFileSource ||
            mutable.value.preview != null || completionRefresh?.isActive == true) return
        val selected = mutable.value.activeSession ?: return
        val started = epoch
        fun current() = started == epoch && mutable.value.activeSession == selected && !mutable.value.localFileSource
        completionRefresh = viewModelScope.launch {
            while(view in dirtyContent && visibleContent == view) {
                if (!immediateContentRefresh) delay(TASK_COMPLETION_REFRESH_INTERVAL_MS)
                // A reconnect can already have refreshed this window during the delay.
                if (view !in dirtyContent || visibleContent != view) return@launch
                immediateContentRefresh = false
                if(!current() || mutable.value.busy || mutable.value.preview != null) return@launch
                dirtyContent.remove(view)
                try { refreshContentWindow(view == ContentView.FILES, view == ContentView.ALBUMS, silent = true) }
                catch(e: CancellationException) { if(current()) dirtyContent.add(view); throw e }
                catch(e: Exception) {
                    if(current()) dirtyContent.add(view)
                    com.hea.cli.common.logging.Logger("mobile.ui", runtime.logs).warn("content.auto_refresh_failed", mapOf("type" to e.javaClass.simpleName))
                    return@launch
                }
            }
        }
    }
    internal suspend fun personalSpaceSuggestion(session: AccountSession): PersonalSpaceSuggestion {
        fun current() = mutable.value.let { it.setupSession == session && it.pendingSetup == null }
        if (!current()) return PersonalSpaceSuggestion.Unknown
        val result = try { server.personalSpaceSuggestion(session) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { PersonalSpaceSuggestion.Unknown } // An older server may reject this optional parameter.
        currentCoroutineContext().ensureActive()
        return if (current()) result else PersonalSpaceSuggestion.Unknown
    }

    private var hostBrowser = 0L
    fun closeHostBrowser(session: AccountSession) {
        if (mutable.value.activeSession != session) return
        hostBrowser++
        mutable.update { it.copy(hostDirectories = null, hostLoadFailed = false, hostAppending = false, hostRequestedPath = null) }
    }
    fun browseHost(session: AccountSession, path: String? = null, more: Boolean = false) {
        val browser = hostBrowser
        fun current() = browser == hostBrowser && mutable.value.let {
            it.setupSession == session && it.pendingSetup?.canReselect != false
        }
        if (!current()) return
        run {
            if (!current()) return@run
            val old = mutable.value.hostDirectories
            mutable.update { it.copy(hostLoadFailed = false, hostAppending = more, hostRequestedPath = path,
                hostDirectories = old.takeIf { more }) }
            try {
                val result = server.browseDirectories(path, if (more) old?.nextOffset ?: 0 else 0, session)
                if (!current()) return@run
                val entries = (if (more && old != null && old.path == result.path) old.entries + result.entries else result.entries).distinctBy { it.path }
                val progressed = result.entries.isNotEmpty() && (!more || (result.nextOffset != old?.nextOffset && entries.size > old?.entries.orEmpty().size))
                mutable.update { it.copy(hostDirectories = result.copy(entries = entries, nextOffset = result.nextOffset.takeIf { progressed })) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (!current()) return@run
                mutable.update { it.copy(hostLoadFailed = true) }
                throw e
            }
        }
    }

    fun initializeAccount(parent: String, directoryName: String, nickname: String, existing: Boolean = false,
                          expectedSession: AccountSession? = mutable.value.setupSession,
                          expectedPending: PersonalSetupStatus? = mutable.value.pendingSetup) {
        val session = expectedSession ?: return
        fun current() = mutable.value.let { it.setupSession == session && it.pendingSetup == expectedPending }
        if (!current()) return
        run {
            if (!current() || session != account().session || server.pendingSetup(session) != expectedPending) return@run
            try {
                server.initialize(parent, directoryName, nickname, existing = existing, expectedSession = session,
                    refreshOnly = expectedPending?.refreshOnly == true)
            } catch (error: ClientException) {
                // The form shows the next action in place. Preserve authentication and transport failures.
                val pending = server.pendingSetup(session)
                if (pending != null && (error.code == "personal_space_reselect" ||
                    error.code == "personal_space_required" || error.code == "permission_denied" && pending.refreshOnly))
                    return@run
                throw error
            } finally {
                mutable.update { if (it.activeSession == session) it.copy(pendingSetup = server.pendingSetup(session)) else it }
            }
            if (session == mutable.value.activeSession && session == account().session) connected(refreshContext = false)
        }
    }
    fun refreshAssignedSpace() {
        val waiting = mutable.value
        if (waiting.currentRole != ClientAccountRole.MEMBER || waiting.personalRoot != null) return
        run {
            if (waiting.activeSession != account().session || waiting.activeSession != mutable.value.activeSession) return@run
            connected()
        }
    }
    internal fun prepareRemoval(device: ServerIdentity, account: AccountScope?, reviewing: Boolean = false) {
        if (removal?.applying == true || removal?.saving == true || mutable.value.busy) return
        loadRemoval(RemovalPrompt(device, account, reviewing = reviewing))
    }

    private fun loadRemoval(request: RemovalPrompt) {
        removalReturn = null
        removalRead?.cancel()
        removal = request
        removalRead = viewModelScope.launch {
            try {
                val plan = runtime.planLocalRemoval(request.device, request.account)
                if (removal === request) removal = request.copy(plan = plan)
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) {
                if (removal === request) removal = request.copy(issue = LocalRemovalIssue.READ_FAILED)
            }
        }
    }

    internal fun dismissRemoval() {
        if (removal?.applying == true) return
        removalRead?.cancel()
        removal = null
    }

    internal fun reviewRemoval(request: RemovalPrompt) {
        if (removal === request && !request.applying && !request.saving) removal = request.copy(reviewing = true)
    }

    private fun canHandle(request: RemovalPrompt, account: AccountRecord) =
        removal === request && !request.applying && !request.saving && request.reviewing &&
            request.plan?.accounts?.contains(account) == true && !mutable.value.busy &&
            request.plan.counts.none { it.issue == LocalRemovalIssue.READ_FAILED }

    internal fun retryRemovalTasks(request: RemovalPrompt, account: AccountRecord, show: () -> Unit) {
        val session = mutable.value.activeSession ?: return
        if (!canHandle(request, account) || account.scope != mutable.value.effectiveScope) return
        dismissRemoval()
        removalReturn = RemovalPrompt(request.device, request.account, reviewing = true) to session
        show()
    }

    internal fun returnToRemoval() {
        val (request, session) = removalReturn ?: return
        removalReturn = null
        if (removal == null && mutable.value.activeSession == session) loadRemoval(request)
    }

    internal fun leaveRemovalTasks(inTasks: Boolean, current: AccountSession?) {
        if (!inTasks || current != removalReturn?.second) removalReturn = null
    }

    internal fun selectRemovalAccount(request: RemovalPrompt, account: AccountRecord, signIn: () -> Unit) {
        val state = mutable.value
        if (!canHandle(request, account)) return
        dismissRemoval()
        val resume = RemovalPrompt(request.device, request.account, reviewing = true)
        // The retained-content route is limited to the already selected local identity.
        if (state.offlineAccount == account && state.activeSession == null) {
            run {
                openRetainedAccount(account)
                if (mutable.value.effectiveScope == account.scope) loadRemoval(resume)
            }
        } else switchSavedAccount(account, signIn) { loadRemoval(resume) }
    }

    internal fun saveRemoval(request: RemovalPrompt, account: AccountRecord) {
        val plan = request.plan ?: return
        val state = mutable.value
        val session = state.activeSession ?: return
        if (!canHandle(request, account) || state.effectiveScope != account.scope ||
            plan.counts.none { it.scope == account.scope && it.remainingFiles > 0 }) return
        val saving = request.copy(saving = true, saveFailed = false)
        removal = saving
        removalRead = viewModelScope.launch {
            var failed = false
            try {
                val gateway = checkNotNull(activity)
                check(gateway.request(AndroidCapability.LEGACY_MEDIA_EXPORT).granted)
                check(mutable.value.activeSession == session && removal === saving)
                runtime.saveLocalOriginals(plan, session)
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { failed = true }
            if (removal !== saving) return@launch
            val fresh = try {
                runtime.planLocalRemoval(request.device, request.account)
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { null }
            if (removal === saving) removal = RemovalPrompt(request.device, request.account,
                plan = fresh, reviewing = true, saveFailed = failed,
                issue = LocalRemovalIssue.READ_FAILED.takeIf { fresh == null })
        }
    }

    internal fun confirmRemoval(request: RemovalPrompt, stopPending: Boolean = false) {
        val plan = request.plan ?: return
        if (removal !== request || request.applying || request.saving || request.saveFailed ||
            request.issue != null || mutable.value.busy || !plan.canRemove ||
            stopPending != plan.needsTaskConsent || stopPending && !request.reviewing) return
        removal = request.copy(applying = true)
        val before = mutable.value
        mutable.update { it.copy(busy = true) }
        viewModelScope.launch {
            try {
                val result = server.removeLocally(plan, stopPending)
                if (result.disconnected.isNotEmpty() || result.forgotten != null) {
                    savedDirectory.afterRemoval(result)
                    val disconnected = result.disconnected
                    val forgotten = result.forgotten?.deviceId
                    val leftAccount = before.account?.scope in disconnected ||
                        before.activeSession?.account?.scope in disconnected ||
                        (before.account == null && (before.offlineAccount?.scope in disconnected ||
                            savedLoginScope in disconnected || (forgotten != null && before.serverInfo?.deviceId == forgotten)))
                    if (leftAccount || savedLoginScope in disconnected) {
                        consumeSavedLogin()
                        clearLoginPassword()
                    }
                    if (leftAccount || nativeReauthenticationScope in disconnected) nativeReauthenticationScope = null
                    if (leftAccount || reauthenticationContent?.account?.scope in disconnected) reauthenticationContent = null
                    if (forgotten != null && incomingConnection?.imported?.deviceId == forgotten) incomingConnection = null
                    if (leftAccount || (forgotten != null && (importedConnection?.deviceId == forgotten ||
                            importedLoginTarget == forgotten || before.connectionSetup?.server?.deviceId == forgotten ||
                            deviceState.value.setup?.server?.deviceId == forgotten ||
                            accessName.isNotBlank() && accessName == plan.server.accessName))) {
                        cancelDeviceConnection()
                        deviceConnection.clear()
                        accessName = ""; accessCode = ""; importedConnection = null; importedLoginTarget = null
                        loginTarget = null
                        clearLoginPassword()
                        mutable.update { it.copy(connectionSetup = null) }
                    }
                    if (leftAccount) {
                        retireAccountPresentation()
                        try { releasePreview() } finally {
                            val navigation = before.authenticationNavigation + 1
                            mutable.value = before.signedOut().copy(authenticationNavigation = navigation, removalNavigation = navigation)
                        }
                    } else mutable.update { it.withSavedDirectory() }
                } else if (result.problem == LocalRemovalIssue.CHANGED) savedDirectory.refresh()
                removal = result.problem?.let {
                    if (it == LocalRemovalIssue.SYNC_DISCONNECT)
                        RemovalPrompt(request.device, request.account, plan = plan, issue = it, reviewing = true)
                    else RemovalPrompt(request.device, request.account, issue = it)
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) {
                savedDirectory.refresh()
                removal = RemovalPrompt(request.device, request.account, issue = LocalRemovalIssue.INCOMPLETE)
            } finally {
                mutable.update { it.copy(busy = false) }
            }
        }
    }

    private fun State.signedOut() = State(legalReady = legalReady, consentAccepted = consentAccepted,
        onboardingShown = onboardingShown, miniTestUpdates = miniTestUpdates, updateSource = updateSource,
        sourceGeneration = sourceGeneration, appearance = appearance).withSavedDirectory()

    // A saved-login failure for another account leaves a working selection alone.
    private suspend fun endMismatchedSession(session: AccountSession?, code: String): Boolean {
        if (session == null || code !in setOf("saved_computer_mismatch", "saved_account_mismatch") ||
            runtime.currentAccount() != null || mutable.value.activeSession != session) return false
        val old = mutable.value
        retireAccountPresentation()
        mutable.value = old.signedOut().copy(error = code, authenticationNavigation = old.authenticationNavigation + 1)
        return true
    }
    private fun retireAccountPresentation() {
        removalReturn = null
        endFileFavorites()
        invalidateNavigationCatalog()
        reauthenticationContent = null
        consumeSavedLogin()
        clearLoginPassword()
        restoreFailed = false
        imports?.close(); imports=null; importOwner=null
        epoch++; operation?.cancel(); completionRefresh?.cancel(); taskObserver?.cancel(); connectionObserver?.cancel(); overviewJob?.cancel(); clearThumbnailMemory(); stopDiscovery()
        directoryRead?.cancel(); storageJob?.cancel(); storageDevicesJob?.cancel()
    }
    fun logout() {
        retireAccountPresentation()
        mutable.update { it.copy(busy = false) }
        run { try { releasePreview(); server.logout() } finally { mutable.value = mutable.value.signedOut(); savedDirectory.refresh() } }
    }
    private var storageDevicesJob: Job? = null
    private var storageDevicesRequest: java.util.UUID? = null
    private var storageDevicesPage: java.util.UUID? = null
    fun presentStorageDevices(): java.util.UUID {
        val page = java.util.UUID.randomUUID()
        storageDevicesRequest = null; storageDevicesJob?.cancel(); storageDevicesJob = null
        storageDevicesPage = page
        mutable.update { it.copy(storageDevicesLoading = false) }
        startStorageDevicesRead()
        return page
    }
    fun retireStorageDevices(page: java.util.UUID) {
        if(storageDevicesPage != page) return
        storageDevicesPage = null; storageDevicesRequest = null
        storageDevicesJob?.cancel(); storageDevicesJob = null
        mutable.update { it.copy(storageDevicesLoading = false) }
    }
    fun refreshStorageDevices() { if(storageDevicesPage != null) startStorageDevicesRead() }
    private fun startStorageDevicesRead() {
        val before = mutable.value
        val session = before.activeSession ?: return
        if(before.needsPassword) return
        if(storageDevicesJob?.isActive == true && storageDevicesReadSession == session && storageDevicesReadLocal == before.localFileSource) return
        storageDevicesJob?.cancel()
        val request = java.util.UUID.randomUUID(); val page = storageDevicesPage; val started = epoch
        storageDevicesRequest = request; storageDevicesReadSession = session; storageDevicesReadLocal = before.localFileSource
        mutable.update { it.copy(storageDevicesLoading = true, storageDevicesFailed = false,
            storageDevices = it.storageDevices.takeIf { _ -> storageDevicesValueSession == session && storageDevicesValueLocal == before.localFileSource }) }
        storageDevicesJob = viewModelScope.launch {
            var resources: com.hea.cli.mobile.app.AndroidAccountResources? = null
            fun current() = epoch == started && storageDevicesRequest == request && storageDevicesPage == page &&
                mutable.value.activeSession == session && mutable.value.localFileSource == before.localFileSource && !mutable.value.needsPassword
            suspend fun checkCurrent() {
                currentCoroutineContext().ensureActive()
                val active = runtime.currentAccount()
                currentCoroutineContext().ensureActive()
                if(active !== resources || active?.session != session || !current()) throw CancellationException("storage_devices_changed")
            }
            try {
                resources = runtime.currentAccount(); checkCurrent()
                if(before.localFileSource) throw ClientException("not_cached")
                val owner = requireNotNull(resources)
                val devices = ServerAccountApi(owner.queryTransport(QueryReadPolicy.REFRESH)).storageDevices()
                checkCurrent()
                val catalog = if(page != null) owner.onlineSpaceCatalog() else null
                checkCurrent()
                if(page != null) { navigationJob?.cancel(); navigationJob = null }
                storageDevicesValueSession = session; storageDevicesValueLocal = before.localFileSource
                mutable.update { state ->
                    val result = state.copy(storageDevices = devices, storageDevicesFailed = false)
                    if(catalog == null) result else result.copy(navigationRequest = java.util.UUID.randomUUID(),
                        navigationCatalog = NavigationCatalog(session, before.localFileSource, catalog),
                        roots = catalog.roots(), navigationLoading = false, navigationFailed = false)
                }
            } catch(e: CancellationException) { throw e }
            catch(_: Exception) { if(current()) { checkCurrent(); mutable.update { it.copy(storageDevicesFailed = true) } } }
            finally {
                if(current()) { storageDevicesJob = null; mutable.update { it.copy(storageDevicesLoading = false) } }
            }
        }
    }
    private var storageDevicesReadSession: com.hea.cli.common.session.AccountSession? = null
    private var storageDevicesReadLocal = false
    private var storageDevicesValueSession: com.hea.cli.common.session.AccountSession? = null
    private var storageDevicesValueLocal = false
    fun navigateFilePath(path: String, presented: State) {
        val current = mutable.value
        if(current.fileNavigation?.identity != presented.fileNavigation?.identity || current.activeSession != presented.activeSession ||
            current.localFileSource != presented.localFileSource || current.directory != presented.directory) return
        if(current.busy || path != current.directory && (current.fileBoundary == null || !SpacePaths.withinDirectory(path, current.navigationRoot))) return
        fileFavorites?.acceptExplicitDirectory(path)
        files(path)
    }
    internal fun requestFilePage(presented: State, retry: Boolean) {
        if (mutable.value.acceptsFilePage(presented, retry)) files(more = !retry || presented.fileAppending)
    }
    fun files(path: String? = null, more: Boolean = false) {
        val before = mutable.value
        if(before.busy || before.directory.isEmpty() && path == null) return
        if(path != null && path != before.directory &&
            (before.fileBoundary == null || !SpacePaths.withinDirectory(path, before.navigationRoot))) return
        if(path != null) {
            val journey = deviceNavigation?.identity == before.fileNavigation?.identity
            mutable.update { it.copy(directory = path, filePages = DirectoryPages(), documentsOnly = false,
                fileReadIssue = null, fileAppending = false, stale = false,
                fileNavigation = it.fileNavigation?.let { nav -> FileNavigation(nav.session, nav.local, nav.target) },
                createdDirectory = it.createdDirectory.takeIf { _ -> it.directory == path }) }
            if(journey) deviceNavigation = mutable.value.fileNavigation
        }
        val accepted = mutable.value
        run(readOnlyNavigation = true) {
            if(mutable.value.fileNavigation?.identity != accepted.fileNavigation?.identity || mutable.value.activeSession != accepted.activeSession ||
                mutable.value.localFileSource != accepted.localFileSource) return@run
            if(more && (!mutable.value.fileMore || mutable.value.filesLoading)) return@run
            readFiles(more)
        }
    }
    /** Explicit refresh publishes one complete replacement, retaining old rows on failure. */
    fun refreshContent(files: Boolean, albumList: Boolean = false) = run(readOnlyNavigation = true) {
        if (mutable.value.cachedSession && !mutable.value.offlineBrowsing) {
            retryCurrentConnection(mutable.value)
            return@run
        }
        if(files && !mutable.value.localFileSource) refreshAccountRole()
        refreshContentWindow(files, albumList, silent = false)
    }
    fun consumeRefreshFailure(event: Long): Boolean {
        val current = mutable.value
        if (current.refreshCompleted != event || !current.refreshFailed || current.refreshHandled >= event) return false
        mutable.update { it.copy(refreshHandled = event) }
        return true
    }
    private suspend fun refreshContentWindow(files: Boolean, albumList: Boolean, silent: Boolean) {
        if(files && mutable.value.directory.isEmpty()) return
        val before = mutable.value
        val started = epoch
        val revision = galleryRevision
        val window = if (files) ++directoryRefreshGeneration else 0L
        fun belongs() = started == epoch && mutable.value.activeSession == before.activeSession &&
            localSource(mutable.value) == localSource(before) &&
            (if (files) window == directoryRefreshGeneration && mutable.value.directory == before.directory &&
                mutable.value.fileNavigation?.identity == before.fileNavigation?.identity && mutable.value.sameFileQuery(before)
            else revision == galleryRevision && mutable.value.album?.id == before.album?.id && mutable.value.collection?.id == before.collection?.id &&
                (albumList || mutable.value.mediaFilter == before.mediaFilter))
        var resources: com.hea.cli.mobile.app.AndroidAccountResources? = null
        suspend fun checkCurrent() {
            currentCoroutineContext().ensureActive()
            val active = runtime.currentAccount()
            currentCoroutineContext().ensureActive()
            if(!belongs() || active !== resources || active?.session != before.activeSession) throw CancellationException("content_changed")
        }
        val initializer = if(files) initialDirectoryJob else if(!albumList) initialMediaJob else null
        initializer?.takeIf { it !== currentCoroutineContext()[Job] }?.cancelAndJoin()
        currentCoroutineContext().ensureActive()
        if (!belongs()) throw CancellationException("content_changed")
        if(!silent) mutable.update { it.copy(refreshing = true) }
        try {
            val owner = account(); resources = owner; checkCurrent()
            val api = ServerAccountApi(owner.queryTransport(QueryReadPolicy.REFRESH))
            val zone = java.time.ZoneId.systemDefault().id
            val viewport = if (files || albumList) null else visibleTimeline?.invoke()?.takeIf {
                it.first === cachedAlbumTimeline(before, zone)
            }
            if(files) {
                val path = AccessPath(before.directory)
                val result = refreshDirectoryPages(before.filePage) { page ->
                    checkCurrent()
                    if(before.documentsOnly) {
                        if(before.localFileSource) throw ClientException("not_cached")
                        val loaded = api.documents(before.directory, page, options = before.fileListOptions(page))
                        checkCurrent()
                        FsResult.Success(FsDirectory(path, loaded.items, page, loaded.hasMore))
                    } else {
                        var online: FsResult<FsDirectory> = FsResult.Failure(FsError.OnlineRequired)
                        owner.fileSystem().directoryUpdates(path,
                            before.fileListOptions(page)).collect { update ->
                            checkCurrent()
                            val failure = update.error
                            if(failure != null) online = FsResult.Failure(failure)
                            else update.snapshot?.takeIf { !update.refreshing && it.source == FsSource.REMOTE && !it.stale }?.let {
                                online = FsResult.Success(it.value)
                            }
                        }
                        online
                    }
                }
                checkCurrent()
                when(result) {
                    is FsResult.Success -> mutable.update { it.copy(filePages = result.value, stale = false, fileReadIssue = null) }
                    is FsResult.Failure -> throw ClientException("refresh_failed")
                }
            } else if(albumList) {
                val result = api.refreshLibrary(before.albumPage, before.collection?.id)
                checkCurrent()
                mutable.update { it.withLibrary(result, false).copy(albumsLoadFailed = false) }
            } else if (before.timelineFilterOnly && viewport == null) {
                // No mounted window yet. Retry the same filter instead of querying unfiltered pages.
                checkCurrent()
                mutable.update { it.copy(timelineRevision = before.timelineRevision + 1) }
            } else if (viewport != null) {
                val fresh = server.refreshTimeline(owner.session, before.album?.id, before.mediaFilter,
                    zone, before.timelineRevision, viewport.second)
                checkCurrent()
                mutable.update {
                    val album = if (before.mediaFilter == 0) it.album?.copy(count = fresh.total) else it.album
                    it.copy(album = album, albums = it.albums.map { item -> if (item.id == album?.id) album else item },
                        media = emptyList(), mediaPage = 0, mediaMore = false, mediaLoadFailed = false,
                        timelineFilterOnly = true, timelineRevision = before.timelineRevision + 1)
                }
            } else {
                val media = mutableListOf<FsNode>()
                var page = 1; var more: Boolean
                do {
                    checkCurrent()
                    val result = api.media(before.album?.id, page, before.mediaFilter == 3)
                    checkCurrent()
                    owner.localFiles.saveNodes(result.items, System.currentTimeMillis())
                    checkCurrent()
                    media += result.items.filter(com.hea.cli.mobile.client.ClientMediaFilter.entries[before.mediaFilter]::matches)
                    more = result.hasMore
                    if(!more || (page >= before.mediaPage && media.isNotEmpty())) break
                    page++
                } while(true)
                checkCurrent()
                mutable.update {
                    val nodes = media.distinctBy { n -> n.id }
                    val updatedAlbum = it.album?.let { a -> a.copy(count = com.hea.cli.mobile.client.ClientAlbumPresentation.totalCount(a.count, nodes.size, before.mediaFilter == 0, more)) }
                    it.copy(album = updatedAlbum, albums = it.albums.map { a -> if(a.id == updatedAlbum?.id) updatedAlbum else a }, media = nodes, mediaPage = page, mediaMore = more, mediaLoadFailed = false, timelineFilterOnly = false,
                        timelineRevision = it.timelineRevision + 1)
                }
            }
            checkCurrent()
            if(!silent) mutable.update { it.copy(refreshCompleted = it.refreshCompleted + 1, refreshFailed = false) }
        } catch(e: CancellationException) {
            throw e
        } catch(e: Exception) {
            checkCurrent()
            com.hea.cli.common.logging.Logger("mobile.content", runtime.logs).warn("content.refresh_failed", mapOf(
                "type" to e.javaClass.simpleName,
                "code" to ((e as? ClientException)?.code ?: "local_failure")))
            if(silent) throw e
            if(belongs()) mutable.update { it.copy(refreshCompleted = it.refreshCompleted + 1, refreshFailed = true, refreshTarget = if(files) "files" else if(albumList) "albums" else "media") }
        } finally {
            if(!silent && readOwnerIsCurrent(resources, ::belongs)) mutable.update { it.copy(refreshing = false) }
        }
    }
    internal var previewFileSelection by mutableStateOf<FileSelectionPresentation?>(null)
        private set
    fun choosePreviewTarget(moving: Boolean) {
        val current=mutable.value
        val node=current.preview ?: return
        if(current.busy || current.localFileSource || current.needsPassword) return
        previewFileSelection?.close()
        val flow=FileSelectionPresentation(this,viewModelScope,current,previewNode=node)
        previewFileSelection=flow
        flow.begin(node);flow.chooseTarget(moving)
    }
    fun toggleFilePreviewFavorite() {
        val before=mutable.value
        val node=before.preview ?: return
        run {
            val resources=previewResources(before)
            val started=epoch
            val selected=!node.favorite
            ServerAccountApi(resources.queryTransport()).setFileFavorite(node.path.value,selected)
            checkPreviewOwner(resources,before,started) { mutable.value.preview?.id == node.id && mutable.value.preview?.path == node.path }
            fun updated(n:FsNode)=if(n.path==node.path) n.copy(favorite=selected) else n
            mutable.update { it.copy(preview=it.preview?.let(::updated),previewItems=it.previewItems.map(::updated)) }
            fileFavorites?.invalidateOriginFiles()
            fileFavorites?.load(refresh=true)
        }
    }
    internal var fileSelection by mutableStateOf<FileSelectionPresentation?>(null)
        private set
    private var fileSelectionVisible: () -> Boolean = { false }
    internal fun fileSelectionPageCurrent(value: FileSelectionPresentation): Boolean =
        fileSelection === value && fileSelectionVisible()
    internal fun presentFileSelectionPage(gallery: Boolean = false, visible: () -> Boolean) {
        fileSelectionVisible = visible
        val now = mutable.value
        if (!visible() || now.activeSession == null || (!gallery && now.directory.isEmpty()) || now.needsPassword) {
            retireFileSelectionPage(); return
        }
        if (fileSelection?.gallery != gallery || fileSelection?.sourceCurrent() != true) {
            fileSelection?.close()
            fileSelection = FileSelectionPresentation(this, viewModelScope, now, gallery = gallery)
        }
    }
    internal fun retireFileSelectionPage() { fileSelection?.close(); fileSelection = null }
    private var galleryRevision = 0L

    internal fun galleryDeleted(deleted: List<ClientFileSelectionItem>) {
        if (deleted.isEmpty()) return
        val ids = deleted.associate { it.path to it.observedId }
        galleryRevision++
        mutable.update { state ->
            val media = state.media.filterNot { ids[it.path.value] == it.id }
            val removed = state.media.size - media.size
            val album = state.album?.let {
                it.copy(count = (it.count - removed).coerceAtLeast(media.size),
                    cover = it.cover?.takeUnless { cover -> ids[cover.path.value] == cover.id })
            }
            state.copy(media = media, album = album, mediaLoading = false, mediaAppending = false,
                timelineRevision = state.timelineRevision + 1,
                refreshing = state.refreshing && visibleContent == ContentView.FILES,
                albums = state.albums.map { if (it.id == album?.id) album else it })
        }
    }

    internal suspend fun fileSelectionChangedContent(presentation: FileSelectionPresentation, deletedMedia: Boolean) {
        if (deletedMedia) {
            completionRefresh?.cancelAndJoin()
            if (mutable.value.activeSession != presentation.session) return
            immediateContentRefresh = true
        }
        filesChanged()
    }
    internal fun filesChanged() {
        clearThumbnailMemory()
        fileFavorites?.invalidateOriginFiles()
        refreshAfterTaskCompletion()
    }
    internal suspend fun executeFileSelection(presentation: FileSelectionPresentation, receipt: ClientFileSelectionSnapshot,
        action: String, destination: String, keepBoth: Boolean, operationCurrent: () -> Boolean): FileBatchResult {
        val resources = account()
        suspend fun owns(): Boolean = withContext(Dispatchers.Main.immediate) {
            val active = runtime.currentAccount()
            currentCoroutineContext().ensureActive()
            active === resources && resources.session == presentation.session && operationCurrent() && presentation.current()
        }
        if (!owns()) throw CancellationException("file_selection_changed")
        if (!presentation.selectionStillCurrent(receipt)) return FileBatchResult(receipt.items.map { FileBatchItem(it.path, "pending") })
        if (action == "download") {
            val gateway = activity ?: throw ClientException("foreground_activity_required")
            val permission = gateway.request(AndroidCapability.LEGACY_MEDIA_EXPORT)
            if (!owns() || activity !== gateway) throw CancellationException("file_selection_changed")
            if (!presentation.selectionStillCurrent(receipt)) return FileBatchResult(receipt.items.map { FileBatchItem(it.path, "pending") })
            if (!permission.granted) return FileBatchResult(receipt.items.map { FileBatchItem(it.path, "pending", "permission_denied") })
        }
        return com.hea.cli.mobile.app.AndroidFileBatch(resources, receipt, operationCurrent, ::owns)
            .execute(action, destination, keepBoth)
    }
    internal class FileDestinationWindow(val rows: List<ClientSpaceRoot>, val more: Boolean, val catalog: ClientSpaceCatalog? = null)
    internal suspend fun fileSelectionDestinations(presentation: FileSelectionPresentation, directory: String?, page: Int,
        presented: () -> Boolean): FileDestinationWindow {
        val resources = account()
        suspend fun checkOwner() {
            currentCoroutineContext().ensureActive()
            val active = runtime.currentAccount()
            currentCoroutineContext().ensureActive()
            if (active !== resources || resources.session != presentation.session || !presentation.current() || !presented())
                throw CancellationException("file_selection_changed")
        }
        checkOwner()
        val transport = resources.queryTransport()
        val api = ServerAccountApi { method, params, replay ->
            checkOwner()
            try { transport.call(method, params, replay).also { checkOwner() } }
            catch (error: CancellationException) { throw error }
            catch (error: Exception) { checkOwner(); throw error }
        }
        return if(directory == null) {
            val catalog = api.spaceCatalog()
            FileDestinationWindow(catalog.roots().filter { it.writable }, false, catalog)
        } else api.restoreDestinations(directory, page).let { FileDestinationWindow(it.first, it.second) }
    }
    internal var fileFavorites by mutableStateOf<FileFavoritesPresentation?>(null)
        private set
    fun beginFileFavorites(presented: State): Boolean {
        val current = mutable.value
        if(current.busy || current.needsPassword || current.activeSession == null || current.activeSession != presented.activeSession ||
            current.localFileSource != presented.localFileSource || current.fileNavigation?.identity != presented.fileNavigation?.identity) return false
        fileFavorites?.let { if(it.current()) return false else it.close() }
        fileFavorites = FileFavoritesPresentation(this, viewModelScope, current)
        return true
    }
    fun endFileFavorites() { fileFavorites?.close(); fileFavorites = null; favoritePreviewItems = emptyList() }
    internal suspend fun fileFavoritesApi(expected: com.hea.cli.common.session.AccountSession, local: Boolean,
                                         isPresented: () -> Boolean): ServerAccountApi {
        val resources = runtime.currentAccount()
        suspend fun checkOwner() {
            currentCoroutineContext().ensureActive()
            val active = runtime.currentAccount()
            currentCoroutineContext().ensureActive()
            val state = mutable.value
            if(!isPresented() || active !== resources || active?.session != expected || state.activeSession != expected ||
                state.localFileSource != local || state.needsPassword) throw CancellationException("favorites_changed")
        }
        checkOwner()
        if(local) throw ClientException("not_cached")
        val transport = requireNotNull(resources).queryTransport()
        return ServerAccountApi { method, params, replay ->
            checkOwner()
            transport.call(method, params, replay).also { checkOwner() }
        }
    }
    internal suspend fun restoreFavoriteOrigin(origin: State, isPresented: () -> Boolean): Boolean {
        val resources = runtime.currentAccount()
        currentCoroutineContext().ensureActive()
        if(resources?.session != origin.activeSession || !isPresented()) return false
        val restored = restoreFileOrigin(origin, isPresented)
        if(restored && origin.filesLoading) startInitialDirectory(requireNotNull(resources), origin.localFileSource,
            preserveWindow = origin.filePage > 0)
        return restored
    }
    internal fun openFavoriteFile(node: FsNode, siblings: List<FsNode>) {
        if(fileFavorites?.current() != true || mutable.value.busy || node.kind == FsNodeKind.DIRECTORY) return
        favoritePreviewItems = siblings
        preview(node, PreviewOrigin.FAVORITES)
    }
    private var favoritePreviewItems: List<FsNode> = emptyList()

    private var deviceOrigin: State? = null
    private var deviceNavigation: FileNavigation? = null
    private fun clearDeviceOrigin() { deviceOrigin = null; deviceNavigation = null }
    fun beginDevices(presented: State): Boolean {
        val current = mutable.value
        if(current.busy || current.needsPassword || current.activeSession == null || current.activeSession != presented.activeSession ||
            current.localFileSource != presented.localFileSource || current.fileNavigation?.identity != presented.fileNavigation?.identity ||
            current.directory != presented.directory) return false
        val origin = deviceOrigin
        if(origin == null || origin.activeSession != current.activeSession || origin.localFileSource != current.localFileSource ||
            deviceNavigation?.identity != current.fileNavigation?.identity) deviceOrigin = current.copy(previewImage = null, player = null)
        deviceNavigation = current.fileNavigation
        return true
    }
    suspend fun restoreDeviceOrigin(presented: State, isPresented: () -> Boolean): Boolean {
        val current = mutable.value
        if(current.activeSession != presented.activeSession || current.localFileSource != presented.localFileSource ||
            current.fileNavigation?.identity != presented.fileNavigation?.identity || current.directory != presented.directory) return false
        val origin = deviceOrigin ?: return isPresented()
        if(origin.activeSession != mutable.value.activeSession || origin.localFileSource != mutable.value.localFileSource) {
            clearDeviceOrigin(); return isPresented()
        }
        if(current.fileNavigation?.identity == origin.fileNavigation?.identity && current.directory == origin.directory) { clearDeviceOrigin(); return isPresented() }
        val resources = runtime.currentAccount()
        currentCoroutineContext().ensureActive()
        val beforeRestore = mutable.value
        if(resources?.session != current.activeSession || beforeRestore.activeSession != current.activeSession ||
            beforeRestore.localFileSource != current.localFileSource || beforeRestore.fileNavigation?.identity != current.fileNavigation?.identity ||
            beforeRestore.directory != current.directory || !isPresented()) return false
        val restored = restoreFileOrigin(origin) { deviceOrigin === origin && isPresented() }
        if(restored) {
            clearDeviceOrigin()
            if(origin.filesLoading) startInitialDirectory(requireNotNull(resources), mutable.value.localFileSource, preserveWindow = origin.filePage > 0)
        }
        return restored
    }
    fun root(root: ClientSpaceRoot, presented: State = mutable.value, fromDevices: Boolean = false): Boolean {
        val before = mutable.value
        if(before.activeSession != presented.activeSession || before.localFileSource != presented.localFileSource ||
            before.navigationCatalog !== presented.navigationCatalog || before.fileNavigation?.identity != presented.fileNavigation?.identity) return false
        if(before.busy || before.needsPassword) return false
        val session = before.activeSession ?: return false
        val target = before.rootTarget(root.path) ?: return false
        if(fromDevices && deviceOrigin?.fileNavigation?.identity == before.fileNavigation?.identity && deviceOrigin?.directory == before.directory)
            deviceOrigin = before.copy(previewImage = null, player = null)
        mutable.update { it.copy(root = target.authorizedRoot,
            previousApplication = ClientTrashScopes.rememberApplication(target, it.previousApplication),
            fileNavigation = FileNavigation(session, before.localFileSource, target)) }
        if(fromDevices) deviceNavigation = mutable.value.fileNavigation else clearDeviceOrigin()
        if(fromDevices) fileFavorites?.acceptExplicitDirectory(target.path)
        files(target.path)
        return true
    }
    fun backFiles() {
        val started = epoch
        val before = mutable.value
        val root = before.navigationRoot
        fun isCurrent() = started == epoch && mutable.value.fileNavigation?.identity == before.fileNavigation?.identity &&
            mutable.value.activeSession == before.activeSession && mutable.value.localFileSource == before.localFileSource
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            // Serialize repeated Back presses. Cancel only the directory read, never an
            // upload/rename/delete. Join before navigating so its results/finally cannot
            // overwrite the parent page. Do not change the account/image generation.
            fileBackMutex.withLock {
                if(!isCurrent()) return@withLock
                val current = operation
                if(current != null && current === directoryRead) current.cancelAndJoin() else current?.join()
                if(!isCurrent()) return@withLock
                val s = mutable.value
                if(s.documentsOnly) documents(false)
                else if(s.directory != root && s.fileBoundary != null) SpacePaths.parentFile(s.directory)?.takeIf { SpacePaths.withinDirectory(it, root) }?.let { files(it) }
            }
        }
    }
    fun sort(field: String, desc: Boolean, hidden: Boolean, foldersFirst: Boolean = mutable.value.foldersFirst) = run(readOnlyNavigation = true) {
        require(field in setOf("name", "modifiedAt", "size", "extension"))
        mutable.update { it.copy(sort = field, descending = desc, hidden = hidden, foldersFirst = foldersFirst,
            filePages = DirectoryPages(), filesLoading = false, fileAppending = false, fileReadIssue = null,
            refreshing = false, refreshFailed = false, stale = false) }
        readFiles(false)
    }
    fun documents(only: Boolean) = run(readOnlyNavigation = true) {
        mutable.update { it.copy(documentsOnly = only, filePages = DirectoryPages(), filesLoading = false,
            fileAppending = false, fileReadIssue = null, refreshing = false, refreshFailed = false, stale = false) }
        readFiles(false)
    }
    private var roleJob: Job? = null
    private var roleRequest: java.util.UUID? = null
    fun refreshTrashEntry() { refreshAccountRole(); startNavigationCatalog() }
    fun refreshAccountRole() {
        val before = mutable.value
        if(before.activeSession == null || before.needsPassword) return
        if(trashPresentationCurrent(before.trashPresentation)) { trash(); return }
        roleJob?.cancel()
        val token = java.util.UUID.randomUUID(); roleRequest = token
        mutable.update { it.copy(accountRole = null, roleSession = before.activeSession, roleLoading = true, roleFailed = false) }
        roleJob = viewModelScope.launch {
            fun current() = roleRequest == token && mutable.value.activeSession == before.activeSession && mutable.value.localFileSource == before.localFileSource
            try {
                val owner = account()
                if(owner.session != before.activeSession || !current()) return@launch
                if(before.localFileSource) throw ClientException("not_cached")
                val role = ServerAccountApi(owner.queryTransport(QueryReadPolicy.REFRESH)).currentRole()
                if(runtime.currentAccount() !== owner || !current()) return@launch
                mutable.update { it.copy(accountRole = role, roleLoading = false, roleFailed = false) }
            } catch(e: CancellationException) { throw e }
            catch(e: Exception) { if(current()) mutable.update { it.copy(accountRole = null, roleLoading = false, roleFailed = true) } }
            finally { if(current()) { roleJob = null; mutable.update { it.copy(roleLoading = false) } } }
        }
    }
    private var trashJob: Job? = null
    private var trashOperation: java.util.UUID? = null
    fun beginTrash(origin: State, followsNavigation: Boolean = true, isPresented: () -> Boolean): Boolean {
        val state = mutable.value
        if(state.busy || state.trashBusy || origin.activeSession == null || state.activeSession != origin.activeSession ||
            state.localFileSource != origin.localFileSource || state.needsPassword) return false
        if(followsNavigation && (state.directory != origin.directory || state.fileNavigation?.identity != origin.fileNavigation?.identity)) return false
        if(state.trashEntryScope(origin)?.entryVisible != true) return false
        endTrash()
        val presentation = TrashPresentation(origin.copy(trashPresentation = null, trashConfirmation = null,
            previewImage = null, player = null), followsNavigation, isPresented)
        mutable.update { it.copy(trashPresentation = presentation, trashRange = java.util.UUID.randomUUID(),
            trashScope = null, trashScopeFailed = false, trash = emptyList(), systemTrash = emptyList(),
            systemTrashSelected = false, trashPage = 0, trashMore = false, trashLoadFailed = false, restoredPath = null) }
        return true
    }
    fun trashPresentationCurrent(presentation: TrashPresentation?, requireVisible: Boolean = true): Boolean {
        val entry = presentation ?: return false
        val state = mutable.value; val origin = entry.origin
        return state.trashPresentation === entry && (!requireVisible || entry.isPresented()) &&
            state.activeSession == origin.activeSession && state.localFileSource == origin.localFileSource && !state.needsPassword &&
            (!entry.followsNavigation || state.directory == origin.directory && state.fileNavigation?.identity == origin.fileNavigation?.identity)
    }
    fun suspendTrash() {
        trashOperation = null; trashJob?.cancel(); trashJob = null
        mutable.update { it.copy(trashBusy = false, trashRange = java.util.UUID.randomUUID(), trashConfirmation = null,
            trashDeletion = null, trashDeletionRoot = null, systemTrashDeletion = null) }
    }
    fun endTrash() {
        trashOperation = null; trashJob?.cancel(); trashJob = null
        mutable.update { it.copy(trashPresentation = null, trashRange = null, trashScope = null, trashBusy = false,
            trashScopeFailed = false, trashLoadFailed = false, trashAppending = false, trash = emptyList(), systemTrash = emptyList(),
            trashConfirmation = null, trashDeletion = null, trashDeletionRoot = null, systemTrashDeletion = null, restoredPath = null) }
    }
    private class TrashRequest(val presentation: TrashPresentation, var range: java.util.UUID,
        val token: java.util.UUID, val resources: com.hea.cli.mobile.app.AndroidAccountResources)
    private fun trashRequestPresented(request: TrashRequest): Boolean = trashOperation == request.token &&
        mutable.value.trashRange == request.range && trashPresentationCurrent(request.presentation)
    private suspend fun checkTrashRequest(request: TrashRequest) {
        currentCoroutineContext().ensureActive()
        val active = runtime.currentAccount()
        currentCoroutineContext().ensureActive()
        if(!trashRequestPresented(request) || active !== request.resources ||
            request.resources.session != request.presentation.origin.activeSession) throw CancellationException("trash_changed")
    }
    private fun runTrash(presentation: TrashPresentation?, range: java.util.UUID?, more: Boolean = false,
                         block: suspend (TrashRequest, ServerAccountApi) -> Unit) {
        val entry = presentation ?: return
        val selectedRange = range ?: return
        if(!trashPresentationCurrent(entry) || mutable.value.trashRange != selectedRange || mutable.value.busy || mutable.value.trashBusy) return
        val token = java.util.UUID.randomUUID(); trashOperation = token
        mutable.update { it.copy(trashBusy = true, trashAppending = more, error = null) }
        trashJob = viewModelScope.launch {
            var request: TrashRequest? = null
            try {
                val resources = account()
                val owner = TrashRequest(entry, selectedRange, token, resources); request = owner
                checkTrashRequest(owner)
                val transport = resources.queryTransport(QueryReadPolicy.REFRESH)
                val api = ServerAccountApi { method, params, replay ->
                    checkTrashRequest(owner)
                    if(entry.origin.localFileSource) throw ClientException("not_cached")
                    try { transport.call(method, params, replay).also { checkTrashRequest(owner) } }
                    catch(e: CancellationException) { throw e }
                    catch(e: Exception) { checkTrashRequest(owner); throw e }
                }
                block(owner, api)
            } catch(e: CancellationException) { throw e }
            catch(e: Exception) {
                val owner = request
                if(owner != null) {
                    checkTrashRequest(owner)
                    if((e as? ClientException)?.code == "permission_denied") {
                        // Re-read authoritative role; denial alone does not establish MEMBER.
                        val refreshApi = ServerAccountApi { method, params, replay ->
                            checkTrashRequest(owner)
                            owner.resources.queryTransport(QueryReadPolicy.REFRESH).call(method, params, replay).also { checkTrashRequest(owner) }
                        }
                        try {
                            val projection = resolveTrashScope(owner, refreshApi, refresh = true)
                            if(!projection.systemVisible) readTrash(owner, refreshApi, more = false)
                        } catch(cancelled: CancellationException) { throw cancelled }
                        catch(_: Exception) { checkTrashRequest(owner) }
                    }
                    mutable.update { it.copy(error = (e as? ClientException)?.code ?: e.message ?: "operation_failed") }
                }
            } finally {
                if(trashOperation == token) {
                    trashOperation = null; trashJob = null
                    mutable.update { it.copy(trashBusy = false) }
                }
            }
        }
    }
    private suspend fun resolveTrashScope(request: TrashRequest, api: ServerAccountApi, refresh: Boolean): ClientTrashScope {
        if(!refresh) mutable.value.trashScope?.let { return it }
        val previous = mutable.value.trashScope
        val selectedSystem = mutable.value.systemTrashSelected
        checkTrashRequest(request)
        request.range = java.util.UUID.randomUUID()
        mutable.update { it.copy(trashRange = request.range, trashScope = null, trashScopeFailed = false, trashConfirmation = null,
            trash = emptyList(), systemTrash = emptyList(), trashPage = 0, trashMore = false,
            trashDeletion = null, trashDeletionRoot = null, systemTrashDeletion = null) }
        try {
            checkTrashRequest(request)
            val origin = request.presentation.origin
            val role = api.currentRole()
            checkTrashRequest(request)
            roleRequest = null; roleJob?.cancel(); roleJob = null
            mutable.update { it.copy(accountRole = role, roleSession = origin.activeSession, roleLoading = false, roleFailed = false) }
            val catalog = if(origin.localFileSource) request.resources.offlineSpaceCatalog() else request.resources.onlineSpaceCatalog()
            checkTrashRequest(request)
            navigationJob?.cancel(); navigationJob = null
            mutable.update { it.copy(navigationRequest = java.util.UUID.randomUUID(),
                navigationCatalog = NavigationCatalog(requireNotNull(origin.activeSession), origin.localFileSource, catalog),
                roots = catalog?.roots().orEmpty(), navigationLoading = false, navigationFailed = false) }
            val source = catalog?.let { SpacePaths.navigationPath(origin.directory,
                origin.fileBoundary?.authorizedRoot ?: origin.directory, it) }
                ?.takeIf { origin.fileBoundary == null || it.kind == origin.fileBoundary?.kind }
                ?: throw ClientException("location_unavailable")
            val projection = ClientTrashScopes.resolve(source, origin.previousApplication, requireNotNull(catalog), role)
                ?: throw ClientException("location_unavailable")
            if(!projection.entryVisible) { endTrash(); throw CancellationException("trash_unavailable") }
            mutable.update { it.copy(trashScope = projection, trashScopeFailed = false,
                systemTrashSelected = if(previous == null) projection.initiallySystem else selectedSystem && projection.systemVisible) }
            return projection
        } catch(e: CancellationException) {
            checkTrashRequest(request)
            mutable.update { it.copy(trashScopeFailed = true) }
            throw e
        }
        catch(e: Exception) { checkTrashRequest(request); mutable.update { it.copy(trashScopeFailed = true, accountRole = null, roleFailed = true, roleLoading = false) }; throw e }
    }
    fun selectTrash(system: Boolean, presentation: TrashPresentation? = mutable.value.trashPresentation,
                    range: java.util.UUID? = mutable.value.trashRange) {
        val s = mutable.value
        if(!trashPresentationCurrent(presentation) || range != s.trashRange || s.busy || s.trashBusy || s.systemTrashSelected == system ||
            s.trashScope == null || system && !s.trashScope.systemVisible || !system && s.trashScope.application == null) return
        mutable.update { it.copy(systemTrashSelected = system, trashRange = java.util.UUID.randomUUID(), trash = emptyList(), systemTrash = emptyList(),
            trashPage = 0, trashMore = false, trashLoadFailed = false, trashConfirmation = null, trashDeletion = null, systemTrashDeletion = null, restoredPath = null) }
        trash()
    }
    private suspend fun readTrash(request: TrashRequest, api: ServerAccountApi, more: Boolean) {
        val projection = resolveTrashScope(request, api, refresh = !more)
        checkTrashRequest(request)
        val s = mutable.value
        val page = if(more) s.trashPage + 1 else 1
        mutable.update { it.copy(trashLoadFailed = false, trashAppending = more) }
        try {
            if(s.systemTrashSelected) {
                val result = api.systemTrash(page)
                val entries = (if(more) s.systemTrash + result.first else result.first).distinctBy { it.id }
                mutable.update { it.copy(systemTrash = entries, trashPage = page,
                    trashMore = result.second && result.first.isNotEmpty() && (!more || entries.size > s.systemTrash.size)) }
            } else {
                val result = api.trash(requireNotNull(projection.application).spaceId, page)
                val entries = (if(more) s.trash + result.first else result.first).distinctBy { it.id }
                mutable.update { it.copy(trash = entries, trashPage = page,
                    trashMore = result.second && result.first.isNotEmpty() && (!more || entries.size > s.trash.size)) }
            }
        } catch(e: CancellationException) {
            checkTrashRequest(request)
            mutable.update { it.copy(trashLoadFailed = true) }
            throw e
        }
        catch(e: Exception) { checkTrashRequest(request); mutable.update { it.copy(trashLoadFailed = true) }; throw e }
    }
    fun trash(more: Boolean = false, presentation: TrashPresentation? = mutable.value.trashPresentation,
              range: java.util.UUID? = mutable.value.trashRange) = runTrash(presentation, range, more) { request, api -> readTrash(request, api, more) }

    fun restoreTrash(id: String, expectedSession: com.hea.cli.common.session.AccountSession? = mutable.value.activeSession,
                     presentation: TrashPresentation? = mutable.value.trashPresentation, range: java.util.UUID? = mutable.value.trashRange) {
        if(presentation?.origin?.activeSession != expectedSession) return
        runTrash(presentation, range) { request, api ->
            if(mutable.value.systemTrashSelected || mutable.value.trash.none { it.id == id && !it.systemTrash }) return@runTrash
            val path = api.restoreTrash(id)
            request.resources.localFiles.invalidate(FsInvalidation(setOf(AccessPath(path)), setOf(AccessPath(path.substringBeforeLast('/')))))
            checkTrashRequest(request)
            mutable.update { it.copy(restoredPath = path, trash = it.trash.filterNot { item -> item.id == id }) }
            filesRestored()
        }
    }
    fun restoreSystemTrash(entry: ClientSystemTrashEntry, expectedSession: com.hea.cli.common.session.AccountSession? = mutable.value.activeSession,
                           presentation: TrashPresentation? = mutable.value.trashPresentation, range: java.util.UUID? = mutable.value.trashRange) {
        if(presentation?.origin?.activeSession != expectedSession) return
        runTrash(presentation, range) { request, api ->
            if(!mutable.value.systemTrashSelected || mutable.value.systemTrash.none { it.id == entry.id }) return@runTrash
            val path = api.restoreSystemTrash(entry.id)
            path?.let { request.resources.localFiles.invalidate(FsInvalidation(setOf(AccessPath(it)), setOf(AccessPath(it.substringBeforeLast('/'))))) }
            checkTrashRequest(request)
            mutable.update { it.copy(systemTrash = it.systemTrash.filterNot { row -> row.id == entry.id }, restoredPath = path ?: entry.originalPath ?: entry.name) }
            filesRestored()
        }
    }
    fun dismissRestoredPath() { mutable.update { it.copy(restoredPath = null) } }
    fun prepareSystemTrashDeletion(entry: ClientSystemTrashEntry, presentation: TrashPresentation? = mutable.value.trashPresentation,
                                   range: java.util.UUID? = mutable.value.trashRange) {
        val s = mutable.value
        if(!trashPresentationCurrent(presentation) || range != s.trashRange || s.busy || s.trashBusy || !s.systemTrashSelected || s.systemTrash.none { it.id == entry.id }) return
        val confirmation = TrashConfirmation(requireNotNull(presentation), requireNotNull(range), systemEntry = entry)
        mutable.update { it.copy(trashConfirmation = confirmation, systemTrashDeletion = entry) }
    }
    fun prepareTrashDeletion(entry: ClientTrashEntry? = null, presentation: TrashPresentation? = mutable.value.trashPresentation,
                             range: java.util.UUID? = mutable.value.trashRange) = runTrash(presentation, range) { request, api ->
        val projection = mutable.value.trashScope ?: return@runTrash
        if(mutable.value.systemTrashSelected) return@runTrash
        val entries = if(entry == null) api.trashDeletionSnapshot(requireNotNull(projection.application).spaceId)
            else mutable.value.trash.filter { it.id == entry.id && !it.systemTrash }
        checkTrashRequest(request)
        if(entries.isNotEmpty()) mutable.update { it.copy(trashConfirmation = TrashConfirmation(request.presentation, request.range, entries.toList()),
            trashDeletion = entries.toList(), trashDeletionRoot = projection.application?.authorizedRoot) }
    }
    fun cancelTrashConfirmation(confirmation: TrashConfirmation) {
        if(mutable.value.trashConfirmation !== confirmation || mutable.value.trashBusy) return
        mutable.update { it.copy(trashConfirmation = null, trashDeletion = null, trashDeletionRoot = null, systemTrashDeletion = null) }
    }
    fun confirmTrashDeletion(confirmation: TrashConfirmation) {
        if(mutable.value.trashConfirmation !== confirmation) return
        runTrash(confirmation.presentation, confirmation.range) { request, api ->
            if(mutable.value.trashConfirmation !== confirmation) return@runTrash
            mutable.update { it.copy(trashConfirmation = null, trashDeletion = null, trashDeletionRoot = null, systemTrashDeletion = null) }
            var failure: Throwable? = null
            try {
                if(confirmation.systemEntry != null) api.deleteSystemTrash(confirmation.systemEntry.id)
                else for(entry in confirmation.entries) {
                    api.deleteTrash(entry)
                    mutable.update { it.copy(trash = it.trash.filterNot { row -> row.id == entry.id }) }
                }
            } catch(e: Throwable) { failure = e; throw e }
            finally {
                if(failure !is CancellationException) {
                    try { checkTrashRequest(request); readTrash(request, api, false) }
                    catch(e: Exception) { if(failure == null) throw e else failure.addSuppressed(e) }
                }
            }
        }
    }
    private suspend fun readFiles(more: Boolean): Boolean {
        initialDirectoryJob?.takeIf { it !== currentCoroutineContext()[Job] }?.cancelAndJoin()
        if(mutable.value.directory.isEmpty()) return false
        val readJob = currentCoroutineContext()[Job]
        directoryRead = readJob
        val s = mutable.value; val page = if(more) s.filePage + 1 else 1
        val started = epoch
        fun belongs() = started == epoch && mutable.value.activeSession == s.activeSession &&
            mutable.value.fileNavigation?.identity == s.fileNavigation?.identity && mutable.value.directory == s.directory && localSource(mutable.value) == localSource(s) &&
            mutable.value.sameFileQuery(s)
        var resources: com.hea.cli.mobile.app.AndroidAccountResources? = null
        suspend fun checkCurrent() {
            currentCoroutineContext().ensureActive()
            val active = runtime.currentAccount()
            currentCoroutineContext().ensureActive()
            if(!belongs() || active !== resources || active?.session != s.activeSession) throw CancellationException("directory_changed")
        }
        var pages = if(more) s.filePages else DirectoryPages()
        var issue: FileReadIssue? = FileReadIssue.FAILED
        mutable.update { it.copy(filesLoading = true, fileReadIssue = null, fileAppending = more) }
        try {
            val owner = account(); resources = owner; checkCurrent()
            if(s.documentsOnly) {
                if(s.recoveringFiles) {
                    issue = FileReadIssue.NO_SNAPSHOT
                    return false
                }
                if(s.localFileSource) throw ClientException("not_cached")
                val result = ServerAccountApi(owner.queryTransport()).documents(s.directory, page, options = s.fileListOptions(page))
                checkCurrent()
                pages = pages.replace(page, result.items, result.hasMore, complete = true)
                mutable.update { it.copy(filePages = pages, stale = false) }
                issue = null
            } else owner.fileSystem().directoryUpdates(AccessPath(s.directory), s.fileListOptions(page)).collect { update ->
                checkCurrent()
                if(!more && s.localFileSource && !update.refreshing && update.snapshot == null &&
                    update.error == FsError.OfflineNotCached) issue = FileReadIssue.NO_SNAPSHOT
                update.snapshot?.let { snapshot ->
                    val complete = !update.refreshing && update.error == null
                    pages = pages.replace(page, snapshot.value.entries, snapshot.value.hasMore, complete)
                    mutable.update { it.copy(filePages = pages, stale = snapshot.stale) }
                    if(complete) issue = null
                }
            }
            checkCurrent()
            return issue == null
        } catch(e: CancellationException) {
            throw e
        } catch(e: Exception) {
            checkCurrent()
            if(!more) throw e
            return false
        } finally {
            if(directoryRead === readJob) directoryRead = null
            if(readOwnerIsCurrent(resources, ::belongs)) mutable.update { it.copy(filesLoading = false, fileReadIssue = issue) }
        }
    }
    private fun State.withLibrary(result: ClientLibrary, more: Boolean) = copy(
        collection = if (more || collection == null) collection else result.collections.singleOrNull() ?: collection,
        collections = if (more || collection != null) collections else result.collections,
        collectionsSupported = result.supported, album = null, mediaFilter = 0, timelineFilterOnly = false,
        albums = if (more) (albums + result.items).distinctBy { it.id } else result.items,
        albumPage = result.page, albumMore = result.hasMore,
    )

    internal suspend fun collectionApi(expected: com.hea.cli.common.session.AccountSession?): ServerAccountApi {
        val owner = account()
        if (expected == null || owner.session != expected || mutable.value.activeSession != expected) throw CancellationException()
        val transport = owner.queryTransport(QueryReadPolicy.REFRESH)
        return ServerAccountApi { method, params, replay ->
            suspend fun guard() {
                currentCoroutineContext().ensureActive()
                if (runtime.currentAccount() !== owner || mutable.value.activeSession != expected) throw CancellationException()
            }
            guard()
            val result = transport.call(method, params, replay)
            guard()
            result
        }
    }

    fun albums(more: Boolean = false, collection: ClientCollection? = mutable.value.collection) = run(readOnlyNavigation = true) {
        if(more && !mutable.value.albumMore) return@run
        val started = epoch
        if(!more) mutable.update {
            if (it.collection?.id == collection?.id) it.copy(album = null, collection = collection)
            else it.copy(album = null, collection = collection, albums = emptyList(), albumPage = 0, albumMore = false)
        }
        val before = mutable.value
        fun belongs() = started == epoch && mutable.value.activeSession == before.activeSession &&
            localSource(mutable.value) == localSource(before) && mutable.value.album?.id == before.album?.id && mutable.value.collection?.id == before.collection?.id
        var resources: com.hea.cli.mobile.app.AndroidAccountResources? = null
        suspend fun checkCurrent() {
            currentCoroutineContext().ensureActive()
            val active = runtime.currentAccount()
            currentCoroutineContext().ensureActive()
            if(!belongs() || active !== resources || active?.session != before.activeSession) throw CancellationException("albums_changed")
        }
        mutable.update { it.copy(albumsLoading = true, albumsLoadFailed = false, albumsAppending = more) }
        try {
            val owner = account(); resources = owner; checkCurrent()
            val page = if(more) before.albumPage + 1 else 1
            val result = ServerAccountApi(owner.queryTransport()).library(page, before.collection?.id)
            checkCurrent()
            mutable.update { it.withLibrary(result, more) }
        } catch(e: CancellationException) { throw e }
        catch(e: Exception) {
            checkCurrent()
            mutable.update { it.copy(albumsLoadFailed = true) }
        } finally {
            if(readOwnerIsCurrent(resources, ::belongs)) mutable.update { it.copy(albumsLoading = false) }
        }
    }
    fun media(album: ClientAlbum? = null, more: Boolean = false) = run(readOnlyNavigation = true) {
        if(more && !mutable.value.mediaMore) return@run
        try { readMedia(album, more) }
        catch(e: CancellationException) { throw e }
        catch(e: Exception) { /* Paging footer retains rows and offers retry. */ }
    }
    internal fun cachedAlbumTimeline(snapshot: State, zone: String, allowOffline: Boolean = false): AlbumTimeline? {
        val session = snapshot.activeSession ?: return null
        if (snapshot.localFileSource && !allowOffline || snapshot.needsPassword ||
            snapshot.account?.scope != session.account.scope) return null
        return server.cachedTimeline(session, snapshot.album?.id, snapshot.mediaFilter, zone, snapshot.timelineRevision)
    }
    internal suspend fun openAlbumYears(snapshot: State, zone: String): AlbumYearSelection? {
        val session = snapshot.activeSession ?: return null
        if (snapshot.needsPassword || snapshot.account?.scope != session.account.scope) return null
        return server.openAlbumYears(session, snapshot.album?.id, snapshot.mediaFilter, zone,
            snapshot.timelineRevision, snapshot.canUseAlbumTimeline)
    }
    suspend fun albumTimeline(snapshot: State, zone: String): com.hea.cli.mobile.client.AlbumTimeline {
        val session = snapshot.activeSession ?: throw ClientException("unauthenticated")
        val result = server.timeline(session, snapshot.album?.id, snapshot.mediaFilter, zone, snapshot.timelineRevision)
        if (!mutable.value.sameTimeline(snapshot))
            throw CancellationException("timeline_changed")
        return result
    }
    internal fun fallbackMedia(snapshot: State, zone: String, error: Throwable): Boolean {
        val current = mutable.value
        if (!isTimelineMethodMissing(error) || !current.sameTimeline(snapshot) || zone != java.time.ZoneId.systemDefault().id)
            return false
        if (!snapshot.timelineFilterOnly) return true // Ordinary pages are already mounted.
        if (current.busy || !current.timelineFilterOnly) return false
        media(snapshot.album)
        return true
    }
    fun previewWindow(node: FsNode, window: List<FsNode>, wall: com.hea.cli.mobile.client.AlbumTimeline, ordinal: Int) {
        val before = mutable.value
        val position = wall.position(ordinal) ?: return
        if (window.getOrNull(position.local)?.id != node.id) return
        run(readOnlyNavigation = true) {
            val owner = previewResources(before)
            mutable.update { it.copy(previewOrigin = PreviewOrigin.MEDIA, previewItems = window, previewMore = false,
                previewWall = wall, wallPosition = position) }
            loadPreview(node, before, owner) { mutable.value.album?.id == before.album?.id && mutable.value.mediaFilter == before.mediaFilter }
        }
    }
    fun filterMedia(filter: Int) {
        val current = mutable.value
        val next = mutable.updateAndGet { it.withMediaFilter(filter) }
        if (current === next) return
        // Even at photo density a sparse category must start with its own summary and first window.
        galleryRevision++
        initialMediaJob?.cancel()
        if (!next.timelineFilterOnly) media(next.album)
    }
    suspend fun contentSearch(expectedSession: com.hea.cli.common.session.AccountSession? = null) = androidClientSearch(runtime, expectedSession)
    private var searchOrigin: State? = null
    fun rememberSearchOrigin() { searchOrigin = mutable.value.copy(previewImage = null, player = null) }
    fun discardSearchOrigin() { searchOrigin = null }
    private fun localSource(state: State) = state.cachedSession || state.offlineBrowsing ||
        state.activeSession?.mode == com.hea.cli.common.session.SessionMode.OFFLINE
    suspend fun restoreSearchOrigin(consume: Boolean = false, isPresented: () -> Boolean = { true }): Boolean {
        val old = searchOrigin ?: return false
        val restored = restoreFileOrigin(old) { searchOrigin === old && isPresented() }
        if(restored && consume) searchOrigin = null
        return restored
    }
    suspend fun restoreFileOrigin(old: State, isPresented: () -> Boolean = { true }): Boolean {
        val returning = mutable.value
        val started = epoch
        fun current() = old.activeSession != null &&
            old.activeSession == mutable.value.activeSession && localSource(old) == localSource(mutable.value) &&
            !mutable.value.needsPassword && started == epoch && mutable.value.root == returning.root &&
            mutable.value.fileNavigation?.identity == returning.fileNavigation?.identity && mutable.value.directory == returning.directory && mutable.value.album?.id == returning.album?.id &&
            mutable.value.preview?.id == returning.preview?.id && mutable.value.preview?.path == returning.preview?.path && isPresented()
        if(!current()) return false
        val resources = runtime.currentAccount()
        currentCoroutineContext().ensureActive()
        if(!current() || resources?.session != old.activeSession) return false
        val active = operation
        // Navigation must not cancel an in-progress rename, upload or other business action.
        if(active?.isActive == true && active !== navigationRead) return false
        active?.takeIf { it === navigationRead }?.cancelAndJoin()
        if(!current()) return false
        completionRefresh?.cancelAndJoin()
        if(!current()) return false
        val latest = runtime.currentAccount()
        currentCoroutineContext().ensureActive()
        if(!current() || latest !== resources || (operation?.isActive == true && operation !== active)) return false
        epoch++
        mutable.update { it.copy(root = old.root, directory = old.directory, fileNavigation = old.fileNavigation?.let { nav -> FileNavigation(nav.session, nav.local, nav.target) }, filePages = old.filePages,
            sort = old.sort, descending = old.descending, hidden = old.hidden, foldersFirst = old.foldersFirst, previousApplication = old.previousApplication,
            documentsOnly = old.documentsOnly, album = old.album, media = old.media, mediaPage = old.mediaPage,
            mediaMore = old.mediaMore, mediaFilter = old.mediaFilter, timelineFilterOnly = old.timelineFilterOnly, collection = old.collection, collections = old.collections, collectionsSupported = old.collectionsSupported, albums = old.albums, albumPage = old.albumPage,
            albumMore = old.albumMore, busy = false, filesLoading = false, mediaLoading = false,
            albumsLoading = false, refreshing = false, fileReadIssue = old.fileReadIssue, fileAppending = old.fileAppending, stale = old.stale,
            mediaLoadFailed = old.mediaLoadFailed, albumsLoadFailed = old.albumsLoadFailed, error = old.error) }
        return true
    }
    data class FileLocationReceipt(val node: FsNode, val session: com.hea.cli.common.session.AccountSession,
        val epoch: Long, val local: Boolean, val location: ClientFileLocation?)

    /** One completed read, reusable by a search presentation across ordinary preview navigation. */
    internal class LocationCatalogReceipt internal constructor(
        internal val resources: com.hea.cli.mobile.app.AndroidAccountResources,
        val session: com.hea.cli.common.session.AccountSession,
        val local: Boolean,
        val catalog: ClientSpaceCatalog?,
    )

    internal suspend fun locationCatalogIsCurrent(receipt: LocationCatalogReceipt): Boolean {
        val current = runtime.currentAccount()
        currentCoroutineContext().ensureActive()
        val state = mutable.value
        return current === receipt.resources && receipt.resources.session == receipt.session &&
            state.activeSession == receipt.session && !state.needsPassword &&
            receipt.local == (state.cachedSession || state.offlineBrowsing ||
                receipt.session.mode == com.hea.cli.common.session.SessionMode.OFFLINE)
    }

    internal suspend fun readLocationCatalog(expectedSession: com.hea.cli.common.session.AccountSession, isPresented: () -> Boolean = { true }): LocationCatalogReceipt {
        val resources = account()
        val state = mutable.value
        val receipt = LocationCatalogReceipt(resources, expectedSession,
            state.cachedSession || state.offlineBrowsing || expectedSession.mode == com.hea.cli.common.session.SessionMode.OFFLINE, null)
        if (!locationCatalogIsCurrent(receipt) || !isPresented()) throw CancellationException("session_changed")
        val catalog = if (receipt.local) resources.offlineSpaceCatalog() else resources.onlineSpaceCatalog()
        if (!locationCatalogIsCurrent(receipt) || !isPresented()) throw CancellationException("session_changed")
        return LocationCatalogReceipt(resources, expectedSession, receipt.local, catalog)
    }

    suspend fun directorySize(node: FsNode, refresh: Boolean, expectedSession: com.hea.cli.common.session.AccountSession): Long? {
        val owner = account()
        suspend fun checkOwner() {
            val state = mutable.value
            if (runtime.currentAccount() !== owner || state.activeSession != expectedSession || state.needsPassword || state.cachedSession || state.offlineBrowsing)
                throw CancellationException("session_changed")
        }
        checkOwner()
        return ServerAccountApi { method, params, replay ->
            checkOwner()
            owner.queryTransport(QueryReadPolicy.REFRESH).call(method, params, replay).also { checkOwner() }
        }.directorySize(node.path.value, refresh)
    }

    suspend fun fileLocation(node: FsNode, expectedSession: com.hea.cli.common.session.AccountSession): FileLocationReceipt {
        val started = epoch
        val receipt = readLocationCatalog(expectedSession) { started == epoch }
        if (started != epoch) throw CancellationException("session_changed")
        return FileLocationReceipt(node, expectedSession, started, receipt.local,
            receipt.catalog?.let { SpacePaths.containingLocation(node.path.value, it) })
    }

    suspend fun openContainingFolder(receipt: FileLocationReceipt, isPresented: () -> Boolean): Boolean {
        val current = runtime.currentAccount()
        currentCoroutineContext().ensureActive()
        val state = mutable.value
        if (!isPresented() || state.busy || receipt.epoch != epoch || state.needsPassword || state.activeSession != receipt.session ||
            current?.session != receipt.session || receipt.local != (state.cachedSession || state.offlineBrowsing ||
                receipt.session.mode == com.hea.cli.common.session.SessionMode.OFFLINE)) return false
        val location = receipt.location ?: return false
        if (state.preview != null) {
            if (state.preview.id != receipt.node.id || state.preview.path != receipt.node.path) return false
            closePreview()
        }
        clearDeviceOrigin()
        val target = ClientAuthorizedPath(location.kind, location.spaceName, location.directoryPath, location.authorizedRoot)
        mutable.update { it.copy(root = location.authorizedRoot, documentsOnly = false,
            previousApplication = ClientTrashScopes.rememberApplication(target, it.previousApplication),
            fileNavigation = FileNavigation(receipt.session, receipt.local, target)) }
        files(location.directoryPath)
        return true
    }
    internal suspend fun openSearchDirectory(node: FsNode, receipt: LocationCatalogReceipt, isPresented: () -> Boolean): Boolean =
        openReferencedDirectory(node, receipt, isPresented)
    internal suspend fun openReferencedDirectory(node: FsNode, receipt: LocationCatalogReceipt, isPresented: () -> Boolean): Boolean {
        if(node.kind != FsNodeKind.DIRECTORY) return false
        if(!locationCatalogIsCurrent(receipt) || !isPresented() || mutable.value.busy) return false
        val target = receipt.catalog?.let { SpacePaths.authorizedPath(node.path.value, it) } ?: return false
        clearDeviceOrigin()
        mutable.update { it.copy(root = target.authorizedRoot, documentsOnly = false,
            previousApplication = ClientTrashScopes.rememberApplication(target, it.previousApplication),
            fileNavigation = FileNavigation(receipt.session, receipt.local, target)) }
        files(target.path)
        return true
    }
    fun openSearchFile(node: FsNode, siblings: List<FsNode>) {
        if(node.kind == FsNodeKind.DIRECTORY) return // Directory navigation requires the catalog receipt.
        mutable.update { it.copy(searchResults = siblings) }
        preview(node, PreviewOrigin.SEARCH)
    }

    private suspend fun readMedia(album: ClientAlbum?, more: Boolean) {
        initialMediaJob?.takeIf { it !== currentCoroutineContext()[Job] }?.cancelAndJoin()
        val started = epoch
        if(!more && mutable.value.album?.id != album?.id) mutable.update {
            it.copy(album = album, media = emptyList(), mediaPage = 0, mediaMore = false, timelineFilterOnly = false)
        }
        val before = mutable.value
        val revision = galleryRevision
        fun belongs() = revision == galleryRevision && started == epoch && mutable.value.activeSession == before.activeSession &&
            localSource(mutable.value) == localSource(before) && mutable.value.album?.id == before.album?.id &&
            mutable.value.mediaFilter == before.mediaFilter
        var resources: com.hea.cli.mobile.app.AndroidAccountResources? = null
        suspend fun checkCurrent() {
            currentCoroutineContext().ensureActive()
            val active = runtime.currentAccount()
            currentCoroutineContext().ensureActive()
            if(!belongs() || active !== resources || active?.session != before.activeSession) throw CancellationException("media_changed")
        }
        mutable.update { it.copy(mediaLoading = true, mediaLoadFailed = false, mediaAppending = more) }
        try {
        val owner = account(); resources = owner; checkCurrent()
        val api = ServerAccountApi(owner.queryTransport())
        var page = if(more) before.mediaPage + 1 else 1
        val filter = before.mediaFilter
        var result: ClientNodes
        do {
            checkCurrent()
            val loaded = api.media(album?.id, page, filter == 3)
            checkCurrent()
            owner.localFiles.saveNodes(loaded.items, System.currentTimeMillis())
            checkCurrent()
            result = loaded.copy(items = loaded.items.filter(com.hea.cli.mobile.client.ClientMediaFilter.entries[filter]::matches))
            if(result.items.isNotEmpty() || !result.hasMore) break
            page++
        } while(true)
        checkCurrent()
        mutable.update {
            val nodes = if(more) (it.media + result.items).distinctBy { n -> n.id } else result.items
            val updatedAlbum = album?.copy(count = com.hea.cli.mobile.client.ClientAlbumPresentation.totalCount(album.count, nodes.size, filter == 0, result.hasMore))
            it.copy(album = updatedAlbum, albums = it.albums.map { a -> if(a.id == updatedAlbum?.id) updatedAlbum else a }, media = nodes, mediaPage = page, mediaMore = result.hasMore,
                timelineFilterOnly = false,
                timelineRevision = if (more || it.timelineFilterOnly) it.timelineRevision else it.timelineRevision + 1)
        }
        } catch(e: CancellationException) { throw e }
        catch(e: Exception) {
            checkCurrent()
            mutable.update { it.copy(mediaLoadFailed = true) }
            throw e
        } finally {
            if(readOwnerIsCurrent(resources, ::belongs)) mutable.update { it.copy(mediaLoading = false) }
        }
    }
    fun createAlbum(name: String) = run { val a = server.createAlbum(name); mutable.update { it.copy(albums = listOf(a) + it.albums) }; readMedia(a, false) }
    private fun invalidateGalleryViews(immediate: Boolean = true) {
        dirtyContent.add(ContentView.MEDIA)
        dirtyContent.add(ContentView.ALBUMS)
        if (immediate) immediateContentRefresh = true
        scheduleContentRefresh()
    }
    internal fun reanalyzeMedia(session: com.hea.cli.common.session.AccountSession, target: ReanalysisTarget,
                                type: String, recursive: Boolean, accepted: () -> Unit) = run {
        val owner = account()
        if (owner.session != session || mutable.value.activeSession != session || mutable.value.localFileSource) return@run
        val api = ServerAccountApi(owner.queryTransport())
        api.reanalyzeMedia(target.reference, target.albumId, type, recursive)
        if (runtime.currentAccount() === owner && mutable.value.activeSession == session) accepted()
    }

    private var imports: GalleryImportMonitor? = null
    private var importOwner: com.hea.cli.common.session.AccountSession? = null
    fun importFolder(node: FsNode, merged: Boolean, track: Boolean, show: Boolean, collectionId: String? = null,
                     includeFuture: Boolean = false, accepted: () -> Unit) = run {
        val owner = account()
        val api = ServerAccountApi(owner.queryTransport())
        val id = api.importFolder(node.path.value, merged, track, show, collectionId, includeFuture)
        if (mutable.value.activeSession != owner.session) return@run
        invalidateGalleryViews()
        accepted()
        if (importOwner != owner.session || imports == null) {
            imports?.close()
            importOwner = owner.session
            imports = GalleryImportMonitor(viewModelScope, api,
                { runtime.currentAccount() === owner && mutable.value.activeSession == owner.session },
                { failed ->
                    if (failed) mutable.update { it.copy(error = "operation_failed") }
                    invalidateGalleryViews()
                })
        }
        imports?.track(id)
    }
    fun setAlbumVisibility(album: ClientAlbum, show: Boolean) = setAlbumsVisibility(listOf(album), show)

    fun setAlbumsVisibility(albums: List<ClientAlbum>, show: Boolean, updated: (String) -> Unit = {}) = run {
        val owner = account()
        val api = ServerAccountApi(owner.queryTransport())
        try {
            for (album in albums.distinctBy { it.id }) {
                if (mutable.value.activeSession != owner.session) return@run
                if (album.showInAll != show) api.setAlbumVisibility(album.id, show)
                if (mutable.value.activeSession != owner.session) return@run
                mutable.update { state -> state.copy(
                    album = state.album?.let { if (it.id == album.id) it.copy(showInAll = show) else it },
                    albums = state.albums.map { if (it.id == album.id) it.copy(showInAll = show) else it }) }
                updated(album.id)
            }
        } finally {
            if (mutable.value.activeSession == owner.session) invalidateGalleryViews()
        }
    }
    fun renameAlbum(album: ClientAlbum, name: String) = run {
        val owner = account()
        ServerAccountApi(owner.queryTransport()).renameAlbum(album.id, name)
        if (mutable.value.activeSession != owner.session) return@run
        fun renamed(item: ClientAlbum) = if (item.id == album.id) item.copy(name = name.trim()) else item
        mutable.update { it.copy(album = it.album?.let(::renamed), albums = it.albums.map(::renamed)) }
    }
    fun removeAlbum(album: ClientAlbum) = run {
        val owner = account()
        ServerAccountApi(owner.queryTransport()).removeAlbum(album.id)
        if (mutable.value.activeSession != owner.session) return@run
        mutable.update { it.copy(albums = it.albums.filterNot { item -> item.id == album.id }) }
        if (mutable.value.album?.id == album.id) readMedia(null, false)
        invalidateGalleryViews()
    }
    fun dismissCreatedDirectory(id: String) {
        mutable.update { if(it.createdDirectory?.id == id) it.copy(createdDirectory = null) else it }
    }
    fun mkdir(name: String, completed: (String?) -> Unit = {}) {
        val before = mutable.value
        val session = before.activeSession ?: return
        val started = epoch
        fun current() = started == epoch && mutable.value.activeSession == session && mutable.value.directory == before.directory
        run {
            if(!current()) return@run
            val result = try { server.createDirectory(before.directory, name, expectedSession = session) }
            catch(e: CancellationException) { throw e }
            catch(e: Exception) { if(current()) completed(nameFailure(e)); return@run }
            if(!current()) return@run
            mutable.update { it.copy(createdDirectory = CreatedDirectoryNotice(java.util.UUID.randomUUID().toString(), session, before.directory, result)) }
            completed(null)
            // Only a complete read replaces the window; a confirmed write never becomes a read error.
            fun queryCurrent() = current() && mutable.value.sameFileQuery(before) &&
                mutable.value.fileNavigation?.identity == before.fileNavigation?.identity &&
                mutable.value.localFileSource == before.localFileSource
            initialDirectoryJob?.takeIf { it !== currentCoroutineContext()[Job] }?.cancelAndJoin()
            if(!queryCurrent()) return@run
            mutable.update { it.copy(filesLoading = true, fileReadIssue = null, fileAppending = false) }
            try {
                val resources = account()
                if(!queryCurrent() || resources.session != session) return@run
                val path = AccessPath(before.directory)
                val refreshed = refreshDirectoryPages(before.filePage) { page ->
                    if(!queryCurrent()) throw CancellationException("directory_changed")
                    var online: FsResult<FsDirectory> = FsResult.Failure(FsError.OnlineRequired)
                    resources.fileSystem().directoryUpdates(path, before.fileListOptions(page)).collect { update ->
                        if(!queryCurrent()) throw CancellationException("directory_changed")
                        val failure = update.error
                        if(failure != null) online = FsResult.Failure(failure)
                        else update.snapshot?.takeIf { !update.refreshing && it.source == FsSource.REMOTE && !it.stale }?.let {
                            online = FsResult.Success(it.value)
                        }
                    }
                    online
                }
                if(queryCurrent()) mutable.update { if(refreshed is FsResult.Success) it.copy(filePages = refreshed.value, stale = false, fileReadIssue = null)
                    else it.copy(fileReadIssue = FileReadIssue.FAILED) }
            } catch(e: CancellationException) { throw e }
            catch(_: Exception) { if(queryCurrent()) mutable.update { it.copy(fileReadIssue = FileReadIssue.FAILED) } }
            finally { if(queryCurrent()) mutable.update { it.copy(filesLoading = false) } }
        }
    }
    fun rename(node: FsNode, name: String, completed: (String?) -> Unit = {}) = run {
        val started = epoch
        try { server.rename(node.path.value, name) }
        catch(e: CancellationException) { throw e }
        catch(e: Exception) { if(started == epoch) completed(nameFailure(e)); return@run }
        if(started != epoch) return@run
        completed(null)
        refreshAfterPreviewMutation(node)
        readFiles(false)
    }
    private fun nameFailure(error: Exception): String {
        val code = (error as? ClientException)?.code ?: "operation_uncertain"
        return if(com.hea.cli.mobile.client.FileBatchOperations.isDefiniteFailure(code)) code else "operation_uncertain"
    }
    data class RemovalSelection(val node: FsNode, val session: com.hea.cli.common.session.AccountSession)
    fun removalSelection(node: FsNode): RemovalSelection? = mutable.value.activeSession?.let { RemovalSelection(node, it) }
    fun remove(node: FsNode) { removalSelection(node)?.let { remove(it, false) } }
    fun remove(selection: RemovalSelection, permanent: Boolean) = run {
        val resources = account()
        check(resources.session == selection.session) { "authentication_required" }
        val result = resources.fileSystem().delete(selection.node.path, permanent = permanent)
        if (runtime.currentAccount()?.session != selection.session) return@run
        clearThumbnailMemory()
        // Even an uncertain response can have removed bytes: never leave a playable stale preview.
        if (mutable.value.preview?.id == selection.node.id) {
            releasePreview()
            mutable.update { it.copy(preview = null, player = null, previewImage = null, previewDocument = null, previewHtml = null, previewItems = emptyList()) }
        }
        when (result) {
            is FsResult.Success -> { readFiles(false); dirtyContent.add(ContentView.MEDIA); dirtyContent.add(ContentView.ALBUMS) }
            is FsResult.Failure -> {
                try { readFiles(false) } catch (e: CancellationException) { throw e } catch (_: Exception) { }
                throw ClientException("file_removal_uncertain")
            }
        }
    }
    private suspend fun refreshAfterPreviewMutation(node: FsNode) {
        if(mutable.value.preview?.id != node.id) return
        releasePreview()
        mutable.update { it.copy(preview = null, player = null, previewImage = null, previewDocument = null, previewHtml = null, previewItems = emptyList()) }
        readMedia(mutable.value.album, false)
    }
    fun upload(fromPhotos: Boolean, album: ClientAlbum? = null) = run(operationName = "upload") {
        val owner = account()
        val gateway = activity ?: throw ClientException("foreground_activity_required")
        offerTransferNotifications()
        val directory = album?.let { server.albumDirectory(it.id) } ?: mutable.value.directory
        val uri = if(fromPhotos) gateway.pickMedia() else gateway.openDocument(arrayOf("*/*"))
        com.hea.cli.common.logging.Logger("mobile.ui", runtime.logs).info("ui.upload.selection", mapOf("selected" to (uri != null).toString()))
        if(uri != null) {
            if(account().session != owner.session) throw CancellationException("upload_owner_changed")
            if(com.hea.cli.mobile.storage.isOriginalMediaItem(uri)) requireOriginalMedia()
            if(account().session != owner.session) throw CancellationException("upload_owner_changed")
            owner.enqueueUpload(uri, RemotePath(directory), album?.id).valueOrThrow()
        }
    }
    fun downloadAlbum(album: ClientAlbum) = downloadAlbums(listOf(album))
    fun downloadAlbums(albums: List<ClientAlbum>, chooseFolder: Boolean = false, zip: Boolean = false) = run(operationName = "download_album") {
        val owner = account()
        if (!zip) {
            val gateway = activity ?: throw ClientException("foreground_activity_required")
            if (android.os.Build.VERSION.SDK_INT < 29 && !gateway.request(AndroidCapability.LEGACY_MEDIA_EXPORT).granted)
                throw ClientException("photo_album_access_denied")
            fun verify() {
                if (mutable.value.activeSession != owner.session || gateway !== activity)
                    throw CancellationException("download_owner_changed")
            }
            verify()
            val api = ServerAccountApi(owner.queryTransport(QueryReadPolicy.REFRESH))
            val key = java.util.UUID.randomUUID().toString()
            var skipped = false
            val payload = owner.downloads.prepareLibrary(key, albums.map { it.id to it.name }, page = { id, page ->
                verify()
                api.media(id,page,false).also { verify() }
            }, empty = { skipped = true }) ?: throw ClientException("album_import_empty")
            verify()
            val admitted = owner.taskCenter.enqueue(TaskRequest(owner.session.account.scope, payload, key,
                limits = TransferLimits(allowMeteredNetwork = true)), userInitiated = true).valueOrThrow()
            verify()
            trackReceipt(owner.session, admitted.ref)
            if (skipped) mutable.update { it.copy(error = "album_import_skipped") }
            // Notification permission must never gate the actual transfer.
            offerTransferNotifications()
            return@run
        }
        val selectDirectory = chooseFolder || android.os.Build.VERSION.SDK_INT < 29
        val tree = if (selectDirectory) activity?.chooseDownloadDirectory()?.toString() ?: return@run else null
        offerTransferNotifications()
        for (album in albums) {
            check(mutable.value.activeSession == owner.session) { "session_closed" }
            val payload = com.hea.cli.mobile.client.albumArchiveDownload(album.id, album.name).copy(outputTree = tree)
            val admitted = owner.taskCenter.enqueue(TaskRequest(owner.session.account.scope, payload, java.util.UUID.randomUUID().toString(),
                limits = TransferLimits(allowMeteredNetwork = true)), userInitiated = true).valueOrThrow()
            trackReceipt(owner.session, admitted.ref)
        }
    }
    fun download(node: FsNode) = run(operationName = "download") {
        val resources = account()
        offerTransferNotifications()
        activity?.request(AndroidCapability.LEGACY_MEDIA_EXPORT)
        if (resources.session != account().session) throw CancellationException("download_owner_changed")
        val source = if(node.kind == FsNodeKind.DIRECTORY) DownloadSource.Directory(RemotePath(node.path.value)) else DownloadSource.File(RemotePath(node.path.value))
        val admitted = resources.taskCenter.enqueue(TaskRequest(resources.session.account.scope,
            TaskPayload.Download(DownloadRequest(source, if(source is DownloadSource.Directory) ArchiveOptions() else null), node.id, node.revision), java.util.UUID.randomUUID().toString(),
            limits = TransferLimits(allowMeteredNetwork = true)), userInitiated = true).valueOrThrow()
        trackReceipt(resources.session, admitted.ref)
    }
    private fun trackReceipt(owner: com.hea.cli.common.session.AccountSession, ref: TaskRef) {
        mutable.update { state ->
            if (state.activeSession != owner) state else {
                val pending = state.downloadReceipts.takeIf { state.receiptOwner == owner }.orEmpty()
                state.copy(receiptOwner = owner, downloadReceipts = (pending - ref) + ref)
            }
        }
    }
    fun finishReceipt(ref: TaskRef) {
        mutable.update { it.copy(downloadReceipts = it.downloadReceipts - ref) }
    }
    suspend fun destinationLabel(record: TaskRecord): String? {
        val owner = runtime.currentAccount() ?: return null
        if (owner.session != mutable.value.activeSession || record.ref.scope != owner.session.account.scope ||
            record.state != TaskState.SUCCEEDED) return null
        val id = record.checkpoint?.transferId ?: return null
        return (owner.downloads.resultLabel(id) as? Outcome.Success)?.value
            ?.takeIf { owner.session == mutable.value.activeSession }
    }
    fun openTaskNotice(intent: android.content.Intent?) {
        if (intent?.action != AndroidTaskNotifications.OPEN_TASK) return
        val device = intent.getStringExtra("device")?.takeIf { it.isNotBlank() && it.length <= 256 } ?: return
        val user = intent.getStringExtra("user")?.takeIf { it.isNotBlank() && it.length <= 256 } ?: return
        val task = intent.getStringExtra("task")?.takeIf { it.isNotBlank() && it.length <= 256 } ?: return
        val ref = TaskRef(com.hea.cli.common.scope.AccountScope(com.hea.cli.common.scope.ServerIdentity(device), user), task)
        val ticket = intent.getStringExtra(AndroidTaskNotifications.EXTRA_WINDOW)
        if (!AndroidTaskNotifications.ownsNotice(ref, ticket)) return
        noticeRequestIdentity = java.util.UUID.randomUUID()
        savedState["noticeDevice"] = device; savedState["noticeUser"] = user; savedState["noticeTask"] = task
        savedState["noticeWindow"] = ticket
        mutable.update { it.copy(noticeRequest = ref, noticeNavigation = null, noticeTask = null,
            noticeTarget = "", noticeNeedsAccount = false) }
        resolveTaskNotice()
    }
    private fun resolveTaskNotice() {
        val device = savedState.get<String>("noticeDevice") ?: return
        val user = savedState.get<String>("noticeUser") ?: return
        val task = savedState.get<String>("noticeTask") ?: return
        val ticket = savedState.get<String>("noticeWindow")
        val ref = TaskRef(com.hea.cli.common.scope.AccountScope(com.hea.cli.common.scope.ServerIdentity(device), user), task)
        val request = noticeRequestIdentity
        val resolution = java.util.UUID.randomUUID().also { noticeResolution = it }
        fun current() = noticeRequestIdentity == request && noticeResolution == resolution && mutable.value.noticeRequest == ref
        mutable.update { it.copy(noticeRequest = ref) }
        viewModelScope.launch {
            if (!current()) return@launch
            if (!AndroidTaskNotifications.ownsNotice(ref, ticket)) { dismissTaskNotice(); return@launch }
            if (task == AndroidTaskNotifications.SYNC_SUMMARY) {
                val session = runtime.currentAccount()?.session
                if (!current()) return@launch
                if (session == null || session.account.scope != ref.scope ||
                    !AndroidTaskNotifications.canOpenSync(session, ticket) || mutable.value.needsPassword || mutable.value.localFileSource) {
                    dismissTaskNotice()
                    return@launch
                }
                // Restoration will resolve the same request after publishing this session.
                if (mutable.value.activeSession != session) return@launch
                dismissTaskNotice()
                mutable.update { it.copy(noticeNavigation = TaskNoticeNavigation(session, false, null, sync = true, ticket = ticket)) }
                return@launch
            }
            val server = (runtime.registry.servers() as? Outcome.Success)?.value?.firstOrNull { it.identity == ref.scope.server }
            val serverLabel = listOfNotNull(server?.displayName, server?.accessName).firstOrNull {
                it.isNotBlank() && it != ref.scope.server.deviceId
            }
            if(!current()) return@launch
            val userLabel = (runtime.registry.accounts(ref.scope.server) as? Outcome.Success)?.value?.firstOrNull { it.scope == ref.scope }?.user?.userName
            if(!current()) return@launch
            val resources = runtime.currentAccount()
            if(!current()) return@launch
            if (!AndroidTaskNotifications.ownsNotice(ref, ticket)) { dismissTaskNotice(); return@launch }
            mutable.update { it.copy(noticeTarget = listOfNotNull(serverLabel, userLabel).joinToString(" · ")) }
            if (resources == null || resources.session.account.scope != ref.scope || resources.session.mode != com.hea.cli.common.session.SessionMode.ONLINE) {
                mutable.update { it.copy(noticeNeedsAccount = true) }; return@launch
            }
            // Account restoration will resolve this same pending click after publishing its UI session.
            if(mutable.value.activeSession != resources.session) return@launch
            if(mutable.value.needsPassword || mutable.value.localFileSource) {
                mutable.update { it.copy(noticeNeedsAccount = true) }; return@launch
            }
            mutable.update { it.copy(noticeNeedsAccount = false) }
            fun ownerCurrent() = current() && mutable.value.activeSession == resources.session &&
                !mutable.value.needsPassword && !mutable.value.localFileSource
            try {
                val backup = ref.id == AndroidTaskNotifications.BACKUP_SUMMARY
                val aggregate = ref.id == AndroidTaskNotifications.TRANSFER_SUMMARY
                val record = if(backup || aggregate) null else resources.tasks.get(ref).valueOrThrow()
                val active = runtime.currentAccount()
                if(active !== resources || !ownerCurrent()) return@launch
                dismissTaskNotice()
                if (!AndroidTaskNotifications.ownsNotice(ref, ticket)) return@launch
                if (!backup && !aggregate && record == null) mutable.update { it.copy(error = "notice_task_missing") }
                else mutable.update { it.copy(noticeNavigation = TaskNoticeNavigation(resources.session, backup, record, ticket = ticket)) }
            } catch(e: CancellationException) { throw e }
            catch(_: Exception) {
                val active = runtime.currentAccount()
                if(active === resources && ownerCurrent()) { dismissTaskNotice(); mutable.update { it.copy(error = "notice_task_missing") } }
            }
        }
    }
    /** Check after the runtime read, then consume and let the caller change page without another suspension. */
    suspend fun consumeTaskNotice(event: TaskNoticeNavigation, isPresented: () -> Boolean): TaskNoticeNavigation? {
        if(mutable.value.noticeNavigation !== event || !isPresented()) return null
        val resources = runtime.currentAccount()
        currentCoroutineContext().ensureActive()
        if(mutable.value.noticeNavigation !== event || !isPresented()) return null
        val current = mutable.value
        if(resources?.session != event.session || current.activeSession != event.session ||
            (event.sync && (!current.legalReady || !current.consentAccepted ||
                !AndroidTaskNotifications.canOpenSync(event.session, event.ticket))) ||
            (!event.sync && !AndroidTaskNotifications.ownsNotice(TaskRef(event.session.account.scope,
                AndroidTaskNotifications.TRANSFER_SUMMARY), event.ticket)) ||
            event.session.mode != com.hea.cli.common.session.SessionMode.ONLINE || current.needsPassword || current.localFileSource) {
            mutable.update { if(it.noticeNavigation === event) it.copy(noticeNavigation = null) else it }
            return null
        }
        mutable.update { it.copy(noticeNavigation = null, noticeTask = event.record) }
        return event
    }
    fun dismissTaskNotice() {
        noticeRequestIdentity = java.util.UUID.randomUUID(); noticeResolution = java.util.UUID.randomUUID()
        savedState.remove<String>("noticeDevice"); savedState.remove<String>("noticeUser"); savedState.remove<String>("noticeTask")
        savedState.remove<String>("noticeWindow")
        mutable.update { it.copy(noticeRequest = null, noticeNavigation = null, noticeNeedsAccount = false, noticeTarget = "") }
    }
    fun taskResult(record: TaskRecord, share: Boolean = false) = run {
        val owner=account()
        if(record.ref.scope != owner.session.account.scope || record.state != TaskState.SUCCEEDED) return@run
        if ((record.request.payload as? TaskPayload.Download)?.albumItems != null) {
            if (!share) showTaskDetail(record)
            return@run
        }
        val id=record.checkpoint?.transferId
        val intent=if(id!=null) owner.downloads.resultIntent(id,share) else null
        if(mutable.value.activeSession != owner.session) return@run
        if(intent is Outcome.Success) activity?.share(intent.value)
        else mutable.update {it.copy(error="download_result_unavailable")}
    }
    fun showTaskDetail(record: TaskRecord) { mutable.update { it.copy(noticeTask = record) } }
    fun closeNoticeDetail() { mutable.update { it.copy(noticeTask = null) } }
    fun openNoticeAccount(signIn: () -> Unit) {
        val ref = mutable.value.noticeRequest ?: return
        val request = noticeRequestIdentity
        viewModelScope.launch {
            val record = (runtime.registry.accounts(ref.scope.server) as? Outcome.Success)?.value?.firstOrNull { it.scope == ref.scope }
            if(noticeRequestIdentity != request || mutable.value.noticeRequest != ref) return@launch
            if(record == null) { dismissTaskNotice(); mutable.update { it.copy(error = "notice_task_missing") } }
            else selectSavedAccount(record, signIn)
        }
    }
    fun backupTasks(command: String) = run(operationName = "backup_control", diagnosticFields = mapOf("action" to command)) {
        if(command in setOf("resume","retry")) requireOriginalMedia()
        runtime.controlBackup(account().session.account.scope, command).valueOrThrow()
    }
    fun refreshTaskRecords() = run {
        val owner=account()
        val rows=owner.tasks.presentationChanges().first()
        if(mutable.value.activeSession==owner.session) mutable.update {it.copy(tasks=rows)}
    }
    fun removeTaskHistory(presented: State, kind: String, filter: String, confirmed: Set<TaskRef>) = run(operationName = "task_history_remove") {
        val owner = account()
        if (owner.session != presented.activeSession) return@run
        val refs = mutable.value.removableHistory(owner.session, kind, filter, confirmed)
        if (refs.isNotEmpty()) owner.tasks.removeTaskHistory(refs).valueOrThrow()
    }
    fun controlSelectedTasks(rows: List<TaskRecord>, action: String) = run(operationName = "task_bulk_control") {
        val owner = account()
        var failure: Outcome.Failure? = null
        for (row in rows.distinctBy { it.ref }) {
            if (mutable.value.activeSession != owner.session) throw CancellationException("session_closed")
            if (row.ref.scope != owner.session.account.scope) continue
            val record = owner.tasks.get(row.ref).valueOrThrow() ?: continue
            if (action !in com.hea.cli.mobile.client.ClientTaskPresentation.actions(record.state.name)) continue
            if (action in setOf("resume", "retry") && (record.request.payload is TaskPayload.Backup || record.failureCode == "original_media_permission_required")) requireOriginalMedia()
            val result = when (action) {
                "pause" -> owner.taskCenter.pause(row.ref)
                "resume" -> owner.taskCenter.resume(row.ref)
                "retry" -> owner.taskCenter.retry(row.ref)
                "cancel" -> owner.taskCenter.cancel(row.ref)
                else -> error("invalid_action")
            }
            if (result is Outcome.Failure && result.reason != ProtocolFailure.Conflict) failure = result
        }
        failure?.valueOrThrow()
        Unit
    }
    fun task(record: TaskRecord, action: String) = run(operationName = "task_control", diagnosticFields = mapOf("taskId" to record.ref.id, "action" to action)) {
        if(action in setOf("resume","retry") && (record.request.payload is TaskPayload.Backup || record.failureCode == "original_media_permission_required")) requireOriginalMedia()
        val center = account().taskCenter
        when(action) { "pause" -> center.pause(record.ref); "resume" -> center.resume(record.ref); "retry" -> center.retry(record.ref); else -> center.cancel(record.ref) }.valueOrThrow()
    }
    var loadingBackupSettings = false
        private set
    fun backupSettings() = run(operationName = "backup_settings") {
        loadingBackupSettings = true
        try {
            runtime.triggerBackup(BackupTrigger.APP_FOREGROUND)
            mutable.update { it.copy(backupReady = false) }
            val r = runtime.initializeBackupRoot().valueOrThrow()
            applyBackupRoot(r)
        } finally { loadingBackupSettings = false }
    }
    private suspend fun applyBackupRoot(r: BackupRootInitialization) {
        val owner = account()
        val policy = owner.backupPolicies.list().valueOrThrow().firstOrNull { it.id == r.profile.policyId }
        val wifiOnly = owner.backupPolicies.photoNetwork.load().valueOrThrow() != NetworkRequirement.ANY
        if (owner.session != mutable.value.activeSession) return
        mutable.update { it.copy(backupRoot = r.root?.value, suggestedRoot = r.suggestedRoot.value,
            backupProfile = r.profile, backupTags = r.tags, backupTagRequired = r.selectionRequired,
            policy = policy, backupWifiOnly = wifiOnly, backupReady = true) }
    }
    fun backupTags() = run { val tags = runtime.availableBackupTags().valueOrThrow(); mutable.update { it.copy(backupTags = tags) } }
    fun selectBackupTag(tag: String) = run(operationName = "backup_profile") {
        mutable.update { it.copy(backupReady = false) }
        applyBackupRoot(runtime.selectBackupTag(tag).valueOrThrow())
    }
    fun photoSources() = run(operationName = "backup_sources") {
        val resources = account()
        activity?.let { runtime.attachActivity(it).valueOrThrow() }
        val permission = resources.localMedia.requestAccess()
        com.hea.cli.common.logging.Logger("mobile.ui", runtime.logs).info("ui.backup.permission", mapOf("access" to permission.name))
        if(permission == MediaAccessState.DENIED) throw ClientException("photo_permission_required")
        val albums = resources.localMedia.listAlbums()
        com.hea.cli.common.logging.Logger("mobile.ui", runtime.logs).info("ui.backup.sources_loaded", mapOf("count" to albums.size.toString()))
        mutable.update { it.copy(localAlbums = albums, limited = permission == MediaAccessState.SELECTED) }
    }
    fun saveBackupWifiOnly(wifiOnly: Boolean) = run(operationName = "backup_network") {
        val owner = account()
        if (owner.session != mutable.value.activeSession) return@run
        ++overviewRevision
        runtime.savePhotoBackupNetwork(owner, wifiOnly).valueOrThrow()
        val saved = owner.backupPolicies.photoNetwork.load().valueOrThrow()
        mutable.update { state ->
            if (state.activeSession != owner.session) state
            else state.copy(backupWifiOnly = saved != NetworkRequirement.ANY,
                policy = state.policy?.let { it.copy(conditions = it.conditions.copy(network = saved)) })
        }
    }
    fun saveBackup(path: String, settings: PhotoBackupSettings, onSaved: () -> Unit = {}) = run(operationName = "backup_save") { if(settings.automatic) offerTransferNotifications(); persistBackup(path, settings); onSaved() }
    fun saveAndBackup(path: String, settings: PhotoBackupSettings, onSaved: () -> Unit = {}) = run(operationName = "backup_save_start") {
        offerTransferNotifications()
        requireOriginalMedia()
        persistBackup(path, settings)
        onSaved()
        runtime.triggerBackup(BackupTrigger.MANUAL).valueOrThrow()
    }
    private suspend fun persistBackup(path: String, settings: PhotoBackupSettings) {
        val resources = account()
        if(settings.albums.isEmpty()) throw ClientException("photo_source_required")
        if(mutable.value.backupTagRequired) throw ClientException("backup_tag_required")
        val profile = resources.backupRoots.profile().valueOrThrow()
        val root = runtime.confirmBackupRoot(BackupRoot(path)).valueOrThrow()
        val policy = settings.policy(resources.session.account.scope, resources.backupRootPath(root), profile)
        if(policy.enabled) requireOriginalMedia()
        runtime.saveBackupPolicy(policy).valueOrThrow()
        mutable.update { it.copy(backupRoot = root.value, policy = policy) }
    }
    private suspend fun requireOriginalMedia() {
        val granted = activity?.request(AndroidCapability.ORIGINAL_MEDIA)?.granted == true
        com.hea.cli.common.logging.Logger("mobile.ui", runtime.logs).info("ui.backup.original_permission", mapOf("granted" to granted.toString()))
        if(!granted) throw ClientException("original_media_permission_required")
    }
    fun backupNow() = run(operationName = "backup_start") { offerTransferNotifications(); requireOriginalMedia(); runtime.triggerBackup(BackupTrigger.MANUAL).valueOrThrow() }
    internal fun cachedThumbnail(node: FsNode, tiny: Boolean = false, session: AccountSession? = mutable.value.activeSession): Bitmap? =
        session?.let { runtime.cachedThumbnail(it, node, tiny) }

    internal fun cachedYearEdge(session: AccountSession, wall: AlbumTimeline, first: Int, count: Int): com.hea.cli.mobile.media.YearTilePreview? {
        val state = mutable.value
        if (state.activeSession != session || cachedAlbumTimeline(state, java.time.ZoneId.systemDefault().id) !== wall) return null
        return runtime.cachedYearEdge(session, wall, first, count) {
            val active = mutable.value
            active.sameTimeline(state) && cachedAlbumTimeline(active, java.time.ZoneId.systemDefault().id) === wall
        }
    }

    internal suspend fun localPhotoRow(
        session: AccountSession, nodes: List<FsNode?>, visible: IntRange = nodes.indices,
    ): List<Bitmap?> {
        val owner = runtime.currentAccount()?.takeIf { it.session == session } ?: throw CancellationException("session_changed")
        val tiles = owner.thumbnailCache.localTiles(nodes, visible)
        if (runtime.currentAccount() !== owner || mutable.value.activeSession != session) throw CancellationException("session_changed")
        return tiles
    }

    internal suspend fun visiblePhotoSources(
        session: AccountSession, nodes: List<FsNode>, priorities: List<Int>, runSize: Int?, deliver: (Int, Bitmap) -> Unit,
    ) {
        val owner = runtime.currentAccount()?.takeIf { it.session == session } ?: throw CancellationException("session_changed")
        if (mutable.value.localFileSource) return
        owner.thumbnailCache.visibleSources(nodes, priorities, runSize) { start, ready ->
            if (runtime.currentAccount() !== owner || mutable.value.activeSession != session) throw CancellationException("session_changed")
            ready.forEachIndexed { i, tile -> if (tile != null) deliver(start + i, tile) }
        }
    }

    internal suspend fun prepareYear(session: AccountSession, wall: AlbumTimeline, anchor: Int, columns: Int,
                                     rowPixels: Int, headerPixels: Int, height: Int, anchorTop: Int?) {
        val owner = runtime.currentAccount()?.takeIf { it.session == session } ?: throw CancellationException("session_changed")
        // Keep key generation, memory lookups and window preparation off the UI thread.
        withContext(Dispatchers.Default) {
            owner.thumbnailCache.prepareYear(wall, anchor, columns, rowPixels, headerPixels, height, anchorTop)
        }
        if (runtime.currentAccount() !== owner || mutable.value.activeSession != session) throw CancellationException("session_changed")
    }

    internal suspend fun warmPhotoRows(session: AccountSession, wall: AlbumTimeline, first: Int, last: Int, columns: Int) {
        val owner = runtime.currentAccount()?.takeIf { it.session == session } ?: return
        if (cachedAlbumTimeline(mutable.value, java.time.ZoneId.systemDefault().id) === wall)
            owner.thumbnailCache.warmNeighbors(wall, first, last, columns)
    }

    internal suspend fun thumbnail(node: FsNode, session: AccountSession? = mutable.value.activeSession,
                                    tiny: Boolean = false, rank: Int = Int.MAX_VALUE, checkedLocal: Boolean = false): ThumbnailResult {
        val resources = runtime.currentAccount()?.takeIf { it.session == session } ?: return ThumbnailResult.Failed
        return thumbnail(resources, node, tiny, rank, checkedLocal)
    }

    private suspend fun thumbnail(resources: com.hea.cli.mobile.app.AndroidAccountResources, node: FsNode,
                                  tiny: Boolean = false, rank: Int = Int.MAX_VALUE, checkedLocal: Boolean = false): ThumbnailResult {
        if (runtime.currentAccount() !== resources) return ThumbnailResult.Failed
        val result = resources.thumbnailCache.image(node, mutable.value.localFileSource, tiny, rank, checkedLocal)
        if (runtime.currentAccount() !== resources) return ThumbnailResult.Failed
        return result.bitmap?.let(ThumbnailResult::Ready)
            ?: if (result.unavailable) ThumbnailResult.Unavailable else ThumbnailResult.Failed
    }
    fun handOff(node: FsNode, open: Boolean, origin: PreviewOrigin = PreviewOrigin.FILES) {
        if (node.kind == FsNodeKind.DIRECTORY) return
        val expected = mutable.value
        val favorites = fileFavorites.takeIf { origin == PreviewOrigin.FAVORITES }
        run(readOnlyNavigation = true, operationName = "file_handoff") {
            val owner = previewResources(expected)
            val started = epoch
            val host = activity ?: throw ClientException("foreground_activity_required")
            suspend fun check() = checkPreviewOwner(owner, expected, started) {
                val now = mutable.value
                activity === host && foreground.value && expected.fileNavigation?.identity == now.fileNavigation?.identity &&
                    (origin != PreviewOrigin.FAVORITES || (favorites != null && favorites === fileFavorites && favorites.current())) &&
                    (origin != PreviewOrigin.SEARCH || now.searchResults.any { it.path == node.path && it.id == node.id })
            }
            check()
            val fs = owner.fileSystem()
            val policy = if (expected.localFileSource) ReadPolicy.LOCAL_ONLY else ReadPolicy.LOCAL_THEN_ONLINE
            val lease = (fs.previewOriginal(node.path, PreviewFiles.version(node), policy) as? FsResult.Success)?.value
                ?: throw ClientException("preview_unavailable")
            try {
                check()
                val intent = owner.exports.share(lease.ref, node.name, handOffMime(node), open).valueOrThrow()
                check()
                host.share(intent)
            } finally { withContext(NonCancellable) { fs.releaseResource(lease) } }
        }
    }
    private fun handOffMime(node: FsNode) = com.hea.cli.mobile.client.ExternalDocument.contentType(node.name, node.mimeType,
        android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(node.name.substringAfterLast('.', "").lowercase()))

    fun preview(node: FsNode, origin: PreviewOrigin = PreviewOrigin.MEDIA) {
        if (com.hea.cli.mobile.client.ExternalDocument.isWebFile(node.name, node.mimeType)) {
            handOff(node, open = true, origin = origin)
            return
        }
        val expected = mutable.value
        val favoriteOwner = fileFavorites.takeIf { origin == PreviewOrigin.FAVORITES }
        run(readOnlyNavigation = true) {
            val resources = previewResources(expected)
            if(origin == PreviewOrigin.FAVORITES && (favoriteOwner == null || fileFavorites !== favoriteOwner || !favoriteOwner.current())) return@run
            val collection = when(origin) { PreviewOrigin.MEDIA -> expected.media.inPhotoOrder(); PreviewOrigin.FILES -> expected.files; PreviewOrigin.SEARCH -> expected.searchResults; PreviewOrigin.FAVORITES -> favoritePreviewItems }
            mutable.update { it.copy(previewOrigin = origin, previewItems = collection.filter(::visual), previewWall = null, wallPosition = null,
                previewMore = when(origin) { PreviewOrigin.MEDIA -> expected.mediaMore; PreviewOrigin.FILES -> expected.fileMore; PreviewOrigin.SEARCH, PreviewOrigin.FAVORITES -> false }) }
            loadPreview(node, expected, resources) { favoriteOwner == null || fileFavorites === favoriteOwner && favoriteOwner.current() }
        }
    }
    private fun visual(node: FsNode) = node.mimeType?.let { it.startsWith("image/") || it.startsWith("video/") } == true
    fun movePreview(delta: Int) = run(readOnlyNavigation = true) {
        require(delta == -1 || delta == 1)
        val current = mutable.value.preview ?: return@run
        val snapshot = mutable.value
        val wall = snapshot.previewWall
        val position = snapshot.wallPosition
        if (wall != null && position != null) {
            val next = position.adjacent(delta) ?: return@run
            val window = if (position.page == next.page) snapshot.previewItems else wall.window(next.page)
            val target = window.getOrNull(next.local) ?: throw ClientException("timeline_changed")
            currentCoroutineContext().ensureActive()
            if (mutable.value.previewWall !== wall || mutable.value.wallPosition !== position ||
                mutable.value.activeSession != snapshot.activeSession || mutable.value.preview?.id != current.id) return@run
            mutable.update { it.copy(previewItems = window, wallPosition = next) }
            loadPreview(target)
            return@run
        }
        var index = mutable.value.previewItems.indexOfFirst { it.id == current.id }
        if(index < 0) return@run
        while(delta > 0 && index + 1 >= mutable.value.previewItems.size && mutable.value.previewMore) {
            when(mutable.value.previewOrigin) {
                PreviewOrigin.MEDIA -> readMedia(mutable.value.album, true)
                PreviewOrigin.FILES -> if(!readFiles(true)) return@run
                PreviewOrigin.SEARCH, PreviewOrigin.FAVORITES -> break
            }
            mutable.update { it.copy(previewItems = (if(it.previewOrigin == PreviewOrigin.MEDIA) it.media.inPhotoOrder() else it.files).filter(::visual),
                previewMore = if(it.previewOrigin == PreviewOrigin.MEDIA) it.mediaMore else it.fileMore) }
            index = mutable.value.previewItems.indexOfFirst { it.id == current.id }
        }
        mutable.value.previewItems.getOrNull(index + delta)?.let { loadPreview(it) }
    }
    fun favoritePreview() = run {
        val before = mutable.value
        val node = before.preview ?: return@run
        server.favorite(node.path.value, !node.favorite)
        val changed = node.copy(favorite = !node.favorite)
        mutable.update {
            if (it.activeSession != before.activeSession || it.preview?.path != node.path || it.preview.id != node.id) it
            else it.copy(preview = changed, previewItems = it.previewItems.map { n -> if(n.id == node.id) changed else n },
                timelineRevision = it.timelineRevision + 1,
                media = it.media.map { n -> if(n.id == node.id) changed else n }.filter { n -> it.mediaFilter != 3 || n.favorite })
        }
    }
    fun exportPreview(saveToPhotos: Boolean, open: Boolean = false, saveAs: Boolean = false) {
        val expected = mutable.value
        val node = expected.preview ?: return
        run(readOnlyNavigation = true, operationName = "file_handoff") {
            val started = epoch
            val resources = previewResources(expected)
            suspend fun check() = checkPreviewOwner(resources, expected, started) {
                mutable.value.preview?.id == node.id && mutable.value.preview?.path == node.path
            }
            val gateway = activity ?: throw ClientException("foreground_activity_required")
            if(saveToPhotos) gateway.request(AndroidCapability.LEGACY_MEDIA_EXPORT)
            val mime = handOffMime(node)
            val destination = if (saveAs) gateway.createDocument(node.name, mime) ?: return@run else null
            check()
            val fs = resources.fileSystem()
            val policy = if (expected.localFileSource) ReadPolicy.LOCAL_ONLY else ReadPolicy.LOCAL_THEN_ONLINE
            val lease = (fs.previewOriginal(node.path, PreviewFiles.version(node), policy) as? FsResult.Success)?.value ?: throw ClientException("preview_unavailable")
            try {
                check()
                if (destination != null) resources.exports.toDocument(lease.ref, destination).valueOrThrow()
                else if(saveToPhotos) resources.exports.media(lease.ref, node.name, node.mimeType ?: "image/jpeg").valueOrThrow()
                else {
                    val share = resources.exports.share(lease.ref, node.name, mime, open = open).valueOrThrow()
                    check(); gateway.share(share)
                }
                check()
                mutable.update { it.copy(previewOffline = lease.offlineAvailable) }
            } finally { withContext(NonCancellable) { fs.releaseResource(lease) } }
        }
    }
    fun originalPreview() {
        val expected = mutable.value
        val node = expected.preview ?: return
        run(readOnlyNavigation = true) {
            val started = epoch
            val resources = previewResources(expected)
            suspend fun check() = checkPreviewOwner(resources, expected, started) {
                mutable.value.preview?.id == node.id && mutable.value.preview?.path == node.path
            }
            val image = decoder.decodeWithMetadata(resources, node, false) ?: throw ClientException("preview_unavailable")
            check()
            mutable.value.player?.close()
            check()
            mutable.update { it.copy(player = null, previewImage = image.bitmap, previewOriginal = true, previewOffline = image.offlineAvailable) }
        }
    }
    private suspend fun previewResources(expected: State): com.hea.cli.mobile.app.AndroidAccountResources {
        val resources = account()
        checkPreviewOwner(resources, expected, epoch)
        return resources
    }
    private suspend fun checkPreviewOwner(resources: com.hea.cli.mobile.app.AndroidAccountResources,
                                          expected: State, started: Long, isPresented: () -> Boolean = { true }) {
        currentCoroutineContext().ensureActive()
        val active = runtime.currentAccount()
        currentCoroutineContext().ensureActive()
        val now = mutable.value
        if(started != epoch || active !== resources || resources.session != expected.activeSession ||
            now.activeSession != expected.activeSession || now.localFileSource != expected.localFileSource || now.needsPassword || !isPresented())
            throw CancellationException("preview_changed")
    }
    private suspend fun loadPreview(node: FsNode, expected: State = mutable.value,
        fixedResources: com.hea.cli.mobile.app.AndroidAccountResources? = null, overwrite: Boolean = false,
        isPresented: () -> Boolean = { true }) {
        val started = epoch
        val resources = fixedResources ?: previewResources(expected)
        suspend fun check() = checkPreviewOwner(resources, expected, started, isPresented)
        check()
        previewFileSelection?.close();previewFileSelection=null
        releasePreview()
        check()
        val initialImage = if (node.mimeType?.startsWith("image/") == true && !node.motionPhoto) cachedThumbnail(node) else null
        mutable.update { it.copy(preview = node, previewHtml = null, previewDocument = null, previewImage = initialImage, previewImageLoading = initialImage == null && node.mimeType?.startsWith("image/") == true, player = null, previewOriginal = false, previewOffline = false) }
        val localOriginal = resources.localFiles.content(node.path, FsContentVariant.ORIGINAL)?.value
        check()
        mutable.update { it.copy(previewOffline = localOriginal != null) }
        val isImage = node.mimeType?.startsWith("image/") == true
        val isVideo = node.mimeType?.startsWith("video/") == true
        if (expected.localFileSource && (isImage || isVideo && localOriginal == null)) {
            val image = decoder.cachedImage(resources, node, thumbnailOnly = false, gridImage = cachedThumbnail(node))
            check()
            mutable.update { it.copy(previewImage = image) }
        } else if(node.mimeType?.startsWith("video/") == true || node.motionPhoto) {
            val source = if (expected.localFileSource && localOriginal != null) PlaybackSource.Local(localOriginal)
                else PlaybackSource.File(node.path, node.revision, motionVideo = node.motionPhoto)
            val player = resources.player(resources.fileSystem(), if (expected.localFileSource) null else resources.streamingMediaResolver())
            try {
                check()
                val result = player.load(PlaybackRequest(source))
                if (result is Outcome.Failure && result.reason in setOf(ProtocolFailure.Unavailable, ProtocolFailure.Timeout)
                    && player.state.value.phase == PlaybackPhase.FAILED) {
                    resources.reachability.requestCheck()
                } else result.valueOrThrow()
                check()
                mutable.update { it.copy(player = player) }
            } catch(e: Exception) { withContext(NonCancellable) { player.close() }; throw e }
        } else if(node.mimeType?.startsWith("image/") == true) {
            photoPreviewRead = viewModelScope.launch {
                fun current(state: State) = state.activeSession == expected.activeSession && state.localFileSource == expected.localFileSource &&
                    state.preview?.id == node.id && state.preview.path == node.path && !state.previewOriginal && epoch == started
                try {
                    if (initialImage == null) {
                        val small = decoder.cachedImage(resources, node, thumbnailOnly = true)
                        check()
                        if (small != null) mutable.update { if (current(it)) it.copy(previewImage = small) else it }
                    }
                    val image = decoder.preview(resources, node) ?: throw ClientException("preview_unavailable")
                    check()
                    mutable.update { if (current(it)) it.copy(previewImage = image) else it }
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    com.hea.cli.common.logging.Logger("mobile.images", runtime.logs).warn("preview.load_failed", mapOf("type" to e.javaClass.simpleName))
                } finally {
                    mutable.update { if (current(it)) it.copy(previewImageLoading = false) else it }
                }
            }
        } else if (PreviewFiles.automatic(node.name, node.mimeType.orEmpty())) {
            val fs = resources.fileSystem()
            val policy = when {
                expected.localFileSource -> ReadPolicy.LOCAL_ONLY
                overwrite -> ReadPolicy.ONLINE_ONLY
                else -> ReadPolicy.LOCAL_THEN_ONLINE
            }
            val lease = (fs.previewOriginal(node.path, PreviewFiles.version(node), policy) as? FsResult.Success)?.value
                ?: throw ClientException("preview_unavailable")
            var retained = false
            var player: AndroidPlayback? = null
            try {
                check()
                val file = resources.content.privateFile(lease.ref) ?: throw ClientException("preview_unavailable")
                if (PreviewFiles.isAudio(node.name, node.mimeType.orEmpty())) {
                    player = resources.player(fs, null)
                    player.load(PlaybackRequest(PlaybackSource.Local(lease.ref))).valueOrThrow()
                }
                check()
                originalReader = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
                    try { awaitCancellation() } finally { fs.releaseResource(lease) }
                }
                retained = true
                mutable.update { it.copy(previewDocument = file, previewOffline = lease.offlineAvailable, player = player) }
            } finally {
                if (!retained) withContext(NonCancellable) {
                    try { player?.close() } finally { fs.releaseResource(lease) }
                }
            }
        } else if(com.hea.cli.mobile.client.ClientDocumentPreview.supports(node.name) && (node.sizeBytes ?: 0) <= com.hea.cli.mobile.client.ClientDocumentPreview.maxBytes) {
            val fs=resources.fileSystem()
            val lease=(fs.previewOriginal(node.path, PreviewFiles.version(node),
                if (expected.localFileSource) ReadPolicy.LOCAL_ONLY else ReadPolicy.LOCAL_THEN_ONLINE) as? FsResult.Success)?.value ?: throw ClientException("preview_unavailable")
            try {
                val html=withContext(Dispatchers.IO) {
                    resources.content.openStream(lease.ref).use { input ->
                        val buffer=ByteArray(com.hea.cli.mobile.client.ClientDocumentPreview.maxBytes + 1)
                        var count=0
                        while(count<buffer.size) { val n=input.read(buffer,count,buffer.size-count); if(n<0) break; count+=n }
                        val bytes=buffer.copyOf(count)
                        com.hea.cli.mobile.client.ClientDocumentPreview.render(node.name,bytes)
                    }
                }
                check()
                mutable.update { it.copy(previewHtml=html) }
            } finally { withContext(NonCancellable) { fs.releaseResource(lease) } }
        }
    }
    fun replacePreview() {
        val expected = mutable.value
        val node = expected.preview ?: return
        if (!expected.localFileSource) run(readOnlyNavigation = true) { loadPreview(node, expected, overwrite = true) }
    }
    fun reloadVisiblePreview() {
        val expected = mutable.value
        val node = expected.preview ?: return
        run(readOnlyNavigation = true) { loadPreview(node, expected) }
    }
    fun closePreview() {
        photoPreviewRead?.cancel()
        previewFileSelection?.close();previewFileSelection=null
        val player = mutable.value.player
        val reader = originalReader
        originalReader = null
        epoch++; operation?.cancel(); completionRefresh?.cancel()
        mutable.update { it.copy(previewHtml = null, previewDocument = null, previewItems = emptyList(), previewWall = null, wallPosition = null, preview = null, previewImage = null, player = null, busy = false, filesLoading = false, refreshing = false, mediaLoading = false, albumsLoading = false) }
        viewModelScope.launch { try { player?.close() } finally { reader?.cancel() } }
    }
    override fun onCleared() { getApplication<Application>().unregisterComponentCallbacks(memoryCallbacks); miniPackages.close(); appUpdates.close(); discoveryObserver?.cancel(); discovery?.close(); super.onCleared() }
}

private const val TASK_COMPLETION_REFRESH_INTERVAL_MS = 3_000L
