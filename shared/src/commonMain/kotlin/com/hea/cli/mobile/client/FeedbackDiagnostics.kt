package com.hea.cli.mobile.client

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
    // A scan-to-task record also links earlier planning context to a later transfer failure.
    val related = rows.indices.filter { identities(it).any(failureIdentities::contains) }
    val linkedIdentities = failureIdentities + related.flatMap(::identities)
    take(rows.indices.reversed().filter { identities(it).any(linkedIdentities::contains) }, (maxBytes-used)/2)
    take(rows.indices.reversed().filter { rows[it].text("event") in setOf("updates.channel_loaded","updates.channel_saved","updates.channel_save_failed") }, minOf(8192,maxBytes-used))
    take(rows.indices.reversed(), maxBytes - used)
    return selected.sorted().map(rows::get)
}
