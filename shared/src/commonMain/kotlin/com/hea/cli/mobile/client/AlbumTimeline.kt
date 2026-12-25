package com.hea.cli.mobile.client

import com.hea.cli.fs.FsNode
import com.hea.cli.common.storage.SharedRequests
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.ensureActive
import com.hea.cli.common.routing.ReplaySafety
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

data class PhotoPeriod(val date: String?, val offset: Int, val count: Int)

/** Global zero-based position. Crossing a metadata window never changes the photo counter. */
class PhotoPosition internal constructor(val index: Int, val total: Int, private val windowSize: Int) {
    val page = index / windowSize
    val local = index % windowSize
    fun adjacent(direction: Int): PhotoPosition? {
        if (direction != -1 && direction != 1) return null
        val target = index + direction
        return if (target in 0 until total) PhotoPosition(target, total, windowSize) else null
    }
}

/** A picker owns a private summary until the caller accepts a verified destination. */
class AlbumYearSelection internal constructor(
    val summary: AlbumTimeline, private val online: Boolean,
    private val date: (Long) -> String?, private val reload: suspend () -> AlbumTimeline,
    private val commit: (AlbumTimeline) -> Boolean
) {
    @Throws(Exception::class)
    suspend fun resolve(year: String): AlbumYearTarget? {
        var source = summary
        for (attempt in 0..1) {
            currentCoroutineContext().ensureActive()
            val position = source.yearStart(year) ?: return null
            try {
                val members = source.yearWindow(year, online) ?: return null
                if (!source.matchesDates(position.page, members, date)) fail("timeline_changed")
                currentCoroutineContext().ensureActive()
                return AlbumYearTarget(source, position, members, commit)
            } catch (e: ClientException) {
                if (!online || attempt != 0 || e.code != "timeline_changed") throw e
                // Media may have been added while the picker was open. Re-resolve the
                // year, never its old ordinal, and never walk the intervening windows.
                currentCoroutineContext().ensureActive()
                source = reload()
            }
        }
        return null
    }
}

class AlbumYearTarget internal constructor(
    val timeline: AlbumTimeline, val position: PhotoPosition, val members: List<FsNode>,
    private val commit: (AlbumTimeline) -> Boolean
) {
    /** Called on the UI thread only after rechecking the gesture, screen and session. */
    fun publish(): Boolean = timeline.cachedWindow(position.page) === members && commit(timeline)
}

/** Owned by exactly one account generation. A detached screen has no authority over its lifetime. */
internal class AlbumTimelineCache(private val owner: CoroutineScope) {
    data class Key(val album: String?, val filter: ClientMediaFilter, val zone: String, val revision: String)
    private class Slot {
        val timeline = MutableStateFlow<AlbumTimeline?>(null)
    }
    // One bounded set of filters for the current album. Publishing through a captured
    // slot makes an old response harmless after a revision change or an explicit clear.
    private val slots = MutableStateFlow<Map<Key, Slot>>(emptyMap())
    private val requests = SharedRequests<Slot, AlbumTimeline>(owner, parallelism = 2, capacity = 8)

    fun clear() { slots.value = emptyMap() }
    fun peek(key: Key): AlbumTimeline? =
        if (owner.isActive) slots.value[key]?.timeline?.value else null

    private fun slotFor(key: Key): Slot {
        while (true) {
            val previous = slots.value
            previous[key]?.let { return it }
            val sameScope = previous.keys.firstOrNull()?.copy(filter = key.filter) == key
            val fresh = Slot()
            val next = if (sameScope) previous + (key to fresh) else mapOf(key to fresh)
            if (slots.compareAndSet(previous, next)) return fresh
        }
    }

    /** An explicit online year action bypasses obtain(), without evicting the displayed grid. */
    suspend fun openYears(key: Key, transport: ServerAccountTransport?, date: (Long) -> String?): AlbumYearSelection? {
        owner.coroutineContext.ensureActive()
        currentCoroutineContext().ensureActive()
        val previous = if (transport == null) slots.value[key] ?: return null else slotFor(key)
        val snapshot = previous.timeline.value
        suspend fun load(): AlbumTimeline {
            if (slots.value[key] !== previous) throw kotlinx.coroutines.CancellationException("timeline_changed")
            return requests.await(Slot()) {
                AlbumTimeline.load(checkNotNull(transport), key.album, key.filter, key.zone, owner)
            }
        }
        val summary = if (transport == null) snapshot ?: return null else load()
        return AlbumYearSelection(summary, transport != null, date, ::load) { destination ->
            val current = slots.value
            if (!owner.isActive || current[key] !== previous || previous.timeline.value !== snapshot) false
            else if (transport == null) destination === snapshot
            else {
                val replacement = Slot().also { it.timeline.value = destination }
                slots.compareAndSet(current, current + (key to replacement))
            }
        }
    }

    /** Stage the visible windows before replacing a live wall. Errors leave the entire old scope intact. */
    suspend fun refresh(key: Key, nextRevision: String, visible: IntRange, transport: ServerAccountTransport): AlbumTimeline {
        val previous = slots.value[key] ?: throw kotlinx.coroutines.CancellationException("timeline_changed")
        val fresh = Slot()
        val result = requests.await(fresh) {
            val wall = AlbumTimeline.load(transport, key.album, key.filter, key.zone, owner)
            if (wall.total > 0) {
                val first = visible.first.coerceIn(0, wall.total - 1) / wall.windowSize
                val last = visible.last.coerceIn(0, wall.total - 1) / wall.windowSize
                // Stay within the window cache even on a very large display.
                kotlinx.coroutines.coroutineScope {
                    (first..minOf(last, first + AlbumTimeline.windowCapacity - 1)).map { page ->
                        async { wall.window(page) }
                    }.awaitAll()
                }
            }
            wall
        }
        fresh.timeline.value = result
        while (true) {
            currentCoroutineContext().ensureActive()
            owner.coroutineContext.ensureActive()
            val current = slots.value
            if (current[key] !== previous) throw kotlinx.coroutines.CancellationException("timeline_changed")
            if (slots.compareAndSet(current, mapOf(key.copy(revision = nextRevision) to fresh))) return result
        }
    }

    suspend fun obtain(key: Key, transport: ServerAccountTransport): AlbumTimeline {
        owner.coroutineContext.ensureActive()
        currentCoroutineContext().ensureActive()
        val slot = slotFor(key)
        return slot.timeline.value ?: requests.await(slot) {
            // Publication is confined to this slot. A late reply cannot replace a different query.
            slot.timeline.value ?: AlbumTimeline.load(transport, key.album, key.filter, key.zone, owner)
                .also { slot.timeline.value = it }
        }
    }
}

class AlbumTimeline internal constructor(
    val total: Int, val years: List<PhotoPeriod>, val months: List<PhotoPeriod>,
    val days: List<PhotoPeriod>, val windowSize: Int, internal val query: JsonObject,
    private val cursors: List<JsonObject>, private val transport: ServerAccountTransport, private val owner: CoroutineScope
) {
    private val requests = SharedRequests<Int, List<FsNode>>(owner, parallelism = 2, capacity = 48)
    private val gate = Mutex()
    private val windows = linkedMapOf<Int, List<FsNode>>()
    // Immutable map of references to the same LRU windows, suitable for synchronous first paint.
    private val published = MutableStateFlow<Map<Int, List<FsNode>>>(emptyMap())
    internal fun belongsTo(scope: CoroutineScope): Boolean = owner === scope && owner.isActive
    internal fun cachedWindows(): Map<Int, List<FsNode>> =
        if (owner.isActive) published.value else emptyMap()
    fun cachedWindow(page: Int): List<FsNode>? = cachedWindows()[page]
    fun position(index: Int): PhotoPosition? =
        if (index in 0 until total) PhotoPosition(index, total, windowSize) else null

    fun sections(level: Int): List<PhotoPeriod> = if (level == PhotoGridZoom.day) days else months

    /** Validated server order in this query's time zone. Undated media stays in the grid. */
    val jumpYears: List<PhotoPeriod> = years.filter { it.date != null && it.count > 0 }

    fun yearAt(ordinal: Int): String? = jumpYears.lastOrNull { it.offset <= ordinal }
        ?.takeIf { ordinal - it.offset < it.count }?.date

    fun yearStart(year: String): PhotoPosition? =
        jumpYears.firstOrNull { it.date == year }?.let { position(it.offset) }

    /** Read exactly the cursor containing the target. Offline callers never open a transport. */
    @Throws(Exception::class)
    suspend fun yearWindow(year: String, online: Boolean): List<FsNode>? {
        val target = yearStart(year) ?: return null
        return cachedWindow(target.page) ?: if (online) window(target.page) else null
    }

    /** Check the actual page against this query's local days, including the last
     * window which has no following cursor to detect a shifted boundary. */
    internal fun matchesDates(page: Int, rows: List<FsNode>, date: (Long) -> String?): Boolean {
        val first = page * windowSize
        var section = days.binarySearchBy(first) { it.offset }.let { if (it >= 0) it else -it - 2 }
        if (section < 0) return false
        for ((index, node) in rows.withIndex()) {
            if (first + index >= days[section].offset + days[section].count) section++
            val stamp = node.takenAt?.toLongOrNull() ?: node.modifiedAt?.toLongOrNull()
            if (section >= days.size || days[section].date != stamp?.let(date)) return false
        }
        return true
    }

    private suspend fun cached(page: Int) = gate.withLock {
        owner.coroutineContext.ensureActive()
        windows.remove(page)?.also { windows[page] = it }
    }

    /** The mutex covers only the LRU. Other visible windows can progress during a slow read. */
    @Throws(Exception::class)
    suspend fun window(page: Int): List<FsNode> {
        if (page < 0 || page > cursors.size || total == 0) fail("invalid_params")
        cached(page)?.let { return it }
        return requests.await(page) { cached(page) ?: fetch(page) }
    }

    private suspend fun fetch(page: Int): List<FsNode> {
        val size = minOf(windowSize, total - page * windowSize)
        val args = buildJsonObject {
            put("query", query)
            put("limit", size)
            if (page > 0) put("after", cursors[page - 1])
        }
        val response = transport.call(ServerContract.MEDIA_WINDOW, args, ReplaySafety.READ_ONLY)
        val rows = response.rows("items").map(::decodeServerNode)
        if (rows.size != size || rows.distinctBy { it.id }.size != size) fail("timeline_changed")
        if (page < cursors.size && rows.last().id != cursors[page].text("itemId")) fail("timeline_changed")
        gate.withLock {
            currentCoroutineContext().ensureActive()
            windows[page] = rows
            if (windows.size > windowCapacity) windows.remove(windows.keys.first())
            published.value = windows.toMap()
        }
        return rows
    }

    internal companion object {
        const val windowCapacity = 24
        suspend fun load(transport: ServerAccountTransport, albumId: String?, filter: ClientMediaFilter, zone: String,
                         owner: CoroutineScope): AlbumTimeline {
            owner.coroutineContext.ensureActive()
            if (zone.isBlank()) fail("invalid_params")
            val query = buildJsonObject {
                albumId?.let { put("albumId", it) }
                put("filter", filter.wire)
                put("timeZone", zone)
            }
            return decode(transport.call(ServerContract.TIMELINE, query, ReplaySafety.READ_ONLY), query,
                transport, owner)
        }

        fun decode(raw: JsonObject, query: JsonObject, transport: ServerAccountTransport, owner: CoroutineScope): AlbumTimeline {
            owner.coroutineContext.ensureActive()
            fun JsonObject.numeric(key: String) = (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
            fun JsonObject.int(key: String): Int = numeric(key)?.takeIf { it in 0..Int.MAX_VALUE.toLong() }?.toInt()
                ?: fail("invalid_response")
            val total = raw.int("total")
            val size = raw.int("windowSize")
            val cursors = raw.rows("cursors")
            if (size !in 1..1000 || cursors.size != (total - 1).coerceAtLeast(0) / size ||
                cursors.any { it.text("itemId").isBlank() || it.numeric("captured") == null } ||
                cursors.distinctBy { it.text("itemId") }.size != cursors.size) fail("invalid_response")
            fun periods(key: String, depth: Int): List<PhotoPeriod> {
                var next = 0
                var preceding = Long.MAX_VALUE
                val buckets = raw.rows(key).map { row ->
                    val stamp = row["date"] ?: fail("invalid_response")
                    val date = if (stamp is JsonNull) null else (stamp as? JsonPrimitive)?.takeIf { it.isString }?.content ?: fail("invalid_response")
                    val offset = row.int("offset")
                    val count = row.int("count")
                    if (date != null && !datePattern[depth].matches(date) || offset != next || count !in 1..(total-next))
                        fail("invalid_response")
                    val order = date?.let { dateOrder(it, depth) } ?: Long.MIN_VALUE
                    if (order >= preceding) fail("invalid_response")
                    preceding = order
                    next += count
                    PhotoPeriod(date, offset, count)
                }
                if (next != total) fail("invalid_response")
                return buckets
            }
            val years = periods("years", 0)
            val months = periods("months", 1)
            val days = periods("days", 2)
            checkHierarchy(years, months)
            checkHierarchy(months, days)
            return AlbumTimeline(total, years, months, days, size, query, cursors, transport, owner)
        }
        private val datePattern = listOf(Regex("-?[0-9]{4}"), Regex("-?[0-9]{4}-(0[1-9]|1[012])"),
            Regex("-?[0-9]{4}-(0[1-9]|1[012])-(0[1-9]|[12][0-9]|3[01])"))
        private fun dateOrder(date: String, depth: Int): Long {
            val parts = date.removePrefix("-").split('-')
            val year = parts[0].toLong() * if (date.startsWith('-')) -1 else 1
            val month = parts.getOrNull(1)?.toInt() ?: 1
            val day = parts.getOrNull(2)?.toInt() ?: 1
            if (depth == 2) {
                val leap = year % 4 == 0L && (year % 100 != 0L || year % 400 == 0L)
                val lastDay = when (month) {
                    2 -> if (leap) 29 else 28
                    4, 6, 9, 11 -> 30
                    else -> 31
                }
                if (day > lastDay) fail("invalid_response")
            }
            return year * 10000 + month * 100 + day
        }
        private fun checkHierarchy(parents: List<PhotoPeriod>, children: List<PhotoPeriod>) {
            var i = 0
            for (child in children) {
                while (i < parents.size && parents[i].offset + parents[i].count <= child.offset) i++
                val parent = parents.getOrNull(i) ?: fail("invalid_response")
                if (child.date?.substringBeforeLast('-') != parent.date ||
                    child.offset + child.count > parent.offset + parent.count) fail("invalid_response")
            }
        }
    }
}
