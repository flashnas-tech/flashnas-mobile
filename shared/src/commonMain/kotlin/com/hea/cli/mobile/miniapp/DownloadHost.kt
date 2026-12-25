package com.hea.cli.mobile.miniapp

import kotlinx.serialization.json.*
import com.hea.cli.mobile.client.*

/** Remote downloads use the account's real server transport and standard PathRef values. */
class DownloadHost(private val wire: NvrWire, private val updates: ServerUpdatesApi? = null) : MiniHost {
    private val module = updates?.let { OptionalModuleHost("remote-downloader", wire, it) }
    private val files = NvrHost(wire)
    override suspend fun invoke(operation: String, params: JsonObject): JsonElement {
        if (operation == "context") return buildJsonObject { put("preview", false) }
        if (operation == "fs.list") return files.invoke(operation, params)
        require(operation == "rpc") { "capability_denied" }
        val method = params["method"]?.jsonPrimitive?.content ?: error("invalid_request")
        require(method in MiniBridge.methods.getValue("download")) { "capability_denied" }
        if (method.startsWith("download.")) return (module ?: error("service_unavailable"))
            .invoke(method.substringAfter('.'), params)
        val result = wire.call(method, JsonObject(params.filterKeys { it != "method" }), method != "remoteDownloader.query")
        if (method == "remoteDownloader.remove" || method == "remoteDownloader.control") {
            val requested = params["taskIds"]?.jsonArray.orEmpty().map { it.jsonPrimitive.content }.toSet()
            val accepted = result.jsonObject["taskIds"]?.jsonArray.orEmpty().map { it.jsonPrimitive.content }.toSet()
            check(accepted.containsAll(requested)) { "operation_not_accepted" }
        }
        return result
    }
    companion object {
        val PREPARATION_METHODS = setOf("download.prepare", "download.preparation", "download.cancelPreparation")
    }
}
