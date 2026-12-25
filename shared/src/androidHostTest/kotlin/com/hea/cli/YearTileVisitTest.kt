package com.hea.cli

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.common.storage.SharedRequests
import com.hea.cli.fs.AccessPath
import com.hea.cli.fs.FsNode
import com.hea.cli.fs.FsNodeKind
import com.hea.cli.mobile.client.MicroThumbnailKey
import com.hea.cli.mobile.media.YearTileVisit
import com.hea.cli.mobile.media.readTileBatch
import com.hea.cli.mobile.media.readVisibleRuns
import com.hea.cli.mobile.storage.MicroThumbnailStore.Digest
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class YearTileVisitTest {
    private val owner = AccountScope(ServerIdentity("device"), "first")
    private fun photo(i: Int) = FsNode("$i", null, "$i.jpg", AccessPath("/folder/$i.jpg"),
        FsNodeKind.FILE, sizeBytes = 21, modifiedAt = "1")
    private fun digest(node: FsNode, scope: AccountScope = owner) =
        Digest.of(checkNotNull(MicroThumbnailKey.from(node).identity(scope)))

    @Test fun onlyVerifiedVersionedMembersAppearAcrossShortAndFullWindows() {
        val visit = YearTileVisit(owner, 192, 50_000)
        val start = 49_876
        val a = List(192) { photo(259 * 192 + it) }
        val b = List(80) { photo(260 * 192 + it) }
        visit.learn(259, a)
        visit.learn(260, b.dropLast(1))
        assertEquals(44, visit.ids(start, 49).count { it != null })
        visit.learn(260, b)
        assertEquals(List(49) { digest(photo(start + it)) }, visit.ids(start, 49))
        assertEquals(listOf(digest(photo(49_999)), null, null), visit.ids(49_999, 3))
        assertTrue(YearTileVisit(owner, 192, 50_000).ids(start, 49).all { it == null })
        assertNotEquals(digest(a.first()), digest(a.first(), owner.copy(userId = "second")))
        assertNotEquals(digest(a.first()), digest(a.first(), owner.copy(server = ServerIdentity("other"))))
    }

    @Test fun changedPageWithdrawsOtherPreviewsButIdenticalPageIsStable() {
        val visit = YearTileVisit(owner, 2, 4)
        val first = listOf(photo(0), photo(1))
        visit.learn(0, first)
        visit.learn(1, listOf(photo(2), photo(3)))
        visit.learn(0, first.map { it.copy(favorite = true) })
        assertEquals(0, visit.revision)
        val replacement = photo(0).copy(revision = "new")
        visit.learn(0, listOf(replacement, photo(1).copy(modifiedAt = null)))
        assertEquals(1, visit.revision)
        assertEquals(listOf(digest(replacement), null, null, null), visit.ids(0, 4))
    }

    @Test fun byteLimitEvictsLeastRecentlyUsedPagesAndNeverRetainsAnOversizeWindow() {
        val visit = YearTileVisit(owner, 2, 6, maxBytes = 128)
        fun page(i: Int) = listOf(photo(i * 2), photo(i * 2 + 1))
        visit.learn(0, page(0))
        visit.learn(1, page(1))
        assertNotNull(visit.ids(0, 1)[0])
        visit.learn(2, page(2))
        assertEquals(listOf(true, true, false, false, true, true), visit.ids(0, 6).map { it != null })
        val tiny = YearTileVisit(owner, 2, 2, maxBytes = 63)
        tiny.learn(0, page(0))
        assertTrue(tiny.ids(0, 2).all { it == null })
    }

    @Test fun aVisibleReadOvertakingANearbyBatchCannotSkipIt() = runTest {
        val gate = Mutex(locked = true)
        val pending = MutableStateFlow(0)
        val order = mutableListOf<Int>()
        val nearby = launch {
            for (batch in 1..2) gate.readTileBatch(pending) { order += batch }
        }
        runCurrent()
        pending.value = 1
        val visible = launch {
            gate.readTileBatch(null) { order += 0 }
            pending.value = 0
        }
        runCurrent()
        gate.unlock()
        joinAll(nearby, visible)
        assertEquals(listOf(0, 1, 2), order)
    }

    @Test fun cancellingDeferredRowsDoesNotBlockOrResumeAnOldVisit() = runTest {
        val gate = Mutex(locked = true)
        val pending = MutableStateFlow(0)
        val order = mutableListOf<Int>()
        val old = launch { gate.readTileBatch(pending) { order += 1 } }
        runCurrent()
        pending.value = 1
        gate.unlock()
        runCurrent()
        assertFalse(gate.isLocked)
        assertTrue(old.isActive)
        old.cancelAndJoin()
        gate.readTileBatch(null) { order += 0 }
        pending.value = 0
        gate.readTileBatch(pending) { order += 2 }
        assertEquals(listOf(0, 2), order)
    }

    @Test fun aSlowFirstFileDoesNotHoldTheOtherVisibleRunOrReorderItsOrdinals() = runTest {
        val first = CompletableDeferred<Unit>()
        val next = CompletableDeferred<Unit>()
        val slots = IntArray(20)
        val started = mutableListOf<Int>()
        var active = 0
        val row = launch {
            readVisibleRuns(slots.size, 6) { start, end ->
                assertTrue(++active <= 2)
                started += start
                if (start == 0) first.await()
                if (start == 6) next.await()
                for (i in start until end) slots[i]++
                active--
            }
        }
        runCurrent()
        assertEquals(listOf(0, 6), started)
        next.complete(Unit)
        runCurrent()
        assertEquals(listOf(0, 6, 18), started)
        assertEquals(0, slots[0])
        assertEquals(1, slots[18])
        first.complete(Unit)
        row.join()
        assertTrue(slots.all { it == 1 })
        assertEquals(0, active)
    }

    @Test fun aShortOrPartialRowReadsOnlyItsOwnCells() = runTest {
        for (size in 0..90) for (group in listOf(null, 1, 5, 6, 90, Int.MAX_VALUE)) {
            val actual = mutableListOf<IntRange>()
            readVisibleRuns(size, group) { start, end -> actual += start until end }
            assertEquals((0 until size).toList(), actual.flatMap { it.toList() }.sorted())
            assertTrue(actual.all { !it.isEmpty() })
            if (size > 0 && group == null) assertEquals(listOf(0 until size), actual)
            if (size > 0 && group != null) {
                assertEquals(0 until minOf(size, group), actual.first())
                assertTrue(actual.all { it.count() == minOf(group, size - it.first) })
            }
        }
    }

    @Test fun leavingTheRowCancelsBothSubscriptionsButOnlyAdmittedFilesFinish() = runTest {
        val queue = SharedRequests<Int, Int>(backgroundScope, parallelism = 1, capacity = 3, reuseWorkers = true)
        val release = CompletableDeferred<Unit>()
        val ran = mutableListOf<Int>()
        val row = launch {
            readVisibleRuns(49, 6) { start, end ->
                val keys = (start until end).toList()
                queue.awaitBatch(keys, keys) {
                    ran += it
                    release.await()
                    it
                }
            }
        }
        runCurrent()
        assertEquals(listOf(0), ran)
        row.cancelAndJoin()
        val other = async { queue.await(2) { error("already admitted") } }
        runCurrent()
        release.complete(Unit)
        assertEquals(2, other.await())
        runCurrent()
        assertEquals(listOf(0, 2, 1), ran)
    }
}
