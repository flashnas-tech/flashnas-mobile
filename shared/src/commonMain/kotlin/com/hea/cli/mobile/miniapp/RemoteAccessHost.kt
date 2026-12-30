package com.hea.cli.mobile.miniapp

import com.hea.cli.mobile.client.ClientException
import com.hea.cli.mobile.client.ServerUpdatesApi
import com.hea.cli.mobile.client.fields
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

/** A complete NAS RPC rejection, distinct from a lost transport response. Never carries prose. */
class RemoteAccessRejected : Exception("operation_failed")

/** One captured NAS/account session. Secrets exist only in the current request, never saved views. */
internal class RemoteAccessHost(private val wire: AccessWire, private val deviceId: String,
    private val updates: ServerUpdatesApi?, private val cloudflare: CloudflareTokenSealer? = null) {
    private val lock = Mutex()
    private val preparations = mutableMapOf<String, ComponentPreparationHost>()
    private var last: JsonObject? = null
    private var uncertain = false
    private var stoppingProvider: String? = null
    private var previousOperation: String? = null

    suspend fun invoke(method: String, params: JsonObject): JsonObject = lock.withLock {
        require(method in METHODS) { "capability_denied" }
        if (method in PREPARATION_METHODS) return@withLock prepare(method, params)
        if (method == "remote.view") {
            require(params.keys == setOf("method")) { "invalid_request" }
            return@withLock refresh()
        }
        require(params.keys.all { it in if(method == "remote.configure")
            setOf("method", "provider", "token", "address", "autoStart", "retryBinding") else setOf("method", "provider") }) { "invalid_request" }
        check(!uncertain) { "operation_pending" }
        val before = read()
        check(before.boolean("canManage")) { "permission_denied" }
        check(before.optionalText("pending") == null) { "operation_pending" }
        val request = if(method == "remote.disable") {
            val provider = params.requiredText("provider")
            require(provider in PROVIDERS) { "invalid_request" }
            fields("provider" to provider)
        } else configuration(params, before)
        stoppingProvider = if (method == "remote.disable") request.requiredText("provider") else null
        previousOperation = before.optionalText("operationId")
        uncertain = true // Even coroutine cancellation cannot make a sent control safe to replay.
        try {
            val response = sanitize(wire.call(if(method == "remote.configure") "remoteAccessor.configure" else "remoteAccessor.disable", request, true))
            uncertain = false
            last = response
            present(response)
        } catch(error: Exception) {
            val code = (error as? ClientException)?.code ?: error.message
            if (error is RemoteAccessRejected || code in setOf("permission_denied", "authentication_required", "unauthenticated"))
                uncertain = false
            critical(error)
            refresh(failed = true)
        }
    }
    private suspend fun configuration(params: JsonObject, view: JsonObject): JsonObject {
        val provider = params.requiredText("provider").also { require(it in PROVIDERS) { "invalid_request" } }
        val row = view.provider(provider)
        check(row.boolean("available")) { "service_unavailable" }
        check(row.boolean("installed")) { "component_required" }
        check((row.optionalLong("retryAfterMillis") ?: 0) == 0L) { "rate_limited" }
        val auto = params["autoStart"]?.let { (it as? JsonPrimitive)?.booleanOrNull }
        require(auto != null) { "invalid_request" }
        if (provider == "cloudflare") {
            val sealer = cloudflare ?: error("server_upgrade_required")
            check(row.optionalText("cloudflareOrigin") != null) { "server_upgrade_required" }
            require("address" !in params && "retryBinding" !in params) { "invalid_request" }
            val request = fields("provider" to provider, "autoStart" to auto)
            if ("token" !in params) {
                require(row.boolean("configured")) { "invalid_request" }
                return request
            }
            val input = params.optionalText("token")
            require(input != null && ManagedCloudflare.validToken(input)) { "invalid_request" }
            // Challenge allocation is not replayable. Failure here has not sent a configuration.
            val envelope = try {
                val challenge = wire.call("remoteAccessor.cloudflareKey", fields("expectedDeviceId" to deviceId), true)
                sealer.seal(challenge, input, auto)
            } catch (error: Exception) {
                critical(error)
                error("service_unavailable")
            }
            return JsonObject(request + ("cloudflareToken" to envelope))
        }
        val token = params.optionalText("token")?.trim()?.takeIf { it.isNotEmpty() }
        val address = params.optionalText("address")?.trim()
        val retry = params["retryBinding"]?.let { (it as? JsonPrimitive)?.booleanOrNull ?: error("invalid_request") } ?: false
        require(token == null || provider in setOf("zeronews", "ngrok") && token.length <= 16384 && token.none { it.isISOControl() }) { "invalid_request" }
        require(address == null || provider == "custom") { "invalid_request" }
        require(!retry || provider == "zeronews") { "invalid_request" }
        if(provider == "ngrok") require(token == null || token.none { it.isWhitespace() }) { "invalid_request" }
        if(provider in setOf("zeronews", "ngrok")) require(token != null || row.boolean("configured")) { "invalid_request" }
        if(provider == "custom") require(address != null && address.length <= 4096 && address.isNotBlank()) { "invalid_request" }
        return fields("provider" to provider, "token" to token, "address" to address, "autoStart" to auto, "retryBinding" to retry)
    }
    private suspend fun prepare(method: String, params: JsonObject): JsonObject {
        require(params.keys == setOf("method", "provider")) { "invalid_request" }
        val provider = params.requiredText("provider")
        require(provider in COMPONENTS) { "invalid_request" }
        val api = updates ?: error("service_unavailable")
        val host = preparations.getOrPut(provider) {
            ComponentPreparationHost(api, beforePrepare = {
                check(!uncertain) { "operation_pending" }
                check(read().optionalText("pending") == null) { "operation_pending" }
            }) {
                val view = read()
                val row = view.provider(provider)
                check(row.boolean("available")) { "service_unavailable" }
                check(provider != "cloudflare" || row.optionalText("cloudflareOrigin") != null) { "server_upgrade_required" }
                val id = row.optionalText("componentId") ?: error("service_unavailable")
                check(id in COMPONENTS.getValue(provider)) { "service_unavailable" }
                PreparationCapability(id, row.boolean("installed"), view.boolean("canManage"))
            }
        }
        return host.invoke(when(method) {
            "remote.prepare" -> PreparationAction.PREPARE
            "remote.preparation" -> PreparationAction.OBSERVE
            else -> PreparationAction.CANCEL
        }, fields("method" to method))
    }
    private suspend fun read(): JsonObject = sanitize(wire.call("remoteAccessor.view", fields(), false)).also { last = it }
    private suspend fun refresh(failed: Boolean = false): JsonObject = try {
        val view = read()
        var operationFailed = failed
        if (uncertain && view.optionalText("pending") == null) {
            val provider = stoppingProvider
            if (provider != null) {
                val channel = view.getValue("channels").jsonObject[provider]?.jsonObject
                if (channel != null) {
                    val stopFailed = channel.optionalText("connectionFailure") == "stopFailed" ||
                        channel.optionalText("lastFailure") == "stopFailed"
                    val rejected = view.optionalText("operationId")?.let { it != previousOperation } == true &&
                        view.optionalText("lastFailureProvider") == provider && view.optionalText("lastFailure") != null
                    if (rejected || stopFailed || (!channel.boolean("enabled") && !channel.boolean("autoStart") && channel["active"] == JsonNull)) {
                        uncertain = false
                        operationFailed = rejected || stopFailed
                    }
                }
            } else if (view.optionalText("operationId")?.let { it != previousOperation } == true) {
                uncertain = false
            }
        }
        present(view, failed = operationFailed)
    } catch(error: Exception) {
        critical(error)
        present(last ?: error("service_unavailable"), reachable = false, failed = failed)
    }
    private fun present(view: JsonObject, reachable: Boolean = true, failed: Boolean = false): JsonObject {
        val manage = reachable && view.boolean("canManage")
        val idle = manage && !uncertain && view.optionalText("pending") == null
        val providers = view.getValue("providers").jsonArray.map { value ->
            val row = value.jsonObject
            val channel = view.getValue("channels").jsonObject[row.requiredText("provider")]?.jsonObject
            val supported = row.requiredText("provider") != "cloudflare" || row.optionalText("cloudflareOrigin") != null
            JsonObject(row + fields("canDisable" to (idle && channel != null && (channel.boolean("enabled") || channel.optionalText("connectionFailure") == "stopFailed")),
                "canConfigure" to (idle && supported && row.boolean("available") && row.boolean("installed") && (row.optionalLong("retryAfterMillis") ?: 0) == 0L),
                "canPrepare" to (idle && supported && row.boolean("available") && !row.boolean("installed") &&
                    row.requiredText("provider") in COMPONENTS && updates != null)))
        }
        return JsonObject(view + fields(
            "reachable" to reachable, "canManage" to manage,
            "canDisable" to (idle && view.boolean("enabled")),
            "providers" to JsonArray(providers),
            "uncertain" to uncertain, "operationFailed" to failed))
    }
    private fun sanitize(raw: JsonObject): JsonObject {
        val providers = (raw["providers"] as? JsonArray)?.map { item ->
            val row = item as? JsonObject ?: error("invalid_response")
            val provider = row.requiredText("provider")
            check(provider in PROVIDERS) { "invalid_response" }
            val component = row.optionalText("componentId")
            check(if(provider in COMPONENTS) component in COMPONENTS.getValue(provider) else component == null) { "invalid_response" }
            val origin = if (provider == "cloudflare" && cloudflare != null)
                (row["cloudflareOrigin"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf(ManagedCloudflare::validOrigin)
            else null
            fields("provider" to provider, "componentId" to component, "available" to row.boolean("available"),
                "cloudflareOrigin" to origin,
                "installed" to row.boolean("installed"), "configured" to row.boolean("configured"),
                "retryAfterMillis" to (row.optionalLong("retryAfterMillis") ?: 0).also { check(it >= 0) { "invalid_response" } })
        } ?: error("invalid_response")
        val ids = providers.map { it.requiredText("provider") }.toSet()
        check(ids.containsAll(PROVIDERS - "cloudflare") && providers.size == ids.size) { "invalid_response" }
        val selected = raw.optionalText("selected").also { check(it == null || it in PROVIDERS) { "invalid_response" } }
        val pending = raw.optionalText("pending").also { check(it == null || it in PROVIDERS) { "invalid_response" } }
        val active = raw["active"].takeUnless { it == null || it == JsonNull }?.let {
            val row = it as? JsonObject ?: error("invalid_response")
            check(row.requiredText("deviceId") == deviceId) { "identity_mismatch" }
            check(row.requiredText("provider") == selected) { "identity_mismatch" }
            val url = row.optionalText("url")
            check(if (selected == "tailcat") url == null else !url.isNullOrBlank()) { "invalid_response" }
            if (selected == "cloudflare") check(url != null && ManagedCloudflare.validPublicUrl(url)) { "invalid_response" }
            fields("provider" to selected, "url" to url, "deviceId" to deviceId)
        }
        val channels = (raw["channels"] as? JsonObject ?: error("invalid_response")).mapValues { (kind,value) ->
            check(kind in PROVIDERS) { "invalid_response" }
            val row = value as? JsonObject ?: error("invalid_response")
            val endpoint = row["active"].takeUnless { it == null || it == JsonNull }?.let {
                val entry = it as? JsonObject ?: error("invalid_response")
                check(entry.requiredText("deviceId") == deviceId && entry.requiredText("provider") == kind) { "identity_mismatch" }
                val url = entry.optionalText("url")
                check(if(kind == "tailcat") url == null else !url.isNullOrBlank()) { "invalid_response" }
                if (kind == "cloudflare") check(url != null && ManagedCloudflare.validPublicUrl(url)) { "invalid_response" }
                fields("provider" to kind,"url" to url,"deviceId" to deviceId)
            }
            fields("enabled" to row.boolean("enabled"),"autoStart" to row.boolean("autoStart"),"active" to endpoint,
                "activeObservedAt" to row.optionalLong("activeObservedAt"),"observedAt" to row.optionalLong("observedAt"),
                "lastFailure" to failure(row,"lastFailure"),"connectionFailure" to failure(row,"connectionFailure"))
        }
        return fields("channels" to JsonObject(channels),"canManage" to raw.boolean("canManage"), "selected" to selected,
            "enabled" to raw.boolean("enabled"), "autoStart" to raw.boolean("autoStart"), "pending" to pending,
            "active" to active, "customAddress" to raw.optionalText("customAddress"), "activeObservedAt" to raw.optionalLong("activeObservedAt"),
            "operationId" to raw.optionalText("operationId"), "lastFailure" to failure(raw,"lastFailure"),
            "lastFailureProvider" to raw.optionalText("lastFailureProvider").also { check(it == null || it in PROVIDERS) { "invalid_response" } },
            "connectionFailure" to failure(raw,"connectionFailure"), "observedAt" to raw.optionalLong("observedAt"),
            "providers" to JsonArray(providers))
    }
    private fun failure(row:JsonObject,key:String):String? = row.optionalText(key)?.let { if(it in FAILURES) it else "providerUnavailable" }
    private fun critical(error: Exception) {
        if(error is CancellationException) throw error
        val code = (error as? ClientException)?.code ?: error.message
        if(code in setOf("session_closed", "authentication_required", "unauthenticated", "permission_denied", "identity_mismatch", "invalid_response", "consent_required")) throw error
    }
    private fun JsonObject.provider(id:String):JsonObject = getValue("providers").jsonArray.map { it.jsonObject }.single { it.requiredText("provider") == id }
    private fun JsonObject.boolean(key:String):Boolean = (get(key) as? JsonPrimitive)?.booleanOrNull ?: error("invalid_response")
    private fun JsonObject.requiredText(key:String):String = optionalText(key) ?: error("invalid_response")
    private fun JsonObject.optionalText(key:String):String? = get(key).let {
        if(it == null || it == JsonNull) null else (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content ?: error("invalid_response")
    }
    private fun JsonObject.optionalLong(key:String):Long? = get(key).let {
        if(it == null || it == JsonNull) null else (it as? JsonPrimitive)?.longOrNull ?: error("invalid_response")
    }
    companion object {
        val PROVIDERS = setOf("zeronews", "tailcat", "cloudflare", "ngrok", "custom")
        private val COMPONENTS = mapOf("zeronews" to setOf("zeronews-official"), "cloudflare" to setOf("cloudflared"), "ngrok" to setOf("ngrok"), "tailcat" to setOf("tailcat"))
        private val FAILURES = setOf("componentMissing", "componentInvalid", "configurationRequired", "invalidAddress", "portOccupied", "providerUnavailable", "providerNotReady", "identityMismatch", "responseInvalid", "rateLimited", "gatewayRejected", "cancelled", "unsupported", "stateSaveFailed", "auditUnavailable", "stopFailed")
        val PREPARATION_METHODS = setOf("remote.prepare", "remote.preparation", "remote.cancelPreparation")
        val METHODS = PREPARATION_METHODS + setOf("remote.view", "remote.configure", "remote.disable")
    }
}
