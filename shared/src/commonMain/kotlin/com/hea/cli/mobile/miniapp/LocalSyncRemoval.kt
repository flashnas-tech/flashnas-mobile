package com.hea.cli.mobile.miniapp

import com.hea.cli.common.scope.AccountScope
import kotlinx.serialization.json.*

/** A member can leave its local group independently. An anchor still supplying the
 * certificate/index to another NAS cannot be destroyed or reassigned by name. */
internal fun releaseLocalBindings(
    rows: JsonObject, scope: AccountScope, knownFolders: Set<String>,
    retain: ((row: JsonObject, survivors: JsonObject) -> Pair<String, JsonObject>)? = null,
    key: (String) -> String,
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
        check(local != null && matches.single() == local && id == row.getValue("anchor").jsonPrimitive.content)
        val retained = row["retained"] == JsonPrimitive(true)
        check((id in members) == !retained)
        val survivors = JsonObject(members - local)
        when {
            survivors.isEmpty() -> next.remove(id)
            id != local -> next[id] = JsonObject(row + ("members" to survivors))
            else -> {
                // Only a platform that can keep the existing engine may remove its first member.
                val (anchor, updated) = retain?.invoke(row, survivors) ?: return null
                check(anchor !in rows && anchor !in next && anchor !in members)
                check(updated["anchor"] == JsonPrimitive(anchor) && updated["retained"] == JsonPrimitive(true))
                check(updated.getValue("members").jsonObject.keys == survivors.keys)
                next.remove(id)
                next[anchor] = updated
            }
        }
    }
    return JsonObject(next)
}
