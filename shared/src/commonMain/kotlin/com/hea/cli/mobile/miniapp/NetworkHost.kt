package com.hea.cli.mobile.miniapp

import kotlinx.serialization.json.*

/** Read-only account-bound sharing facts; no arbitrary RPC or credentials. */
class NetworkHost(private val wire: AccessWire) : MiniHost {
    override suspend fun invoke(operation: String, params: JsonObject): JsonElement {
        require(operation == "rpc" && params["method"]?.jsonPrimitive?.content == "network.sharing") { "capability_denied" }
        return wire.call("facade.networkSharing", buildJsonObject {}, false)
    }
}

fun NetworkHost.withOfflineSharing(cache: MiniQueryCache) =
    cache.register("network", "network.sharing", this) { live ->
        buildJsonObject {
            put("serverName", live.getValue("serverName"))
            for (service in listOf("smb", "webdav")) {
                val status = live.getValue(service).jsonObject
                val ready = status["enabled"] == JsonPrimitive(true) && status["ready"] == JsonPrimitive(true)
                put(service, buildJsonObject {
                    put("addresses", if (ready) status.getValue("addresses").jsonArray else JsonArray(emptyList()))
                    if (ready) status["shareName"]?.let { put("shareName", it) }
                })
            }
        }
    }
