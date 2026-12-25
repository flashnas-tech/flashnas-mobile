package com.hea.cli.mobile.miniapp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

/** Integrity-checked descriptor payload; no account or authentication credentials belong here. */
data class MiniResource(val path: String, val sha256: String, val size: Int)
data class MiniBundle(val id: String, val version: String, val files: List<MiniResource>)
data class MiniRelease(val app: MiniBundle, val ui: MiniBundle, val bridge: Int, val preview: Boolean, val catalog: MiniCatalogMetadata? = null) {
    companion object {
        @Throws(Exception::class)
        fun parse(payload: String, expectedId: String): MiniRelease {
            val json = Json.parseToJsonElement(payload).jsonObject
            require(json["bridge"]?.jsonPrimitive?.int == 1) { "bridge_incompatible" }
            fun bundle(name: String): MiniBundle {
                val b = json.getValue(name).jsonObject
                val id = b.getValue("id").jsonPrimitive.content
                val version = b.getValue("version").jsonPrimitive.content
                require(id.matches(Regex("[a-z][a-z0-9-]{0,31}"))) { "invalid_id" }
                require(version.matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+"))) { "invalid_version" }
                val files = b.getValue("files").jsonArray.map { item ->
                    val f = item.jsonObject
                    MiniResource(f.getValue("path").jsonPrimitive.content, f.getValue("sha256").jsonPrimitive.content, f.getValue("size").jsonPrimitive.int).also {
                        require(safeMiniPath(it.path)) { "invalid_path" }
                        require(it.sha256.matches(Regex("[a-f0-9]{64}"))) { "invalid_digest" }
                        require(it.size in 1..4_194_304) { "invalid_size" }
                    }
                }
                require(files.isNotEmpty() && files.size <= 128 && files.sumOf { it.size.toLong() } <= 12_582_912 && files.map { it.path }.distinct().size == files.size) { "invalid_bundle" }
                return MiniBundle(id, version, files)
            }
            val app = bundle("app"); val ui = bundle("ui")
            require(app.id == expectedId && app.id in MINI_APP_IDS && ui.id == "shared-ui") { "identity_mismatch" }
            require(app.files.any { it.path == "index.html" }) { "entry_missing" }
            return MiniRelease(app, ui, 1, json["preview"]?.jsonPrimitive?.booleanOrNull ?: false,
                json["catalog"]?.let { MiniCatalogMetadata.parse(expectedId, it.jsonObject) })
        }
    }
}
val MINI_APP_IDS = MiniAppOrder.defaults.toSet()
fun safeMiniPath(path: String): Boolean = path.length in 1..180 && path.split('/').all {
    it.matches(Regex("[A-Za-z0-9_-][A-Za-z0-9_.-]*")) && it !in setOf(".", "..")
}
data class MiniCloudReference(val packageId: String, val originHash: String, val label: String? = null) {
    init { require(label == null || label in setOf("main", "test")) }
    fun json(): JsonObject = buildJsonObject { put("packageId",packageId);put("originHash",originHash);label?.let {put("label",it)} }
    companion object {
        fun parse(value: JsonObject): MiniCloudReference = MiniCloudReference(value.getValue("packageId").jsonPrimitive.content,
            value.getValue("originHash").jsonPrimitive.content,value["label"]?.jsonPrimitive?.contentOrNull)
    }
}
data class InstalledMiniApp(val release: MiniRelease, val payload: String, val cloud: MiniCloudReference? = null, val storageRevision: String? = null) {
    // Objective-C NSObject.release shadows the exported property in Swift.
    fun descriptor(): MiniRelease = release
}
enum class MiniPackageSource { BUNDLED, REPOSITORY }
interface MiniPackagePlatform {
    /** Optional seed distributed inside the host. Uses the same descriptor format and install store. */
    suspend fun bundled(id: String): InstalledMiniApp? = null
    suspend fun installed(id: String): InstalledMiniApp?
    /** Throws MiniRepositoryUnavailable for missing candidates or temporary transport failure, never authorization or integrity errors. */
    suspend fun latest(id: String): InstalledMiniApp
    suspend fun stage(bundle: MiniBundle, source: MiniPackageSource = MiniPackageSource.REPOSITORY)
    suspend fun activate(app: InstalledMiniApp)
    /** Metadata remains useful for downgrade protection even when files are damaged. */
    suspend fun installedRecord(id: String): InstalledMiniApp? = installed(id)
    suspend fun repairCandidate(id: String): InstalledMiniApp = latest(id)
    /** A fresh private generation; never overwrite resources used by another container. */
    suspend fun stageFresh(app: InstalledMiniApp): InstalledMiniApp = error("repair_not_supported")
    suspend fun discardFresh(app: InstalledMiniApp) {}
}
class MiniRepositoryUnavailable(cause: Throwable? = null) : Exception("repository_unavailable", cause)
class MiniAppLoader(private val platform: MiniPackagePlatform, private val beforeUse: suspend (InstalledMiniApp) -> Unit = {}) {
    private val mutex = Mutex()
    /** Opening verified local resources never depends on a Cloud update request. */
    suspend fun open(id: String): InstalledMiniApp = mutex.withLock {
        require(id in MINI_APP_IDS)
        val current = platform.installed(id)
        val seed = platform.bundled(id)
        if (seed != null && (current == null || compareMiniVersions(seed.release.app.version, current.release.app.version) > 0)) {
            install(seed, MiniPackageSource.BUNDLED)
            return@withLock seed
        }
        if (current != null) return@withLock current.also { beforeUse(it) }
        updateLocked(id)
    }
    /** User-requested update retains all remote validation and atomic activation checks. */
    suspend fun update(id: String): InstalledMiniApp = mutex.withLock { updateLocked(id) }
    private suspend fun updateLocked(id: String): InstalledMiniApp {
        require(id in MINI_APP_IDS)
        var current = platform.installed(id)
        val bundled = platform.bundled(id)
        // Seeds bootstrap missing resources or upgrade them with a newer host release.
        // A same-version seed must not block querying Cloud for a newer release.
        // Keep the verified installed copy; remote same-version conflicts stay strict.
        if (bundled != null && (current == null ||
                compareMiniVersions(bundled.release.app.version, current.release.app.version) > 0)) {
            install(bundled, MiniPackageSource.BUNDLED)
            current = bundled
        }
        val remote = try { platform.latest(id) }
            catch (e: MiniRepositoryUnavailable) { return (current ?: throw e).also { beforeUse(it) } }
        if (!shouldInstall(current, remote)) {
            return requireNotNull(current).also { beforeUse(it) }
        }
        try { install(remote, MiniPackageSource.REPOSITORY) }
        catch (e: MiniRepositoryUnavailable) { return (current ?: throw e).also { beforeUse(it) } }
        return remote
    }
    suspend fun redownload(id: String): InstalledMiniApp = mutex.withLock {
        require(id in MINI_APP_IDS)
        val current = platform.installedRecord(id) ?: platform.bundled(id)
        val candidate = platform.repairCandidate(id)
        require(current == null || compareMiniVersions(candidate.release.app.version, current.release.app.version) >= 0) { "repair_would_downgrade" }
        // Explicit repair accepts the current authenticated Cloud record at the same version.
        // Explicit update retains its strict same-version conflict detection.
        val fresh = platform.stageFresh(candidate)
        var committed = false
        try {
            beforeUse(fresh)
            platform.activate(fresh)
            committed = true
            fresh
        } finally {
            if (!committed) kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { platform.discardFresh(fresh) }
        }
    }
    private suspend fun install(app: InstalledMiniApp, source: MiniPackageSource) {
        platform.stage(app.release.ui, source)
        platform.stage(app.release.app, source)
        // Source does not affect paths or activation; interrupted staging keeps the old pointer.
        beforeUse(app)
        platform.activate(app)
    }
    private fun shouldInstall(current: InstalledMiniApp?, next: InstalledMiniApp): Boolean {
        if (current == null) return true
        val order = compareMiniVersions(next.release.app.version, current.release.app.version)
        if (order < 0) return false
        if (order == 0) {
            require(next.release == current.release) { "version_conflict" }
            return false
        }
        return true
    }

}

fun isNewerMiniVersion(candidate: String, installed: String): Boolean = compareMiniVersions(candidate, installed) > 0

/** Numeric segments without Int overflow; published versions are immutable. */
internal fun compareMiniVersions(left: String, right: String): Int {
    for ((a, b) in left.split('.').zip(right.split('.'))) {
        val x = a.trimStart('0').ifEmpty { "0" }; val y = b.trimStart('0').ifEmpty { "0" }
        val result = if (x.length != y.length) x.length.compareTo(y.length) else x.compareTo(y)
        if (result != 0) return result
    }
    return 0
}

/** Each WebView has its own lifetime; old replies must never cross a new account/container. */
class MiniBridge(private val appId: String, private val scope: String, private val currentScope: () -> String,
    private val host: MiniHost, private val locale: () -> String = { "en" },
    private val serverPlatform: () -> com.hea.cli.mobile.client.ClientServerPlatform? = { null },
    diagnosticSink: com.hea.cli.common.logging.LogSink = com.hea.cli.common.logging.LogSink {},
    private val localServerName: Boolean = false,
    private val preparationServer: () -> com.hea.cli.mobile.client.ClientServerInfo? = { null },
    private val readClipboardText: suspend () -> String? = { error("capability_denied") }) {
    private val log = com.hea.cli.common.logging.Logger("mobile.miniapp", diagnosticSink)
    private var closed = false
    private val activeIds = mutableSetOf<String>()
    fun close() { closed = true; activeIds.clear() }
    suspend fun handle(raw: String): String {
        var id = ""
        var registered = false
        try {
            require(raw.length <= 65_536) { "request_too_large" }
            val request = Json.parseToJsonElement(raw).jsonObject
            id = request.getValue("id").jsonPrimitive.content
            require(id.matches(Regex("[A-Za-z0-9_-]{1,80}"))) { "invalid_request" }
            check(!closed && currentScope() == scope) { "session_closed" }
            require(activeIds.size < 32 && activeIds.add(id)) { "request_busy" }
            registered = true
            val operation = request.getValue("operation").jsonPrimitive.content
            val params = request["params"] as? JsonObject ?: buildJsonObject {}
            require(operation in setOf("presentation", "context", "rpc", "fs.list", "transfer.download", "transfer.downloadStates", "media.play", "media.thumbnail", "recording.view", "clipboard.readText")) { "capability_denied" }
            if (operation in setOf("transfer.downloadStates", "media.thumbnail", "recording.view")) require(appId == "nvr") { "capability_denied" }
            if (operation == "clipboard.readText") require(appId == "access" && params.isEmpty()) { "capability_denied" }
            if (operation == "rpc") require(params["method"]?.jsonPrimitive?.content in methods.getValue(appId)) { "capability_denied" }
            log.info("miniapp.bridge_started", mapOf("miniAppId" to appId, "requestId" to id,
                "method" to (if (operation == "rpc") params.getValue("method").jsonPrimitive.content else "mini.$operation")))
            val result = if (operation == "presentation") buildJsonObject {
                put("locale", locale())
                if (appId == "access") put("localServerName", localServerName)
                val platform = if (localServerName && appId in setOf("download", "nvr", "access", "sync")) {
                    // Only presentation data for the selected NAS crosses the bridge.
                    val server = preparationServer()
                    server?.let { info ->
                        val name = sequenceOf(info.accessName.takeUnless { info.accessEnabled == false }, info.displayName)
                            .mapNotNull { it?.trim() }.firstOrNull { it.isNotEmpty() && it != info.deviceId }
                        if (name != null) put("preparationDeviceName", name)
                    }
                    put("motionDelayMillis", com.hea.cli.mobile.client.BrandMotion.delayMillis)
                    server?.platform
                } else serverPlatform()
                put("serverPlatform", platform?.let { Json.encodeToJsonElement(it) } ?: JsonNull)
            }
                else if (operation == "clipboard.readText") JsonPrimitive(readClipboardText().orEmpty())
                else if (operation == "rpc" && appId == "access" &&
                    params["method"]?.jsonPrimitive?.content in setOf("access.save", "access.disable")) {
                    // Use the same native product setting as presentation, never a WebView override.
                    host.invoke(operation, JsonObject(params + ("localServerName" to JsonPrimitive(localServerName))))
                }
                else host.invoke(operation, params)
            check(!closed && currentScope() == scope) { "session_closed" }
            log.info("miniapp.bridge_completed", mapOf("miniAppId" to appId, "requestId" to id))
            return buildJsonObject { put("id", id); put("result", result) }.toString()
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            val code = e.message?.takeIf { it in setOf("request_too_large", "invalid_request", "session_closed", "request_busy", "capability_denied", "online_required", "mini_backend_required", "server_upgrade_required", "service_unavailable", "permission_denied", "authentication_required", "provider_authentication_failed", "revision_conflict", "operation_pending", "component_required", "rate_limited", "sync_storage_permission_required", "sync_existing_files_confirmation_required", "sync_location_overlap", "sync_location_already_bound", "sync_root_changed", "sync_root_missing", "sync_location_required", "sync_foreign_root", "sync_storage_unavailable", "sync_invalid_location", "sync_select_subdirectory", "sync_file_exists", "sync_copy_failed", "sync_state_invalid", "sync_location_registry_invalid") } ?: "operation_failed"
            log.warn("miniapp.bridge_failed", mapOf("miniAppId" to appId, "requestId" to id.takeIf { it.matches(Regex("[A-Za-z0-9_-]{1,80}")) }.orEmpty(),
                "code" to code, "type" to (e::class.simpleName ?: "Exception")))
            return buildJsonObject { put("id", id); put("error", buildJsonObject { put("code", code) }) }.toString()
        } finally { if (registered) activeIds.remove(id) }
    }
    companion object {
        val methods = mapOf(
            "sync" to SyncHost.METHODS,
            "network" to setOf("network.sharing"),
            "management" to setOf("management.machineInfo", "management.machineRuntime", "management.jobs", "management.job", "management.scanTask", "management.loginDevices", "management.overview", "management.sessions", "management.loginHistory", "management.operations", "management.accessHistory", "management.configHistory", "management.users", "management.createUser", "management.revokeSession", "management.watchedDirectories", "management.watchDirectory", "management.scanSchedule", "management.setScanSchedule",
                "management.browseDirectories", "management.assignPersonalSpace"),
            "access" to (setOf("access.status", "access.get", "access.save", "access.disable", "relay.save", "relay.stop") + AccessHost.PREPARATION_METHODS + AccessHost.REMOTE_METHODS),
            "download" to (setOf("remoteDownloader.query", "remoteDownloader.add", "remoteDownloader.control", "remoteDownloader.remove", "download.capability") + DownloadHost.PREPARATION_METHODS),
            "nvr" to (NvrHost.MODULE_METHODS + setOf("storage.mkdir", "nvr.cameras.discover", "nvr.cameras.bindDiscovered", "nvr.cameras.previewHost", "nvr.cameras.changeHost", "nvr.cameras.list", "nvr.cameras.bind", "nvr.cameras.remove", "nvr.cameras.destination", "nvr.cameras.record", "nvr.policy.get", "nvr.policy.set", "nvr.recordings.list", "nvr.recordings.retention", "nvr.recordings.export", "nvr.recordings.delete", "nvr.live.open", "nvr.live.keep", "nvr.live.close")))
    }
}
/** A verified local shell may open offline. Defer its NAS version check until
 * the first actual network operation; local-only capabilities never wait for it. */
internal class DeferredMiniBackend(private val verify: suspend () -> Boolean) {
    private class Guard(val backend: DeferredMiniBackend?) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
        companion object Key : kotlin.coroutines.CoroutineContext.Key<Guard>
    }
    companion object {
        suspend fun checkRequest() {
            kotlinx.coroutines.currentCoroutineContext()[Guard]?.backend?.check()
        }
    }
    private val lock = Mutex()
    private var verified = false
    private suspend fun check(statusOnly: Boolean = false): Boolean = lock.withLock {
        if (!verified) {
            // A stopped download module permits only an inventory read, never a cached pass.
            verified = kotlinx.coroutines.withContext(Guard(null)) { verify() }
            kotlin.check(verified || statusOnly) { "mini_backend_required" }
        }
        verified
    }
    fun host(delegate: MiniHost, allowDownloadStatus: Boolean) = MiniHost { operation, params ->
        if (allowDownloadStatus && (operation == "rpc" || operation == "fs.list")) {
            val status = operation == "rpc" && params.size == 1 &&
                params["method"] == JsonPrimitive("download.capability")
            val ready = check(statusOnly = status)
            val result = delegate.invoke(operation, params)
            // The module can change between the compatibility check and the capability read.
            if (!ready && (result.jsonObject["installed"] != JsonPrimitive(true) ||
                    result.jsonObject["available"] != JsonPrimitive(false) ||
                    result.jsonObject["state"]?.jsonPrimitive?.content !in setOf("stopped", "disabled"))) check()
            result
        } else kotlinx.coroutines.withContext(Guard(this)) { delegate.invoke(operation, params) }
    }
}

fun deferredMiniHost(delegate: MiniHost, verify: suspend () -> Unit): MiniHost =
    DeferredMiniBackend { verify(); true }.host(delegate, false)

fun deferredMiniHost(delegate: MiniHost, allowDownloadStatus: Boolean, verify: suspend () -> Boolean): MiniHost =
    DeferredMiniBackend(verify).host(delegate, allowDownloadStatus)

fun interface MiniHost { suspend fun invoke(operation: String, params: JsonObject): JsonElement }
