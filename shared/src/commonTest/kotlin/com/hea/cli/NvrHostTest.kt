package com.hea.cli

import com.hea.cli.mobile.miniapp.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class NvrHostTest {
    @Test fun localRecordingResultsRequireExplicitHostSupport() = runTest {
        val wire = NvrWire { method, _, _ ->
            assertEquals("users.me", method)
            buildJsonObject { put("role", "admin") }
        }
        for (tracking in listOf(false, true)) {
            for (results in listOf(false, true)) {
                val context = NvrHost(wire, tracksDownloads = tracking, recordingResults = results)
                    .invoke("context", buildJsonObject {}).jsonObject
                assertEquals(tracking, context.getValue("tracksDownloads").jsonPrimitive.boolean)
                assertEquals(tracking && results, context["recordingResults"]?.jsonPrimitive?.boolean == true)
            }
        }
    }

    @Test fun bridgeUsesRealProtocolAndRestrictsCapabilities() = runTest {
        val calls=mutableListOf<Triple<String,JsonObject,Boolean>>()
        val host=NvrHost(NvrWire { method,params,mutation ->
            calls+=Triple(method,params,mutation)
            buildJsonObject { put("role","admin");put("items",JsonArray(emptyList())) }
        })
        val bridge=MiniBridge("nvr","account",{"account"},host)
        suspend fun request(method:String, extra:Map<String,JsonElement> = emptyMap()):JsonObject {
            val params=JsonObject(mapOf("method" to JsonPrimitive(method))+extra)
            return Json.parseToJsonElement(bridge.handle(buildJsonObject {put("id","r1");put("operation","rpc");put("params",params)}.toString())).jsonObject
        }
        assertNotNull(request("nvr.cameras.list")["result"])
        assertEquals("nvr.cameras.list",calls.last().first)
        assertFalse(calls.last().third)
        request("nvr.cameras.record",mapOf("cameraId" to JsonPrimitive("cam"),"recording" to JsonPrimitive(false)))
        assertEquals(false,calls.last().second["recording"]!!.jsonPrimitive.boolean)
        assertTrue(calls.last().third)
        val count=calls.size
        assertNotNull(request("hub.nvr.schedule")["error"])
        assertEquals(count,calls.size)
        val context=host.invoke("context",buildJsonObject {}).jsonObject
        assertTrue(context["admin"]!!.jsonPrimitive.boolean)
        assertFalse(context["preview"]!!.jsonPrimitive.boolean)
    }
    @Test fun directoryAndMediaRemainAccountBound() = runTest {
        var called=""
        var payload=buildJsonObject {}
        val host=NvrHost(NvrWire { method,params,_ ->called=method;payload=params;buildJsonObject {} },MiniHost { op,params ->called=op;params })
        val target=buildJsonObject {put("spaceId","sp_abc123");put("path","照片/录像")}
        host.invoke("fs.list",buildJsonObject {put("target",target);put("page",2)})
        assertEquals("storage.readdir",called)
        assertEquals(target,payload["target"])
        assertEquals("directory",payload["filter"]!!.jsonObject["kinds"]!!.jsonArray[0].jsonPrimitive.content)
        val result=host.invoke("media.play",buildJsonObject {put("sessionId","a".repeat(32))})
        assertEquals("media.play",called)
        assertNotNull(result.jsonObject["sessionId"])
        assertFailsWith<IllegalArgumentException> { host.invoke("rpc",buildJsonObject {put("method","users.create")}) }
    }
    @Test fun liveUsesStandardSharedSpaceAndRejectsPrivatePaths() {
        val target=buildJsonObject { put("spaceId","sp_system_cache");put("path","nvr/live/cam_1/${"a".repeat(32)}/index.m3u8") }
        assertEquals("/spaces/sp_system_cache/files/nvr/live/cam_1/${"a".repeat(32)}/index.m3u8",nvrLivePath(target))
        for(path in listOf("/nvr/live/session/index.m3u8", "/spaces/sp_user/files/password", "/spaces/sp_system_cache/files/nvr/live/../index.m3u8")) {
            assertFailsWith<IllegalArgumentException> { requireNvrLivePath(path) }
        }
    }
    @Test fun bindingCreatesExactPersonalDirectoryAndPreservesExistingDestination() = runTest {
        val calls=mutableListOf<String>()
        val target=buildJsonObject {put("spaceId","sp_alice");put("path","NVR")}
        var existing=false
        val host=NvrHost(NvrWire { method,params,_ ->
            calls+=method
            when(method) {
                "storage.spaces" -> Json.parseToJsonElement("""{"spaces":[{"spaceId":"sp_alice","kind":"personal","writable":true,"roots":[""]}]}""").jsonObject
                "storage.mkdir" -> {assertEquals("fail",params["conflict"]!!.jsonPrimitive.content);error("already exists")}
                "storage.stat" -> buildJsonObject {put("kind","directory");put("location",target)}
                "nvr.cameras.bindDiscovered" -> buildJsonObject {put("cameraId","cam");put("destination",if(existing) buildJsonObject {put("spaceId","sp_alice");put("path","Custom")} else JsonNull)}
                "nvr.cameras.destination" -> {assertEquals(target,params["destination"]);buildJsonObject {put("cameraId","cam");put("destination",target)}}
                else -> error(method)
            }
        })
        val request=buildJsonObject {put("method","nvr.cameras.bindDiscovered");put("cameraId","cam");put("discoveryId","d");put("name","Camera")}
        assertEquals(target,host.invoke("rpc",request).jsonObject["destination"])
        existing=true;calls.clear();host.invoke("rpc",request)
        assertFalse("nvr.cameras.destination" in calls)
    }
    @Test fun defaultDirectoryFileCollisionDoesNotBindCamera() = runTest {
        var bound=false
        val host=NvrHost(NvrWire { method,_,_ ->
            when(method) {
                "storage.spaces" -> Json.parseToJsonElement("""{"spaces":[{"spaceId":"sp_a","kind":"personal","writable":true,"roots":[""]}]}""").jsonObject
                "storage.mkdir" -> error("conflict")
                "storage.stat" -> buildJsonObject {put("kind","file")}
                else -> {bound=true;buildJsonObject {}}
            }
        })
        assertFailsWith<IllegalArgumentException> {host.invoke("rpc",buildJsonObject {put("method","nvr.cameras.bindDiscovered")})}
        assertFalse(bound)
    }

}
