package com.hea.cli.mobile.miniapp

import com.hea.cli.mobile.client.fields
import kotlinx.serialization.json.*

/** The name is a single child, never a path relative to a grant. */
internal fun requireSyncDirectoryName(name: String) {
    require(name.isNotBlank() && name.length <= 128 && name == name.trim() &&
        name.encodeToByteArray().size <= 255 && !name.startsWith('.') &&
        name.none { it == '/' || it == '\\' || it == ':' || it.isISOControl() }) { "sync_invalid_location" }
}

/** Native engine lifetime belongs to the account runtime, never to this page. */
interface SyncDevice {
    val supportsSharedFolder: Boolean get() = false
    val nativeFolderPicker: Boolean get() = false
    suspend fun configureShared(ticket: String, request: JsonObject): JsonObject = error("capability_denied")
    suspend fun localFolders(): JsonArray = JsonArray(emptyList())
    fun folder(folderId: String): SyncDevice = this
    suspend fun reviewPhone(path: String): SyncPhoneReview = error("capability_denied")
    suspend fun status(): JsonObject
    suspend fun observeServer(status:JsonObject) {}
    suspend fun observedStatus(server: JsonObject): JsonObject {
        observeServer(server)
        return status()
    }
    suspend fun directories(path:String,page:Int,requestPermission:Boolean):JsonObject = error("sync_location_unavailable")
    suspend fun creationParent(path:String,page:Int,requestPermission:Boolean):JsonObject = error("sync_location_unavailable")
    suspend fun createDirectory(path:String,name:String):JsonObject = error("sync_location_unavailable")
    suspend fun setLocation(path:String,acceptExisting:Boolean, previousMarker:String?=null):JsonObject = error("sync_location_unavailable")
    suspend fun join(): JsonObject
    suspend fun joinShared(): JsonObject = error("capability_denied")
    suspend fun pause(paused: Boolean): JsonObject
    suspend fun scan(): JsonObject
    suspend fun leave(): JsonObject
    suspend fun files(path: String, page: Int): JsonObject = error("sync_engine_unavailable")
    suspend fun importFile(): JsonObject = error("sync_engine_unavailable")
    suspend fun exportFile(path: String): JsonObject = error("sync_engine_unavailable")
    suspend fun removeFile(path: String): JsonObject = error("sync_engine_unavailable")
}

/** An explicit capability state while an OS engine is not installed/supported. */
object UnavailableSyncDevice : SyncDevice {
    override suspend fun status() = buildJsonObject {
        put("available", false); put("joined", false); put("state", "engineUnavailable")
    }
    override suspend fun join(): JsonObject = error("sync_engine_unavailable")
    override suspend fun pause(paused: Boolean): JsonObject = error("sync_engine_unavailable")
    override suspend fun scan(): JsonObject = error("sync_engine_unavailable")
    override suspend fun leave(): JsonObject = error("sync_engine_unavailable")
}

/** Limited account-bound bridge. Native pairing keys and raw REST never reach JS. */
class SyncHost(private val wire: AccessWire, private val device: SyncDevice,
    updates:com.hea.cli.mobile.client.ServerUpdatesApi?=null) : MiniHost {
    // Native confirmation never leaves this account-bound WebView. Each read
    // invalidates the previous choice, including a concurrent, slower read.
    private val review = kotlinx.coroutines.flow.MutableStateFlow<Any?>(null)
    private data class Parent(val folder: String, val ticket: String)
    private val parent = kotlinx.coroutines.flow.MutableStateFlow<Any?>(null)
    fun withOfflineFolders(cache: MiniQueryCache, computer: suspend () -> String): MiniHost {
        val list = cache.register("sync", "sync.list", this) { live ->
            buildJsonObject {
                put("folders", buildJsonArray {
                    for (entry in live.getValue("folders").jsonArray) {
                        val server = entry.jsonObject.getValue("server").jsonObject
                        add(JsonObject(server.filterKeys { it == "folderId" || it == "location" }))
                    }
                })
            }
        }
        return MiniHost { operation, params ->
            if (operation == "rpc" && params["method"] == JsonPrimitive("sync.capability") && params.size == 1) {
                review.value = null
                if (cache.offline()) buildJsonObject { put("offline", true) }
                else JsonObject(invoke(operation, params).jsonObject + ("folderSnapshots" to JsonPrimitive(true)))
            } else if (operation == "rpc" && params["method"] == JsonPrimitive("sync.list") && params["offlineSnapshot"] == JsonPrimitive(1)) {
                val reply = list.invoke(operation, params).jsonObject
                if (reply["source"] == JsonPrimitive("live")) reply
                else buildJsonObject {
                    put("source", reply.getValue("source"))
                    put("value", reply.getValue("value"))
                    put("computer", computer())
                    put("localFolders", device.localFolders())
                }
            } else invoke(operation, params)
        }
    }
    private val preparation=updates?.let { api->ComponentPreparationHost(api){
        val status=wire.call("sync.capability",fields(),false)
        check(status["enabled"]?.jsonPrimitive?.booleanOrNull==true){"service_unavailable"}
        PreparationCapability("syncthing",status["installed"]?.jsonPrimitive?.booleanOrNull==true,
            status["canPrepare"]?.jsonPrimitive?.booleanOrNull==true)
    }}
    private suspend fun requireSharedCapability() {
        val cap = wire.call("sync.capability", fields(), false)
        check(cap["installed"] == JsonPrimitive(true) && cap["canReviewRoot"] == JsonPrimitive(true) &&
            cap["canJoinMobileFolder"] == JsonPrimitive(true)) { "capability_denied" }
    }
    override suspend fun invoke(operation: String, params: JsonObject): JsonElement {
        if (operation == "fs.list") return NvrHost(NvrWire { method, values, mutation ->
            wire.call(method, values, mutation)
        }).invoke(operation, params)
        require(operation == "rpc") { "capability_denied" }
        val method = params["method"]?.jsonPrimitive?.content ?: error("invalid_request")
        require(method in METHODS) { "capability_denied" }
        if (method != "sync.localCreateDirectory") parent.value = null
        if (method != "sync.localJoin" || "recoveryTicket" !in params) review.value = null
        if(method in PREPARATION_METHODS) return (preparation?:error("service_unavailable")).invoke(when(method){
            "sync.prepare"->PreparationAction.PREPARE
            "sync.preparation"->PreparationAction.OBSERVE
            else->PreparationAction.CANCEL
        },params)
        if(method=="sync.capability"){
            require(params.keys==setOf("method")){"invalid_request"}
            val cap = wire.call(method, fields(), false)
            // Only advertise the extra bridge method when both the app and NAS support it.
            val supported = cap["installed"] == JsonPrimitive(true) && cap["canReviewRoot"] == JsonPrimitive(true)
            val mobile = supported && device.supportsSharedFolder && cap["canJoinMobileFolder"] == JsonPrimitive(true)
            return JsonObject((cap - "rootReview" - "sharedFolder" - "locationPicker") + ("rootReview" to JsonPrimitive(supported)) +
                buildJsonObject {
                    if (mobile) put("sharedFolder", true)
                    if (mobile && device.nativeFolderPicker) put("locationPicker", "native")
                })
        }
        val raw = JsonObject(params.filterKeys { it != "method" })
        if (method == "sync.reviewRoot" || method == "sync.configure") {
            val id = raw["operationId"] as? JsonPrimitive
            val location = raw["location"]
            require(id != null && id.isString && id.content.isNotBlank() &&
                (location == JsonNull || location is JsonObject &&
                    location.keys == setOf("spaceId", "path") &&
                    location.values.all { it is JsonPrimitive && it.isString })) { "invalid_request" }
            if (method == "sync.reviewRoot") {
                require(raw.keys == setOf("operationId", "location")) { "invalid_request" }
                return wire.call(method, raw, false)
            }
            if ("reuseProof" in raw) {
                val proof = raw["reuseProof"] as? JsonPrimitive
                require(proof != null && proof.isString && proof.content.matches(Regex("[a-f0-9]{64}")) &&
                    raw["acceptExistingFiles"] == JsonPrimitive(true) &&
                    raw["expectedRevision"] == JsonPrimitive(0)) { "invalid_request" }
            }
        }
        val folderId = raw["folderId"]?.jsonPrimitive?.content
        if(folderId != null) require(folderId.matches(Regex("[A-Za-z0-9_-]{1,128}"))) { "invalid_request" }
        val target = folderId?.let(device::folder) ?: device
        val request = JsonObject(raw.filterKeys { it != "folderId" })
        if(method == "sync.list") {
            require(raw.isEmpty()) { "invalid_request" }
            val result = wire.call(method,raw,false)
            val entries = checkNotNull(result.syncFolders()) { "sync_state_invalid" }
            val folders = entries.map { (id, server) ->
                val folder = device.folder(id)
                buildJsonObject {put("server",server);put("local",folder.observedStatus(server))}
            }
            return JsonObject(result + ("folders" to JsonArray(folders)))
        }
        when (method) {
            "sync.status" -> {
                if ("reviewPhonePath" in request) {
                    val path = request["reviewPhonePath"] as? JsonPrimitive
                    require(device.supportsSharedFolder && folderId != null && request.size == 1 &&
                        path != null && path.isString && path.content.startsWith("/") && path.content.length <= 4096) { "invalid_request" }
                    val reading = Any()
                    review.value = reading
                    val result = target.reviewPhone(path.content)
                    check(review.compareAndSet(reading, result.takeIf { it.confirm != null })) { "sync_state_invalid" }
                    return result.reply
                }
                require(request.isEmpty()) { "invalid_request" }
                val server = wire.call(method, raw, false)
                check(folderId == null || server["folderId"] == JsonPrimitive(folderId)) { "sync_state_invalid" }
                return buildJsonObject { put("server", server); put("local", target.observedStatus(server)) }
            }
            "sync.localDirectories" -> {
                require((folderId != null || device.supportsSharedFolder) &&
                    request.keys - "forCreation" == setOf("path", "page", "requestPermission")) { "invalid_request" }
                val path = request.getValue("path").jsonPrimitive.content
                val page = request.getValue("page").jsonPrimitive.int
                val ask = request.getValue("requestPermission").jsonPrimitive.boolean
                if ("forCreation" !in request) return target.directories(path, page, ask)
                require(folderId != null && request["forCreation"] == JsonPrimitive(true)) { "invalid_request" }
                val pending = Any()
                parent.value = pending
                val result = target.creationParent(path, page, ask)
                val ticket = result["parentTicket"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
                check(parent.compareAndSet(pending, ticket?.let { Parent(folderId, it) })) { "session_closed" }
                return result
            }
            "sync.localCreateDirectory" -> {
                require(folderId != null && (request.keys == setOf("path", "name") ||
                    request.keys == setOf("path", "cancel") && request["cancel"] == JsonPrimitive(true))) { "invalid_request" }
                require((request["path"] as? JsonPrimitive)?.isString == true &&
                    ("name" !in request || (request["name"] as? JsonPrimitive)?.isString == true)) { "invalid_request" }
                val selected = Parent(folderId, request.getValue("path").jsonPrimitive.content)
                check(parent.compareAndSet(selected, null)) { "sync_location_required" }
                if ("cancel" in request) return buildJsonObject { put("cancelled", true) }
                val name = request.getValue("name").jsonPrimitive.content
                requireSyncDirectoryName(name)
                return target.createDirectory(selected.ticket, name)
            }
            "sync.localSetLocation" -> {
                require(folderId!=null && request.keys-"previousMarker"==setOf("path","acceptExistingFiles")) {"invalid_request"}
                return target.setLocation(request.getValue("path").jsonPrimitive.content,request.getValue("acceptExistingFiles").jsonPrimitive.boolean,request["previousMarker"]?.jsonPrimitive?.content)
            }
            "sync.localJoin" -> {
                if ("recoveryTicket" in request) {
                    val choice = review.value as? SyncPhoneReview ?: error("sync_foreign_root")
                    val shared = choice.reply.getValue("local").jsonObject["sharedBinding"] == JsonPrimitive(true)
                    require(folderId != null && choice.reply.getValue("server").jsonObject["folderId"] == JsonPrimitive(folderId) &&
                        choice.ticket != null && request["recoveryTicket"] == JsonPrimitive(choice.ticket) &&
                        (if (shared) request.size == 2 && request["confirmPropagation"] == JsonPrimitive(true)
                        else request.size == 1)) { "invalid_request" }
                    if (shared) requireSharedCapability()
                    check(review.compareAndSet(choice, null)) { "sync_foreign_root" }
                    return requireNotNull(choice.confirm).invoke()
                }
                if (request.isEmpty()) return target.join()
                require(folderId != null && device.supportsSharedFolder &&
                    request.keys == setOf("confirmPropagation") && request["confirmPropagation"] == JsonPrimitive(true)) { "invalid_request" }
                requireSharedCapability()
                return target.joinShared()
            }
            "sync.localScan" -> { require(request.isEmpty()); return target.scan() }
            "sync.localLeave" -> { require(request.isEmpty()); return target.leave() }
            "sync.localFiles" -> {
                require(request.keys == setOf("path", "page")) { "invalid_request" }
                return target.files(request.getValue("path").jsonPrimitive.content,request.getValue("page").jsonPrimitive.int)
            }
            "sync.localImport" -> { require(request.isEmpty());return target.importFile() }
            "sync.localExport", "sync.localRemove" -> {
                require(request.keys == setOf("path")) { "invalid_request" }
                val path=request.getValue("path").jsonPrimitive.content
                return if(method=="sync.localExport")target.exportFile(path) else target.removeFile(path)
            }
            "sync.localPause" -> {
                require(request.keys == setOf("paused")) { "invalid_request" }
                return target.pause(request.getValue("paused").jsonPrimitive.boolean)
            }
        }
        val allowed = when (method) {
            "sync.configure" -> setOf("operationId", "expectedRevision", "location", "acceptExistingFiles") +
                (if ("reuseProof" in raw) setOf("reuseProof") else emptySet())
            "sync.control" -> setOf("operationId", "expectedRevision", "operation")
            "sync.revoke" -> setOf("operationId", "expectedRevision", "enrollmentId")
            else -> error("capability_denied")
        }
        if(method == "sync.configure") require(folderId == null) { "invalid_request" }
        if (method == "sync.configure" && "sharedTicket" in request) {
            val token = request["sharedTicket"] as? JsonPrimitive
            require(device.supportsSharedFolder && token != null && token.isString &&
                token.content.matches(Regex("[0-9a-f]{32}")) && request["confirmPropagation"] == JsonPrimitive(true) &&
                request["acceptExistingFiles"] == JsonPrimitive(true) && request["expectedRevision"] == JsonPrimitive(0) &&
                request.keys == allowed + setOf("sharedTicket", "confirmPropagation")) { "invalid_request" }
            requireSharedCapability()
            return device.configureShared(token.content, JsonObject(request.filterKeys { it in allowed }))
        }
        require(request.keys == allowed) { "invalid_request" }
        // The caller owns a stable operationId. Never replay an ambiguous mutation
        // here; status and the durable server command journal resolve lost responses.
        return wire.call(method, raw, true)
    }
    companion object {
        val PREPARATION_METHODS=setOf("sync.prepare","sync.preparation","sync.cancelPreparation")
        val METHODS = PREPARATION_METHODS + setOf("sync.capability","sync.reviewRoot","sync.localDirectories","sync.localCreateDirectory","sync.localSetLocation","sync.list", "sync.status", "sync.configure", "sync.control", "sync.revoke",
            "sync.localJoin", "sync.localPause", "sync.localScan", "sync.localLeave",
            "sync.localFiles", "sync.localImport", "sync.localExport", "sync.localRemove")
    }
}
