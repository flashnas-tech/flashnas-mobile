package com.hea.cli.mobile.miniapp

import kotlinx.serialization.json.*

/** Shared folder/trust projection. Platform adapters retain filesystem and control credentials. */
internal object SyncEngineConfiguration {
    fun addresses(enrollment: JsonObject, bridge: String?): JsonArray {
        val original = (enrollment["addresses"] as? JsonArray)?.map { it.jsonPrimitive.content }.orEmpty()
        return JsonArray((original.ifEmpty { listOf("dynamic") } + listOfNotNull(bridge)).distinct().map(::JsonPrimitive))
    }

    data class Member(val enrollment: JsonObject, val bridge: String?)

    fun apply(value: JsonObject, enrollment: JsonObject, identity: String,
              path: String, paused: Boolean, bridge: String?) =
        replaceMembers(value, enrollment.getValue("folderId").jsonPrimitive.content, identity,
            path, listOf(Member(enrollment, bridge)), paused)

    /** Project only the caller's authorized members. Never infer consent from old engine config. */
    fun replaceMembers(value: JsonObject, id: String, identity: String, path: String,
                       members: List<Member>, paused: Boolean = false): JsonObject {
        require(id.matches(Regex("[A-Za-z0-9_-]{1,128}"))) { "sync_folder_invalid" }
        if (members.isEmpty()) return pause(value, id, identity)
        val remotes = mutableMapOf<String, JsonArray>()
        for ((enrollment, bridge) in members) {
            require(enrollment["folderId"] == JsonPrimitive(id)) { "sync_folder_mismatch" }
            val server = enrollment.getValue("serverDeviceId").jsonPrimitive.content
            require(server.matches(Regex("[A-Z2-7]{7}(-[A-Z2-7]{7}){7}"))) { "sync_identity_invalid" }
            check(server != identity && server !in remotes) { "sync_identity_mismatch" }
            remotes[server] = addresses(enrollment, bridge)
        }
        val defaults = value.getValue("defaults").jsonObject
        fun device(peer: String) = JsonObject(defaults.getValue("device").jsonObject + mapOf(
            "deviceID" to JsonPrimitive(peer), "name" to JsonPrimitive(""),
            "introducer" to JsonPrimitive(false), "autoAcceptFolders" to JsonPrimitive(false),
            "paused" to JsonPrimitive(false),
            "addresses" to (remotes[peer] ?: JsonArray(listOf(JsonPrimitive("dynamic"))))))
        val folder = JsonObject(defaults.getValue("folder").jsonObject + mapOf(
            "id" to JsonPrimitive(id), "label" to JsonPrimitive(""), "path" to JsonPrimitive(path),
            "type" to JsonPrimitive("sendreceive"), "paused" to JsonPrimitive(paused),
            "markerName" to JsonPrimitive(".stfolder"), "devices" to peers(identity, *remotes.keys.toTypedArray())))
        val previous = value.getValue("folders").jsonArray
        val (replaced, others) = previous.partition { it.jsonObject["id"]?.jsonPrimitive?.content == id }
        check(replaced.size <= 1) { "sync_folder_mismatch" }
        val folders = others + folder
        val devices = value.getValue("devices").jsonArray.associateBy { it.jsonObject.getValue("deviceID").jsonPrimitive.content }.toMutableMap()
        devices[identity] = device(identity)
        for (server in remotes.keys) devices[server] = device(server)
        val removed = peerIds(replaced) - peerIds(folders) - identity
        removed.forEach { devices.remove(it) }
        return JsonObject(value + mapOf("folders" to JsonArray(folders), "devices" to JsonArray(devices.values.toList())))
    }

    /** Retain paused folders: deleting an upstream folder can remove its marker. */
    fun pause(value: JsonObject, folderId: String, identity: String): JsonObject {
        val folders = value.getValue("folders").jsonArray.map { entry ->
            val folder = entry.jsonObject
            if (folder["id"]?.jsonPrimitive?.content == folderId)
                JsonObject(folder + mapOf("paused" to JsonPrimitive(true), "devices" to peers(identity))) else entry
        }
        val retained = peerIds(folders) + identity
        val devices = value.getValue("devices").jsonArray.filter { it.jsonObject.getValue("deviceID").jsonPrimitive.content in retained }
        return JsonObject(value + mapOf("folders" to JsonArray(folders), "devices" to JsonArray(devices)))
    }

    private fun peerIds(folders: List<JsonElement>) =
        folders.flatMap { it.jsonObject.getValue("devices").jsonArray.map { peer ->
            peer.jsonObject.getValue("deviceID").jsonPrimitive.content
        } }.toSet()

    fun refreshAddresses(value: JsonObject, enrollments: Collection<JsonObject>, bridge: String?) =
        refreshMemberAddresses(value, enrollments.map { Member(it, bridge) })

    fun refreshMemberAddresses(value: JsonObject, members: Collection<Member>): JsonObject {
        val bound = mutableMapOf<String, JsonArray>()
        for ((enrollment, bridge) in members) {
            val remote = enrollment.getValue("serverDeviceId").jsonPrimitive.content
            val next = addresses(enrollment, bridge)
            check(remote !in bound || bound[remote] == next) { "sync_identity_mismatch" }
            bound[remote] = next
        }
        val devices = value.getValue("devices").jsonArray.map { entry ->
            val row = entry.jsonObject
            bound[row.getValue("deviceID").jsonPrimitive.content]?.let {
                JsonObject(row + ("addresses" to it))
            } ?: row
        }
        return JsonObject(value + ("devices" to JsonArray(devices)))
    }

    private fun peers(vararg ids: String) = JsonArray(ids.map { buildJsonObject { put("deviceID", it) } })
}
