package com.hea.cli.mobile.client

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.fs.FsNode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull

/** Pixel identity is independent of album order, favorite state and login generation. */
internal data class MicroThumbnailKey(
    val path: String, val id: String, val size: Long?, val modified: String?, val revision: String?,
) {
    // Length framing distinguishes null, empty values and separators inside real file names.
    val versioned get() = id.isNotBlank() && (!revision.isNullOrBlank() ||
        (size != null && size >= 0 && !modified.isNullOrBlank()))

    fun identity(scope: AccountScope): String? = if (!versioned) null else buildString {
        append("square-v1/").append(EDGE)
        for (value in listOf(scope.server.deviceId, scope.userId, path, id, size?.toString(), modified, revision)) {
            append('|').append(value?.length ?: -1).append(':')
            if (value != null) append(value)
        }
    }

    companion object {
        const val EDGE = 40
        fun from(node: FsNode) = MicroThumbnailKey(node.path.normalized().value, node.id, node.sizeBytes,
            node.modifiedAt, node.revision)
    }
}

/** Aim for the current viewport and one screen of reverse scroll. Size by
 * decoded bytes, keeping a separate allowance for ordinary photos. */
internal fun yearTileBudget(visible: Int, bytesPerTile: Int, minimum: Int, maximum: Int): Int {
    if (visible <= 0 || bytesPerTile <= 0) return minimum
    return (visible.toLong() * 2 * bytesPerTile).coerceIn(minimum.toLong(), maximum.toLong()).toInt()
}

/** Two rows on either side, only from already authorized and resident metadata. Never calls window(). */
internal fun AlbumTimeline.neighboringThumbnails(first: Int, last: Int, columns: Int): List<FsNode> {
    if (columns !in 1..90 || first !in 0 until total || last !in first until total) return emptyList()
    val windows = cachedWindows()
    if (windows.isEmpty()) return emptyList()
    return buildList {
        fun append(rank: Int) {
            if (rank in 0 until total) windows[rank / windowSize]?.getOrNull(rank % windowSize)?.let(::add)
        }
        for (distance in 1..columns * 2) {
            append(last + distance)
            append(first - distance)
        }
    }
}

/** Project the focus row into the new density. Near either end the grid clamps its scroll
 * position, so rows above the focus can also be visible, even on a jump to the last item. */
internal fun AlbumTimeline.initialYearRange(anchor: Int, columns: Int, rowPixels: Int,
                                           headerPixels: Int, height: Int, anchorTop: Int? = null): IntRange {
    if (anchor !in 0 until total || columns !in 2..90 || rowPixels <= 0 || height <= 0) return IntRange.EMPTY
    val header = headerPixels.coerceAtLeast(0)
    fun rowsHeight(year: PhotoPeriod) = (1L + (year.count - 1) / columns) * rowPixels
    var content = 0L
    var scroll = 0L
    for (year in years) {
        content += header
        if (anchor in year.offset until year.offset + year.count) {
            val focus = content + (anchor - year.offset) / columns * rowPixels.toLong()
            val top = anchorTop ?: if (year.offset == anchor) header else 0
            scroll = focus - top.coerceIn(1 - rowPixels, height - 1)
        }
        content += rowsHeight(year)
    }
    scroll = scroll.coerceIn(0L, (content - height).coerceAtLeast(0L))
    val bottom = scroll + height
    var first = anchor
    var last = anchor
    var y = 0L
    for (year in years) {
        y += header
        if (y >= bottom) break
        val end = y + rowsHeight(year)
        if (end > scroll) {
            val startRow = (scroll - y).coerceAtLeast(0L) / rowPixels
            val rows = 1 + (minOf(bottom, end) - y - 1) / rowPixels
            first = minOf(first, year.offset + (startRow * columns).toInt())
            last = year.offset + minOf(year.count.toLong(), rows * columns).toInt() - 1
        }
        y = end
    }
    return first..last
}

/** Stage only the visible, authorized members. A hot wall may need one more round-trip
 * for its last windows. The deadline only detaches subscribers from SharedRequests. */
internal suspend fun AlbumTimeline.stageYearTiles(
    anchor: Int, bounds: IntRange, restore: suspend (List<FsNode>) -> Boolean
) {
    if (anchor !in bounds || anchor !in 0 until total) return
    val anchorPage = anchor / windowSize
    suspend fun restorePage(page: Int): Boolean {
        val nodes = window(page)
        val start = page * windowSize
        return restore(nodes.subList(maxOf(0, bounds.first - start), minOf(nodes.size, bounds.last - start + 1)))
    }
    if (!restorePage(anchorPage)) return // Cold: let the visible rows start fetching their images.
    val first = maxOf(bounds.first / windowSize, anchorPage - AlbumTimeline.windowCapacity + 1)
    val last = minOf(bounds.last / windowSize, first + AlbumTimeline.windowCapacity - 1)
    val pages = (first..last).filter { it != anchorPage }
    if (pages.isEmpty()) return
    val budget = 900L
    withTimeoutOrNull(2 * budget) {
        val warm = MutableStateFlow(0)
        val reads = pages.map { page ->
            async {
                try {
                    if (restorePage(page)) warm.update { it + 1 }
                } catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { /* The visible grid will retry and present errors. */ }
            }
        }
        if (withTimeoutOrNull(budget) { reads.awaitAll() } == null) {
            if (warm.value * 2 >= pages.size) reads.awaitAll()
            else reads.forEach { it.cancel() }
        }
    }
}
