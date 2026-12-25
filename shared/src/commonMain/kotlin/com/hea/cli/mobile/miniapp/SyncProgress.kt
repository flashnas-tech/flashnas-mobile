package com.hea.cli.mobile.miniapp

import kotlinx.serialization.json.*

private fun JsonObject.count(key: String) = (get(key) as? JsonPrimitive)
    ?.takeUnless { it.isString }?.longOrNull?.takeIf { it >= 0 }

internal fun JsonObject.syncRevision(): Long? = count("revision")

private fun JsonObject.hasIndex(total: String) =
    count("sequence")?.let { it > 0 || count(total) == 0L } == true

private fun JsonObject.locallySettled() = this["state"] == JsonPrimitive("upToDate") &&
    count("receiveItems") == 0L && count("sendItems") == 0L &&
    count("pendingFiles") == 0L && count("pendingBytes") == 0L

private val folderKey = Regex("[A-Za-z0-9_-]{1,128}")
private val stableMembershipStates = setOf("waiting", "upToDate", "scanning", "syncing", "paused")

// Validate the complete batch before the first call that could stop a folder or
// persist identity metadata. The NAS can legitimately return a failed folder.
internal fun JsonObject.syncFolders(): Map<String, JsonObject>? {
    if (this["error"] != null && this["error"] != JsonNull) return null
    val folders = this["folders"] as? JsonArray ?: return null
    val result = linkedMapOf<String, JsonObject>()
    for (entry in folders) {
        val server = entry as? JsonObject ?: return null
        val id = server["folderId"] as? JsonPrimitive ?: return null
        if (!id.isString || !folderKey.matches(id.content) || result.put(id.content, server) != null) return null
        if ("available" in this && this["available"] != JsonPrimitive(true) &&
            server["available"] == JsonPrimitive(true)) return null
    }
    return result
}

// Only a successful, unambiguous directory observation can establish membership.
// A missing connected value is valid on an offline peer but never proves completion.
internal fun JsonObject.syncMembers(enrollment: JsonObject): Set<JsonPrimitive>? {
    val id = enrollment["enrollmentId"] as? JsonPrimitive ?: return null
    val folder = enrollment["folderId"] as? JsonPrimitive ?: return null
    if (!id.isString || id.content.isBlank()) return null
    if ("revision" in enrollment && (syncRevision() ?: return null) < (enrollment.syncRevision() ?: return null)) return null
    return directoryMembers(folder)
}

internal fun JsonObject.directoryMembers(folder: JsonPrimitive): Set<JsonPrimitive>? {
    if (!folder.isString || !folderKey.matches(folder.content) ||
        this["folderId"] != folder || this["available"] != JsonPrimitive(true) ||
        this["error"] != null && this["error"] != JsonNull) return null
    val state = (this["state"] as? JsonPrimitive)?.contentOrNull
    if (state !in stableMembershipStates) return null
    syncRevision() ?: return null
    val devices = this["devices"] as? JsonArray ?: return null
    if (state == "upToDate" && devices.isEmpty()) return null
    val ids = mutableSetOf<JsonPrimitive>()
    for (device in devices) {
        val row = device as? JsonObject ?: return null
        val member = row["enrollmentId"] as? JsonPrimitive ?: return null
        if (!member.isString || member.content.isBlank() || !ids.add(member)) return null
        val connected = row["connected"]
        if (connected != null && connected != JsonNull &&
            connected != JsonPrimitive(true) && connected != JsonPrimitive(false)) return null
        if (state == "upToDate" && connected != JsonPrimitive(true)) return null
    }
    return ids
}

private fun JsonObject.onlineMember(enrollment: JsonObject): Boolean {
    val ids = syncMembers(enrollment) ?: return false
    val id = enrollment.getValue("enrollmentId").jsonPrimitive
    return id in ids && getValue("devices").jsonArray.any {
        it.jsonObject["enrollmentId"] == id && it.jsonObject["connected"] == JsonPrimitive(true)
    }
}

// Directory status covers all phones. A second read is useful only when another member
// could explain the aggregate and the NAS itself has no outstanding receive work.
internal fun memberConfirmation(local: JsonObject, server: JsonObject, enrollment: JsonObject): JsonObject? {
    if (!local.locallySettled() || !server.onlineMember(enrollment) ||
        server["state"] !in listOf(JsonPrimitive("waiting"), JsonPrimitive("syncing")) ||
        server.count("pendingFiles") != 0L || server.count("pendingBytes") != 0L) return null
    if (server.getValue("devices").jsonArray.size < 2) return null
    val serverId = enrollment["serverDeviceId"] as? JsonPrimitive ?: return null
    if (!serverId.isString || serverId.content.isBlank()) return null
    return buildJsonObject {
        put("folderId", enrollment.getValue("folderId"))
        put("enrollmentId", enrollment.getValue("enrollmentId"))
        put("serverDeviceId", serverId)
    }
}

/** A phone may be idle while the NAS is still scanning or receiving its changes. */
internal fun confirmedProgress(local: JsonObject, server: JsonObject?, enrollment: JsonObject): JsonObject {
    if (local["state"] != JsonPrimitive("upToDate")) return local
    if (server == null || !local.locallySettled() || server["folderId"] != enrollment["folderId"] ||
        server["available"] != JsonPrimitive(true)) return local.unconfirmed("waiting")
    val state = (server["state"] as? JsonPrimitive)?.contentOrNull
    val items = server.count("pendingFiles")
    val bytes = server.count("pendingBytes")
    val visible = when {
        state != null && state in setOf("scanning", "applying", "error", "engineUnavailable", "rootUnavailable") -> state
        !server.onlineMember(enrollment) || state == "paused" -> "waiting"
        items == null || bytes == null -> "waiting"
        items > 0 || bytes > 0 || state == "syncing" -> "syncing"
        state == "upToDate" && (server["error"] == null || server["error"] == JsonNull) -> return local
        else -> "waiting"
    }
    return local.unconfirmed(visible)
}

// The phone's zero counters do not describe work the NAS has yet to index.
private fun JsonObject.unconfirmed(state: String) = JsonObject(
    (this - setOf("pendingFiles", "pendingBytes", "sendItems", "receiveItems")) + ("state" to JsonPrimitive(state))
)

/** Syncthing counts items (including directories/deletions), not only files. */
internal fun syncProgress(folder: JsonObject, peer: JsonObject?, connected: Boolean, paused: Boolean): JsonObject {
    val engineState = (folder["state"] as? JsonPrimitive)?.contentOrNull
    val errors = folder.count("errors")
    val measurable = errors == 0L && when (engineState) {
        "idle" -> folder.hasIndex("globalTotalItems")
        "syncing", "sync-waiting", "sync-preparing" -> true
        else -> false
    }
    val peerReady = measurable && connected && peer != null && peer["remoteState"] == JsonPrimitive("valid") &&
        peer.hasIndex("globalItems")
    val receiveBytes = if (measurable) folder.count("needBytes") else null
    val sendBytes = if (peerReady) peer.count("needBytes") else null
    val receive = if (measurable) folder.count("needTotalItems")?.takeUnless {
        it == 0L && (folder.count("needDeletes") != 0L || receiveBytes != 0L)
    } else null
    val send = if (peerReady) peer.count("needItems")?.takeUnless {
        it == 0L && (peer.count("needDeletes") != 0L || sendBytes != 0L)
    } else null
    val complete = connected && receive == 0L && receiveBytes == 0L && errors == 0L &&
        (peer?.get("completion") as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull == 100.0 &&
        send == 0L && sendBytes == 0L
    val state = when {
        paused -> "paused"
        errors != null && errors > 0 -> "error"
        else -> when (engineState) {
            "scanning", "scan-waiting" -> "scanning"
            "syncing", "sync-waiting", "sync-preparing" -> "syncing"
            "error" -> "error"
            "idle" -> if (complete) "upToDate" else if (connected) "syncing" else "waiting"
            else -> "waiting"
        }
    }
    return buildJsonObject {
        put("state", state)
        put("receiveItems", receive?.let(::JsonPrimitive) ?: JsonNull)
        put("sendItems", send?.let(::JsonPrimitive) ?: JsonNull)
        // Existing summary/notification consumers retain their field, now accounting for both directions.
        if (receive != null && send != null && receive <= Long.MAX_VALUE - send) put("pendingFiles", receive + send)
        if (receiveBytes != null && sendBytes != null && receiveBytes <= Long.MAX_VALUE - sendBytes) put("pendingBytes", receiveBytes + sendBytes)
    }
}
