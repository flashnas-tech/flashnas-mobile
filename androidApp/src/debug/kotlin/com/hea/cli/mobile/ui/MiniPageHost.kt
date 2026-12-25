package com.hea.cli.mobile.ui

import com.hea.cli.mobile.miniapp.*
import kotlinx.serialization.json.*
import java.io.File
import java.util.UUID

/** Isolated, ephemeral page preview. Never calls account services or retains entered credentials. */
internal fun miniPageHost(app: InstalledMiniApp, files: AndroidMiniPackages): MiniHost {
    check(app.release.preview) { "service_unavailable" }
    return PreviewMiniHost(Json.parseToJsonElement(File(files.directory(app.release.app), "preview.json").readText()).jsonObject)
}
private class PreviewMiniHost(private var state: JsonObject): MiniHost {
    private fun JsonObject.text(key: String) = get(key)?.jsonPrimitive?.content.orEmpty()
    private fun obj(vararg fields: Pair<String, JsonElement>) = JsonObject(fields.toMap())
    private fun patch(value: JsonObject, fields: JsonObject) = JsonObject(value + fields)
    private fun list(key: String) = state[key]?.jsonArray?.map { it.jsonObject }.orEmpty()
    private fun items(values: List<JsonObject>) = buildJsonObject { put("items", JsonArray(values)) }
    private fun change(key: String, values: List<JsonObject>) { state = patch(state, obj(key to JsonArray(values))) }
    private var recent = "个人空间 / Downloads"
    override suspend fun invoke(operation: String, params: JsonObject): JsonElement {
        if(operation == "context") return buildJsonObject { put("platform", "android"); put("preview", true) }
        if(operation == "fs.list") return buildJsonObject { put("items", JsonArray((when(params.text("path")) {
            "recent" -> listOf(recent, "公共空间 / 资料")
            "disk" -> listOf("USB", "Data")
            else -> listOf("Downloads", "文档", "照片")
        }).map(::JsonPrimitive))) }
        if(operation == "transfer.download") return buildJsonObject { put("id", "preview-${UUID.randomUUID()}") }
        check(operation == "rpc")
        val id = params.text("id")
        when(params.text("method")) {
            "management.overview" -> return buildJsonObject { put("user",state.getValue("user"));put("accessHistoryAvailable",true);put("configHistoryAvailable",false) }
            "management.sessions" -> return obj("sessions" to state.getValue("sessions"))
            "management.loginHistory", "management.operations", "management.accessHistory" -> return buildJsonObject {
                val records=list(params.text("method").substringAfter('.'))
                val term=params.text("text").trim()
                put("items",JsonArray(records.filter { term.isEmpty() || it.toString().contains(term,ignoreCase=true) }))
                put("pagination",buildJsonObject { put("hasMore",false) })
            }
            "management.users" -> { check(state.getValue("user").jsonObject.text("role")=="admin") { "permission_denied" };return obj("users" to state.getValue("users")) }
            "management.configHistory" -> error("service_unavailable")
            "management.revokeSession" -> {
                val target=list("sessions").first { it.text("sessionId")==params.text("sessionId") }
                require(target["current"]?.jsonPrimitive?.boolean!=true) { "capability_denied" }
                change("sessions",list("sessions").filterNot { it.text("sessionId")==params.text("sessionId") })
            }
            "management.createUser" -> {
                check(state.getValue("user").jsonObject.text("role")=="admin") { "permission_denied" }
                require(params.text("userName").isNotBlank() && params.text("password").isNotEmpty())
                require(list("users").none { it.text("userName")==params.text("userName") })
                change("users",list("users")+buildJsonObject { put("userId",UUID.randomUUID().toString().take(6));put("userName",params.text("userName"));put("nickname",params.text("nickname"));put("role","member") })
            }
            "access.status" -> return state
            "access.save" -> {
                state = patch(state, JsonObject(params.filterKeys { it in setOf("name", "code") } + ("enabled" to JsonPrimitive(true))))
                if(params.text("address").isNotBlank()) change("addresses", list("addresses") + buildJsonObject { put("label", "自定义地址"); put("url", params.text("address")) })
            }
            "access.disable" -> state = patch(state, obj("enabled" to JsonPrimitive(false)))
            "relay.save", "relay.stop" -> state = patch(state, obj("relay" to patch(state.getValue("relay").jsonObject, buildJsonObject {
                put("configured", true); put("connected", params.text("method") == "relay.save"); put("auto", params["auto"] ?: JsonPrimitive(true))
            })))
            "downloads.list", "cameras.list" -> return items(list("items"))
            "downloads.control" -> change("items", list("items").filterNot { params.text("action") == "cancel" && it.text("status") != "已完成" }.map { task ->
                if((id.isEmpty() || task.text("id") == id) && task.text("status") != "已完成") patch(task, obj("status" to JsonPrimitive(if(params.text("action") == "stop") "已暂停" else "下载中"))) else task
            })
            "downloads.add" -> {
                recent = params.text("destination")
                change("items", params.getValue("urls").jsonArray.map { url -> buildJsonObject {
                    put("id", UUID.randomUUID().toString()); put("name", url.jsonPrimitive.content.substringAfterLast('/').ifBlank { "新下载" }); put("status", "等待中"); put("progress", 0); put("size", "等待获取大小"); put("destination", recent)
                } } + list("items"))
            }
            "downloads.remove", "cameras.remove" -> change("items", list("items").filterNot { it.text("id") == id })
            "cameras.discover" -> return buildJsonObject { put("items", JsonArray(listOf("客厅摄像头", "书房摄像头").map(::JsonPrimitive))) }
            "cameras.bind" -> change("items", list("items") + buildJsonObject {
                put("id", UUID.randomUUID().toString()); put("name", params.text("name")); put("online", true); put("record", false)
                put("policy", buildJsonObject { put("mode", "off"); put("retention", 7); put("quota", 50) })
            })
            "cameras.record" -> change("items", list("items").map { if(it.text("id") == id) patch(it, obj("record" to params.getValue("record"))) else it })
            "recordings.policy" -> change("items", list("items").map { if(it.text("id") == id) patch(it, obj("policy" to JsonObject(params.filterKeys { key -> key in setOf("mode", "retention", "quota", "week", "start", "end") }))) else it })
            "recordings.list" -> return buildJsonObject { put("clips", state.getValue("clips")) }
            "recordings.export" -> change("clips", list("clips") + buildJsonObject {
                put("id", UUID.randomUUID().toString()); put("name", "${params.text("name")} ${params.text("day")} ${params.text("start")}—${params.text("end")}.mp4"); put("duration", "已保存片段")
            })
            "recordings.remove" -> Unit
            else -> error("capability_denied")
        }
        return buildJsonObject { put("ok", true) }
    }
}
