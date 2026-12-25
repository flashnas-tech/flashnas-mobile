package com.hea.cli

import com.hea.cli.mobile.client.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class ClientMediaPagingTest {
    private fun row(id: String, name: String) = fields("file" to fields(
        "itemId" to id, "kind" to "file", "name" to name, "times" to fields(),
        "location" to fields("spaceId" to "sp_user", "path" to name)))
    private fun page(items: List<JsonObject>, more: Boolean) = fields(
        "items" to JsonArray(items), "pagination" to fields("hasMore" to more))

    @Test fun skipsUnmatchedPagesAndResumesFromSourceCursor() = runTest {
        val calls = mutableListOf<Int>()
        val api = ServerAccountApi { method, params, _ ->
            assertEquals(ServerContract.MEDIA, method)
            assertEquals("album", params.text("albumId"))
            val n = params.obj("pagination").number("page")!!.toInt()
            calls += n
            page(listOf(row("$n", if (n == 3 || n == 5) "$n.mov" else "$n.jpg")), n < 5)
        }
        val first = api.filteredMedia("album", 1, ClientMediaFilter.VIDEO)
        assertEquals(listOf(1, 2, 3), calls)
        assertEquals(listOf("3"), first.items.map { it.id })
        assertEquals(4, first.nextPage)
        val last = api.filteredMedia("album", first.nextPage!!, ClientMediaFilter.VIDEO)
        assertEquals(listOf(1, 2, 3, 4, 5), calls)
        assertEquals(listOf("5"), last.items.map { it.id })
        assertNull(last.nextPage)
    }

    @Test fun motionFilterUsesNasFlagAcrossPagesAndRefresh() = runTest {
        val api = ServerAccountApi { _, params, _ ->
            val n = params.obj("pagination").number("page")!!.toInt()
            val file = row("moving", "moving.jpg").obj("file")
            val moving = fields("file" to JsonObject(file + ("media" to fields("isMotionPhoto" to true))))
            page(if (n == 1) listOf(row("static","static.jpg"), row("video","ordinary.mov"))
                 else listOf(moving), n == 1)
        }
        val filter = ClientMediaFilter.parse("motion")
        val loaded = api.filteredMedia("album", 1, filter)
        assertEquals(2, loaded.lastSourcePage)
        assertEquals(listOf("moving"), loaded.items.map { it.id })
        assertEquals(loaded.items, api.refreshFilteredMedia("album", 2, filter).items)
    }

    @Test fun favoritesAreFilteredByServerBeforePagination() = runTest {
        var calls = 0
        val api = ServerAccountApi { _, params, _ ->
            calls++
            assertTrue(params.flag("favoritesOnly"))
            assertFalse(params.containsKey("albumId"))
            page(emptyList(), false)
        }
        val result = api.filteredMedia(null, 1, ClientMediaFilter.FAVORITES)
        assertTrue(result.items.isEmpty())
        assertNull(result.nextPage)
        assertEquals(1, calls)
    }

    @Test fun cancellationStopsBeforeReadingMoreSourcePages() = runTest {
        val entered = CompletableDeferred<Unit>()
        var calls = 0
        val api = ServerAccountApi { _, _, _ ->
            calls++
            if (calls == 2) { entered.complete(Unit); awaitCancellation() }
            page(listOf(row("first", "first.jpg")), true)
        }
        val request = launch { api.filteredMedia(null, 1, ClientMediaFilter.VIDEO) }
        entered.await()
        request.cancelAndJoin()
        assertEquals(2, calls)
        assertTrue(request.isCancelled)
    }

    @Test fun failureIsNotAnEmptyResultAndInvalidContinuationsStop() = runTest {
        val denied = ServerAccountApi { _, _, _ -> throw ClientException("permission_denied") }
        assertEquals("permission_denied", assertFailsWith<ClientException> {
            denied.filteredMedia(null, 1, ClientMediaFilter.PHOTO)
        }.code)
        for (items in listOf(emptyList(), listOf(row("same", "same.jpg")))) {
            var calls = 0
            val api = ServerAccountApi { _, _, _ -> calls++; page(items, true) }
            assertEquals("invalid_response", assertFailsWith<ClientException> {
                api.filteredMedia(null, 1, ClientMediaFilter.VIDEO)
            }.code)
            assertTrue(calls <= 2)
        }
    }

    @Test fun refreshKeepsSourceWindowWithoutScanningUnloadedPages() = runTest {
        val calls = mutableListOf<Int>()
        val api = ServerAccountApi { _, params, _ ->
            val n = params.obj("pagination").number("page")!!.toInt()
            calls += n
            page(listOf(row("$n", if (n == 2) "$n.mov" else "$n.jpg")), true)
        }
        val result = api.refreshFilteredMedia(null, 4, ClientMediaFilter.VIDEO)
        assertEquals(listOf(1, 2, 3, 4), calls)
        assertEquals(listOf("2"), result.items.map { it.id })
        assertEquals(4, result.lastSourcePage)
        assertEquals(5, result.nextPage)
    }

    @Test fun refreshStopsAtShortenedLibraryAndDoesNotReturnPartialSuccess() = runTest {
        val calls = mutableListOf<Int>()
        var denied = false
        val api = ServerAccountApi { _, params, _ ->
            val n = params.obj("pagination").number("page")!!.toInt()
            calls += n
            if (denied && n == 2) throw ClientException("permission_denied")
            page(listOf(row("$n", "$n.jpg")), n < 2)
        }
        val result = api.refreshFilteredMedia("album", 5, ClientMediaFilter.ALL)
        assertEquals(listOf(1, 2), calls)
        assertEquals(listOf("1", "2"), result.items.map { it.id })
        assertNull(result.nextPage)
        assertEquals(2, result.lastSourcePage)
        denied = true
        assertEquals("permission_denied", assertFailsWith<ClientException> {
            api.refreshFilteredMedia("album", 5, ClientMediaFilter.ALL)
        }.code)
    }

    @Test fun albumRefreshReplacesWholeLoadedWindowAndHandlesShrinkOrFailure() = runTest {
        val calls = mutableListOf<Int>()
        var denied = false
        val api = ServerAccountApi { method, params, _ ->
            assertEquals(ServerContract.ALBUMS, method)
            val n = params.obj("pagination").number("page")!!.toInt()
            calls += n
            if (denied && n == 2) throw ClientException("permission_denied")
            fields("albums" to JsonArray(listOf(fields("albumId" to "$n", "name" to "Album $n", "mediaCount" to 2))),
                "pagination" to fields("hasMore" to (n < 2)))
        }
        val result = api.refreshAlbums(4)
        assertEquals(listOf(1, 2), calls)
        assertEquals(listOf("1", "2"), result.items.map { it.id })
        assertEquals(2, result.page)
        assertFalse(result.hasMore)
        denied = true
        assertEquals("permission_denied", assertFailsWith<ClientException> { api.refreshAlbums(4) }.code)
    }
}
