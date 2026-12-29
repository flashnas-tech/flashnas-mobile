package com.hea.cli.mobile.client

import kotlinx.serialization.json.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal class ClientCloud(private val platform: FeedbackPlatform, endpoint: String, rawMaterial: String, private val checkContext: suspend () -> Unit = {}) {
    private val root: String
    private val rpcPath: String
    private val apiPath: String
    private val material = Json.parseToJsonElement(rawMaterial).jsonObject
    private val isFlashNas = material.text("product") == "flashnas"
    val version = material.text("version")
    init {
        val match = Regex("https?://[^/?#@\\s]+(/[^?#\\s]+)").matchEntire(endpoint) ?: fail("invalid_address")
        rpcPath = match.groupValues[1]
        if (rpcPath.endsWith("/")) fail("invalid_address")
        root = endpoint.removeSuffix(rpcPath)
        apiPath = rpcPath.substringBeforeLast('/')
        for (key in listOf("keyId", "product", "platform", "architecture")) requireIdentifier(material.text(key))
        if (material.text("version").isBlank() || material.text("version").length > 80) fail("feedback_material_missing")
        if (!material.text("buildMaterial").matches(Regex("[a-f0-9]{64}"))) fail("feedback_material_missing")
    }
    suspend fun resolve(name: String, normalize: (String, Boolean) -> String): List<ClientEndpoint> = resolve(name, null, normalize)
    suspend fun resolve(name: String, expectedDeviceId: String?, normalize: (String, Boolean) -> String): List<ClientEndpoint> {
        if (name.isBlank()) fail("missing_access")
        register()
        val result = call("discovery.resolve", fields("name" to name.trim(), "expectedDeviceId" to expectedDeviceId))
        // Finish on the original Cloud, but never publish stale candidates after a switch.
        checkContext()
        if (expectedDeviceId != null && result.text("deviceId") != expectedDeviceId) fail("identity_mismatch")
        return decodeQuickAccess(result, platform.now(), normalize)
    }
    /** Only legacy products bind distribution to a registered installation. */
    suspend fun distribution(method: String, params: JsonObject): JsonObject {
        if (method !in distributionMethods) fail("invalid_params")
        if (!isFlashNas) register()
        return call(method, params)
    }
    suspend fun register() {
        val result = call("device.register", fields("name" to "", "acquisitionSource" to null))
        if (result.text("id") != platform.installationId() || result.text("clientKind") != "mobileHost" || result.text("product") != material.text("product")) fail("identity_mismatch")
        call("device.reportClient", fields("version" to material.text("version"), "osVersion" to platform.osVersion(), "manufacturer" to platform.manufacturer(), "model" to platform.model(), "reportedAt" to platform.now()))
    }
    suspend fun discoverNative(name: String, expectedDeviceId: String? = null): DiscoveredTailcatConnection? = null
    /** One discovery attempt binds HTTP and native candidates to the same NAS identity. */
    suspend fun discoverServer(name: String, normalize: (String, Boolean) -> String): DiscoveredServer = discoverServer(name, normalize) { null }
    suspend fun discoverServer(name: String, normalize: (String, Boolean) -> String,
        localConnection: suspend (String) -> DiscoveredTailcatConnection?): DiscoveredServer {
        currentCoroutineContext().ensureActive(); checkContext()
        if (name.isBlank()) fail("missing_access")
        register()
        val response = call("discovery.resolve", fields("name" to name.trim()), strictEnvelope = true)
        currentCoroutineContext().ensureActive(); checkContext()
        val deviceId = (response["deviceId"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?.also(::requireIdentifier) ?: fail("invalid_response")
        val endpoints = response["endpoints"] as? JsonArray ?: fail("invalid_response")
        if (endpoints.any { it !is JsonObject }) fail("invalid_response")
        val http = decodeQuickAccessCandidates(response, platform.now(), normalize)
        val native = localConnection(deviceId)
        currentCoroutineContext().ensureActive(); checkContext()
        return DiscoveredServer(deviceId, http, native, platform.uuid())
    }
    suspend fun call(method: String, params: JsonObject, strictEnvelope: Boolean = false): JsonObject {
        if (isFlashNas && method !in distributionMethods) fail("unavailable")
        return rpc(method, params, strictEnvelope, feedback = false)
    }
    /** Explicit feedback has a submitter. Anonymous catalog reads must never consult that identity. */
    suspend fun feedback(method: String, params: JsonObject): JsonObject {
        if (method !in setOf("feedback.create", "feedback.prepareAttachment")) fail("invalid_params")
        if (!isFlashNas && method == "feedback.create") register()
        return rpc(method, params, strictEnvelope = false, feedback = true)
    }
    private suspend fun rpc(method: String, params: JsonObject, strictEnvelope: Boolean, feedback: Boolean): JsonObject {
        val id = platform.uuid()
        val context=buildMap<String,String> {
            put("targetHash",platform.sha256(root.encodeToByteArray()).take(16))
            (params["test"] as? JsonPrimitive)?.booleanOrNull?.let { put("channel",if(it) "test" else "main") }
            listOf("id","componentId").firstNotNullOfOrNull { (params[it] as? JsonPrimitive)?.content?.takeIf { v -> v in com.hea.cli.mobile.miniapp.MINI_APP_IDS } }?.let { put("miniAppId",it) }
        }
        val trace=RequestDiagnostics(com.hea.cli.common.logging.Logger("mobile.cloud",com.hea.cli.common.logging.LogSink(platform::recordDiagnostic)),id,method,"cloud",context)
        trace.started()
        try {
            val bytes = fields("jsonrpc" to "2.0", "id" to id, "method" to method, "params" to params).toString().encodeToByteArray()
            val response=request("POST",rpcPath,bytes,id,feedback)
            if (strictEnvelope) validateNasRpcEnvelope(response, id)
            if (response.text("id") != id) fail("invalid_response")
            if (response["error"] != null && response["error"] != JsonNull) {
                val error=response["error"] as? JsonObject ?: fail("invalid_response")
                val reason=(error["data"] as? JsonObject)?.text("reason")?.takeIf {
                    it in setOf("INVALID_PARAMS","UNAUTHORIZED","FORBIDDEN","NOT_FOUND","CONFLICT","EXPIRED","RATE_LIMITED","UNAVAILABLE","INTERNAL")
                }
                if (isFlashNas && feedback && reason == "NOT_FOUND" && response["jsonrpc"] == JsonPrimitive("2.0") &&
                    response["result"] == null && error["code"] == JsonPrimitive(-32000))
                    throw ClientException("feedback_retired", reason)
                val code=(error["code"] as? JsonPrimitive)?.content?.let(::diagnosticCode) ?: "remote_error"
                throw ClientException(if(reason in setOf("UNAUTHORIZED","FORBIDDEN") || code in setOf("1001","1002","UNAUTHENTICATED","PERMISSION_DENIED")) "feedback_cloud_rejected" else "feedback_cloud_failed",reason ?: code)
            }
            val result=response.obj("result")
            val summary=buildMap<String,String> {
                (result["items"] as? JsonArray)?.let {put("count",it.size.toString())}
                for(key in listOf("version","label","assignment","reason")) {
                    val value=(result[key] as? JsonPrimitive)?.content ?: continue
                    if(key=="version" && value.matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+"))) put("version",value)
                    if(key in setOf("label","assignment") && value in setOf("main","test","stable")) put("resultChannel",value)
                    if(key=="reason" && value in setOf("ready","paused","noCompatibleRelease","upToDate","noMatchingModule","serverUpgradeRequired","moduleUnavailable")) put("resultReason",value)
                }
                if("recommendation" in result) {
                    val candidate=result["recommendation"] as? JsonObject
                    put("candidate",(candidate!=null).toString())
                    (candidate?.get("version") as? JsonPrimitive)?.content?.takeIf { it.matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+")) }?.let {put("version",it)}
                }
            }
            trace.completed(summary)
            return result
        } catch(error: Exception) {
            trace.failed(error)
            if(error !is kotlinx.coroutines.CancellationException) platform.recordFailure(method,diagnosticCode((error as? ClientException)?.detail?.takeIf {it.isNotEmpty()} ?: (error as? ClientException)?.code ?: "network_unavailable"))
            throw error
        }
    }
    suspend fun uploadFeedback(id: String, bytes: ByteArray): JsonObject {
        requireIdentifier(id)
        if (id == "." || id == ".." || bytes.isEmpty()) fail("invalid_params")
        val requestId=platform.uuid()
        val trace=RequestDiagnostics(com.hea.cli.common.logging.Logger("mobile.cloud",com.hea.cli.common.logging.LogSink(platform::recordDiagnostic)),requestId,"feedback.uploadAttachment","cloud",mapOf("bytes" to bytes.size.toString()))
        trace.started()
        try { return request("PUT", "$apiPath/attachments/$id", bytes,requestId,feedback = true).also {trace.completed()} }
        catch(error:Exception) {trace.failed(error);throw error}
    }
    internal suspend fun downloadProof(url: String): String {
        checkContext()
        if (!url.startsWith(root + "/") || url.contains('?') || url.contains('#') || url.contains('\\')) fail("invalid_address")
        val path = url.removePrefix(root)
        if (!Regex(".*/packages/[A-Za-z0-9_-]+/objects/[0-9]+").matches(path) || path.contains("..") || path.contains('%')) fail("invalid_address")
        return proof("GET", path, byteArrayOf())
    }
    private suspend fun request(method: String, path: String, bytes: ByteArray, requestId: String, feedback: Boolean): JsonObject {
        checkContext()
        return Json.parseToJsonElement(platform.exchangeObserved(root + path, method, proof(method, path, bytes, feedback), bytes,requestId)).jsonObject
    }
    private fun proof(method: String, path: String, bytes: ByteArray, feedback: Boolean = false): String {
        val timestamp = platform.now(); val nonce = platform.uuid(); val installation = if (isFlashNas && !feedback) "anonymous" else platform.installationId()
        val key = material.text("buildMaterial").chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val input = buildProofInput(listOf("flash.material.request.v1", material.text("keyId"), material.text("product"), version, material.text("platform"), material.text("architecture"), installation,
            timestamp.toString(), nonce, method, path, platform.sha256(bytes)))
        val proof = fields("keyId" to material.text("keyId"), "product" to material.text("product"), "version" to version, "platform" to material.text("platform"), "architecture" to material.text("architecture"), "deviceId" to installation,
            "timestamp" to timestamp, "nonce" to nonce, "signature" to platform.hmac(key, input))
        return proof.toString()
    }
}
private val distributionMethods = setOf("catalog.checkUpdate", "catalog.getMiniApp", "catalog.searchMiniApps")

internal fun buildProofInput(values: List<String>): ByteArray {
    val parts = values.map { it.encodeToByteArray() }
    val result = ByteArray(parts.sumOf { 8 + it.size }); var at = 0
    for (part in parts) {
        for (shift in 7 downTo 0) result[at++] = (part.size.toLong() ushr (shift * 8)).toByte()
        part.copyInto(result, at); at += part.size
    }
    return result
}

/** Returned endpoints are only candidates. NAS identity and user login are checked separately. */
internal fun decodeQuickAccess(value: JsonObject, now: Long, normalize: (String, Boolean) -> String): List<ClientEndpoint> =
    decodeQuickAccessCandidates(value, now, normalize).also { if (it.isEmpty()) fail("no_candidates") }

private fun decodeQuickAccessCandidates(value: JsonObject, now: Long, normalize: (String, Boolean) -> String): List<ClientEndpoint> {
    val id = value.text("deviceId").also(::requireIdentifier)
    val resolvedAt = value.number("resolvedAt") ?: fail("invalid_response")
    if (resolvedAt <= 0) fail("invalid_response")
    val result = mutableListOf<ClientEndpoint>()
    for (row in value.rows("endpoints")) {
        // A deadline belongs to the access entitlement, never to address age.
        val validUntil = when (row["validUntil"]) {
            JsonNull -> null
            else -> row.number("validUntil") ?: fail("invalid_response")
        }
        if (validUntil != null && (validUntil <= now || validUntil <= resolvedAt)) continue
        val entry = row.obj("endpoint")
        val lan = when(entry.text("networkScope")) { "lan" -> true; "public" -> false; else -> fail("invalid_response") }
        val route = when(entry.text("routeKind")) {
            "direct" -> com.hea.cli.protocol.common.ConnectionPath.DIRECT
            "relay" -> com.hea.cli.protocol.common.ConnectionPath.RELAY
            else -> fail("invalid_response")
        }
        val address = try { normalize(entry.text("url"), lan) } catch (_: ClientException) { continue }
        val candidate = ClientEndpoint(address, lan, id, route)
        if (result.none { it.address == address && it.connectionPath == route }) result += candidate
    }
    return result
}
