package com.hea.cli.mobile.task

import kotlinx.serialization.json.*

/** The account database owns the attempt sequence. A retry never overwrites a past receipt. */
data class RecordingAttempt(val record: TaskRecord?, val nextKey: String) {
    fun mayEnqueue(missing: Boolean): Boolean = when (record?.state) {
        null, TaskState.FAILED, TaskState.CANCELLED, TaskState.ORPHANED -> true
        TaskState.SUCCEEDED -> missing
        else -> false
    }
}

suspend fun recordingAttempt(id: String, latest: suspend (String, String) -> TaskRecord?): RecordingAttempt {
    require(id.length in 1..256)
    val prefix = "nvr:${id.length}:$id:"
    val record = latest(prefix + "0", prefix + ":")
    val attempt = record?.let {
        val key = it.request.idempotencyKey
        require(it.request.payload is TaskPayload.Download && key.startsWith(prefix))
        key.removePrefix(prefix).toLong()
    } ?: 0L
    return RecordingAttempt(record, prefix + (attempt + 1).toString().padStart(10, '0'))
}

fun TaskRecord.isRecordingDownload() = request.payload is TaskPayload.Download &&
    request.idempotencyKey.startsWith("nvr:")

/** Only display metadata crosses the mini-app bridge. A finished task alone doesn't prove
 * that the user still has a local file. Never pass a URI, a task key or a private path. */
fun TaskRecord.recordingStatus(readable: Boolean = false, missing: Boolean = false, label: String? = null): JsonObject {
    require(isRecordingDownload())
    return buildJsonObject {
        val complete = state == TaskState.SUCCEEDED
        put("state", when {
            !complete -> state.name
            missing -> "MISSING"
            !readable -> "UNAVAILABLE"
            else -> state.name
        })
        if (complete && readable && !missing) {
            if (label == null) put("inApp", true)
            else put("location", label)
        }
        if (state == TaskState.RUNNING) progress?.let { value ->
            put("received", value.completedBytes)
            value.totalBytes?.takeIf { it > 0 && it >= value.completedBytes }?.let { put("total", it) }
        }
    }
}
