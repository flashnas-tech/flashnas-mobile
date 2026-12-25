package com.hea.cli

import com.hea.cli.common.routing.ReplaySafety
import com.hea.cli.mobile.client.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class MediaReanalysisTest {
    @Test fun explicitScopeAndDefaultNeverImplyAWholeSpaceRebuild() = runTest {
        val calls = mutableListOf<Pair<String, JsonObject>>()
        val api = ServerAccountApi { method, params, replay ->
            assertEquals(ReplaySafety.NON_REPLAYABLE, replay)
            calls += method to params
            buildJsonObject { put("jobId", "accepted") }
        }
        assertEquals("accepted", api.reanalyzeMedia("/spaces/sp_123456/items/item1", null))
        val first = calls.single()
        assertEquals("storage.scan", first.first)
        assertEquals(Json.parseToJsonElement("""{"target":{"spaceId":"sp_123456","itemId":"item1"},"recursive":true,"analysis":{"mode":"rebuild","include":["media"]}}"""), first.second)
        for (type in listOf("images", "videos", "audio")) {
            api.reanalyzeMedia("/spaces/sp_123456/files/A B", null, type, false)
            val params = calls.last().second
            assertEquals("A B", params.getValue("target").jsonObject.getValue("path").jsonPrimitive.content)
            assertFalse(params.getValue("recursive").jsonPrimitive.boolean)
            assertEquals(JsonArray(listOf(JsonPrimitive(type))), params.getValue("analysis").jsonObject["include"])
        }
        for (type in listOf("all", "images", "videos")) {
            api.reanalyzeMedia(null, "album1", type)
            assertEquals("gallery.reanalyze", calls.last().first)
            assertEquals(Json.parseToJsonElement("""{"albumId":"album1","media":"$type"}"""), calls.last().second)
        }
        assertFailsWith<ClientException> { api.reanalyzeMedia(null, "*") }
        assertFailsWith<ClientException> { api.reanalyzeMedia(null, "album1", "audio") }
        assertFailsWith<ClientException> { api.reanalyzeMedia("/spaces/sp_123456/files", null) }
        assertFailsWith<ClientException> { api.reanalyzeMedia(null, null) }
        assertFailsWith<ClientException> { api.reanalyzeMedia("file", "album1") }
        assertFailsWith<ClientException> { api.reanalyzeMedia("file", null, "unknown") }
        assertEquals(7, calls.size)
    }

    @Test fun unsupportedFilterIsNotRetriedAndMissingJobIsNotSuccess() = runTest {
        var attempts = 0
        val api = ServerAccountApi { _, _, _ ->
            attempts++
            if (attempts == 1) error("unsupported")
            JsonObject(emptyMap())
        }
        assertFailsWith<IllegalStateException> { api.reanalyzeMedia("/spaces/sp_user/items/id", null, "videos") }
        assertEquals(1, attempts)
        assertFailsWith<ClientException> { api.reanalyzeMedia(null, "album1") }
        assertEquals(2, attempts)
    }
}
