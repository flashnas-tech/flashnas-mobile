package com.hea.cli.common.storage

import kotlinx.coroutines.*
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Work belongs to the cache owner. A view owns only its subscription. No pending item
 * starts a coroutine or acquires a transfer slot until a worker is available.
 */
internal class SharedRequests<K, V>(
    private val owner: CoroutineScope,
    private val parallelism: Int = 3,
    private val capacity: Int = 512,
    private val reuseWorkers: Boolean = false,
) {
    private class Entry<K, V>(val key: K, parent: Job, val load: suspend () -> V) {
        val result = CompletableDeferred<Result<V>>(parent)
        var rank = Int.MAX_VALUE
        var readers = 0
        var running = false
    }

    init { require(parallelism > 0 && capacity >= parallelism) }
    private val parent = owner.coroutineContext.job
    private val mutex = Mutex()
    private val entries = mutableMapOf<K, Entry<K, V>>()
    private val visible = linkedSetOf<Entry<K, V>>()
    private val hidden = linkedSetOf<Entry<K, V>>()
    private var running = 0
    private class Admission<K, V>(val key: K, parent: Job) {
        val ready = CompletableDeferred<Unit>(parent)
        val ranks = mutableListOf<Int>()
        var granted = false
        var entry: Entry<K, V>? = null
    }
    private val waiting = linkedMapOf<K, Admission<K, V>>()
    private var reserved = 0

    suspend fun await(key: K, load: suspend () -> V): V = awaitOrdered(key, Int.MAX_VALUE, load)

    /** Rank only affects the next free slot. Existing readers and running work are never cancelled. */
    suspend fun awaitOrdered(key: K, rank: Int, load: suspend () -> V): V {
        val entry = subscribe(key, rank, load)
        try { return entry.result.await().getOrThrow() }
        finally {
            withContext(NonCancellable) {
                mutex.withLock {
                    detach(entry)
                }
            }
        }
    }

    /** Subscribe to a short visible run without launching a coroutine per waiting key.
     * Every item still occupies one slot and is independently promoted or retained. */
    suspend fun awaitBatch(keys: List<K>, ranks: List<Int>, load: suspend (K) -> V): List<V> {
        require(keys.size == ranks.size)
        val requested = LinkedHashMap<K, Int>(keys.size)
        keys.forEachIndexed { i, key ->
            requested[key] = minOf(requested[key] ?: Int.MAX_VALUE, ranks[i])
        }
        val group = HashMap<K, Entry<K, V>>(requested.size)
        val blocked = mutableListOf<Admission<K, V>>()
        try {
            currentCoroutineContext().ensureActive()
            mutex.withLock {
                parent.ensureActive()
                // Register the entire run before waiting. Adjacent rows can request
                // the same key in either order, even while the queue is full.
                for ((key, rank) in requested) {
                    if (canAttach(key)) group[key] = attach(key, rank) { load(key) }
                    else blocked.add(enqueue(key, rank))
                }
                pump()
            }
            while (blocked.isNotEmpty()) {
                // A higher-priority reader may promote the last key of this run.
                // Waiting in input order could then strand its reserved slot.
                val next = select<Admission<K, V>> {
                    for (ticket in blocked) ticket.ready.onAwait { ticket }
                }
                mutex.withLock {
                    currentCoroutineContext().ensureActive()
                    parent.ensureActive()
                    group[next.key] = claim(next) { load(next.key) }
                    blocked.remove(next)
                    pump()
                }
            }
            return keys.map { group.getValue(it).result.await().getOrThrow() }
        } finally {
            withContext(NonCancellable) {
                mutex.withLock {
                    group.values.forEach(::detach)
                    if (blocked.isNotEmpty()) {
                        for (ticket in blocked) withdraw(ticket, requested.getValue(ticket.key))
                        pump()
                    }
                }
            }
        }
    }

    private fun detach(entry: Entry<K, V>) {
        if (--entry.readers == 0 && !entry.running && entries[entry.key] === entry) {
            visible.remove(entry)
            hidden.add(entry)
        }
    }

    private fun attach(key: K, rank: Int, load: suspend () -> V): Entry<K, V> {
        val entry = entries[key] ?: Entry(key, parent, load).also { entries[key] = it }
        if (entry.readers++ == 0) {
            entry.rank = rank
            if (!entry.running) {
                hidden.remove(entry)
                visible.add(entry)
            }
        } else entry.rank = minOf(entry.rank, rank)
        return entry
    }

    private fun canAttach(key: K) = key in entries ||
        (entries.size + reserved < capacity && key !in waiting)

    private fun enqueue(key: K, rank: Int): Admission<K, V> =
        waiting.getOrPut(key) { Admission(key, parent) }.also { it.ranks.add(rank) }

    // One reservation per key. A fast worker can finish before all the readers
    // resume, so each reader receives a share of this exact result at admission.
    private fun claim(ticket: Admission<K, V>, load: suspend () -> V): Entry<K, V> {
        ticket.entry?.let { return it }
        waiting.remove(ticket.key)
        reserved--
        val entry = attach(ticket.key, ticket.ranks.min(), load)
        entry.readers += ticket.ranks.size - 1
        ticket.entry = entry
        return entry
    }

    private fun withdraw(ticket: Admission<K, V>, rank: Int) {
        ticket.entry?.let { detach(it); return }
        ticket.ranks.remove(rank)
        if (ticket.ranks.isEmpty()) {
            waiting.remove(ticket.key)
            if (ticket.granted) reserved--
            ticket.ready.cancel()
        }
    }

    private suspend fun subscribe(key: K, rank: Int, load: suspend () -> V): Entry<K, V> {
        currentCoroutineContext().ensureActive()
        val ticket = mutex.withLock {
            parent.ensureActive()
            if (canAttach(key)) {
                val entry = attach(key, rank, load)
                pump()
                return entry
            }
            enqueue(key, rank)
        }
        try {
            ticket.ready.await()
            return mutex.withLock {
                currentCoroutineContext().ensureActive()
                parent.ensureActive()
                claim(ticket, load).also { pump() }
            }
        } catch (cancel: CancellationException) {
            withContext(NonCancellable) {
                mutex.withLock { withdraw(ticket, rank); pump() }
            }
            throw cancel
        }
    }

    // Reserve only free places. A cancelled reader cannot start a transfer
    // before another reader of the same key has actually resumed.
    private fun reserveFreePlaces() {
        while (parent.isActive && entries.size + reserved < capacity && waiting.size > reserved) {
            val ticket = waiting.values.asSequence().filterNot { it.granted }
                .minBy { it.ranks.min() }
            ticket.granted = true
            reserved++
            ticket.ready.complete(Unit)
        }
    }

    private fun take(): Entry<K, V>? {
        if (!parent.isActive || running + reserved >= parallelism) return null
        val entry = visible.minByOrNull { it.rank }?.also { visible.remove(it) }
            ?: hidden.firstOrNull()?.also { hidden.remove(it) } ?: return null
        entry.running = true
        running++
        return entry
    }

    private fun pump() {
        reserveFreePlaces()
        while (true) {
            val first = take() ?: return
            owner.launch {
                var entry = first
                while (true) {
                    val result = runCatching {
                        if (entry === first) yield() // Leave Main.immediate and the scheduling lock.
                        entry.load()
                    }
                    entry = withContext(NonCancellable) {
                        val next = mutex.withLock {
                            entries.remove(entry.key)
                            running--
                            if (reuseWorkers) {
                                // Dense Android rows have many tiny local reads. Reuse this
                                // IO worker but take the next key in current priority order.
                                reserveFreePlaces()
                                take()
                            } else {
                                pump()
                                null
                            }
                        }
                        entry.result.complete(result)
                        next
                    } ?: return@launch
                }
            }
        }
    }
}
