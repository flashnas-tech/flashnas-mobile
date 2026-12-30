package com.hea.cli.mobile.miniapp

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*

/** Only named relay operations; credentials remain write-only and are never cached in the WebView. */
fun interface AccessWire {
    suspend fun call(method: String, params: JsonObject, mutation: Boolean): JsonObject
}
class AccessHost(private val wire: AccessWire, updates: com.hea.cli.mobile.client.ServerUpdatesApi? = null,
    deviceId: String? = null, cloudflare: CloudflareTokenSealer? = null) : MiniHost {
    private val remote = deviceId?.let { RemoteAccessHost(wire, it, updates, cloudflare) }
    private val empty = buildJsonObject {}
    private val discovery = DiscoveryAccessHost(wire)
    private val preparation = updates?.let { AccessPreparationHost(wire,it) }
    private fun JsonObject.text(key: String) = get(key)?.jsonPrimitive?.contentOrNull.orEmpty()
    private fun presentation(status: JsonObject, failed: Boolean = false): JsonObject = buildJsonObject {
        put("deviceManagementAvailable", false)
        put("operationFailed", failed)
        put("relay", buildJsonObject {
            val bound = status.text("bindingState") == "bound"
            put("configured", bound)
            for (key in listOf("bindingState", "hasToken", "connected", "enabled", "installed", "errorCode"))
                status[key]?.let { put(key, it) }
            put("auto", status["autoStart"] ?: JsonPrimitive(false))
            put("address", status["publicUrl"] ?: JsonNull)
        })
    }
    // Only filter the presentation. Keep the NAS receipt intact for operation reconciliation.
    private fun JsonObject.visibleRemoteView(): JsonObject {
        val rows = this["providers"] as? JsonArray ?: return this // component preparation receipt
        return buildJsonObject {
            this@visibleRemoteView.forEach { (key, value) -> put(key, value) }
            put("providers", JsonArray(rows.filterNot { it.jsonObject.text("provider") == "cloudflare" }))
            put("channels", JsonObject(this@visibleRemoteView.getValue("channels").jsonObject - "cloudflare"))
            if (text("selected") == "cloudflare") {
                put("selected", JsonNull)
                put("active", JsonNull)
                put("connectionFailure", JsonNull)
                put("autoStart", false)
                put("enabled", false)
                put("canDisable", false)
            }
            if (text("pending") == "cloudflare") put("pending", JsonNull)
            if (text("lastFailureProvider") == "cloudflare") {
                put("lastFailureProvider", JsonNull)
                put("lastFailure", JsonNull)
            }
        }
    }
    override suspend fun invoke(operation: String, params: JsonObject): JsonElement {
        if (operation == "context") return buildJsonObject { put("preview", false) }
        require(operation == "rpc") { "capability_denied" }
        val method = params.text("method")
        if (method in RemoteAccessHost.METHODS) {
            // Cached pages must not be able to prepare, configure or stop a hidden provider.
            require(params.text("provider") != "cloudflare") { "capability_denied" }
            return (remote ?: error("service_unavailable")).invoke(method, params).visibleRemoteView()
        }
        if (method in setOf("access.get", "access.save", "access.disable")) return discovery.invoke(method, params)
        if (method in PREPARATION_METHODS) return (preparation ?: error("service_unavailable")).invoke(method,params)
        require(method in setOf("access.status", "relay.save", "relay.stop")) { "capability_denied" }
        if (method == "access.status") return presentation(wire.call("remoteAccessor.status", empty, false))
        val before = wire.call("remoteAccessor.status", empty, false)
        if(method == "relay.save") check(before["installed"]?.jsonPrimitive?.booleanOrNull == true) { "component_required" }
        val request = if (method == "relay.stop") empty else buildJsonObject {
            if (before.text("bindingState") != "bound") {
                val token = params.text("token").trim()
                require(token.length <= 16384) { "invalid_request" }
                require(token.isNotEmpty() || before["hasToken"]?.jsonPrimitive?.booleanOrNull == true) { "invalid_request" }
                if (token.isNotEmpty()) put("token", token)
                if (params["retryBinding"]?.jsonPrimitive?.booleanOrNull == true) put("retryBinding", true)
            }
            put("autoStart", params["auto"]?.jsonPrimitive?.booleanOrNull ?: before["autoStart"]?.jsonPrimitive?.booleanOrNull ?: false)
        }
        return try {
            presentation(wire.call(if (method == "relay.stop") "remoteAccessor.stop" else "remoteAccessor.start", request, true))
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            // Lost mutation replies are reconciled through status, never by replaying the bind.
            presentation(wire.call("remoteAccessor.status", empty, false), failed = true)
        }
    }
    companion object {
        val REMOTE_METHODS = RemoteAccessHost.METHODS
        val PREPARATION_METHODS = setOf("relay.prepare", "relay.preparation", "relay.cancelPreparation")
    }
}

fun AccessHost.withOfflineName(cache: MiniQueryCache): MiniHost {
    val names = cache.register("access", "access.get", this) { live ->
        JsonObject(live.filterKeys { it in setOf("name", "enabled") })
    }
    return MiniHost { operation, params ->
        if (operation == "rpc" && params == buildJsonObject { put("method", "access.get"); put("connectionOnly", true) })
            buildJsonObject { put("offline", cache.offline()) }
        else names.invoke(operation, params)
    }
}
