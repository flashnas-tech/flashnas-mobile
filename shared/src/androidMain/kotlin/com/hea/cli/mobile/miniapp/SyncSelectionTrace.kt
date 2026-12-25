package com.hea.cli.mobile.miniapp

import com.hea.cli.common.logging.Logger
import com.hea.cli.mobile.network.AuthRequiredException
import com.hea.cli.mobile.network.RemoteRpcException
import java.io.IOException
import java.util.UUID
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

/** Per bridge call. The random correlation ID is never an enrollment operation or a picker ticket. */
internal class SyncSelectionTrace(private val logger: Logger, private val method: String) :
    AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<SyncSelectionTrace>
    private val operation = UUID.randomUUID().toString()
    private val start = System.nanoTime()
    fun request(method: String, request: String, member: Boolean) {
        if (method !in setOf("sync.status", "sync.configure", "sync.enroll", "sync.capability")) return
        logger.info("sync.selection_request", mapOf("operationId" to operation, "requestId" to request,
            "method" to method, "code" to if (member) "member" else "directory"))
    }
    fun record(code: String, failed: Boolean = false) {
        val values = mapOf("operationId" to operation, "method" to method, "code" to code,
            "durationMs" to ((System.nanoTime() - start) / 1_000_000).toString())
        if (failed) logger.warn("sync.selection", values) else logger.info("sync.selection", values)
    }
}

internal fun phoneSelectionCode(reply: JsonObject): String = when {
    reply["rootConflict"] == JsonPrimitive("occupied") -> "overlap"
    reply["rootConflict"] == JsonPrimitive("mismatch") -> "root_mismatch"
    "rootConflict" in reply -> "source_unverified"
    "registeredFolderId" in reply -> "binding"
    "sharedTicket" in reply -> "shared_verified"
    "previousMarker" in reply -> "marker"
    reply["recovery"] == JsonPrimitive("start") -> "retained"
    reply["recovery"] == JsonPrimitive("authorize") -> "authorization_needed"
    reply["recovery"] == JsonPrimitive("receipt") -> "receipt_needed"
    reply["local"] is JsonObject -> "member_verified"
    "directories" in reply -> "browse"
    else -> "completed"
}

internal fun MiniHost.tracePhoneSelection(logger: Logger, resume: () -> Unit) = MiniHost { operation, params ->
    val method = (params["method"] as? JsonPrimitive)?.content
    val step = when (method) {
        "sync.localDirectories" -> if ("folderId" in params) "browse_detail" else "browse_add"
        "sync.status" -> if ("reviewPhonePath" in params) "verify_selection" else null
        "sync.localSetLocation" -> "bind"
        "sync.localJoin" -> if ("recoveryTicket" in params) "confirm_selection" else "join"
        "sync.configure" -> if ("sharedTicket" in params) "confirm_shared" else null
        else -> null
    }
    if (operation != "rpc" || method == null || step == null) return@MiniHost invoke(operation, params)
    val trace = SyncSelectionTrace(logger, method)
    trace.record(step)
    try {
        val result = withContext(trace) { this@tracePhoneSelection.invoke(operation, params) }
        val code = phoneSelectionCode(result.jsonObject)
        trace.record(code, code in setOf("overlap", "root_mismatch", "source_unverified"))
        if (step == "confirm_selection") resume()
        result
    } catch (cancel: CancellationException) {
        trace.record("cancelled")
        throw cancel
    } catch (failure: Exception) {
        val reason = when {
            failure is AuthRequiredException || failure is RemoteRpcException && failure.code == "1001" -> "authentication_required"
            failure is RemoteRpcException && failure.code == "1008" -> "temporarily_unavailable"
            failure is RemoteRpcException -> "rejected"
            failure is SyncRevisionConflict -> "revision_conflict"
            failure is IOException -> "temporarily_unavailable"
            failure.message in setOf("authentication_required","permission_denied","session_closed",
                "sync_storage_permission_required","sync_foreign_root","sync_identity_changed","sync_root_changed",
                "sync_state_invalid","online_required") -> requireNotNull(failure.message)
            else -> "unverified"
        }
        trace.record(reason, true)
        if (reason == "authentication_required") error(reason)
        if (step == "verify_selection" && reason !in setOf("session_closed","online_required","permission_denied")) {
            buildJsonObject { put("recoveryIssue", if (reason == "temporarily_unavailable" || reason == "sync_state_invalid") "temporary" else "mismatch") }
        } else throw failure
    }
}
