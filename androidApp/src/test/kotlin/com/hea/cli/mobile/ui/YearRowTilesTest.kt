package com.hea.cli.mobile.ui

import com.hea.cli.fs.AccessPath
import com.hea.cli.fs.FsNode
import com.hea.cli.fs.FsNodeKind
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class YearRowTilesTest {
    private fun node(rank: Int) = FsNode("$rank", null, "$rank.jpg", AccessPath("/$rank.jpg"), FsNodeKind.FILE)

    @Test fun windowsCoverEachRankExactlyOnceIncludingShortRows() {
        assertEquals(listOf(YearRowPart(180, 0, 180, 12), YearRowPart(192, 1, 0, 18)),
            yearRowParts(180, 30, 192))
        for (first in listOf(0, 1, 173, 191, 192, 382, 576)) for (size in 1..90) {
            val parts = yearRowParts(first, size, 192)
            assertEquals((first until first + size).toList(), parts.flatMap { part ->
                check(part.offset + part.count <= 192)
                List(part.count) { part.page * 192 + part.offset + it }
            })
        }
    }

    @Test fun latePageDoesNotRestartWaitingHalfOrDelayLocalHits() = runBlocking {
        val (a, b) = yearRowParts(180, 30, 192)
        val leftPage = List(192, ::node)
        val left = a.tiles(leftPage, null) { if (it.id == "180") "memory" else null }!!
        val slots = Semaphore(3)
        val started = CompletableDeferred<Unit>()
        val reply = CompletableDeferred<String>()
        val requests = mutableListOf<Int>()
        val job = launch {
            left.fill(slots, { true }, { holes ->
                assertEquals((181..191).map(::node), holes)
                holes.map { if (it.id == "191") null else "disk" }
            }) { _, rank ->
                requests.add(rank)
                started.complete(Unit)
                reply.await()
            }
        }
        withTimeout(5000) { started.await() }
        assertEquals("memory", left[0])
        assertEquals("disk", left[1])
        assertNull(left[11])
        assertSame(left, a.tiles(leftPage.toList(), left) { error("first page was checked again") })
        val right = b.tiles(List(18) { node(192 + it) }, null) { "memory" }!!
        right.fill(slots, { true }, { error("already drawn") }) { _, _ -> error("already drawn") }
        assertEquals("memory", right[17])
        reply.complete("late")
        job.join()
        assertEquals("late", left[11])
        assertEquals(listOf(191), requests)
    }

    @Test fun reverseScrollRetainsHitsAndResubscribesOnlyToHoles() = runBlocking {
        val part = yearRowParts(0, 3, 192).single()
        val page = List(3, ::node)
        val row = part.tiles(page, null) { if (it.id == "0") "full" else null }!!
        val started = CompletableDeferred<Unit>()
        val slots = Semaphore(3)
        val wait = CompletableDeferred<String>()
        val old = launch {
            row.fill(slots, { true }, { listOf("local", null) }) { _, _ ->
                started.complete(Unit)
                wait.await()
            }
        }
        withTimeout(5000) { started.await() }
        old.cancelAndJoin()
        assertSame(row, part.tiles(null, row) { error("no metadata") })
        val back = part.tiles(page, row) { error("same window") }!!
        back.fill(slots, { true }, {
            assertEquals(listOf(node(2)), it)
            listOf("now local")
        }) { _, _ -> error("local hit") }
        assertEquals(listOf("full", "local", "now local"), List(3, back::get))
        assertEquals(3, slots.availablePermits)
    }

    @Test fun prefetchedRowRechecksOnlyItsHolesBeforeFirstVisibleDraw() {
        val page = List(192, ::node)
        val part = yearRowParts(147, 49, 192).first()
        val initial = part.tiles(page, null) { if (it.id == "147") "seen" else null }!!
        val lookedUp = mutableListOf<String>()
        val returned = part.tiles(page, initial, entering = true) { lookedUp += it.id; "warm" }!!
        assertEquals((148..191).map { it.toString() }, lookedUp)
        assertEquals("seen", returned[0])
        assertEquals("warm", returned[44])
        assertSame(returned, part.tiles(page, returned, entering = true) { error("complete") })
    }

    @Test fun staleSessionCannotPublishEitherLocalOrRemoteResponse() = runBlocking {
        val part = yearRowParts(0, 1, 192).single()
        val page = listOf(node(0))
        for (switchDuringLocal in listOf(true, false)) {
            var active = true
            val old = part.tiles<String>(page, null) { null }!!
            old.fill(Semaphore(3), { active }, {
                if (switchDuringLocal) active = false
                listOf(if (switchDuringLocal) "old disk" else null)
            }) { _, _ ->
                check(!switchDuringLocal)
                active = false
                "old reply"
            }
            val other = part.tiles(page, null) { "new" }!!
            assertNotSame(old, other)
            assertNull(old[0])
            assertEquals("new", other[0])
        }
    }

    @Test fun changedRevisionNeverInheritsAnOlderBitmap() {
        val part = yearRowParts(0, 2, 192).single()
        val old = part.tiles(listOf(node(0), node(1)), null) { "old" }!!
        assertEquals(false, old.needsLoad)
        val next = part.tiles(listOf(node(0).copy(revision = "2"), node(1)), old) { null }!!
        assertNotSame(old, next)
        assertEquals(true, next.needsLoad)
        assertNull(next[0])
        assertEquals("old", next[1])
    }

    @Test fun bothHalvesShareThreeSlotsAndPreserveGlobalRank() = runBlocking {
        val slots = Semaphore(3)
        val ranks = mutableListOf<Int>()
        var active = 0
        var peak = 0
        yearRowParts(185, 20, 192).map { part ->
            launch {
                val row = YearRowTiles<String>(List(part.count) { node(it + part.first) }, part.first) { null }
                row.fill(slots, { true }, { List(it.size) { null } }) { node, rank ->
                    assertEquals(node.id, rank.toString())
                    ranks.add(rank)
                    peak = maxOf(peak, ++active)
                    yield()
                    active--
                    "tile"
                }
            }
        }.forEach { it.join() }
        assertEquals(3, peak)
        assertEquals((185..204).toList(), ranks.sorted())
    }

    @Test fun retainedRowsOnlyReadMicroMissesAndFallbackInRankOrder() = runBlocking {
        val window = List(192, ::node)
        val part = yearRowParts(187, 5, 192).single()
        val row = part.tiles(window, null) { if (it.id == "187") "memory" else null }!!
        val loads = mutableListOf<Int>()
        row.fill(Semaphore(3), { true }, local = { holes ->
            assertEquals((188..191).map(::node), holes)
            listOf("micro", null, null, "micro")
        }, sources = { missing, ranks, publish ->
            assertEquals(listOf(189, 190), ranks)
            assertEquals(listOf(node(189), node(190)), missing)
            assertEquals("micro", row[1])
            assertEquals("micro", row[4])
            publish(1, "file")
        }) { item, rank ->
            assertEquals(item, node(rank))
            loads += rank
            "ordinary"
        }
        assertEquals(listOf(189), loads)
        assertEquals(listOf("memory", "micro", "ordinary", "file", "micro"), (0..4).map { row[it] })
    }

    @Test fun revokedDuringRetainedReadCannotFillOrFallThrough() = runBlocking {
        val part = yearRowParts(192, 2, 192).single()
        val row = part.tiles(listOf(node(192), node(193)), null) { null as String? }!!
        var allowed = true
        row.fill(Semaphore(3), { allowed }, local = { listOf(null, null) }, sources = { _, _, publish ->
            allowed = false
            publish(0, "stale")
        }) { _, _ -> error("inactive session reached ordinary loading") }
        assertNull(row[0])
        assertNull(row[1])
    }

    @Test fun firstRunUsesRowOrderEvenAcrossAWindowBoundary() {
        val total = 50_000
        val row = 49_876
        val parts = yearRowParts(row, 49, 192)
        assertEquals(listOf(44, 5), parts.map { it.count })
        val positions = (row until row + 49).toList()
        assertEquals(positions, positions.reversed().sortedBy { yearTilePriority(row, it, total) })
        val next = row + 49
        check(yearTilePriority(next, next, total) > yearTilePriority(row, row + 4, total))
        check(yearTilePriority(next, next, total) < yearTilePriority(row, row + 5, total))
        check(yearTilePriority(row, 49_920, total) > yearTilePriority(next, next + 1, total))
        check(yearTilePriority(Int.MAX_VALUE - 90, Int.MAX_VALUE - 1, Int.MAX_VALUE) >= 0)
    }

    @Test fun retainedRunsCoverOnlyHolesAndGiveEachItsOriginalPosition() {
        for (n in 0..90) for (row in listOf(0, 1, 2, 49, Int.MAX_VALUE)) {
            val plan = YearSourcePlan(n, row, 0)
            assertEquals((0 until n).toList(), plan.indices.sorted())
            assertEquals(n, plan.priorities.size)
            assertEquals(plan.priorities.sorted(), plan.priorities)
            for (group in plan.priorities.chunked(plan.runSize)) assertEquals(1, group.distinct().size)
        }
        val starts = (0..2).map { YearSourcePlan(49, it, 0).indices.take(5) }
        assertEquals(3, starts.distinct().size)
        for (group in starts) check(group.last() - group.first() >= 38)
    }

    @Test fun localReadsFollowTheLeadingEdgeAndReverseWithoutTouchingOtherGrids() {
        val order = YearRowOrder()
        fun rank(first: Int, range: IntRange) = order.plan(first, 49, range, 49).priorities.first()
        val start = 0 until 1960
        val down = 98 until 2058
        val bottom = rank(1911, start)
        val next = rank(2009, down)
        check(next < bottom)
        check(rank(98, down) > next)
        check(rank(0, down) > rank(98, down))
        check(rank(0, start) < next)
        check(rank(0, start) < rank(1911, start))
        val fresh = YearRowOrder()
        assertEquals(bottom, fresh.plan(1911, 49, start, 49).priorities.first())
        val end = Int.MAX_VALUE - 1
        check(fresh.plan(end, 90, end - 90..end, 90).priorities.last() < 0)
    }

    @Test fun partiallyCachedCrossPageRowsStayInPlaceAfterOutOfOrderDelivery() = runBlocking {
        val order = YearRowOrder()
        val first = 49_876
        for (part in yearRowParts(first, 49, 192)) {
            val cells = List(part.count) { node(it + part.first) }
            val row = YearRowTiles(cells, part.first) { it.id.takeIf { id -> id.toInt() % 3 == 0 } }
            row.fill(Semaphore(3), { true }, local = { holes ->
                holes.map { it.id.takeIf { id -> id.toInt() % 7 == 0 } }
            }, sources = { missing, ranks, deliver ->
                val plan = order.plan(first, 49, first until first + 49, missing.size)
                val sources = plan.indices.map(missing::get)
                for (i in sources.indices.reversed()) {
                    val index = plan.indices[i]
                    assertEquals(ranks[index].toString(), sources[i].id)
                    if (i % 4 != 0) deliver(index, sources[i].id)
                }
            }) { n, rank -> assertEquals(n.id, rank.toString()); n.id }
            assertEquals(cells.map { it.id }, cells.indices.map(row::get))
        }
    }

    @Test fun visibleGroupsPublishBeforeTheSlowestFileAndRetirementStopsDelivery() = runBlocking {
        val row = YearRowTiles<String>(List(8) { node(190 + it) }, 190) { null }
        val first = CompletableDeferred<Unit>()
        val last = CompletableDeferred<Unit>()
        var active = true
        val task = launch {
            row.fill(Semaphore(3), { active }, { List(it.size) { null } }, sources = { items, ids, publish ->
                assertEquals((190..197).toList(), ids)
                assertEquals(ids.map(::node), items)
                publish(0, "first")
                publish(6, "ready")
                first.complete(Unit)
                last.await()
                publish(7, "stale")
            }) { _, _ -> error("stale row reached fallback") }
        }
        withTimeout(3_000) { first.await() }
        assertEquals("first", row[0])
        assertEquals("ready", row[6])
        assertNull(row[7])
        active = false
        last.complete(Unit)
        task.join()
        assertNull(row[7])
    }
}
