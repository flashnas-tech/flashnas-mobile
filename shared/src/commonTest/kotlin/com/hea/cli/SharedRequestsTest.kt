package com.hea.cli

import com.hea.cli.common.storage.SharedRequests
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class SharedRequestsTest {
    @Test fun lastViewLeavingDoesNotCancelTheFetchAndReturningViewJoinsIt() = runTest {
        val requests = SharedRequests<String, String>(backgroundScope)
        val release = CompletableDeferred<Unit>()
        var starts = 0
        var stored = false
        suspend fun fetch(): String { starts++; release.await(); stored = true; return "image" }
        val first = async { requests.await("same", ::fetch) }
        val second = async { requests.await("same", ::fetch) }
        runCurrent(); first.cancelAndJoin(); second.cancelAndJoin(); runCurrent()
        assertEquals(1, starts); assertFalse(stored)
        val returned = async { requests.await("same", ::fetch) }
        release.complete(Unit)
        assertEquals("image", returned.await()); assertTrue(stored); assertEquals(1, starts)
        val nobody = async { requests.await("offscreen") { yield(); stored = false; "next" } }
        yield(); nobody.cancelAndJoin(); runCurrent()
        assertFalse(stored)
    }

    @Test fun visibleBeatsOldQueueAndReappearingKeyIsPromotedWithoutResending() = runTest {
        val requests = SharedRequests<String, String>(backgroundScope, parallelism = 1)
        val release = CompletableDeferred<Unit>()
        val starts = mutableListOf<String>()
        fun request(id: String) = async { requests.await(id) {
            starts.add(id)
            if (id == "running") release.await()
            id
        } }
        val running = request("running")
        val old = request("old")
        val back = request("back")
        runCurrent()
        old.cancelAndJoin(); back.cancelAndJoin(); running.cancelAndJoin()
        val now = request("now")
        val promoted = request("back")
        runCurrent(); assertEquals(listOf("running"), starts)
        release.complete(Unit)
        assertEquals("now", now.await()); assertEquals("back", promoted.await()); runCurrent()
        assertEquals(listOf("running", "now", "back", "old"), starts)
    }

    @Test fun capacityCoalescesAndClosingAccountWakesAllWaiters() = runTest {
        val owner = CoroutineScope(coroutineContext + SupervisorJob())
        val requests = SharedRequests<String, String>(owner, parallelism = 1, capacity = 2)
        val started = mutableListOf<String>()
        val tasks = listOf("one", "two", "three", "one").map { id ->
            async { requests.await(id) { started.add(id); awaitCancellation() } }
        }
        runCurrent(); assertEquals(listOf("one"), started)
        owner.cancel()
        tasks.joinAll()
        assertTrue(tasks.all { it.isCancelled })
        assertFailsWith<CancellationException> { requests.await("after") { "never" } }
    }

    @Test fun failedWorkReleasesItsSlotAndBlockedAdmissionsResume() = runTest {
        val requests = SharedRequests<String, String>(backgroundScope, parallelism = 1, capacity = 1)
        val release = CompletableDeferred<Unit>()
        val first = async { assertFailsWith<IllegalStateException> {
            requests.await("first") { release.await(); error("fixture") }
        } }
        var started = false
        val next = async { requests.await("next") { started = true; "done" } }
        runCurrent(); assertFalse(started)
        release.complete(Unit); first.await()
        assertEquals("done", next.await()); assertTrue(started)
        assertEquals("retry", requests.await("first") { "retry" })
    }

    @Test fun newVisibleReaderGetsTheFirstSlotFreedByAFullQueue() = runTest {
        val requests = SharedRequests<String, String>(backgroundScope, parallelism = 1, capacity = 2)
        val release = CompletableDeferred<Unit>()
        val starts = mutableListOf<String>()
        fun read(key: String) = async { requests.await(key) {
            starts.add(key)
            if (key == "running") release.await()
            key
        } }
        val running = read("running")
        val old = read("old")
        runCurrent()
        old.cancelAndJoin()
        val gone = read("gone")
        val current = read("current")
        runCurrent()
        gone.cancelAndJoin()
        release.complete(Unit)
        running.await()
        assertEquals("current", current.await())
        runCurrent()
        assertEquals(listOf("running", "current", "old"), starts)
    }

    @Test fun unrelatedHashCollisionsDoNotBlockEachOther() = runTest {
        val requests = SharedRequests<String, String>(backgroundScope)
        assertEquals("Aa".hashCode(), "BB".hashCode())
        val release = CompletableDeferred<Unit>()
        val slow = async { requests.await("Aa") { release.await(); "slow" } }
        runCurrent()
        assertEquals("hot", requests.await("BB") { "hot" })
        release.complete(Unit); assertEquals("slow", slow.await())
    }

    @Test fun denseViewportUsesVisualOrderAndSkipsReadersThatLeft() = runTest {
        val requests = SharedRequests<Int, Int>(backgroundScope, parallelism = 1, capacity = 3)
        val release = CompletableDeferred<Unit>()
        val started = mutableListOf<Int>()
        fun read(rank: Int) = async {
            requests.awaitOrdered(rank, rank) {
                started += rank
                if (rank == 100) release.await()
                rank
            }
        }
        val running = read(100)
        runCurrent()
        val cells = (8 downTo 1).map { read(it) }
        runCurrent()
        val gone = read(0)
        runCurrent()
        gone.cancelAndJoin()
        running.cancelAndJoin()
        release.complete(Unit)
        cells.awaitAll()
        assertEquals(listOf(100) + (1..8), started)
    }

    @Test fun cancellationAfterGrantReturnsTheReservedPlace() = runTest {
        val requests = SharedRequests<Int, Int>(backgroundScope, parallelism = 1, capacity = 1)
        val release = CompletableDeferred<Unit>()
        val held = async { requests.await(0) { release.await(); 0 } }
        runCurrent()
        val queue = ArrayDeque<Runnable>()
        val dispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) { queue.addLast(block) }
            fun drain() { while (queue.isNotEmpty()) queue.removeFirst().run() }
        }
        val granted = async(dispatcher) { requests.await(1) { error("abandoned grant must not start") } }
        dispatcher.drain()
        val next = async { requests.await(2) { 2 } }
        runCurrent()
        release.complete(Unit)
        runCurrent()
        assertEquals(0, held.await())
        assertFalse(next.isCompleted)
        granted.cancel()
        dispatcher.drain()
        granted.join()
        assertEquals(2, next.await())
    }

    @Test fun sameKeyWaitingForCapacityIsAdmittedOnlyOnceAcrossRows() = runTest {
        for (reuse in listOf(false, true)) {
            val queue = SharedRequests<String, Int>(backgroundScope, parallelism = 1, capacity = 1, reuseWorkers = reuse)
            val gate = CompletableDeferred<Unit>()
            var loads = 0
            val running = async { queue.await("busy") { gate.await(); 0 } }
            runCurrent()
            val row = async { queue.awaitBatch(listOf("X", "X"), listOf(2, 3)) { ++loads } }
            val cell = async { queue.awaitOrdered("X", 1) { ++loads } }
            runCurrent()
            assertEquals(0, loads)
            gate.complete(Unit)
            assertEquals(0, running.await())
            assertEquals(listOf(1, 1), row.await())
            assertEquals(1, cell.await())
            assertEquals(1, loads)
        }
    }

    @Test fun cancellingOneWaitingRowRetainsTheOtherLoaderAndItsRank() = runTest {
        val queue = SharedRequests<Int, Int>(backgroundScope, parallelism = 1, capacity = 1)
        val gate = CompletableDeferred<Unit>()
        val loads = mutableListOf<Int>()
        val busy = async { queue.await(0) { gate.await(); 0 } }
        runCurrent()
        val gone = async { queue.awaitOrdered(1, 0) { error("cancelled before admission") } }
        val second = async { queue.awaitOrdered(1, 3) { loads.add(1); 1 } }
        val preferred = async { queue.awaitOrdered(2, 2) { loads.add(2); 2 } }
        runCurrent()
        gone.cancelAndJoin()
        gate.complete(Unit)
        assertEquals(0, busy.await())
        assertEquals(1, second.await())
        assertEquals(2, preferred.await())
        assertEquals(listOf(2, 1), loads)
    }

    @Test fun overlappingBatchesShareAnEarlierWaiterThatFinishesBeforeTheNextSlot() = runTest {
        val queue = SharedRequests<String, String>(backgroundScope, parallelism = 1, capacity = 1)
        val gate = CompletableDeferred<Unit>()
        val loads = mutableListOf<String>()
        suspend fun read(key: String): String { loads.add(key); return key }
        val running = async { queue.await("busy") { gate.await(); "busy" } }
        runCurrent()
        val first = async { queue.awaitOrdered("X", 0) { read("X") } }
        runCurrent()
        val next = async { queue.awaitBatch(listOf("Y", "X"), listOf(1, 2), ::read) }
        runCurrent()
        gate.complete(Unit)
        running.await()
        assertEquals("X", first.await())
        assertEquals(listOf("Y", "X"), next.await())
        assertEquals(listOf("X", "Y"), loads)
    }

    @Test fun laterSingleReaderJoinsTheTailOfAWaitingBatchInEitherWorkerMode() = runTest {
        for (reuse in listOf(false, true)) {
            val queue = SharedRequests<String, String>(backgroundScope, 1, 1, reuse)
            val gate = CompletableDeferred<Unit>()
            val loads = mutableListOf<String>()
            suspend fun read(key: String): String { loads.add(key); return key }
            val running = async { queue.await("busy") { gate.await(); "busy" } }
            runCurrent()
            val batch = async { queue.awaitBatch(listOf("Y", "X"), listOf(1, 2), ::read) }
            runCurrent()
            val cell = async { queue.awaitOrdered("X", 0) { read("X") } }
            runCurrent()
            gate.complete(Unit)
            running.await()
            assertEquals("X", cell.await())
            assertEquals(listOf("Y", "X"), batch.await())
            assertEquals(listOf("X", "Y"), loads)
        }
    }

    @Test fun cancellingAFullBatchLeavesOnlyIndependentlyRequestedWork() = runTest {
        val queue = SharedRequests<Int, Int>(backgroundScope, 1, 1, reuseWorkers = true)
        val gate = CompletableDeferred<Unit>()
        val hits = mutableListOf<Int>()
        val busy = async { queue.await(0) { gate.await(); 0 } }
        runCurrent()
        val batch = async { queue.awaitBatch(listOf(1, 2, 3, 2), listOf(2, 1, 0, 2)) { hits.add(it); it } }
        runCurrent()
        val keep = async { queue.await(2) { hits.add(2); 2 } }
        runCurrent()
        batch.cancelAndJoin()
        gate.complete(Unit)
        busy.await()
        assertEquals(2, keep.await())
        assertEquals(4, queue.await(4) { hits.add(4); 4 })
        assertEquals(listOf(2, 4), hits)
    }

    @Test fun sameWaitingKeyUsesOnePlaceAtTheImageAndWindowLimits() = runTest {
        for ((limit, slots) in listOf(512 to 3, 48 to 2)) {
            val queue = SharedRequests<Int, Int>(backgroundScope, slots, limit, reuseWorkers = slots == 3)
            val gate = CompletableDeferred<Unit>()
            val otherSlots = CompletableDeferred<Unit>()
            var active = 0
            var peak = 0
            val calls = mutableListOf<Int>()
            suspend fun read(key: Int): Int {
                calls.add(key)
                peak = maxOf(peak, ++active)
                if (key in 1 until slots) otherSlots.await() else gate.await()
                yield()
                active--
                return key
            }
            val full = List(limit) { i -> async { queue.await(i) { read(i) } } }
            runCurrent()
            assertEquals(slots, calls.size)
            val readers = List(12) { i -> async { queue.awaitOrdered(limit, i) { read(limit) } } }
            runCurrent()
            readers.first().cancelAndJoin()
            gate.complete(Unit)
            runCurrent()
            otherSlots.complete(Unit)
            assertEquals(List(limit) { it }, full.awaitAll())
            assertEquals(List(11) { limit }, readers.drop(1).awaitAll())
            assertEquals(slots, peak)
            assertEquals(1, calls.count { it == limit })
            assertEquals(limit, calls[slots])
        }
    }

    @Test fun aFullQueueJoinsExistingKeysBeforeWaitingForANewKey() = runTest {
        val queue = SharedRequests<String, String>(backgroundScope, parallelism = 1, capacity = 2, reuseWorkers = true)
        val gate = CompletableDeferred<Unit>()
        val reads = mutableListOf<String>()
        suspend fun fetch(key: String): String {
            reads.add(key)
            if (key == "A") gate.await()
            return "tile-$key"
        }
        val a = async { queue.await("A") { fetch("A") } }
        val b = async { queue.await("B") { fetch("B") } }
        runCurrent()
        val group = async { queue.awaitBatch(listOf("C", "A"), listOf(0, 1), ::fetch) }
        runCurrent()
        assertEquals(listOf("A"), reads)
        gate.complete(Unit)
        assertEquals(listOf("tile-C", "tile-A"), group.await())
        assertEquals("tile-A", a.await())
        assertEquals("tile-B", b.await())
        assertEquals(listOf("A", "C", "B"), reads)
    }

    @Test fun aRepeatedKeyInOneRunConsumesOnePlaceEvenAcrossCapacityWaits() = runTest {
        val queue = SharedRequests<String, Int>(backgroundScope, parallelism = 1, capacity = 1, reuseWorkers = true)
        val reads = mutableListOf<String>()
        val results = queue.awaitBatch(listOf("X", "Y", "X"), listOf(2, 1, 0)) { key ->
            reads.add(key)
            reads.size
        }
        assertEquals(listOf("X", "Y"), reads)
        assertEquals(listOf(1, 2, 1), results)
        assertEquals(4, queue.await("Z") { 4 })
    }

    @Test fun visibleBatchRetainsOnlyAdmittedItemsAndRejoinsAcrossDifferentBoundaries() = runTest {
        val work = SharedRequests<Int, Int>(backgroundScope, parallelism = 1, capacity = 4, reuseWorkers = true)
        val released = CompletableDeferred<Unit>()
        val ran = mutableListOf<Int>()
        suspend fun read(id: Int): Int {
            ran += id
            if (id == 1) released.await()
            return id
        }
        val old = async { work.awaitBatch(listOf(1,2,3,4,5), (1..5).toList(), ::read) }
        runCurrent()
        assertEquals(listOf(1), ran)
        old.cancelAndJoin()
        val back = async { work.awaitBatch(listOf(3,1,3), listOf(0,1,2)) { error("duplicate read") } }
        runCurrent()
        released.complete(Unit)
        runCurrent()
        assertEquals(listOf(3,1,3), back.await())
        assertEquals(listOf(1,3,2,4), ran)
    }

    @Test fun visibleBatchSharesSlotsWithOrdinaryRequestsAndPreservesResultOrder() = runTest {
        val queue = SharedRequests<Int, Int>(backgroundScope, parallelism = 3, capacity = 8, reuseWorkers = true)
        val gate = CompletableDeferred<Unit>()
        val order = mutableListOf<Int>()
        var inUse = 0
        var highWater = 0
        suspend fun read(i: Int): Int {
            highWater = maxOf(highWater, ++inUse)
            order += i
            gate.await()
            yield()
            inUse--
            return 100+i
        }
        val batch = async { queue.awaitBatch((0..7).toList(), (7 downTo 0).toList(), ::read) }
        runCurrent()
        val same = async { queue.awaitOrdered(4, -1) { error("second worker") } }
        runCurrent()
        assertEquals(setOf(7,6,5), order.toSet())
        gate.complete(Unit)
        runCurrent()
        assertEquals((100..107).toList(), batch.await())
        assertEquals(104, same.await())
        assertEquals(3, highWater)
        assertEquals(4, order[3])
        assertEquals((0..7).toList(), order.sorted())
    }

    @Test fun batchFailureDoesNotCancelSiblingsOrLeakCapacityIntoTheNextAccount() = runTest {
        val account = SupervisorJob()
        val work = SharedRequests<Int, Int>(CoroutineScope(coroutineContext + account), parallelism = 1, capacity = 2, reuseWorkers = true)
        val ran = mutableListOf<Int>()
        assertFailsWith<IllegalArgumentException> {
            work.awaitBatch(listOf(1, 2), listOf(1, 2)) {
                ran += it
                require(it != 1)
                it
            }
        }
        advanceUntilIdle()
        assertEquals(listOf(1, 2), ran)
        assertEquals(7, work.await(3) { 7 })
        val pending = async { work.awaitBatch(listOf(4, 5, 6), listOf(4, 5, 6)) { awaitCancellation() } }
        runCurrent()
        account.cancelAndJoin()
        assertFailsWith<CancellationException> { pending.await() }
        val other = SharedRequests<Int, Int>(backgroundScope)
        assertEquals(listOf(9), other.awaitBatch(listOf(4), listOf(0)) { 9 })
    }
}
