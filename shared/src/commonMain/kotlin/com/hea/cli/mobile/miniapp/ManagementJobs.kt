package com.hea.cli.mobile.miniapp

import kotlinx.serialization.json.*

/** Read-only public jobs adapter. Authentication/scope remains owned by the host session. */
internal class ManagementJobs(private val wire: ManagementWire) {
    private fun JsonObject.text(key: String) = get(key)?.jsonPrimitive?.content.orEmpty()

    suspend fun invoke(method: String, params: JsonObject): JsonObject = when (method) {
        "management.jobs" -> {
            val scope = params.text("scope").ifEmpty { "mine" }
            require(scope in setOf("mine", "all")) { "invalid_request" }
            val view = params.text("view").ifEmpty { "active" }
            require(view in setOf("active", "history")) { "invalid_request" }
            val kind = params.text("kind")
            require(kind in setOf("", "storage.scan", "document.parse", "file.analyze", "gallery.reconcile", "gallery.reanalyze")) { "invalid_request" }
            val page = params["page"]?.jsonPrimitive?.int ?: 1
            require(page > 0) { "invalid_request" }
            val result = wire.call("jobs.query", buildJsonObject {
                put("scope", scope)
                if (kind.isNotEmpty()) put("kind", kind)
                if (view == "history") put("states", JsonArray(listOf("completed", "failed", "cancelled", "interrupted").map(::JsonPrimitive)))
                put("pagination", buildJsonObject { put("page", page); put("perPage", 30) })
            })
            JsonObject(result + ("items" to JsonArray(result.getValue("items").jsonArray.map { present(it.jsonObject) })))
        }
        "management.job" -> {
            val id = params.text("jobId")
            require(id.isNotBlank()) { "invalid_request" }
            present(wire.call("jobs.get", buildJsonObject { put("jobId", id) }))
        }
        "management.scanTask" -> {
            val target = params.getValue("target").jsonObject
            require(target.keys == setOf("spaceId", "path") && target.text("spaceId").isNotBlank()) { "invalid_request" }
            var page = 1
            val seen = mutableSetOf<String>()
            var found: JsonObject? = null
            while (found == null) {
                val result = wire.call("jobs.query", buildJsonObject {
                    put("kind", "storage.scan"); put("states", JsonArray(emptyList()))
                    put("pagination", buildJsonObject { put("page", page); put("perPage", 100) })
                })
                val rows = result.getValue("items").jsonArray.map { it.jsonObject }
                found = rows.firstOrNull { row ->
                    val scan = row["scan"] as? JsonObject
                    val location = scan?.get("target") as? JsonObject
                    location != null && location.text("spaceId") == target.text("spaceId") && location.text("path") == target.text("path")
                }
                val added = rows.count { seen.add(it.text("jobId")) }
                if (found != null || result["pagination"]?.jsonObject?.get("hasMore")?.jsonPrimitive?.boolean != true || added == 0) break
                page++
            }
            buildJsonObject { put("job", found?.let(::present) ?: JsonNull) }
        }
        else -> error("capability_denied")
    }

    private fun present(job: JsonObject): JsonObject {
        val scan = job["scan"] as? JsonObject
        val state = job.text("state")
        val albumCounts = if (job.text("kind") == "gallery.reanalyze") {
            (job["result"] as? JsonObject)?.let { result ->
                buildJsonObject {
                    for (key in listOf("processedFiles", "skippedFiles", "failedFiles")) {
                        (result[key] as? JsonPrimitive)?.longOrNull?.takeIf { it >= 0 }?.let { put(key, it) }
                    }
                }
            }
        } else null
        val partial = state == "completed" && (scan?.text("stage") == "partialFailed" ||
            (albumCounts?.get("failedFiles")?.jsonPrimitive?.longOrNull ?: 0) > 0 ||
            (scan?.get("failedFiles")?.jsonPrimitive?.longOrNull ?: 0) > 0)
        // Only public presentation fields cross the bridge, never arbitrary handler result/error JSON.
        return buildJsonObject {
            for (key in listOf("jobId", "runId", "kind", "state", "scheduledAt", "updatedAt", "scan")) job[key]?.let { put(key, it) }
            albumCounts?.let { put("albumCounts", it) }
            put("displayState", if (partial) "partialFailed" else state)
            put("hasError", job["error"] != null && job["error"] != JsonNull)
        }
    }
}
