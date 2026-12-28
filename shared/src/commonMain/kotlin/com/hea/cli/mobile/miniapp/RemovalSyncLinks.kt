package com.hea.cli.mobile.miniapp

import kotlinx.serialization.json.*

/** Only identifiers from this account's private enrollment receipt, never a NAS display name. */
internal data class RemovalSyncLink(
    val folder: String, val enrollment: String, val serverDevice: String, val revision: Long?,
) {
    fun receipt() = buildJsonObject {
        put("folderId", folder)
        put("enrollmentId", enrollment)
        put("serverDeviceId", serverDevice)
        revision?.let { put("revision", it) }
    }
}

internal fun removalSyncLink(state: JsonObject, directory: String?): RemovalSyncLink? {
    // Recovery can have persisted the NAS receipt before finishing a join. Never
    // replay an enrollment or guess a member from the phone's display name.
    val saved = when {
        "pending" in state -> {
            check("enrollment" !in state)
            val request = state.getValue("pending").jsonObject
            val receipt = checkNotNull(state["phoneReceipt"] as? JsonObject) { "sync_enrollment_pending" }
            receipt.checkEnrollment(request.getValue("folderId").jsonPrimitive.content,
                state["phonePrevious"] as? JsonObject, request)
            receipt
        }
        "enrollment" in state -> state.getValue("enrollment").jsonObject
        else -> {
            check("pendingRevoke" !in state && "leaving" !in state && "phoneReceipt" !in state)
            return null
        }
    }
    fun field(name: String) = saved.getValue(name).jsonPrimitive.also {
        check(it.isString && it.content.isNotBlank())
    }.content
    val folder = field("folderId")
    check(folder.matches(Regex("[A-Za-z0-9_-]{1,128}")) && (directory == null || directory == folder))
    val revision = if ("revision" in saved) checkNotNull(saved.syncRevision()) else null
    return RemovalSyncLink(folder, field("enrollmentId"), field("serverDeviceId"), revision)
}

/** Run only after confirmation and writer shutdown. Resolve every target before the
 * first mutation. On a lost response, a fresh authenticated list makes retry safe. */
internal suspend fun AccessWire.disconnectRemovalLinks(links: Set<RemovalSyncLink>, operationId: () -> String) {
    if (links.isEmpty()) return
    check(links.map { it.folder }.distinct().size == links.size)
    val list = call("sync.list", buildJsonObject {}, false)
    check(list["available"] == JsonPrimitive(true))
    val folders = checkNotNull(list.syncFolders())
    val requests = links.mapNotNull { link ->
        val folder = folders[link.folder] ?: return@mapNotNull null
        val receipt = link.receipt()
        if (JsonPrimitive(link.enrollment) !in checkNotNull(folder.syncMembers(receipt))) return@mapNotNull null
        // A directory list alone cannot prove that an enrollment belongs to this session.
        readPhoneMember(folder, receipt)
        link to buildJsonObject {
            put("operationId", operationId())
            put("folderId", link.folder)
            put("enrollmentId", link.enrollment)
            put("expectedRevision", folder.getValue("revision"))
        }
    }
    for ((link, request) in requests) {
        val result = call("sync.revoke", request, true)
        check(checkNotNull(result.syncRevision()) > request.getValue("expectedRevision").jsonPrimitive.long)
        check(JsonPrimitive(link.enrollment) !in checkNotNull(result.syncMembers(link.receipt())))
    }
}
