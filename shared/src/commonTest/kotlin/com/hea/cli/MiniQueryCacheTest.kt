package com.hea.cli

import com.hea.cli.common.scope.*
import com.hea.cli.mobile.client.AccountSnapshotStore
import com.hea.cli.mobile.miniapp.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class MiniQueryCacheTest {
    private class Disk : AccountSnapshotStore {
        override val scope = AccountScope(ServerIdentity("test"), "alice")
        val values = mutableMapOf<String,JsonObject>()
        override suspend fun read(key: String) = values[key]
        override suspend fun write(key: String, value: JsonObject) { values[key] = value }
        override suspend fun remove(key: String) { values.remove(key) }
    }

    private fun request(method: String, page: Int = 1) = buildJsonObject {
        put("method", method); put("offlineSnapshot", 1); put("page", page)
    }

    @Test fun offlineNameAndFoldersSurviveReopeningWithoutServerCalls() = runTest {
        val disk = Disk()
        var online = true
        val cache = MiniQueryCache(disk, { online }, {})
        val native = SyncCoordinatorTest.Native()
        native.record = buildJsonObject {
            put("enrollment", buildJsonObject { put("folderId","notes"); put("serverDeviceId","private-id") })
            put("paused",true)
        }
        val local = SyncCoordinator(AccessWire { _,_,_ -> error("unexpected sync request") },native,{})
        val wire = AccessWire { method,_,_ ->
            check(online)
            when(method) {
                "cloudDiscovery.get" -> buildJsonObject { put("name","macm3");put("enabled",true);put("revision",2) }
                "sync.list" -> buildJsonObject { put("available",true);put("folders",buildJsonArray {
                    add(buildJsonObject { put("folderId","notes");put("location",buildJsonObject {put("path","Documents/Notes");put("spaceId","sp_a")}) })
                }) }
                else -> error("unexpected $method")
            }
        }
        fun read(method:String) = buildJsonObject {put("method",method);put("offlineSnapshot",1)}
        fun access() = AccessHost(wire).withOfflineName(cache)
        fun sync() = SyncHost(wire,local).withOfflineFolders(cache) {"macm3"}
        val name=read("access.get");val folders=read("sync.list")
        online=false
        val cold=sync().invoke("rpc",folders).jsonObject
        assertEquals(JsonPrimitive("missing"),cold["source"])
        assertEquals(JsonPrimitive("notes"),cold.getValue("localFolders").jsonArray.single().jsonObject["folderId"])
        online=true
        access().invoke("rpc",name); sync().invoke("rpc",folders)
        online=false
        assertEquals(JsonPrimitive("macm3"),access().invoke("rpc",name).jsonObject.getValue("value").jsonObject["name"])
        val saved=sync().invoke("rpc",folders).jsonObject
        assertEquals(JsonPrimitive("saved"),saved["source"])
        assertEquals(JsonPrimitive("paused"),saved.getValue("localFolders").jsonArray.single().jsonObject["state"])
        assertTrue(saved.toString().contains("Documents/Notes"));assertFalse(saved.toString().contains("private-id"))
        assertNull(saved.getValue("localFolders").jsonArray.single().jsonObject["sendItems"])
    }

    @Test fun onlyRegisteredReadsAndFieldsAreSavedAndKeysAreIsolated() = runTest {
        val disk = Disk()
        var online = true
        var calls = 0
        val cache = MiniQueryCache(disk, { online }, {})
        val wire = MiniHost { _,_ -> calls++; buildJsonObject { put("name","home"); put("secret","private") } }
        fun host(app: String) = cache.register(app,"list",wire,setOf("page")) { JsonObject(it.filterKeys { key -> key == "name" }) }
        val a = host("alpha")
        a.invoke("rpc", buildJsonObject { put("method","write") })
        assertTrue(disk.values.isEmpty())
        assertFailsWith<IllegalArgumentException> { a.invoke("rpc", request("write")) }
        assertFailsWith<IllegalArgumentException> { a.invoke("rpc", JsonObject(request("list") + ("token" to JsonPrimitive("private")))) }
        a.invoke("rpc", request("list"))
        assertEquals(setOf("name"),disk.values.values.single().keys)
        online = false
        assertEquals(JsonPrimitive("saved"), a.invoke("rpc",request("list")).jsonObject["source"])
        for (miss in listOf(a.invoke("rpc",request("list",2)), host("beta").invoke("rpc",request("list"))))
            assertEquals(JsonPrimitive("missing"),miss.jsonObject["source"])
        assertEquals(2,calls)
    }

    @Test fun delayedReadCannotRestoreDataAfterDenialAndOfflineReadsDoNotQueueBehindIt() = runTest {
        val disk = Disk()
        var online = true
        var deny = false
        var wait = false
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val host = MiniQueryCache(disk,{ online },{}).register("alpha","list",MiniHost { _,_ ->
            if (deny) error("permission_denied")
            if (wait) { started.complete(Unit); release.await() }
            buildJsonObject { put("name","first") }
        },setOf("page")) { it }
        host.invoke("rpc",request("list"))
        wait = true
        val old = async { assertFailsWith<IllegalStateException> { host.invoke("rpc",request("list")) } }
        started.await()
        online=false
        assertEquals(JsonPrimitive("saved"),host.invoke("rpc",request("list")).jsonObject["source"])
        online=true; deny=true
        assertFailsWith<IllegalStateException> { host.invoke("rpc",request("list")) }
        release.complete(Unit); old.await()
        assertTrue(disk.values.isEmpty())
    }
}
