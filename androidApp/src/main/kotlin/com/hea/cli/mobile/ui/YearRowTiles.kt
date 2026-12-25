package com.hea.cli.mobile.ui

import androidx.compose.runtime.mutableStateOf
import com.hea.cli.fs.FsNode
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

private const val YEAR_TILE_RUN = 5

// Keep ordinary Fs fallbacks in row order within a pass, including short rows
// and both sides of a page boundary. No special pass for the leftmost column.
internal fun yearTilePriority(rowStart: Int, ordinal: Int, total: Int): Int {
    val stride = minOf(total, Int.MAX_VALUE / 90)
    val pass = (ordinal - rowStart) / YEAR_TILE_RUN
    return pass * stride + minOf(ordinal, stride - 1)
}

/** Positions refer to the remaining holes, never to absolute timeline ranks. */
internal class YearSourcePlan(count: Int, row: Int, priority: Int) {
    val runSize = YEAR_TILE_RUN
    // Give nearby rows their first run before returning for another five cells.
    val priorities = List(count) { priority + (it / runSize) * 10 }
    val indices = IntArray(count)

    init {
        // Space a run across the row. Stagger adjacent rows so a slow disk does
        // not leave a large, contiguous blank rectangle on one side of the grid.
        val stride = (count + runSize - 1) / runSize
        var next = 0
        for (pass in 0 until stride) {
            val offset = (row % stride * 3 + pass) % stride
            for (i in offset until count step stride) indices[next++] = i
        }
    }
}

/** Confined to one visible grid on Main. Only the queue order changes. */
internal class YearRowOrder {
    private var previous = IntRange.EMPTY
    private var direction = 0
    private var advance = 0

    fun plan(first: Int, columns: Int, visible: IntRange, count: Int): YearSourcePlan {
        val row = first / columns
        if (first !in visible) return YearSourcePlan(count, row, Int.MAX_VALUE / 2)
        if (!previous.isEmpty() && previous != visible) {
            val delta = if (visible.first != previous.first) visible.first - previous.first
                else visible.last - previous.last
            direction = delta.compareTo(0)
            // Older work already in the same account queue keeps its rank.
            // Move the leading edge ahead of it as the viewport advances.
            val moved = (kotlin.math.abs(delta) / columns).coerceAtLeast(1)
            advance = (advance.toLong() + moved).coerceAtMost(Int.MAX_VALUE / 2L).toInt()
        }
        previous = visible
        val distance = when {
            direction < 0 -> first - visible.first
            direction > 0 || visible.first == 0 -> visible.last - first
            else -> kotlin.math.abs(first - (visible.first + (visible.last - visible.first) / 2))
        }
        return YearSourcePlan(count, row, distance / columns - advance)
    }
}

/** A row can straddle a window boundary. Only the newly arrived part needs a subscription. */
internal data class YearRowPart(val first: Int, val page: Int, val offset: Int, val count: Int)

internal fun yearRowParts(first: Int, count: Int, windowSize: Int): List<YearRowPart> = buildList {
    require(first >= 0 && count >= 0 && windowSize > 0)
    var start = first
    var remaining = count
    while (remaining > 0) {
        val offset = start % windowSize
        val size = minOf(remaining, windowSize - offset)
        add(YearRowPart(start, start / windowSize, offset, size))
        remaining -= size
        start += size
    }
}

/** The caller scopes previous to this row and account. A missing window is not a new identity. */
internal fun <T : Any> YearRowPart.tiles(
    window: List<FsNode>?, previous: YearRowTiles<T>?, entering: Boolean = false, memory: (FsNode) -> T?,
): YearRowTiles<T>? {
    if (window == null) return previous
    val nodes = window.subList(offset, offset + count)
    // A prefetched row may have missed a tile that is now resident. Recheck
    // just its holes on entry, without restarting a still-visible subscription.
    if (previous?.nodes == nodes && (!entering || !previous.hasHoles())) return previous
    return YearRowTiles(nodes.toList(), first, previous, memory)
}

/** Draw state lives only as long as its row, session and timeline. Never write a miss over a hit. */
internal class YearRowTiles<T : Any>(
    val nodes: List<FsNode>, private val first: Int, previous: YearRowTiles<T>? = null, memory: (FsNode) -> T?,
) {
    private val initialHoles = mutableListOf<Int>()
    private val cells = nodes.mapIndexed { column, node ->
        val hit = previous?.takeIf { it.nodes[column] == node }?.get(column) ?: memory(node)
        if (hit == null) initialHoles.add(column)
        mutableStateOf(hit)
    }
    val needsLoad get() = initialHoles.isNotEmpty()
    fun hasHoles() = initialHoles.any { cells[it].value == null }
    operator fun get(column: Int): T? = cells[column].value

    suspend fun fill(
        rowSlots: Semaphore, current: () -> Boolean,
        local: suspend (List<FsNode>) -> List<T?>,
        sources: (suspend (List<FsNode>, List<Int>, (Int, T) -> Unit) -> Unit)? = null,
        load: suspend (FsNode, Int) -> T?,
    ) = coroutineScope {
        val holes = initialHoles.filter { cells[it].value == null }
        if (holes.isEmpty() || !current()) return@coroutineScope
        val hits = local(holes.map(nodes::get))
        ensureActive()
        if (!current()) return@coroutineScope
        val missing = mutableListOf<Int>()
        for ((i, column) in holes.withIndex()) {
            val hit = hits[i]
            if (hit != null) cells[column].value = hit else missing.add(column)
        }
        // Micro hits are already visible before any retained file or network load starts.
        if (sources != null && missing.isNotEmpty()) {
            sources(missing.map(nodes::get), missing.map { first + it }) { index, tile ->
                ensureActive()
                if (current()) cells[missing[index]].value = tile
            }
            ensureActive()
            if (!current()) return@coroutineScope
            missing.removeAll { cells[it].value != null }
        }
        // All continuations below run in the row's UI scope. Both parts share the original limit.
        var next = 0
        repeat(minOf(3, missing.size)) {
            launch {
                while (next < missing.size) {
                    ensureActive()
                    val column = missing[next++]
                    val tile = rowSlots.withPermit {
                        if (!current()) return@launch
                        load(nodes[column], first + column)
                    }
                    ensureActive()
                    if (!current()) return@launch
                    if (tile != null) cells[column].value = tile
                }
            }
        }
    }
}
