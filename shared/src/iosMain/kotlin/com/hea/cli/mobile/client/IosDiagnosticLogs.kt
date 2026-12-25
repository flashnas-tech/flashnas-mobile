@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hea.cli.mobile.client

import com.hea.cli.common.logging.*
import com.hea.cli.mobile.app.*
import platform.Foundation.*

/** Swift supplies only OSLog's formatted output, whose variadic API is not a Kotlin callable. */
fun interface IosConsoleOutput {
    fun emit(level: String, line: String)
}

class IosDiagnosticLogs(
    private val storageBackend: IosPlatformStorage,
    private val console: IosConsoleOutput,
) : IosPlatformServices {
    private val lock = NSRecursiveLock()
    private val allowed =
        setOf(
            "target", "targetHash", "channel", "resultChannel", "previousChannel", "miniAppId", "version", "candidate", "resultReason", "stage", "httpStatus", "type", "revision",
            "operationId", "phase", "previousState", "targetState", "trigger", "eligible", "policyIndex", "sourceIndex", "policies", "queued", "skipped", "nextAttemptAt", "completedBytes", "retrying", "resumable", "published", "payload", "action", "decision",
            "component",
            "scanId",
            "images",
            "videos",
            "albums",
            "records",
            "scope",
            "sessionId",
            "requestId",
            "taskId",
            "method",
            "code",
            "attempt",
            "operation",
            "variant",
            "source",
            "complete",
            "stale",
            "reason",
            "success",
            "count",
            "variantCount",
            "contentBytes",
            "endpointId",
            "kind",
            "bytes",
            "totalBytes",
            "state",
            "durationMs",
            "detail",
            "attached",
            "offsetY",
            "height",
            "viewport",
            "insetTop",
            "bounces",
            "alwaysBounce",
            "refreshControl",
            "refreshing",
            "velocityY",
            "dragging",
            "decelerating",
            "filter",
            "page",
            "sort",
            "descending",
            "includeHidden",
            "foldersFirst",
        )

    override fun storage() = storageBackend.storage()

    override fun readPreferences() = storageBackend.readPreferences()

    override fun writePreferences(value: IosPreferences): Boolean =
        storageBackend.writePreferences(value).also {
            if (!it) event("ios.preferences.write_failed", "WARN", emptyMap())
        }

    override fun write(event: LogEvent) =
        this.event(
            event.event,
            event.level.name,
            event.fields + mapOf("component" to event.component),
        )

    fun event(name: String, level: String, fields: Map<String, String>) {
        lock.lock()
        try {
            val now = NSDate()
            val safe = fields.filterKeys { it in allowed }.mapValues { it.value.take(128) }
            val row =
                AppleIO.json(
                        mapOf(
                            "timestamp" to NSISO8601DateFormatter().stringFromDate(now),
                            "level" to level,
                            "event" to name,
                            "fields" to safe,
                        )
                    )
                    .bytesArray() + byteArrayOf(10)
            console.emit(level, row.decodeToString())
            storageBackend.prepare()
            val format =
                NSDateFormatter().apply {
                    locale = NSLocale(localeIdentifier = "en_US_POSIX")
                    calendar = NSCalendar(calendarIdentifier = NSCalendarIdentifierGregorian)
                    dateFormat = "yyyy-MM-dd"
                }
            val prefix = "runtime-${format.stringFromDate(now)}-"
            var volume =
                logFiles()
                    .filter { it.startsWith(prefix) }
                    .maxOrNull()
                    ?.removeSuffix(".jsonl")
                    ?.takeLast(4)
                    ?.toIntOrNull() ?: 0
            fun path() = "${storageBackend.logs}/$prefix${volume.toString().padStart(4,'0')}.jsonl"
            var file = path()
            var size = if (AppleIO.fm.fileExistsAtPath(file)) AppleIO.size(file) else 0L
            if (size + row.size > 4 * 1024 * 1024) {
                volume++
                file = path()
                size = 0
            }
            if (!AppleIO.fm.fileExistsAtPath(file)) AppleIO.close(AppleIO.openWrite(file))
            val output =
                NSFileHandle.fileHandleForWritingAtPath(file) ?: fail("storage_write_failed")
            try {
                AppleIO.seek(output, size)
                AppleIO.write(output, row)
            } finally {
                AppleIO.close(output)
            }
            var retained = size + row.size
            for (old in
                logFiles()
                    .filter { it.startsWith("runtime-") && "${storageBackend.logs}/$it" != file }
                    .sortedDescending()) {
                val location = "${storageBackend.logs}/$old"
                retained += AppleIO.size(location)
                if (
                    (AppleIO.modified(location) ?: now.timeIntervalSince1970) <
                        now.timeIntervalSince1970 - 7 * 86400 || retained > 64 * 1024 * 1024
                )
                    AppleIO.remove(location)
            }
        } catch (_: Exception) {
            console.emit("ERROR", "ios.log.write_failed")
        } finally {
            lock.unlock()
        }
    }

    private fun logFiles() =
        AppleIO.names(storageBackend.logs).filter {
            (it == "runtime.jsonl" || it.startsWith("runtime.") || it.startsWith("runtime-")) &&
                it.endsWith(".jsonl") &&
                AppleIO.regular("${storageBackend.logs}/$it")
        }

    @Throws(Exception::class)
    fun exportLogs(): String {
        lock.lock()
        val destination = "${storageBackend.temporary}/runtime-${uuid()}.jsonl"
        var complete = false
        try {
            storageBackend.prepare()
            val output = AppleIO.openWrite(destination)
            try {
                for (name in logFiles().sorted()) {
                    val input = AppleIO.openRead("${storageBackend.logs}/$name")
                    try {
                        while (true) {
                            val bytes = AppleIO.read(input, 65536)
                            if (bytes.isEmpty()) break
                            AppleIO.write(output, bytes)
                        }
                    } finally {
                        AppleIO.close(input)
                    }
                }
                AppleIO.sync(output)
                complete = true
                return destination
            } finally {
                AppleIO.close(output)
            }
        } finally {
            if (!complete) runCatching { AppleIO.remove(destination) }
            lock.unlock()
        }
    }

    @Throws(Exception::class)
    fun clearCache() {
        storageBackend.withCacheFiles {
            AppleIO.remove(storageBackend.cache)
            AppleIO.mkdir(storageBackend.cache)
        }
        event("ios.cache.cleared", "INFO", emptyMap())
    }
}
