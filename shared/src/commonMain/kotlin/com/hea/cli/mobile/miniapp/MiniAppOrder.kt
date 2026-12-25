package com.hea.cli.mobile.miniapp

import com.hea.cli.common.scope.AccountScope
import kotlinx.serialization.json.*

/** Durable local account preference; IDs outlive packages, labels and visibility changes. */
object MiniAppOrder {
    val defaults: List<String> = listOf("access", "sync", "download", "nvr", "network", "management")

    fun visible(saved: List<String>, available: List<String> = defaults): List<String> =
        (saved + available).distinct().filter { it in available }

    /** Replace visible slots only, preserving unavailable IDs in their original slots. */
    fun merge(saved: List<String>, edited: List<String>, available: List<String> = defaults): List<String> {
        require(edited.distinct().size == edited.size && edited.toSet() == available.toSet())
        val next = edited.iterator()
        return (saved + available).distinct().map { if (it in available) next.next() else it }
    }

    fun move(ids: List<String>, id: String, destination: Int): List<String> {
        val from = ids.indexOf(id)
        if (from < 0 || destination !in ids.indices || from == destination) return ids
        return ids.toMutableList().apply { removeAt(from); add(destination, id) }
    }

    fun decode(text: String?, scope: AccountScope): List<String> {
        if (text == null) return emptyList()
        // Malformed/cross-account data is never used as another account's layout.
        return runCatching {
            require(text.length <= 65536)
            val value = Json.parseToJsonElement(text).jsonObject
            require(value["schema"] == JsonPrimitive(1))
            require(value["deviceId"] == JsonPrimitive(scope.server.deviceId) && value["userId"] == JsonPrimitive(scope.userId))
            val ids = value.getValue("ids").jsonArray.map {
                val id = it.jsonPrimitive
                require(id.isString && id.content.matches(Regex("[a-zA-Z0-9][a-zA-Z0-9._-]{0,127}")))
                id.content
            }
            require(ids.size <= 256)
            ids.distinct()
        }.getOrDefault(emptyList())
    }

    fun encode(ids: List<String>, scope: AccountScope): String = buildJsonObject {
        put("schema", 1); put("deviceId", scope.server.deviceId); put("userId", scope.userId)
        put("ids", JsonArray(ids.map(::JsonPrimitive)))
    }.toString()
}
