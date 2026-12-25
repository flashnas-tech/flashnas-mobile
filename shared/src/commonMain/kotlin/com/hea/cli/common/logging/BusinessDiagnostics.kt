package com.hea.cli.common.logging

import com.hea.cli.protocol.common.Outcome
import com.hea.cli.protocol.common.ProtocolFailure
import kotlinx.coroutines.CancellationException
import kotlin.random.Random
import kotlin.time.TimeSource

/** Operational boundaries only: callers supply controlled fields, never user content. */
class BusinessDiagnostics(
    private val logger: Logger?,
    private val operation: String,
    context: Map<String, String> = emptyMap(),
    idKey: String = "operationId",
    emitStarted: Boolean = true,
) {
    val id = List(16) { Random.nextInt(256).toString(16).padStart(2, '0') }.joinToString("")
    private val fields = context + (idKey to id)
    private val started = TimeSource.Monotonic.markNow()
    private var stage = "start"
    init { if (emitStarted) event("started") }
    fun stage(value: String, summary: Map<String, String> = emptyMap(), emit: Boolean = true) {
        stage = value
        if (emit) event("stage", summary)
    }
    fun event(name: String, summary: Map<String, String> = emptyMap()) {
        logger?.info("$operation.$name", fields + summary + ("stage" to stage))
    }
    fun warning(name: String, summary: Map<String, String> = emptyMap()) {
        logger?.warn("$operation.$name", fields + summary + ("stage" to stage))
    }
    fun completed(summary: Map<String, String> = emptyMap()) = event("completed", summary + elapsed())
    fun failed(code: String, type: String? = null) {
        logger?.warn("$operation.failed", fields + elapsed() + mapOf("stage" to stage,
            "code" to businessCode(code)) + (type?.let { mapOf("type" to it) } ?: emptyMap()))
    }
    fun cancelled() = event("cancelled", elapsed())
    fun exception(error: Throwable) {
        if (error is CancellationException) cancelled()
        else failed("exception", error::class.simpleName ?: "Exception")
    }
    fun <T> result(result: Outcome<T>, emitSuccess: Boolean = true): Outcome<T> {
        when (result) {
            is Outcome.Success -> if (emitSuccess) completed() else Unit
            is Outcome.Failure -> if (result.reason == ProtocolFailure.Cancelled) cancelled() else failed(businessFailureCode(result.reason))
        }
        return result
    }
    private fun elapsed() = mapOf("durationMs" to started.elapsedNow().inWholeMilliseconds.toString())
}

internal fun businessCode(code: String): String = code.takeIf {
    it.matches(Regex("-?[0-9]{1,8}|[A-Za-z][A-Za-z0-9_]{0,80}"))
} ?: "other"

internal fun businessFailureCode(reason: ProtocolFailure): String = when (reason) {
    ProtocolFailure.Unauthenticated -> "unauthenticated"
    ProtocolFailure.PermissionDenied -> "permission_denied"
    ProtocolFailure.NotFound -> "not_found"
    ProtocolFailure.Conflict -> "conflict"
    ProtocolFailure.InvalidInput -> "invalid_input"
    ProtocolFailure.Unavailable -> "unavailable"
    ProtocolFailure.Timeout -> "timeout"
    ProtocolFailure.Cancelled -> "cancelled"
    is ProtocolFailure.Remote -> businessCode(reason.code)
    is ProtocolFailure.InvalidResponse -> "invalid_response"
    is ProtocolFailure.Unknown -> businessCode(reason.diagnosticCode ?: "unknown")
}

internal suspend fun <T> businessOutcome(logger: Logger?, operation: String,
    context: Map<String, String> = emptyMap(), compactSuccess: Boolean = false, block: suspend (BusinessDiagnostics) -> Outcome<T>): Outcome<T> {
    val trace = BusinessDiagnostics(logger, operation, context, emitStarted = !compactSuccess)
    try { return trace.result(block(trace), emitSuccess = !compactSuccess) }
    catch (error: Exception) { trace.exception(error); throw error }
}
