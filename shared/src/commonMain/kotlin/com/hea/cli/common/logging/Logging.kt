package com.hea.cli.common.logging

import com.hea.cli.common.storage.StorageLocation

enum class LogLevel { TRACE, DEBUG, INFO, WARN, ERROR }

/** Business events are platform-independent; sinks supply timestamps and encoding. */
data class LogEvent(
    val level: LogLevel,
    val component: String,
    val event: String,
    val fields: Map<String, String> = emptyMap(),
    val cause: Throwable? = null,
)

fun interface LogSink {
    /** Runtime sinks report IO failures through a platform fallback; reports must throw. */
    fun write(event: LogEvent)
}

/** An unrotated streaming report, published only after business validation succeeds. */
interface LogReport : LogSink {
    val location: StorageLocation
    fun complete()
    /** Incomplete reports remain distinguishable from completed reports. */
    fun close()
}

interface DiagnosticLogs : LogSink {
    /** IDs must be safe single filename segments. Reports are local and explicitly requested. */
    fun openReport(reportId: String): LogReport
}

/** Inject one logger per business component, as with structured tracing calls. */
class Logger(private val component: String, private val sink: LogSink) {
    fun trace(event: String, fields: Map<String, String> = emptyMap()) =
        emit(LogLevel.TRACE, event, fields)

    fun debug(event: String, fields: Map<String, String> = emptyMap()) =
        emit(LogLevel.DEBUG, event, fields)

    fun info(event: String, fields: Map<String, String> = emptyMap()) =
        emit(LogLevel.INFO, event, fields)

    fun warn(event: String, fields: Map<String, String> = emptyMap()) =
        emit(LogLevel.WARN, event, fields)

    fun error(event: String, fields: Map<String, String> = emptyMap(), cause: Throwable? = null) =
        emit(LogLevel.ERROR, event, fields, cause)

    private fun emit(level: LogLevel, event: String, fields: Map<String, String>, cause: Throwable? = null) {
        require(component.isNotBlank() && event.isNotBlank())
        sink.write(LogEvent(level, component, event, fields, cause))
    }
}
