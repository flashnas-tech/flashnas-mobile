package com.hea.cli.mobile.client

import com.hea.cli.mobile.task.TaskExecutionResult
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.serialization.json.*

/** Byte budgets apply to redacted records. Reserve half for failures before selecting recent context. */
internal fun feedbackDiagnosticRecords(lines: List<String>, maxBytes: Int = 2 * 1024 * 1024): List<JsonObject> {
    val rows = lines.distinct().mapNotNull(::feedbackLogRecord).distinct().sortedBy { it.text("timestamp") }
    val selected = mutableSetOf<Int>()
    var used = 2
    fun take(indices: Iterable<Int>, budget: Int) {
        var added = 0
        for (index in indices) {
            if (index in selected) continue
            val size = rows[index].toString().encodeToByteArray().size + 1
            if (added + size > budget || used + size > maxBytes) continue
            selected += index; used += size; added += size
        }
    }
    take(rows.indices.reversed().filter { rows[it].text("level") in setOf("WARN", "ERROR", "FATAL") }, maxBytes / 2)
    fun identities(index: Int): Set<Pair<String, String>> {
        val fields = rows[index]["fields"] as? JsonObject ?: return emptySet()
        return listOf("requestId", "taskId", "scanId", "operationId").mapNotNull { key ->
            fields[key]?.jsonPrimitive?.content?.let { key to it }
        }.toSet()
    }
    val failureIdentities = selected.flatMap(::identities).toSet()
    take(rows.indices.reversed().filter { com.hea.cli.common.logging.isLifecycleDiagnostic(rows[it].text("event")) }, minOf(128 * 1024, maxBytes / 8))
    // Successful slow lookups have no warning. Keep their task context ahead of enqueue noise.
    val photo = rows.indices.reversed().filter { rows[it].text("event").startsWith("backup.photo.") }
    val photoBudget = minOf(256 * 1024, maxBytes / 4, maxBytes - used)
    take(photo.distinctBy { rows[it].text("event") }, photoBudget / 2)
    take(photo, minOf(photoBudget / 2, maxBytes - used))
    // A scan-to-task record also links earlier planning context to a later transfer failure.
    val related = rows.indices.filter { identities(it).any(failureIdentities::contains) }
    val linkedIdentities = failureIdentities + related.flatMap(::identities)
    take(rows.indices.reversed().filter { identities(it).any(linkedIdentities::contains) }, (maxBytes-used)/2)
    take(rows.indices.reversed().filter { rows[it].text("event") in setOf("updates.channel_loaded","updates.channel_saved","updates.channel_save_failed") }, minOf(8192,maxBytes-used))
    take(rows.indices.reversed(), maxBytes - used)
    return selected.sorted().map(rows::get)
}

/** One attempt only. The random queue reference is the sole correlation key. */
internal class PhotoBackupTrace(
    private val logger: com.hea.cli.common.logging.Logger,
    taskId: String,
    attempt: Int,
    private val clock: kotlin.time.TimeSource = kotlin.time.TimeSource.Monotonic,
) {
    private val base = mapOf("taskId" to taskId, "attempt" to attempt.toString())
    private val started = clock.markNow()
    private var checking = started
    private var albumPages = 0
    private var memberPages = 0
    private var verifyBatches = 0
    private var verifyItems = 0
    private var pageMs = 0L
    private var slowestMs = 0L
    private var slowestMethod: String? = null
    private var lastPageLog = started
    private val written = kotlinx.coroutines.flow.MutableStateFlow(0L)
    var planHits = 0
    var indexHits = 0
    var waitMs = 0L
    var existing = false
    var totalBytes: Long? = null

    fun preparing() = logger.info("backup.photo.preparing", base)
    fun verifying() {
        checking = clock.markNow()
        logger.info("backup.photo.verifying", base + ("elapsedMs" to started.elapsedNow().inWholeMilliseconds.toString()))
    }

    // Write before the call. An interrupted first page has no response to summarize.
    suspend fun <T> page(members: Boolean, number: Int, read: suspend () -> T): T {
        val method = if (members) "gallery.media" else "gallery.list"
        val count = if (members) ++memberPages else ++albumPages
        return timed(method, count, number, read)
    }

    suspend fun <T> batch(items: Int, read: suspend () -> T): T {
        verifyItems += items
        verifyBatches++
        return timed("gallery.verifyBackup", verifyBatches, verifyBatches, read)
    }

    private suspend fun <T> timed(method: String, count: Int, number: Int, read: suspend () -> T): T {
        if (count == 1 || lastPageLog.elapsedNow().inWholeMilliseconds >= 10_000) {
            lastPageLog = clock.markNow()
            logger.info("backup.photo.page", base + counters() + mapOf("method" to method, "page" to number.toString()))
        }
        val begin = clock.markNow()
        return try { read() } finally {
            val elapsed = begin.elapsedNow().inWholeMilliseconds
            pageMs += elapsed
            if (slowestMethod == null || elapsed > slowestMs) {
                slowestMs = elapsed
                slowestMethod = method
            }
        }
    }

    private fun counters() = mapOf(
        "verifyBatches" to verifyBatches.toString(), "verifyItems" to verifyItems.toString(),
        "albumPages" to albumPages.toString(), "memberPages" to memberPages.toString(),
        "planHits" to planHits.toString(), "indexHits" to indexHits.toString(),
        "waitMs" to waitMs.toString(), "pageMs" to pageMs.toString(), "slowestMs" to slowestMs.toString(),
        "durationMs" to checking.elapsedNow().inWholeMilliseconds.toString(),
    )

    fun lookup(code: String) {
        val fields = base + counters() + ("code" to code) +
            (slowestMethod?.let { mapOf("method" to it) } ?: emptyMap())
        if (code in setOf("existing", "unmatched", "replace", "cancelled")) logger.info("backup.photo.lookup", fields)
        else logger.warn("backup.photo.lookup", fields)
    }

    // Called from the HTTP writer, after a file buffer was accepted. Headers never count.
    fun wrote(size: Int) {
        if (size > 0 && written.getAndUpdate { it + size } == 0L)
            logger.info("backup.photo.writing", base + ("bytes" to size.toString()))
    }

    fun finish(result: TaskExecutionResult?) {
        val bytes = written.value
        val code = when (result) {
            null -> "cancelled"
            TaskExecutionResult.Completed -> when {
                bytes > 0 -> "uploaded"
                existing -> "existing"
                else -> "no_body"
            }
            TaskExecutionResult.SourceRemoved -> "source_removed"
            is TaskExecutionResult.Blocked -> diagnosticCode(result.code)
            is TaskExecutionResult.Failed -> diagnosticCode(result.code)
        }
        val fields = base + mapOf("code" to code, "bytes" to bytes.toString(),
            "durationMs" to started.elapsedNow().inWholeMilliseconds.toString()) +
            (totalBytes?.let { mapOf("totalBytes" to it.toString()) } ?: emptyMap())
        if (result is TaskExecutionResult.Failed) logger.warn("backup.photo.finished", fields)
        else logger.info("backup.photo.finished", fields)
    }
}
