@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hea.cli.mobile.client

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.mobile.miniapp.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import platform.Foundation.*

/** Swift implements system presentation, never account state or engine configuration. */
internal interface AppleSyncInteraction {
    suspend fun directory(): NSURL?
    suspend fun importFile(root: String, checkCurrent: () -> Unit): Boolean
    suspend fun exportFile(path: String, checkCurrent: () -> Unit): Boolean
}

/** Owned by the account runtime. All calls are serialized by its SyncCoordinator. */
internal class AppleSyncNative(
    scope: AccountScope,
    durable: String,
    private val interaction: AppleSyncInteraction,
    private val checkSession: () -> Unit,
    private val logs: IosDiagnosticLogs,
    private val syncAccount: () -> AppleTailcatAccount? = { null },
    internal val grants: AppleSyncDirectoryGrants = AppleSyncDirectoryGrants(durable,
        sha256(AppleIO.json(listOf(scope.server.deviceId, scope.userId)).bytesArray()),
        reportFailure = { stage, domain, code ->
            logs.event("ios.sync.directory_access_failed", "WARN",
                mapOf("stage" to stage, "domain" to domain, "code" to code.toString()))
        }),
    private val engineFactory: suspend (String) -> AppleSyncEngine = ::startAppleSyncEngine,
    override val available: Boolean = appleSyncEngineAvailable(),
) : SyncNative {
    internal val root = "$durable/accounts/${sha256(AppleIO.json(listOf(scope.server.deviceId, scope.userId)).bytesArray())}/sync"
    private val roots = AppleSyncRoot(root, grants)
    private var selected: String? = null
    private data class Proposal(val folder: String?, val url: NSURL, val path: String, val identity: String, val marker: String?)
    private data class Parent(val ticket: String, val location: Proposal)
    private var parent: Parent? = null
    private var proposed: Proposal? = null
    private var pickerGeneration = 0
    fun resetPicker() { pickerGeneration++; proposed = null; parent = null }
    fun rememberMarker(url: NSURL, identity: String, marker: String) {
        proposed = Proposal(null, url, url.URLByResolvingSymlinksInPath?.path ?: error("sync_invalid_location"), identity, marker)
    }
    private val leases = mutableMapOf<String, AppleSyncDirectoryGrants.Lease>()
    private val enrollments = mutableMapOf<String, JsonObject>()
    private val projected = mutableSetOf<String>()
    private var engine: AppleSyncEngine? = null
    private var bridge: AppleSyncBridge? = null
    private var bridgeOwner: AppleTailcatAccount? = null
    private var appliedAddress: String? = null
    private fun folder() = selected ?: error("invalid_sync_folder")
    private fun folderRoot() = "$root/folders/${folder()}"
    private fun statePath() = "${folderRoot()}/state.json"

    private fun checkPrivate() {
        for (path in listOf(root, "$root/folders") + listOfNotNull(selected?.let { "$root/folders/$it" }, selected?.let { "$root/folders/$it/state.json" })) {
            check(AppleIO.fm.attributesOfItemAtPath(path, null)?.get(NSFileType) != NSFileTypeSymbolicLink) { "sync_root_changed" }
        }
    }

    override suspend fun select(folderId: String?) {
        require(folderId == null || folderId.matches(Regex("[A-Za-z0-9_-]{1,128}"))) { "invalid_sync_folder" }
        selected = folderId
        // Status polling selects other folders, so selection alone must not revoke the picker lease.
        checkPrivate()
    }

    override suspend fun folders(): List<String> = withContext(Dispatchers.Default) {
        checkPrivate()
        if (!AppleIO.fm.fileExistsAtPath("$root/folders")) return@withContext emptyList()
        val entries = AppleIO.fm.contentsOfDirectoryAtPath("$root/folders", null) ?: error("sync_storage_unavailable")
        entries.filterIsInstance<String>().filter { it.matches(Regex("[A-Za-z0-9_-]{1,128}")) && AppleIO.fm.fileExistsAtPath("$root/folders/$it/state.json") }
    }

    override suspend fun saved(): JsonObject? = withContext(Dispatchers.Default) {
        if (selected == null) return@withContext null
        checkPrivate()
        val path = statePath()
        if (!AppleIO.fm.fileExistsAtPath(path)) return@withContext null
        val data = NSData.dataWithContentsOfFile(path) ?: error("sync_state_invalid")
        check(data.length <= 1_048_576uL) { "sync_state_invalid" }
        try { Json.parseToJsonElement(data.bytesArray().decodeToString(throwOnInvalidSequence = true)).jsonObject }
        catch (_: Exception) { error("sync_state_invalid") }
    }

    override suspend fun save(value: JsonObject) = withContext(Dispatchers.Default) {
        checkPrivate(); AppleIO.mkdir(folderRoot())
        check(NSURL.fileURLWithPath(root).setResourceValue(true, NSURLIsExcludedFromBackupKey, null)) { "sync_storage_unavailable" }
        val bytes = value.toString().encodeToByteArray()
        check(bytes.size <= 1_048_576) { "sync_state_invalid" }
        check(bytes.data().writeToFile(statePath(), NSDataWritingAtomic or NSDataWritingFileProtectionCompleteUntilFirstUserAuthentication, null)) { "sync_storage_unavailable" }
    }

    override suspend fun location(): JsonObject {
        val path = selected?.let(grants::boundPath)
        return buildJsonObject {
            put("locationSupported", true); put("locationPicker", "native"); put("locationBound", path != null)
            path?.let {
                put("localPath", it)
                put("localPathLabel", NSURL.fileURLWithPath(it).lastPathComponent.orEmpty())
            }
        }
    }

    override suspend fun directories(path: String, page: Int, requestPermission: Boolean): JsonObject {
        require(page == 1) { "invalid_request" }
        checkSession()
        val id = folder()
        val generation = pickerGeneration
        parent = null
        val carry = if (!requestPermission) proposed?.takeIf {
            it.path == path && it.marker != null && (it.folder == null || it.folder == id)
        } ?: error("sync_foreign_root") else null
        require(carry != null || path.isEmpty()) { "invalid_request" }
        val url = carry?.url ?: interaction.directory() ?: return buildJsonObject { put("cancelled", true) }
        checkSession()
        check(generation == pickerGeneration && folder() == id) { "session_closed" }
        proposed = null
        val lease = grants.selected(url)
        try {
            val (identity, keys) = grants.inspect(lease)
            check(keys.isEmpty()) { "sync_location_overlap" }
            val marker = AppleSyncRoot.previousMarker(lease.path)
            check(carry == null || carry.identity == identity && marker == carry.marker) { "sync_foreign_root" }
            proposed = Proposal(id, url, lease.path, identity, marker)
            return buildJsonObject {
                put("native", true); put("path", lease.path); put("canSelect", true)
                put("pathLabel", lease.url.lastPathComponent.orEmpty())
                marker?.let { put("previousMarker", it) }
            }
        } finally { lease.close() }
    }

    private suspend fun requireUnbound(id: String) {
        checkSession()
        val state = saved()
        check(grants.boundPath(id) == null && state?.let {
            "enrollment" in it || "pending" in it || "pendingRevoke" in it
        } != true) { "sync_location_already_bound" }
    }

    override suspend fun creationParent(path: String, page: Int, requestPermission: Boolean): JsonObject {
        require(path.isEmpty() && page == 1 && requestPermission) { "invalid_request" }
        val id = folder()
        val generation = pickerGeneration
        parent = null
        requireUnbound(id)
        val url = interaction.directory() ?: return buildJsonObject { put("cancelled", true) }
        requireUnbound(id)
        check(generation == pickerGeneration && folder() == id) { "session_closed" }
        val lease = grants.selected(url)
        try {
            val ticket = newOperationId()
            parent = Parent(ticket, Proposal(id, url, lease.path, lease.identity, null))
            return buildJsonObject {
                put("native", true); put("parentTicket", ticket); put("pathLabel", url.lastPathComponent.orEmpty())
            }
        } finally { lease.close() }
    }

    override suspend fun createDirectory(path: String, name: String): JsonObject {
        val id = folder()
        val generation = pickerGeneration
        val chosen = parent?.takeIf { it.ticket == path && it.location.folder == id }?.location
            ?: error("sync_location_required")
        parent = null
        requireUnbound(id)
        fun current() {
            checkSession()
            check(generation == pickerGeneration && folder() == id) { "session_closed" }
        }
        val (url, expected) = withContext(Dispatchers.Default) {
            val source = grants.selected(chosen.url)
            try {
                check(source.identity == chosen.identity && source.path == chosen.path) { "sync_root_changed" }
                grants.createChild(source, name, ::current)
            } finally { source.close() }
        }
        // Require an independent grant after releasing the parent's scope.
        current()
        val child = grants.selected(url)
        try {
            check(child.path == "${chosen.path}/$name" && child.identity == expected) { "sync_root_changed" }
            check(grants.inspect(child).second.isEmpty()) { "sync_location_overlap" }
            check(AppleSyncRoot.previousMarker(child.path) == null) { "sync_foreign_root" }
            current()
            proposed = Proposal(id, url, child.path, child.identity, null)
            return buildJsonObject {
                put("path", child.path); put("pathLabel", name); put("canSelect", true)
            }
        } finally { child.close() }
    }

    override suspend fun setLocation(path: String, acceptExisting: Boolean, previousMarker:String?): JsonObject {
        checkSession(); val id = folder()
        val old = saved()
        check(old?.let { it["enrollment"] != null || it["pending"] != null || it["pendingRevoke"] != null } != true) { "sync_location_already_bound" }
        val candidate = proposed?.takeIf { it.folder == id && it.path == path } ?: error("sync_location_required")
        parent = null
        check(candidate.marker == previousMarker) { "sync_foreign_root" }
        val lease = grants.selected(candidate.url)
        try {
            check(grants.inspect(lease) == (candidate.identity to emptySet<String>())) { "sync_root_changed" }
            checkSession()
            grants.bind(id, lease, acceptExisting, previousMarker)
            proposed = null
        } finally { lease.close() }
        return location()
    }

    private suspend fun ensureRoot(): String {
        checkSession(); val id = folder()
        val old = saved()
        return try {
            withContext(Dispatchers.Default) {
                val lease = leases[id] ?: grants.restore(id).also { leases[id] = it }
                roots.ensure(id, lease, old?.get("enrollment") == null && old?.get("pending") == null)
            }.also { checkSession() }
        } catch (error: Throwable) {
            withContext(NonCancellable) { shutdown() }
            throw error
        }
    }

    private fun collectEngineLogs() {
        try {
            val batch = appleSyncEngineLogs()
            for (row in batch["rows"]?.jsonArray.orEmpty()) {
                val value = row.jsonObject
                val level = value["level"]?.jsonPrimitive?.content?.takeIf { it in setOf("INFO", "WARN", "ERROR") } ?: "WARN"
                logs.event("ios.sync.engine", level, listOf("source", "event", "kind", "count").associate { key ->
                    (if (key == "event") "stage" else key) to (value[key]?.jsonPrimitive?.content.orEmpty())
                })
            }
            val overflow = batch["overflow"]?.jsonPrimitive?.longOrNull ?: 0
            if (overflow > 0) logs.event("ios.sync.engine_overflow", "WARN", mapOf("count" to overflow.toString()))
        } catch (_: Exception) {
            // Diagnostics must not prevent stopping the engine or releasing directory grants.
            runCatching { logs.event("ios.sync.diagnostics_unavailable", "WARN", emptyMap()) }
        }
    }

    suspend fun checkedRoot() = ensureRoot()

    override suspend fun start(): String {
        ensureRoot()
        return openEngine(root)
    }

    suspend fun openEngine(directory: String): String {
        checkSession(); check(available) { "sync_engine_unavailable" }
        engine?.let { return it.deviceId }
        val opened = try { coroutineScope {
            val began = platform.Foundation.NSDate().timeIntervalSince1970
            val monitor = launch {
                var previous = -1
                var ticks = 0
                while (isActive) {
                    collectEngineLogs()
                    val phase = appleSyncEnginePhase()
                    if (phase != previous || ++ticks >= 15) {
                        logs.event("ios.sync.starting", "INFO", mapOf("phase" to phase.coerceIn(0, 11).toString(),
                            "durationMs" to ((platform.Foundation.NSDate().timeIntervalSince1970 - began) * 1000).toLong().toString()))
                        previous = phase; ticks = 0
                    }
                    delay(1000)
                }
            }
            try { engineFactory(directory) } finally { monitor.cancelAndJoin(); collectEngineLogs() }
        } }
        catch (error: Throwable) { withContext(NonCancellable) { shutdown() }; throw error }
        try { checkSession(); currentCoroutineContext().ensureActive(); engine = opened }
        catch (error: Throwable) { withContext(NonCancellable) { opened.close(); shutdown() }; throw error }
        logs.event("ios.sync.started", "INFO", emptyMap())
        return opened.deviceId
    }

    private suspend fun bridgeAddress(): String? {
        val owner = syncAccount()
        if (owner !== bridgeOwner) {
            bridge?.close(); bridge = null; bridgeOwner = null
            if (owner != null) {
                bridge = AppleSyncBridge(failure = { kind -> logs.event("ios.sync.transport_failed", "WARN", mapOf("type" to kind)) },
                    transfer = { block -> withContext(Dispatchers.Main.immediate) {
                        checkSession(); owner.useSync { stream -> withContext(Dispatchers.Default.limitedParallelism(1)) { block(stream) } }
                    } })
                bridgeOwner = owner
            }
        }
        return bridge?.address
    }

    suspend fun project(id: String, path: String, members: List<SyncEngineConfiguration.Member>, current: JsonObject?) {
        val owner = engine ?: error("sync_engine_unavailable")
        val config = owner.request("GET", "config")
        checkSession()
        val value = SyncEngineConfiguration.replaceMembers(config, id, owner.deviceId, path, members)
        if (value != config) owner.request("PUT", "config", body = value)
        check(owner.request("GET", "config/restart-required")["requiresRestart"]?.jsonPrimitive?.boolean == false) { "sync_restart_required" }
        if (members.isEmpty()) projected.remove(id) else projected.add(id)
        if (current == null) enrollments.remove(id) else enrollments[id] = current
    }

    override suspend fun apply(enrollment: JsonObject, paused: Boolean) {
        val path = ensureRoot(); checkSession()
        val id = folder()
        check(enrollment["folderId"]?.jsonPrimitive?.content == id) { "sync_folder_mismatch" }
        val owner = engine ?: error("sync_engine_unavailable")
        val address = bridgeAddress()
        val config = owner.request("GET", "config")
        owner.request("PUT", "config", body = SyncEngineConfiguration.apply(config, enrollment, owner.deviceId, path, paused, address))
        check(owner.request("GET", "config/restart-required")["requiresRestart"]?.jsonPrimitive?.boolean == false) { "sync_restart_required" }
        checkSession(); enrollments[id] = enrollment; appliedAddress = address
    }

    override suspend fun status(): JsonObject {
        collectEngineLogs()
        if (selected == null) return state("disabled")
        try { if (grants.boundPath(folder()) != null) ensureRoot() }
        catch (error: CancellationException) { throw error }
        catch (_: Exception) { checkSession(); logs.event("ios.sync.root_unavailable", "WARN", emptyMap()); return state("rootUnavailable") }
        val owner = engine ?: return state("engineUnavailable")
        val bound = enrollments[folder()] ?: return state("disabled")
        val address = bridgeAddress()
        if (address != appliedAddress) {
            owner.request("PUT", "config", body = SyncEngineConfiguration.refreshAddresses(owner.request("GET", "config"), enrollments.values, address))
            appliedAddress = address
        }
        val id = folder(); val server = bound.getValue("serverDeviceId").jsonPrimitive.content
        val status = owner.request("GET", "db/status", mapOf("folder" to id))
        val connection = owner.request("GET", "system/connections")["connections"]?.jsonObject?.get(server) as? JsonObject
        val connected = connection?.get("connected") == JsonPrimitive(true)
        val completion = if (connected) owner.request("GET", "db/completion", mapOf("folder" to id, "device" to server)) else null
        val transport = bridgeOwner
        val path = if (transport != null && syncUsesBridge(connection, address)) try {
            withTimeoutOrNull(2500) { transport.probePath() } ?: TailcatPath.UNKNOWN
        } catch (error: CancellationException) { throw error } catch (_: Exception) { TailcatPath.UNKNOWN } else TailcatPath.UNKNOWN
        checkSession()
        return JsonObject(syncProgress(status, completion, connected, false) + ("connectionPath" to
            JsonPrimitive(syncConnectionPath(connection, address, if (syncAccount() === transport) path else TailcatPath.UNKNOWN))))
    }

    private fun state(value: String) = buildJsonObject { put("state", value); put("connectionPath", "disconnected") }
    override suspend fun pause(paused: Boolean) { if (paused) stop() else saved()?.get("enrollment")?.jsonObject?.let { start(); apply(it, false) } }
    override suspend fun scan() { ensureRoot(); (engine ?: error("sync_engine_unavailable")).request("POST", "db/scan", mapOf("folder" to folder())) }
    override fun newOperationId() = uuid()
    override val deviceName: String get() = platform.UIKit.UIDevice.currentDevice.name

    override suspend fun stop() = withContext(NonCancellable) {
        val owner = engine
        val id = selected
        if (owner == null || id == null) { shutdown(); return@withContext }
        try {
            owner.request("PUT", "config", body = SyncEngineConfiguration.pause(owner.request("GET", "config"), id, owner.deviceId))
            enrollments.remove(id)
            // Keep leases until engine shutdown; config acceptance alone doesn't prove all file workers stopped.
            if (enrollments.isEmpty() && projected.isEmpty()) closeEngine()
        } catch (error: Throwable) { shutdown(); throw error }
    }

    override suspend fun shutdown() {
        closeEngine()
        resetPicker()
    }

    suspend fun closeEngine() = withContext(NonCancellable) {
        bridge?.close(); bridge = null; bridgeOwner = null; appliedAddress = null
        val owner = engine
        // If native stop fails, retain the handle and scopes; the next owner must not start.
        try { owner?.close() } finally { collectEngineLogs() }
        engine = null; enrollments.clear(); projected.clear()
        leases.values.forEach { it.close() }; leases.clear()
        if (owner != null) logs.event("ios.sync.stopped", "INFO", emptyMap())
    }

    private suspend fun fileAccess(): AppleSyncFiles {
        ensureRoot(); checkSession()
        val operation = currentCoroutineContext()
        return AppleSyncFiles(leases.getValue(folder())) { operation.ensureActive() }
    }
    override suspend fun files(path: String, page: Int) = fileAccess().list(path, page)
    override suspend fun removeFile(path: String) = fileAccess().remove(path)
    override suspend fun importFile(): JsonObject {
        val root = ensureRoot(); checkSession()
        val complete = interaction.importFile(root) { checkSession(); grants.verify(folder(), leases.getValue(folder())) }
        checkSession(); return buildJsonObject { put("cancelled", !complete) }
    }
    override suspend fun exportFile(path: String): JsonObject {
        val access = fileAccess(); val source = access.regular(path)
        val complete = interaction.exportFile(source) { checkSession(); grants.verify(folder(), leases.getValue(folder())); access.regular(path) }
        checkSession(); return buildJsonObject { put("cancelled", !complete) }
    }
}
