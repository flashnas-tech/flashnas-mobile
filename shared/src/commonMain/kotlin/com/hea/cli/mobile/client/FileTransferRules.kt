package com.hea.cli.mobile.client

import kotlinx.serialization.json.*

/** Source and destination are decoded account-scoped logical paths, never host paths. */
object FileTransferRules {
    fun destinationAllowed(source: String, destination: String, moving: Boolean): Boolean {
        val from = ServerContract.target(source)
        val to = ServerContract.target(destination)
        if (!from.containsKey("path") || !to.containsKey("path") || from.text("path").isEmpty()) return false
        if (from.text("spaceId") != to.text("spaceId")) return true
        val path = from.text("path"); val dest = to.text("path")
        if (dest == path || dest.startsWith("$path/")) return false
        return !moving || dest != path.substringBeforeLast('/', "")
    }

    fun params(source: String, destination: String, moving: Boolean, keepBoth: Boolean): JsonObject {
        if (!destinationAllowed(source,destination,moving)) fail("invalid_destination")
        return fields("sources" to JsonArray(listOf(ServerContract.target(source))),
            "destination" to ServerContract.target(destination), "conflict" to if (keepBoth) "autoRename" else "fail")
    }

    /** A malformed/accepted/partial response must not become a fake completed file. */
    fun completedPath(result: JsonObject, source: String, destination: String): String {
        if (result.text("status") == "accepted") fail("operation_pending")
        if (result.text("status") != "completed") fail("invalid_response")
        val outcomes = result.rows("outcomes")
        if (outcomes.size != 1 || outcomes.single().obj("source") != ServerContract.target(source)) fail("invalid_response")
        val outcome = outcomes.single()
        if (outcome.text("status") == "failed") {
            val code=outcome.obj("error").text("code").lowercase()
            fail(code.ifBlank { "invalid_response" })
        }
        if (outcome.text("status") != "completed") fail("invalid_response")
        val path = ServerContract.path(outcome.obj("file").obj("location"))
        if (path.substringBeforeLast('/') != destination) fail("invalid_response")
        return path
    }
}
