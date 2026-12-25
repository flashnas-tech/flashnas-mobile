package com.hea.cli
import com.hea.cli.mobile.miniapp.*
import com.hea.cli.mobile.client.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class DownloadHostTest {
    @Test fun preparationIsExplicitAndAdminOnlyAndRejectsCallerSelectedComponents() = runTest {
        for ((appId, componentId) in listOf("download" to "remote-downloader", "nvr" to "nvr")) {
            verifyPreparation(appId, componentId)
        }
    }
    private suspend fun verifyPreparation(appId: String, componentId: String) {
        val calls = mutableListOf<String>()
        var role = "member"
        var installed = false
        var missingDependency = true
        val api = ServerUpdatesApi("nas-a") { method, params, _ ->
            calls += method
            when(method) {
                "mgmt.modules.list" -> fields("items" to JsonArray(listOf(fields("id" to componentId,
                    "installedVersion" to "4.0.0", "activeVersion" to if(installed) "4.0.0" else null,
                    "businessApiVersions" to JsonArray(listOf(JsonPrimitive(1))), "state" to if(installed && !missingDependency) "running" else "missing", "businessAllowed" to true))))
                "mgmt.updates.status" -> fields("deviceId" to "nas-a", "phase" to "idle", "operationId" to null, "request" to null, "canCancel" to false, "component" to null)
                "mgmt.updates.apply" -> {
                    assertEquals(componentId, params.text("componentId"))
                    installed = true
                    missingDependency = false
                    fields("deviceId" to "nas-a", "state" to "upToDate", "restart" to "none", "operationId" to null)
                }
                else -> error("unexpected $method")
            }
        }
        val wire = NvrWire { method, _, _ ->
            assertEquals("users.me", method); fields("role" to role)
        }
        val host = if (appId == "nvr") NvrHost(wire, updates = api) else DownloadHost(wire, api)
        suspend fun invoke(method: String) = host.invoke("rpc", fields("method" to method)).jsonObject
        assertFalse(invoke("$appId.capability").flag("installed"))
        invoke("$appId.preparation")
        assertFalse("mgmt.updates.apply" in calls)
        assertFails { invoke("$appId.prepare") }
        assertFalse("mgmt.updates.apply" in calls)
        role = "admin"
        assertFails { host.invoke("rpc", fields("method" to "$appId.prepare", "componentId" to "nvr")) }
        assertEquals("ready", invoke("$appId.prepare").text("phase"))
        assertEquals(1, calls.count { it == "mgmt.updates.apply" })
        assertTrue(invoke("$appId.capability").flag("available"))
        assertTrue(calls.none { it == "remoteDownloader.add" })
    }
    @Test fun realTransportAndRootSelection() = runTest {
        val calls=mutableListOf<Triple<String,JsonObject,Boolean>>()
        val host=DownloadHost(NvrWire {method,params,mutation ->
            calls+=Triple(method,params,mutation)
            buildJsonObject {put("items",JsonArray(emptyList()));put("total",0)}
        })
        val response=host.invoke("rpc",buildJsonObject {put("method","remoteDownloader.query")}).jsonObject
        assertEquals(0,response["total"]!!.jsonPrimitive.int)
        assertEquals("remoteDownloader.query",calls.last().first)
        assertFalse(calls.last().third)
        val target=buildJsonObject {put("spaceId","sp_abc123");put("path","")}
        host.invoke("fs.list",buildJsonObject {put("target",target)})
        assertEquals("storage.readdir",calls.last().first)
        assertEquals(target,calls.last().second["target"])
        host.invoke("rpc",buildJsonObject {put("method","remoteDownloader.add");put("url","https://example.com/file");put("destination",target);put("idempotencyKey","stable-key")})
        assertTrue(calls.last().third)
        assertEquals("stable-key",calls.last().second["idempotencyKey"]!!.jsonPrimitive.content)
        assertFalse(host.invoke("context",buildJsonObject {}) .jsonObject["preview"]!!.jsonPrimitive.boolean)
        for(method in listOf("downloads.list","nvr.cameras.list","users.create")) {
            assertFailsWith<IllegalArgumentException> { host.invoke("rpc",buildJsonObject {put("method",method)}) }
        }
    }
    @Test fun acknowledgementMustIncludeEveryRequestedTask() = runTest {
        var accepted=listOf<String>()
        val host=DownloadHost(NvrWire {_,_,_->buildJsonObject {put("taskIds",JsonArray(accepted.map(::JsonPrimitive)))}})
        for(method in listOf("remoteDownloader.remove","remoteDownloader.control")) {
            val request=buildJsonObject {put("method",method);put("taskIds",JsonArray(listOf(JsonPrimitive("owned-task"))))}
            accepted=emptyList()
            assertFailsWith<IllegalStateException> {host.invoke("rpc",request)}
            accepted=listOf("owned-task")
            assertEquals(1,host.invoke("rpc",request).jsonObject["taskIds"]!!.jsonArray.size)
        }
    }

}
