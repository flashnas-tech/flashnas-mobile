package com.hea.cli.mobile.miniapp

import com.hea.cli.common.scope.AccountScope
import kotlinx.serialization.json.*

/** A member can leave its local group independently. An anchor still supplying the
 * certificate/index to another NAS cannot be destroyed or reassigned by name. */
internal fun releaseLocalBindings(
    rows: JsonObject, scope: AccountScope, knownFolders: Set<String>, key: (String) -> String,
): JsonObject? {
    val owned = knownFolders.mapTo(mutableSetOf(), key)
    val next = rows.toMutableMap()
    for ((id, item) in rows) {
        val row = item.jsonObject
        val folder = row["folderId"]?.jsonPrimitive?.content
        val local = folder?.let(key)
        val members = row["members"]?.jsonObject
        if (members == null) {
            if (id in owned || id == local) {
                check(local == null || local == id)
                next.remove(id)
            }
            continue
        }
        val matches = members.filterValues {
            val member = it.jsonObject
            member.getValue("device").jsonPrimitive.content == scope.server.deviceId &&
                member.getValue("user").jsonPrimitive.content == scope.userId
        }.keys
        if (matches.isEmpty() && local !in members.keys && id !in owned) continue
        check(local != null && matches.single() == local && id == row.getValue("anchor").jsonPrimitive.content && id in members)
        if (id == local) {
            if (members.size > 1) return null
            next.remove(id)
        } else {
            next[id] = JsonObject(row + ("members" to JsonObject(members - local)))
        }
    }
    return JsonObject(next)
}
