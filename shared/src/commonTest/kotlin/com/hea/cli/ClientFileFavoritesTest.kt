package com.hea.cli

import com.hea.cli.common.routing.ReplaySafety
import com.hea.cli.fs.FsNodeKind
import com.hea.cli.mobile.client.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class ClientFileFavoritesTest {
    private fun file(space: String, path: String, kind: String) = fields(
        "name" to path.substringAfterLast('/'), "kind" to kind, "size" to 4_294_967_296L,
        "location" to fields("spaceId" to space, "path" to path), "times" to fields())

    @Test fun listsFilesDirectoriesAndDirectReferencesWithoutGalleryFiltering() = runTest {
        val api = ServerAccountApi { method, params, replay ->
            assertEquals("storage.favorites", method)
            assertEquals(ReplaySafety.READ_ONLY, replay)
            assertEquals(2, params.obj("pagination").number("page")?.toInt())
            assertEquals(setOf("pagination"), params.keys)
            fields("files" to JsonArray(listOf(file("sp_alice", "Docs", "directory"),
                file("sp_host_root", "family/你好.txt", "file"))), "pagination" to fields("hasMore" to true))
        }
        val result = api.fileFavorites(2)
        assertTrue(result.hasMore)
        assertEquals(FsNodeKind.DIRECTORY, result.items.first().kind)
        assertEquals("/spaces/sp_host_root/files/family/你好.txt", result.items.last().path.value)
        assertEquals(4_294_967_296L, result.items.last().sizeBytes)
        assertTrue(result.items.all { it.favorite })
    }
    @Test fun directoryReadStaysBoundToFavoriteIdentity() = runTest {
        val selector = fields("spaceId" to "sp_alice", "itemId" to "folder-id")
        var current = "Books"
        var child = "Books/Original"
        var listings = 0
        val api = ServerAccountApi { method, params, _ ->
            assertEquals(selector, params.obj("target"))
            when (method) {
                "storage.stat" -> JsonObject(file("sp_alice", current, "directory") + ("itemId" to JsonPrimitive("folder-id")))
                "storage.readdir" -> {
                    listings++
                    fields("files" to JsonArray(listOf(file("sp_alice", child, "directory"))),
                        "pagination" to fields("hasMore" to false))
                }
                else -> error(method)
            }
        }
        suspend fun load() = api.favoriteDirectory("/spaces/sp_alice/files/Books", "folder-id", 1)
        assertEquals("Original", load().items.single().name)
        current = "Renamed"
        assertEquals("media_unavailable", assertFailsWith<ClientException> { load() }.code)
        assertEquals(1, listings)
        current = "Books"
        child = "Renamed/Original"
        assertEquals("media_unavailable", assertFailsWith<ClientException> { load() }.code)
    }
    @Test fun unsettingIndexedFavoriteUsesSpaceAndId() = runTest {
        val old = "/spaces/sp_alice/files/Shared"
        val ref = assertNotNull(SpacePaths.storageReference(old, "folder-id"))
        assertEquals(ref, SpacePaths.storageReference("/spaces/sp_alice/files/Renamed", "folder-id"))
        assertEquals(old, SpacePaths.storageReference(old, old))
        val api = ServerAccountApi { method, params, _ ->
            assertEquals("storage.favorite", method)
            assertEquals(fields("spaceId" to "sp_alice", "itemId" to "folder-id"), params.obj("target"))
            assertFalse(params.flag("favorite"))
            fields()
        }
        api.setFileFavorite(ref, false)
    }
    @Test fun cachedFavoriteMustStillBelongToTheSameFileWhenOnline() = runTest {
        val selector = fields("spaceId" to "sp_alice", "itemId" to "original")
        var returnedId = "original"
        val api = ServerAccountApi { method, params, replay ->
            assertEquals("storage.stat", method)
            assertEquals(selector, params.obj("target"))
            assertEquals(ReplaySafety.READ_ONLY, replay)
            JsonObject(file("sp_alice", "Moved/file.txt", "file") + ("itemId" to JsonPrimitive(returnedId)))
        }
        api.verifyFavoriteFile("/spaces/sp_alice/items/original")
        returnedId = "replacement"
        assertEquals("media_unavailable", assertFailsWith<ClientException> {
            api.verifyFavoriteFile("/spaces/sp_alice/items/original")
        }.code)
    }
    @Test fun mutationsUseStorageTargetAndAreNotAutomaticallyReplayed() = runTest {
        val values = mutableListOf<Boolean>()
        val api = ServerAccountApi { method, params, replay ->
            assertEquals("storage.favorite", method)
            assertEquals(ReplaySafety.NON_REPLAYABLE, replay)
            assertEquals("sp_public", params.obj("target").text("spaceId"))
            assertEquals("目录/a b.txt", params.obj("target").text("path"))
            values += params.flag("favorite")
            fields()
        }
        api.setFileFavorite("/spaces/sp_public/files/目录/a b.txt", true)
        api.setFileFavorite("/spaces/sp_public/files/目录/a b.txt", false)
        assertEquals(listOf(true, false), values)
    }
    @Test fun rejectsInvalidPageAndNonadvancingEmptyPage() = runTest {
        var calls=0
        val api=ServerAccountApi { _,_,_ ->
            calls++
            fields("files" to JsonArray(emptyList()),"pagination" to fields("hasMore" to true))
        }
        assertFailsWith<ClientException> {api.fileFavorites(0)}
        assertEquals(0,calls)
        assertFailsWith<ClientException> {api.fileFavorites(1)}
        assertEquals(1,calls)
    }
    @Test fun permissionFailureIsNotConvertedToEmptySuccess() = runTest {
        val api=ServerAccountApi { _,_,_ -> throw ClientException("permission_denied") }
        assertEquals("permission_denied",assertFailsWith<ClientException>{api.fileFavorites(1)}.code)
    }
}
