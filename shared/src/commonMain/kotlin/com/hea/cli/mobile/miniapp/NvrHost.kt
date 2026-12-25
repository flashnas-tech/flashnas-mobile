package com.hea.cli.mobile.miniapp

import kotlinx.serialization.json.*
import kotlinx.coroutines.CancellationException

/** Account-bound mapping shared by Android/iOS. JavaScript never receives credentials. */
fun interface NvrWire {
    suspend fun call(method: String, params: JsonObject, mutation: Boolean): JsonObject
}
class NvrHost(private val wire: NvrWire, private val media: MiniHost? = null, updates: com.hea.cli.mobile.client.ServerUpdatesApi? = null, private val tracksDownloads: Boolean = false, private val recordingResults: Boolean = false) : MiniHost {
    private val module = updates?.let { OptionalModuleHost("nvr", wire, it) }
    override suspend fun invoke(operation: String, params: JsonObject): JsonElement {
        if (operation == "context") {
            val user = wire.call("users.me", buildJsonObject {}, false)
            return buildJsonObject { put("editCameraHost", true); put("recordingGallery", tracksDownloads); put("tracksDownloads", tracksDownloads); if (tracksDownloads && recordingResults) put("recordingResults", true); put("preview", false); put("admin", user["role"]?.jsonPrimitive?.content == "admin") }
        }
        if (operation == "media.play" || operation == "transfer.download" || (tracksDownloads && operation in setOf("transfer.downloadStates", "media.thumbnail", "recording.view")))
            return (media ?: error("service_unavailable")).invoke(operation, params)
        if (operation == "fs.list") {
            val target = params["target"]
            return if (target == null) {
                val spaces = wire.call("storage.spaces", buildJsonObject {}, false)
                if (params["includeDevices"]?.jsonPrimitive?.booleanOrNull == true) {
                    val devices = wire.call("facade.storageDevices", buildJsonObject {}, false)
                    JsonObject(spaces + ("devices" to (devices["devices"] ?: JsonArray(emptyList()))))
                } else spaces
            }
            else wire.call("storage.readdir", buildJsonObject {
                put("target", target)
                put("filter", buildJsonObject { put("kinds", JsonArray(listOf(JsonPrimitive("directory")))) })
                put("pagination", buildJsonObject { put("page", params["page"] ?: JsonPrimitive(1)); put("perPage", 50) })
            }, false)
        }
        require(operation == "rpc") { "capability_denied" }
        val method = params["method"]?.jsonPrimitive?.content ?: error("invalid_request")
        require(method in MiniBridge.methods.getValue("nvr")) { "capability_denied" }
        if (method in MODULE_METHODS) return (module ?: error("service_unavailable")).invoke(method.substringAfter('.'), params)
        val request = JsonObject(params.filterKeys { it != "method" })
        if (method == "nvr.cameras.bindDiscovered") {
            val destination = defaultDirectory()
            val camera = wire.call(method, request, true)
            if (camera["destination"] != null && camera["destination"] != JsonNull) return camera
            return wire.call("nvr.cameras.destination", buildJsonObject {
                put("cameraId", camera.getValue("cameraId")); put("destination", destination)
            }, true)
        }
        return wire.call(method, request, method !in setOf("nvr.cameras.list", "nvr.policy.get", "nvr.recordings.list"))
    }

    private suspend fun defaultDirectory(): JsonElement {
        val spaces = wire.call("storage.spaces", buildJsonObject {}, false).getValue("spaces").jsonArray
        val personal = spaces.map { it.jsonObject }.single { it["kind"]?.jsonPrimitive?.content == "personal" && it["writable"]?.jsonPrimitive?.boolean == true }
        require(personal.getValue("roots").jsonArray.any { it.jsonPrimitive.content == "" }) { "permission_denied" }
        val root = buildJsonObject { put("spaceId", personal.getValue("spaceId")); put("path", "") }
        val target = buildJsonObject { put("spaceId", personal.getValue("spaceId")); put("path", "NVR") }
        val directory = try {
            wire.call("storage.mkdir", buildJsonObject { put("parent", root); put("name", "NVR"); put("conflict", "fail") }, true)
        } catch (cancel: CancellationException) { throw cancel }
          catch (failure: Exception) {
            // Also handles a successful creation whose response was lost; never auto-rename.
            try { wire.call("storage.stat", buildJsonObject { put("target", target) }, false) }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { throw failure }
        }
        require(directory["kind"]?.jsonPrimitive?.content == "directory") { "invalid_recording_directory" }
        require(directory["location"] == target) { "invalid_recording_directory" }
        return target
    }
    companion object {
        val MODULE_METHODS = setOf("nvr.capability", "nvr.prepare", "nvr.preparation", "nvr.cancelPreparation")
    }
}

fun nvrFilePath(target: JsonObject): String = com.hea.cli.mobile.client.ServerContract.path(target)

/** Shared Android/iOS validation of the standard FileRef returned by nvr.live.open. */
fun nvrLivePath(target: JsonObject): String = nvrFilePath(target).also(::requireNvrLivePath)

fun requireNvrLivePath(path: String) {
    require(Regex("/spaces/sp_system_cache/files/nvr/live/[A-Za-z0-9_-]{1,160}/[a-f0-9]{32}/index\\.m3u8").matches(path)) {
        "invalid_live_target"
    }
}
