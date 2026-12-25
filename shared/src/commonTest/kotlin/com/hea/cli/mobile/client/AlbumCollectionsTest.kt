package com.hea.cli.mobile.client

import com.hea.cli.common.routing.ReplaySafety
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.serialization.json.*
import kotlin.test.*

class AlbumCollectionsTest {
    @Test fun albumReferencesAndEditsUseStableIds() {
        val album = decodeClientAlbum(Json.parseToJsonElement("""{"albumId":"a","name":"Two","collections":[
            {"name":"Growth","collectionId":"c"},{"name":"Travel","collectionId":"d"}]}""").jsonObject)
        assertEquals("Growth · Travel",album.collectionNames)
        val first = AlbumCollections.create().renamed("Family").toggle("a").toggle("b")
        val next = first.move("a",1)
        assertEquals(listOf("b","a"),next.albumIds)
        assertEquals(first.id,next.id)
        assertEquals(listOf("b"),next.toggle("a").albumIds)
        assertTrue(next.icon().iconOnly)
        assertFalse(next.automatic().iconOnly)
    }

    @Test fun legacyListIsUsedOnlyForUnsupportedLibrary() = runTest {
        val api = ServerAccountApi { method, _, _ ->
            when(method) {
                "gallery.library" -> throw ClientException("rpc_failed","-32601")
                "gallery.list" -> fields("albums" to JsonArray(emptyList()),"pagination" to fields("hasMore" to false))
                else -> error("unexpected method")
            }
        }
        assertFalse(api.library(1).supported)
        assertFailsWith<ClientException> { api.library(1,"collection") }
        val denied = ServerAccountApi { _,_,_ -> throw ClientException("permission_denied") }
        assertFailsWith<ClientException> { denied.library(1) }
    }

    @Test fun collectionWritesCarryRevisionAndWatchOptions() = runTest {
        val calls = mutableListOf<Pair<String, JsonObject>>()
        val api = ServerAccountApi { method, params, replay ->
            assertEquals(ReplaySafety.NON_REPLAYABLE,replay)
            calls.add(method to params)
            if (method == "gallery.saveCollection") JsonObject(params + ("revision" to JsonPrimitive(1)))
            else fields("jobId" to "accepted")
        }
        val draft=AlbumCollections.create().renamed("Family").toggle("one")
        val saved=api.saveCollection(draft)
        assertEquals(1L,saved.revision)
        val path=ServerContract.path(fields("spaceId" to "sp_a","path" to "Family"))
        api.importFolder(path,false,true,false,saved.id,true)
        api.importFolder(path,true,false,true,saved.id)
        assertEquals("gallery.watchDirectory",calls[1].first)
        assertTrue(calls[1].second.flag("includeFuture"))
        assertEquals(JsonPrimitive(false),calls[1].second["showInAll"])
        assertEquals(saved.id,calls[2].second.text("collectionId"))
        assertFalse("includeFuture" in calls[2].second)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun oneImportMonitorCoalescesWorkAndStopsOnSessionChange() = runTest {
        val requests = mutableListOf<String>()
        val results = mutableListOf<Boolean>()
        var current = true
        val api = ServerAccountApi { method, params, _ ->
            assertEquals("jobs.get", method)
            val key = params.text("jobId")
            requests.add(key)
            if (key == "offline") throw ClientException("unreachable")
            fields("state" to if (key == "slow" && requests.count { it == key } == 1) "running" else "completed")
        }
        val monitor = GalleryImportMonitor(this, api, { current }, { results.add(it) })
        monitor.track("slow"); monitor.track("slow"); monitor.track("fast")
        advanceTimeBy(500); runCurrent()
        assertEquals(listOf("slow","fast"), requests)
        assertEquals(listOf(false), results)
        advanceUntilIdle()
        assertEquals(listOf("slow","fast","slow"), requests)
        assertEquals(listOf(false,false), results)
        monitor.track("offline")
        advanceUntilIdle()
        assertEquals(3, requests.count { it == "offline" })
        assertTrue(results.last())
        monitor.track("late"); current = false
        advanceUntilIdle()
        assertFalse("late" in requests)
        assertEquals(3, results.size)
        monitor.close()
    }
}
