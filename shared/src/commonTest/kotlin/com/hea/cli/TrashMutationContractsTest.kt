package com.hea.cli

import com.hea.cli.common.routing.ReplaySafety
import com.hea.cli.mobile.client.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class TrashMutationContractsTest {
    @Test fun deletionModeIsOneNonReplayableRequestWithNoFallback() = runTest {
        val calls = mutableListOf<Pair<String, JsonObject>>()
        val api = ServerAccountApi { method, params, replay ->
            assertEquals(ReplaySafety.NON_REPLAYABLE, replay)
            calls += method to params
            if (params.flag("permanent")) throw ClientException("unsupported")
            fields()
        }
        api.removeFile("/spaces/sp_test/files/a")
        assertFalse(calls.single().second.containsKey("permanent"))
        assertFailsWith<ClientException> { api.removeFile("/spaces/sp_test/files/a",true) }
        assertEquals(2,calls.size)
        assertTrue(calls.all {it.first=="storage.remove"})
        assertTrue(calls.last().second.flag("permanent"))
    }
    @Test fun systemListingKeepsUnknownFactsAndDoesNotReadPersonalTrash() = runTest {
        val api=ServerAccountApi { method,params,replay ->
            assertEquals("storage.systemTrashList",method);assertEquals(ReplaySafety.READ_ONLY,replay)
            assertEquals(2,params.obj("pagination").number("page")?.toInt())
            fields("items" to JsonArray(listOf(fields("trashId" to "native-a","name" to "photo","originalPath" to null,"size" to null))),
                "pagination" to fields("hasMore" to false))
        }
        val item=api.systemTrash(2).first.single()
        assertFalse(item.requiresDestination);assertNull(item.originalPath);assertNull(item.size)
    }
    @Test fun deniedAndMalformedSystemPagesNeverBecomeEmptySuccess() = runTest {
        val denied=ServerAccountApi { _,_,_ -> throw ClientException("permission_denied") }
        assertFailsWith<ClientException> {denied.systemTrash(1)}
        val malformed=ServerAccountApi { _,_,_ -> fields("items" to JsonArray(emptyList()),"pagination" to fields("hasMore" to true)) }
        assertFailsWith<ClientException> {malformed.systemTrash(1)}
        assertFailsWith<ClientException> {malformed.systemTrash(0)}
    }
    @Test fun restoreUsesOnlyIdentityAndMutationsDoNotReplay() = runTest {
        val calls=mutableListOf<Pair<String,JsonObject>>()
        val api=ServerAccountApi {method,params,replay ->
            assertEquals(ReplaySafety.NON_REPLAYABLE,replay);calls+=method to params
            fields("file" to fields("location" to fields("spaceId" to "sp_test", "path" to "Restored/photo (1).jpg")))
        }
        assertEquals("/spaces/sp_test/files/Restored/photo (1).jpg", api.restoreSystemTrash("os-a"))
        assertEquals("storage.systemTrashRestore",calls.single().first)
        assertEquals(fields("trashId" to "os-a"), calls.single().second)
        api.deleteSystemTrash("os-b")
        assertEquals("storage.systemTrashDelete",calls.last().first)
        assertEquals("os-b",calls.last().second.text("trashId"))
        assertFailsWith<ClientException> {api.deleteSystemTrash("")}
        assertEquals(2,calls.size)
    }
    @Test fun copyMoveDirectoryPickerUsesOnlyWritableAccountRoots() = runTest {
        val api=ServerAccountApi {method,_,_ ->
            assertEquals("storage.spaces",method)
            fields("spaces" to JsonArray(listOf(
                fields("spaceId" to "sp_a","name" to "Mine","kind" to "personal","writable" to true,"roots" to JsonArray(listOf(JsonPrimitive("")))),
                fields("spaceId" to "sp_b","name" to "Read only","kind" to "public","writable" to false,"roots" to JsonArray(listOf(JsonPrimitive("")))))))
        }
        assertEquals(listOf("/spaces/sp_a/files"),api.restoreDestinations(null,1).first.map {it.path})
    }
}
