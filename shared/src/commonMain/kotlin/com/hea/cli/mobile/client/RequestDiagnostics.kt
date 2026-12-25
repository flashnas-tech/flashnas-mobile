package com.hea.cli.mobile.client

import com.hea.cli.common.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlin.time.TimeSource

/** Safe metadata only: never pass request/response bodies, URLs, credentials or error messages. */
internal fun diagnosticCode(value: String): String = value.takeIf {
    it.matches(Regex("-?[0-9]{1,8}|[A-Za-z][A-Za-z0-9_]{0,80}"))
} ?: "unknown_error"

internal class RequestDiagnostics(
    private val logger: Logger,
    requestId: String,
    method: String,
    target: String,
    context: Map<String,String> = emptyMap(),
) {
    private val started = TimeSource.Monotonic.markNow()
    private val base = context + mapOf("requestId" to requestId, "method" to method, "target" to target)
    fun started() = logger.info("request.started", base)
    fun received(status: Int) = logger.info("request.received", base + mapOf("httpStatus" to status.toString(), "durationMs" to elapsed()))
    fun completed(summary: Map<String,String> = emptyMap()) = logger.info("request.completed", base + summary + mapOf("durationMs" to elapsed()))
    fun failed(error: Throwable, code: String? = null) {
        val fields=base + mapOf("durationMs" to elapsed(), "type" to diagnosticCode(error::class.simpleName ?: "Exception"),
            "code" to diagnosticCode(code ?: (error as? ClientException)?.detail?.takeIf { it.isNotEmpty() } ?: (error as? ClientException)?.code ?: "transport_failed"))
        if(error is CancellationException) logger.info("request.cancelled",fields) else logger.warn("request.failed",fields)
    }
    private fun elapsed()=started.elapsedNow().inWholeMilliseconds.coerceAtLeast(0).toString()
}
