package com.hea.cli.common.logging

import android.content.Context
import android.util.Log
import com.hea.cli.common.storage.StorageLocation
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.time.Instant

/** App-scoped, private, no-backup files. Inject this sink into shared business components. */
class AndroidDiagnosticLogs(context: Context) : DiagnosticLogs {
    private val root = File(context.noBackupFilesDir, "mobile-client/app/diagnostics")
    private val runtime = File(root, "logs")
    private val reports = File(root, "reports")
    private val lock = Any()
    private val activeReports = mutableSetOf<File>()

    override fun write(event: LogEvent) {
        if (event.level < LogLevel.DEBUG) return
        try {
            val encoded = encode(event)
            val priority = when (event.level) {
                LogLevel.TRACE -> Log.VERBOSE
                LogLevel.DEBUG -> Log.DEBUG
                LogLevel.INFO -> Log.INFO
                LogLevel.WARN -> Log.WARN
                LogLevel.ERROR -> Log.ERROR
            }
            // Reuse sanitized fields and stack, and emit before file IO so failures stay visible.
            Log.println(priority, LOGCAT_TAG, encoded.trimEnd('\n'))
            val bytes = encoded.toByteArray(Charsets.UTF_8)
            synchronized(lock) {
                ensureDirectory(runtime)
                val current = File(runtime, "runtime.jsonl")
                if (current.length() + bytes.size > MAX_LOG_BYTES) rotate(current)
                FileOutputStream(current, true).use { it.write(bytes) }
                if (isLifecycleDiagnostic(event.event)) {
                    val lifecycle = File(runtime, "lifecycle.jsonl")
                    if (lifecycle.length() + bytes.size > LIFECYCLE_LOG_BYTES) rotate(lifecycle, "lifecycle", 1)
                    FileOutputStream(lifecycle, true).use { it.write(bytes) }
                }
            }
        } catch (error: Exception) {
            // Runtime logging must not fail a transfer or scan, but must expose sink failure.
            Log.e(LOGCAT_TAG, "runtime log write failed (${error.javaClass.simpleName})")
        }
    }

    override fun openReport(reportId: String): LogReport = synchronized(lock) {
        require(reportId.matches(Regex("[A-Za-z0-9_-]{1,100}"))) { "unsafe report id" }
        ensureDirectory(reports)
        val partial = File(reports, "$reportId.incomplete.jsonl")
        val complete = File(reports, "$reportId.complete.jsonl")
        check(!complete.exists() && partial.createNewFile()) { "report id already exists" }
        activeReports.add(partial)
        try {
            FileReport(partial, complete)
        } catch (error: Exception) {
            activeReports.remove(partial)
            throw error
        }
    }

    private inner class FileReport(private val partial: File, private val completed: File) : LogReport {
        private val output = FileOutputStream(partial, true)
        private val writer: BufferedWriter = output.bufferedWriter(Charsets.UTF_8)
        private var closed = false
        private var published = false
        private var rows = 0L
        override val location: StorageLocation
            get() = StorageLocation(if (published) completed.absolutePath else partial.absolutePath)

        @Synchronized
        override fun write(event: LogEvent) {
            check(!closed) { "report is closed" }
            writer.write(encode(event))
            rows++
            if (rows % 1000L == 0L) writer.flush()
        }

        @Synchronized
        override fun complete() {
            check(!closed) { "report is closed" }
            writer.flush()
            output.fd.sync()
            writer.close()
            closed = true
            if (!partial.renameTo(completed)) throw IOException("cannot publish report")
            published = true
        }

        @Synchronized
        override fun close() {
            try {
                if (!closed) {
                    closed = true
                    writer.close()
                }
            } finally {
                synchronized(lock) {
                    activeReports.remove(partial)
                    // Delete whole old reports only after scanning ends, never rotate active details.
                    val retained = reports.listFiles()?.filter {
                        it !in activeReports && it.extension == "jsonl"
                    }?.sortedByDescending { it.lastModified() }.orEmpty()
                    retained.drop(RETAINED_REPORTS).forEach {
                        if (!it.delete()) Log.w(LOGCAT_TAG, "old report cleanup failed")
                    }
                }
            }
        }
    }

    private fun rotate(current: File, stem: String = "runtime", archives: Int = LOG_ARCHIVES) {
        val oldest = File(runtime, "$stem.$archives.jsonl")
        if (oldest.exists() && !oldest.delete()) throw IOException("cannot remove old runtime log")
        for (index in archives - 1 downTo 1) {
            val from = File(runtime, "$stem.$index.jsonl")
            if (from.exists() && !from.renameTo(File(runtime, "$stem.${index + 1}.jsonl"))) {
                throw IOException("cannot rotate runtime log")
            }
        }
        if (current.exists() && !current.renameTo(File(runtime, "$stem.1.jsonl"))) {
            throw IOException("cannot rotate current runtime log")
        }
    }

    private fun ensureDirectory(directory: File) {
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("cannot create log directory")
    }

    private fun encode(event: LogEvent): String = buildString {
        append("{\"timestamp\":").append(json(Instant.now().toString()))
        append(",\"level\":").append(json(event.level.name))
        append(",\"component\":").append(json(event.component))
        append(",\"event\":").append(json(event.event))
        append(",\"fields\":{")
        event.fields.entries.forEachIndexed { index, (key, value) ->
            if (index > 0) append(',')
            append(json(key)).append(':')
            // Credentials must never be logged by callers; this is a secondary safeguard.
            val sensitive = key.lowercase().replace("_", "").replace("-", "")
            append(json(if (sensitive in SECRET_FIELDS) "[REDACTED]" else value))
        }
        append('}')
        event.cause?.let { cause ->
            // No raw exception message: HTTP exceptions may contain authenticated URLs.
            append(",\"errorType\":").append(json(cause.javaClass.name))
            append(",\"stack\":").append(json(cause.stackTrace.joinToString("\n")))
        }
        append("}\n")
    }

    private fun json(value: String): String = buildString {
        append('"')
        value.forEach { char ->
            when (char) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (char.code < 32) append("\\u" + char.code.toString(16).padStart(4, '0')) else append(char)
            }
        }
        append('"')
    }

    private companion object {
        const val LOGCAT_TAG = "MobileClientLogs"
        const val LIFECYCLE_LOG_BYTES = 256L * 1024L
        const val MAX_LOG_BYTES = 1024L * 1024L
        const val LOG_ARCHIVES = 3
        const val RETAINED_REPORTS = 3
        val SECRET_FIELDS = setOf("token", "accesstoken", "refreshtoken", "accesscode", "password", "authorization", "cookie", "secret", "buildmaterial", "proof", "signature", "activationcode", "passwordverifier")
    }
}
