package com.hea.cli

import com.hea.cli.mobile.client.*
import com.hea.cli.common.routing.ReplaySafety
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class ClientSearchTest {
    private class History : SearchHistoryStore {
        var entries = listOf("old", "trip")
        override suspend fun read() = entries
        override suspend fun write(values: List<String>) { entries = values }
    }
    private val file = """{"kind":"file","favorite":true,"file":{"itemId":"i1","name":"trip.jpg","kind":"file","location":{"spaceId":"sp_user","path":"trip.jpg"},"times":{},"format":{"mimeType":"image/jpeg"}}}"""

    @Test fun searchMapsTaggedHitsAndDoesNotTreatHighlightHtmlAsMarkup() = runTest {
        var params: JsonObject? = null
        val search = ServerSearch { method, body, replay ->
            assertEquals("search.query", method); assertEquals(ReplaySafety.READ_ONLY, replay); params = body
            Json.parseToJsonElement("""{"items":[$file,{"kind":"document","file":${Json.parseToJsonElement(file).jsonObject["file"]},"excerpt":"<img src=x> trip","matchedContent":"<b>trip</b>"}],"pagination":{"hasMore":true}}""").jsonObject
        }
        val result = search.query(" trip ", ClientSearchScope.FILES, page = 2, directory = "/spaces/sp_user/files/photos")
        assertEquals(2, params!!["pagination"]!!.jsonObject["page"]!!.jsonPrimitive.int)
        assertEquals("photos", params!!["directory"]!!.jsonObject["path"]!!.jsonPrimitive.content)
        assertEquals("trip", params!!["text"]!!.jsonPrimitive.content)
        assertTrue(result.items[0].file!!.favorite)
        assertEquals("<img src=x> trip", result.items[1].excerpt)
        assertTrue(result.hasMore)
        assertFailsWith<ClientException> { search.query("x", ClientSearchScope.DOCUMENTS, directory = "/spaces/sp_user/files") }
        assertFailsWith<ClientException> { search.query("字".repeat(171), ClientSearchScope.FILES) }
    }

    @Test fun nativeGroupsHistoryAndPagination() = runTest {
        val history = History()
        val client = ClientSearch(ServerSearch { _, params, _ ->
            val scope = params["scope"]!!.jsonPrimitive.content
            if(scope == "documents") error("offline")
            Json.parseToJsonElement("""{"items":${if(scope == "files") "[$file]" else "[]"},"pagination":{"hasMore":true}}""").jsonObject
        }, history)
        val groups = client.query("Trip")
        assertEquals(ClientSearchScope.content, groups.map { it.scope })
        assertTrue(groups[1].failed)
        assertEquals("i1", groups[0].items.single().file?.id)
        assertEquals(listOf("Trip", "old"), client.history())
        val next = client.query("Trip", ClientSearchScope.FILES, 2).single()
        assertEquals(2, next.page); assertTrue(next.hasMore)
        client.removeHistory("Trip"); assertEquals(listOf("old"), client.history())
        client.clearHistory(); assertTrue(client.history().isEmpty())
        repeat(12) { client.query("q$it", ClientSearchScope.FILES) }
        assertEquals(10, client.history().size)
        assertFailsWith<IllegalArgumentException> { client.query("x", ClientSearchScope.OPERATIONS) }
    }
    @Test fun permissionFailureIsNotPresentedAsAnEmptyCategory() = runTest {
        val client = ClientSearch(ServerSearch { _, _, _ -> error("permission_denied") }, History())
        val error = assertFailsWith<IllegalStateException> { client.query("trip") }
        assertEquals("permission_denied", error.message)
    }
}
