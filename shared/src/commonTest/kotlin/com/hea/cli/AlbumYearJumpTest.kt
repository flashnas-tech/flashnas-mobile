package com.hea.cli

import com.hea.cli.common.routing.ReplaySafety
import com.hea.cli.mobile.client.*
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.serialization.json.*
import kotlin.test.*

class AlbumYearJumpTest {
    private fun bucket(date: String?, offset: Int, count: Int) =
        fields("date" to date, "offset" to offset, "count" to count)
    private val request = fields("albumId" to "one", "filter" to "photo", "timeZone" to "Asia/Shanghai")
    private fun row(index: Int) = fields("file" to fields("itemId" to "id-$index", "kind" to "file",
        "name" to "$index.jpg", "location" to fields("spaceId" to "sp_home", "path" to "$index.jpg"),
        "times" to fields("modifiedAt" to 1)))

    private val summary = fields("total" to 2000, "windowSize" to 192,
        "years" to JsonArray(listOf(bucket("2026", 0, 383), bucket("2023", 383, 1614),
            bucket("2017", 1997, 1), bucket(null, 1998, 2))),
        "months" to JsonArray(listOf(bucket("2026-12", 0, 383), bucket("2023-12", 383, 7),
            bucket("2023-01", 390, 1607), bucket("2017-02", 1997, 1), bucket(null, 1998, 2))),
        "days" to JsonArray(listOf(bucket("2026-12-01", 0, 383), bucket("2023-12-25", 383, 5),
            bucket("2023-12-01", 388, 2), bucket("2023-01-01", 390, 1607),
            bucket("2017-02-28", 1997, 1), bucket(null, 1998, 2))),
        "cursors" to JsonArray(List(10) { fields("captured" to 1L, "itemId" to "id-${it*192+191}") }))

    @Test fun sparseYearsAlwaysStartAtTheFirstSectionRegardlessOfDensity() = runTest {
        val wall = AlbumTimeline.decode(summary, request, { _,_,_ -> error("no media reads") }, backgroundScope)
        assertEquals(listOf("2026","2023","2017"), wall.jumpYears.map { it.date })
        assertNull(wall.yearAt(-1))
        assertEquals("2026", wall.yearAt(382))
        assertEquals("2023", wall.yearAt(383))
        assertEquals("2023", wall.yearAt(1996))
        assertEquals("2017", wall.yearAt(1997))
        assertNull(wall.yearAt(1998))
        assertNull(wall.yearAt(2000))
        assertNull(wall.yearStart("2024"))
        for (level in -2..2) {
            val sections = wall.sections(level)
            val start = assertNotNull(wall.yearStart(assertNotNull(wall.yearAt(1990))))
            assertEquals(383, start.index)
            assertEquals(if (level == PhotoGridZoom.day) "2023-12-25" else "2023-12",
                sections.single { it.offset == start.index }.date)
            assertEquals(2, start.adjacent(1)?.page)
            assertEquals(382, start.adjacent(-1)?.index)
        }
    }

    @Test fun directLastCursorAndOfflineReuseNeverWalkEarlierWindows() = runTest {
        var reads = 0
        val wall = AlbumTimeline.load({ method, params, replay ->
            assertEquals(ReplaySafety.READ_ONLY, replay)
            if (method == "gallery.timeline") {
                assertEquals(request, params)
                summary
            } else {
                assertEquals("gallery.mediaWindow", method)
                assertEquals(request, params["query"])
                assertEquals(summary.rows("cursors").last(), params["after"])
                assertEquals(80L, params.number("limit"))
                reads++
                fields("items" to JsonArray(List(80) { row(it + 1920) }))
            }
        }, "one", ClientMediaFilter.PHOTO, "Asia/Shanghai", backgroundScope)
        assertNull(wall.yearWindow("2017", false))
        assertNull(wall.yearWindow("2022", true))
        assertEquals(0, reads)
        val target = assertNotNull(wall.yearStart("2017"))
        val page = assertNotNull(wall.yearWindow("2017", true))
        assertEquals("id-1997", page[target.local].id)
        assertSame(page, wall.yearWindow("2017", false))
        assertSame(page, wall.yearWindow("2017", true))
        assertNull(wall.yearWindow("2023", false))
        assertEquals(1, reads)
    }

    @Test fun failurePreservesLoadedWindowsAndCanBeRetried() = runTest {
        var tries = 0
        val wall = AlbumTimeline.decode(summary, request, { _,params,_ ->
            val start = if ("after" in params) 192 else 0
            if (start > 0 && tries++ == 0) error("offline")
            fields("items" to JsonArray(List(192) { row(start + it) }))
        }, backgroundScope)
        val old = wall.window(0)
        assertFailsWith<IllegalStateException> { wall.yearWindow("2023", true) }
        assertSame(old, wall.yearWindow("2026", false))
        assertNull(wall.yearWindow("2023", false))
        assertEquals("id-383", wall.yearWindow("2023", true)?.last()?.id)
    }
    private class Library {
        var counts = listOf(2025 to 5, 2020 to 6, 2017 to 1)
        var summaries = 0
        val pages = mutableListOf<Int>()
        var broken = false
        var before: suspend () -> Unit = {}
        val date: (Long) -> String? = { "$it-07-31" }
        val key = AlbumTimelineCache.Key("one", ClientMediaFilter.PHOTO, "Asia/Shanghai", "1")
        val wire = ServerAccountTransport { method, params, _ ->
            val items = counts.flatMap { (year, count) -> List(count) { year } }
            if (method == "gallery.timeline") {
                summaries++
                fun periods(suffix: String): JsonArray {
                    var rank = 0
                    return JsonArray(counts.map { (year, n) ->
                        fields("date" to "$year$suffix", "offset" to rank, "count" to n).also { rank += n }
                    })
                }
                fields("total" to items.size, "windowSize" to 4, "years" to periods(""),
                    "months" to periods("-07"), "days" to periods("-07-31"),
                    "cursors" to JsonArray(List((items.size - 1) / 4) { index ->
                        fields("captured" to 1, "itemId" to "i-${4 * index + 3}")
                    }))
            } else {
                val first = (params["after"] as? JsonObject)?.text("itemId")?.substringAfter('-')?.toInt()?.plus(1) ?: 0
                pages += first / 4
                before()
                fields("items" to JsonArray(items.drop(first).take(params.number("limit")!!.toInt()).mapIndexed { i, year ->
                    fields("itemId" to "i-${first + i}", "name" to "test", "kind" to "file",
                        "times" to fields("modifiedAt" to if (broken) 1999 else year),
                        "location" to fields("spaceId" to "sp_home", "path" to "file-${first + i}"))
                }))
            }
        }
    }

    @Test fun eachExplicitOpenRefreshesOnceAndKeepsTheOldGridUntilPublication() = runTest {
        val cache = AlbumTimelineCache(backgroundScope)
        val lib = Library()
        val old = cache.obtain(lib.key, lib.wire)
        old.window(0)
        val cancelled = assertNotNull(cache.openYears(lib.key, lib.wire, lib.date))
        assertSame(old, cache.peek(lib.key))
        assertEquals(2, lib.summaries)
        assertEquals(listOf(0), lib.pages)
        lib.counts = listOf(2026 to 1, 2025 to 5, 2020 to 6, 2017 to 1)
        val fresh = assertNotNull(cache.openYears(lib.key, lib.wire, lib.date))
        assertEquals("2026", fresh.summary.jumpYears.first().date)
        assertEquals("2020", cancelled.summary.yearAt(5))
        assertEquals("2025", fresh.summary.yearAt(5))
        val target = assertNotNull(fresh.resolve("2020"))
        assertEquals(6, target.position.index)
        assertSame(old, cache.peek(lib.key))
        assertTrue(target.publish())
        assertSame(target.timeline, cache.peek(lib.key))
        assertEquals(3, lib.summaries)
        assertEquals(listOf(0, 1), lib.pages)
        val local = assertNotNull(cache.openYears(lib.key, null, lib.date))
        assertNull(local.resolve("2017"))
        assertTrue(assertNotNull(local.resolve("2020")).publish())
        assertEquals(listOf(0, 1), lib.pages)
        assertNull(cache.openYears(lib.key.copy(zone = "UTC"), null, lib.date))
        assertNull(cache.openYears(lib.key.copy(filter = ClientMediaFilter.ALL), null, lib.date))
    }

    @Test fun insertionWhileChoosingRecalculatesByYearOnceWithinAndAcrossWindows() = runTest {
        for (count in listOf(6, 9)) {
            val lib = Library()
            val cache = AlbumTimelineCache(backgroundScope)
            val choice = assertNotNull(cache.openYears(lib.key, lib.wire, lib.date))
            lib.counts = listOf(2025 to count, 2020 to 6, 2017 to 1)
            val target = assertNotNull(choice.resolve("2020"))
            assertEquals(count, target.position.index)
            assertEquals(listOf(1, count / 4), lib.pages)
            assertEquals(2, lib.summaries)
            assertTrue(target.publish())
        }
    }

    @Test fun disappearingYearAndRepeatedConflictNeverPublishAnAdjacentYear() = runTest {
        for (removed in listOf(true, false)) {
            val lib = Library()
            val cache = AlbumTimelineCache(backgroundScope)
            val choice = assertNotNull(cache.openYears(lib.key, lib.wire, lib.date))
            if (removed) {
                lib.counts = listOf(2025 to 11, 2017 to 1)
                assertNull(choice.resolve("2020"))
            } else {
                lib.broken = true
                assertEquals("timeline_changed", assertFailsWith<ClientException> { choice.resolve("2020") }.code)
            }
            assertEquals(2, lib.summaries)
            assertNull(cache.peek(lib.key))
        }
    }

    @Test fun cancelledDestinationAndClearedOwnerCannotReplaceTheGrid() = runTest {
        val lib = Library()
        val cache = AlbumTimelineCache(backgroundScope)
        val old = cache.obtain(lib.key, lib.wire)
        val choice = assertNotNull(cache.openYears(lib.key, lib.wire, lib.date))
        val started = CompletableDeferred<Unit>()
        val allow = CompletableDeferred<Unit>()
        lib.before = { started.complete(Unit); allow.await() }
        val read = async { choice.resolve("2020") }
        started.await()
        read.cancelAndJoin()
        allow.complete(Unit)
        assertSame(old, cache.peek(lib.key))
        val target = assertNotNull(choice.resolve("2017"))
        cache.clear()
        assertFalse(target.publish())
        assertNull(cache.peek(lib.key))
    }

    @Test fun stableIdsAcrossDistantCursorOnlyRetryWhenTheDestinationChanges() = runTest {
        data class Entry(val id: String, val captured: Long)
        for (beforeCursor in listOf(false, true)) {
            val lib = Library()
            val cache = AlbumTimelineCache(backgroundScope)
            val entries = MutableList(1003) { n -> Entry("p-" + (2000 - n), if (n < 603) 2025L else 2020L) }
            val firstOfYear = entries[603].id
            val reads = mutableListOf<String>()
            var summaries = 0
            val wire = ServerAccountTransport { method, params, _ ->
                if (method == "gallery.timeline") {
                    summaries++
                    val start = entries.indexOfFirst { it.captured == 2020L }
                    fun split(suffix: String) = JsonArray(listOf(bucket("2025$suffix", 0, start),
                        bucket("2020$suffix", start, entries.size - start)))
                    fields("total" to entries.size, "windowSize" to 192, "years" to split(""),
                        "months" to split("-07"), "days" to split("-07-31"),
                        "cursors" to JsonArray(List((entries.size - 1) / 192) { i ->
                            val end = entries[i * 192 + 191]
                            fields("captured" to end.captured, "itemId" to end.id)
                        }))
                } else {
                    assertEquals("gallery.mediaWindow", method)
                    val cursor = assertNotNull(params["after"]).jsonObject
                    val id = cursor.text("itemId")
                    val stamp = cursor.number("captured")
                    reads += id
                    val index = entries.indexOfFirst { it.id == id && it.captured == stamp }
                    assertTrue(index >= 0)
                    assertEquals(192L, params.number("limit"))
                    fields("items" to JsonArray(entries.drop(index + 1).take(192).map { item ->
                        fields("itemId" to item.id, "kind" to "file", "name" to "test",
                            "location" to fields("spaceId" to "sp_home", "path" to item.id),
                            "times" to fields("modifiedAt" to 1990),
                            "media" to fields("capturedAt" to item.captured))
                    }))
                }
            }
            val list = assertNotNull(cache.openYears(lib.key, wire, lib.date))
            val after = entries[575].id
            assertEquals(603, list.summary.yearStart("2020")?.index)
            entries.add(if (beforeCursor) 0 else 596, Entry(if (beforeCursor) "p-2001" else "p-1404b", 2025))
            val target = assertNotNull(list.resolve("2020"))
            assertEquals(firstOfYear, target.members[target.position.local].id)
            assertEquals(if (beforeCursor) 603 else 604, target.position.index)
            assertEquals(if (beforeCursor) 1 else 2, summaries)
            assertEquals(List(summaries) { after }, reads)
            assertTrue(target.publish())
            val reopened = assertNotNull(cache.openYears(lib.key, wire, lib.date))
            assertEquals(604, reopened.summary.yearStart("2020")?.index)
            assertEquals(reads.size + 1, summaries)
        }
    }
}
