package com.hea.cli.mobile.miniapp

import kotlinx.serialization.json.*
import com.hea.cli.mobile.client.*
import kotlinx.coroutines.CancellationException

/** Semantic management bridge. No token or generic server RPC capability reaches JavaScript. */
interface ManagementWire {
    suspend fun call(method: String, params: JsonObject, mutation: Boolean = false): JsonObject
    fun sha256(value: String): String
}
class ManagementHost(private val wire: ManagementWire) : MiniHost {
    private val machineJson = Json { encodeDefaults = true }
    private fun obj(vararg pairs: Pair<String, JsonElement>) = JsonObject(pairs.toMap())
    private fun JsonObject.text(key: String) = get(key)?.jsonPrimitive?.content.orEmpty()
    private fun transferRecord(record: JsonObject): JsonObject {
        val bytes = (record["bytes"] as? JsonPrimitive)?.longOrNull
        return JsonObject(record + ("sizeText" to JsonPrimitive(
            bytes?.takeIf { it >= 0 }?.let(ClientStorageCapacity::format) ?: "—"
        )))
    }
    private suspend fun me() = wire.call("users.me", buildJsonObject {})
    override suspend fun invoke(operation: String, params: JsonObject): JsonElement {
        if(operation == "context") return buildJsonObject { put("preview", false) }
        if(operation == "fs.list") return NvrHost(NvrWire { method, values, mutation -> wire.call(method, values, mutation) }).invoke(operation, params)
        require(operation == "rpc") { "capability_denied" }
        val method=params.text("method")
        if (method == "management.machineInfo" || method == "management.machineRuntime") {
            val api = ServerMachineInfo(ServerAccountTransport { name, values, _ -> wire.call(name, values) })
            return if (method == "management.machineInfo") machineJson.encodeToJsonElement(api.information())
                else machineJson.encodeToJsonElement(api.runtime())
        }
        if (method in setOf("management.jobs", "management.job", "management.scanTask")) return ManagementJobs(wire).invoke(method, params)
        if(method == "management.overview") {
            val user=me()
            return buildJsonObject { put("user",user); put("accessHistoryAvailable",true);put("configHistoryAvailable",false) }
        }
        if(method == "management.loginDevices") {
            // Independent sections retain data when the other read fails. Authorization is never swallowed.
            suspend fun read(name: String, values: JsonObject): JsonObject? = try { wire.call(name, values) }
            catch(e: CancellationException) { throw e }
            catch(e: Exception) { if(e.message in setOf("authentication_required","session_closed")) throw e; null }
            val sessions = read("users.sessions", buildJsonObject {})
            val history = read("users.loginHistory", buildJsonObject { put("pagination", buildJsonObject { put("page",1);put("perPage",30) }) })
            return buildJsonObject {
                sessions?.let { put("sessions",it["sessions"] ?: error("invalid_response")) }
                history?.let { put("activity",it) }
                put("sessionsFailed",sessions == null);put("activityFailed",history == null)
            }
        }
        if(method == "management.configHistory") error("service_unavailable")
        if (method in setOf("management.users", "management.createUser", "management.browseDirectories",
                "management.assignPersonalSpace")) {
            check(me().text("role") == "admin") { "permission_denied" }
        }
        val empty=buildJsonObject {}
        val page=(params["page"]?.jsonPrimitive?.intOrNull ?: 1).also { require(it>0) }
        val pagination=buildJsonObject { put("pagination",buildJsonObject { put("page",page);put("perPage",30) }) }
        val text=params.text("text").trim()
        if(text.isNotEmpty() && method in setOf("management.operations","management.accessHistory")) {
            val query=ServerSearch(ServerAccountTransport { name, values, _ -> wire.call(name, values) })
                .query(text, if(method=="management.operations") ClientSearchScope.OPERATIONS else ClientSearchScope.TRANSFERS, page)
            return buildJsonObject {
                put("items",JsonArray(query.items.map {
                    val record = it.record ?: error("invalid_response")
                    if (method == "management.accessHistory") transferRecord(record) else record
                }))
                put("pagination",buildJsonObject { put("page",query.page);put("hasMore",query.hasMore) })
            }
        }
        return when(method) {
            "management.scanSchedule", "management.setScanSchedule" -> {
                val update = method == "management.setScanSchedule"
                val data = if (update) {
                    val number = params["intervalSeconds"] as? JsonPrimitive
                    val seconds = number?.takeUnless { it.isString }?.longOrNull
                    require(seconds != null && seconds in 1..31_536_000L) { "invalid_request" }
                    obj("intervalSeconds" to JsonPrimitive(seconds))
                } else empty
                val result = wire.call(if (update) "storage.setScanSchedule" else "storage.scanSchedule", data, update)
                buildJsonObject {
                    for (key in listOf("intervalSeconds", "defaultSeconds")) {
                        val seconds = result[key]?.jsonPrimitive?.longOrNull ?: error("invalid_response")
                        require(seconds in 1..31_536_000L) { "invalid_response" }
                        put(key, seconds)
                    }
                }
            }
            "management.watchedDirectories" -> wire.call("storage.watchedDirectories", empty)
            "management.watchDirectory" -> {
                val target = params["target"]?.jsonObject ?: error("invalid_request")
                val spaceId = target.text("spaceId")
                val path = target.text("path")
                require(target.keys == setOf("spaceId", "path") && spaceId.isNotBlank() &&
                    (path.isEmpty() || path.split('/').all { it.isNotBlank() && it !in setOf(".", "..") && '\\' !in it && it.none(Char::isISOControl) })) { "invalid_request" }
                val spaces = wire.call("storage.spaces", empty)["spaces"]!!.jsonArray
                require(spaces.any { it.jsonObject.text("spaceId") == spaceId && it.jsonObject.text("kind") == "direct" }) { "permission_denied" }
                // Scope/user is always supplied by the authenticated transport, never JavaScript.
                wire.call("storage.watchDirectory", obj("target" to target), true)
            }
            "management.sessions" -> wire.call("users.sessions",empty)
            "management.loginHistory" -> wire.call("users.loginHistory",buildJsonObject {
                put("pagination",pagination.getValue("pagination"))
                params.text("sessionId").takeIf { it.isNotBlank() }?.let { put("sessionId",it) }
            })
            "management.accessHistory" -> {
                val result = wire.call("gateway.history",pagination)
                JsonObject(result + ("items" to JsonArray(
                    result["items"]?.jsonArray?.map { transferRecord(it.jsonObject) } ?: error("invalid_response")
                )))
            }
            "management.operations" -> wire.call("storage.history",pagination)
            "management.users" -> {
                val result = wire.call("users.list", empty)
                JsonObject(result + ("canAssignPersonalSpace" to JsonPrimitive(result["unassignedUserIds"] is JsonArray)))
            }
            "management.browseDirectories" -> {
                val offset = params["offset"]?.let { it.jsonPrimitive.intOrNull ?: error("invalid_request") } ?: 0
                require(offset >= 0) { "invalid_request" }
                val path = params["path"]?.takeUnless { it is JsonNull }?.let {
                    require(it is JsonPrimitive && it.isString && it.content.isNotBlank()) { "invalid_request" }
                    it.content
                }
                wire.call(ServerContract.BROWSE_DIRECTORIES, buildJsonObject {
                    path?.let { put("path", it) }
                    put("offset", offset)
                })
            }
            "management.assignPersonalSpace" -> {
                // Never fall through to the administrator's own setup on a missing target.
                fun required(key: String): String {
                    val value = params[key]
                    require(value is JsonPrimitive && value.isString && value.content.isNotBlank()) { "invalid_request" }
                    return value.content
                }
                val id = required("userId")
                require(id.matches(Regex("[a-z0-9]{6}"))) { "invalid_request" }
                val result = wire.call(ServerContract.CONFIGURE_PERSONAL_SPACE, buildJsonObject {
                    put("userId", id)
                    put("parentRoot", required("parentRoot"))
                    put("directoryName", required("directoryName"))
                }, true)
                val root = result["personalRoot"] as? JsonPrimitive
                check(root != null && root.isString && root.content.isNotBlank()) { "invalid_response" }
                buildJsonObject { put("assigned", true) }
            }
            "management.revokeSession" -> {
                val id=params.text("sessionId");require(id.isNotBlank())
                val sessions=wire.call("users.sessions",empty)["sessions"]!!.jsonArray
                val session=sessions.map { it.jsonObject }.firstOrNull { it.text("sessionId")==id } ?: error("invalid_request")
                // Current-device logout belongs to the native account lifecycle.
                require(session["current"]?.jsonPrimitive?.boolean != true) { "capability_denied" }
                wire.call("users.revokeSession",obj("sessionId" to JsonPrimitive(id)),true)
            }
            "management.createUser" -> {
                val name=params.text("userName").trim();val password=params.text("password")
                require(name.isNotBlank() && name.length<=64 && password.isNotEmpty() && password.length<=1024) { "invalid_request" }
                val challenge=wire.call("users.preAuth",buildJsonObject { put("userName",name);put("purpose","createUser") },true)
                check(challenge.text("algorithm")=="challenge_v1" && challenge.text("salt").isNotEmpty() && challenge.text("preAuthId").isNotEmpty()) { "service_unavailable" }
                // Enroll password verifiers; file access continues through the product HTTP APIs.
                wire.call("users.create",buildJsonObject {
                    put("userName",name)
                    params["nickname"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                        ?.let { put("nickname", it) }
                    put("language","zh-CN")
                    put("preAuthId",challenge.text("preAuthId"));put("passwordVerifier",wire.sha256(challenge.text("salt")+password))
                    smbCredential(challenge,password,wire.sha256(challenge.text("salt")+password),wire::sha256)?.let { put("smbCredential",it) }
                },true)
            }
            else -> error("capability_denied")
        }
    }
}

fun ManagementHost.withOfflineOverview(cache: MiniQueryCache, computer: () -> String) =
    cache.register("management", "management.overview", this) { live ->
        buildJsonObject {
            put("computer", computer())
            put("userName", live.getValue("user").jsonObject.getValue("userName"))
        }
    }
