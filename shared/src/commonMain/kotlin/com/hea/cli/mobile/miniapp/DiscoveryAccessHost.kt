package com.hea.cli.mobile.miniapp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import kotlin.random.Random

/** Account-bound NAS adapter. Cloud credentials and device identity never come from the page. */
class AccessWriteRejected(val code: String) : Exception(when(code) {
    "1001" -> "authentication_required"; "1002" -> "permission_denied"; "1005" -> "revision_conflict"; else -> "invalid_request"
})

internal class DiscoveryAccessHost(private val wire: AccessWire) {
    private val lock = Mutex()
    private val empty = buildJsonObject {}
    private var pending: String? = null
    private suspend fun read() = wire.call("cloudDiscovery.get", empty, false)
    private suspend fun reconcile(): Boolean {
        val id = pending ?: return true
        val receipt = wire.call("cloudDiscovery.operation", buildJsonObject { put("operationId", id) }, false)
        if (receipt["operationId"]?.jsonPrimitive?.contentOrNull != id) return false
        pending = null
        return true
    }
    private fun result(config: JsonObject, uncertain: Boolean = false) = buildJsonObject {
        put("name", config["name"] ?: JsonPrimitive(""))
        put("enabled", config["enabled"] ?: JsonPrimitive(false))
        put("revision", config["revision"] ?: JsonPrimitive(0))
        put("uncertain", uncertain)
    }
    suspend fun invoke(method: String, params: JsonObject): JsonObject = lock.withLock {
        if (method == "access.get") {
            val resolved = reconcile()
            return@withLock result(read(), !resolved)
        }
        check(reconcile()) { "operation_pending" }
        val before = read()
        val revision = before["revision"]?.jsonPrimitive?.longOrNull ?: 0
        val expected = params["revision"]?.jsonPrimitive?.longOrNull
        require(expected != null && expected >= 0) { "invalid_request" }
        check(expected == revision) { "revision_conflict" }
        val name = if (method == "access.disable") before["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
            else params["name"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        val minimum = if (params["localServerName"] == JsonPrimitive(true)) 3 else 4
        require(name.length in minimum..64 && name.all { it in 'a'..'z' || it in '0'..'9' || it == '-' }) { "invalid_request" }
        val enabled = if (method == "access.disable") false else
            requireNotNull(params["enabled"]?.jsonPrimitive?.booleanOrNull) { "invalid_request" }
        val id = List(32) { "0123456789abcdef"[Random.nextInt(16)] }.joinToString("")
        val request = buildJsonObject {
            put("operationId", id); put("expectedRevision", expected); put("name", name); put("enabled", enabled)
        }
        pending = id
        try {
            val configured = wire.call("cloudDiscovery.configure", request, true)
            pending = null
            result(configured)
        } catch (e: CancellationException) { throw e }
        catch (e: AccessWriteRejected) { pending = null; throw e }
        catch (e: Exception) {
            // Never replay a write after an unknown response. A receipt confirms this operation only.
            val resolved = reconcile()
            result(read(), !resolved)
        }
    }
}
