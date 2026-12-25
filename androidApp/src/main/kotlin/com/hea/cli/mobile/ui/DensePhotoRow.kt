package com.hea.cli.mobile.ui

import android.view.accessibility.AccessibilityManager
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.PorterDuff
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.grid.LazyGridItemInfo
import androidx.compose.foundation.lazy.grid.LazyGridLayoutInfo
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.hea.cli.common.session.AccountSession
import com.hea.cli.fs.FsNode
import com.hea.cli.mobile.client.PhotoPeriod
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** A row may cross metadata windows, but never a date header. The item key is its first rank. */
internal data class PhotoRow(val columns: Int, val count: Int) {
    fun column(x: Float, width: Int, gap: Int, rtl: Boolean): Int {
        val start = if (rtl) width - x else x
        return ((start + gap / 2f) * columns / (width + gap).coerceAtLeast(1)).toInt().coerceIn(0, columns - 1)
    }
}

internal val LazyGridItemInfo.isPhoto: Boolean get() = contentType == "photo" || contentType is PhotoRow

internal fun LazyGridLayoutInfo.denseBounds(): IntRange {
    val head = visibleItemsInfo.firstOrNull { it.contentType is PhotoRow } ?: return IntRange.EMPTY
    val tail = visibleItemsInfo.last { it.contentType is PhotoRow }
    val first = (head.key as? String)?.removePrefix("@")?.toIntOrNull() ?: return IntRange.EMPTY
    val last = (tail.key as? String)?.removePrefix("@")?.toIntOrNull() ?: return IntRange.EMPTY
    return first until last + (tail.contentType as PhotoRow).count
}

internal fun List<PhotoPeriod>.gridIndex(ordinal: Int, rowSize: Int): Int {
    var previous = 0
    for (period in this) {
        previous++ // date header
        val local = ordinal - period.offset
        if (local < period.count) return previous + local.coerceAtLeast(0) / rowSize
        previous += 1 + (period.count - 1) / rowSize
    }
    return 0
}

@Composable internal fun touchExplorationEnabled(): Boolean {
    val manager = LocalContext.current.getSystemService(AccessibilityManager::class.java)
    var enabled by remember(manager) { mutableStateOf(manager.isTouchExplorationEnabled) }
    DisposableEffect(manager) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { enabled = it }
        manager.addTouchExplorationStateChangeListener(listener)
        onDispose { manager.removeTouchExplorationStateChangeListener(listener) }
    }
    return enabled
}

/** Only the visible row's display state. KMP owns all lookup, caching, priority and network work. */
@Composable internal fun DensePhotoRow(
    row: PhotoRow, first: Int, height: Dp, wall: com.hea.cli.mobile.client.AlbumTimeline, pages: Map<Int, List<FsNode>>,
    session: AccountSession?, model: AppModel, placeholder: Color, viewport: State<IntRange>,
    order: YearRowOrder, allowPreview: Boolean, year: Boolean, select: (Int) -> Unit,
) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val onSelect by rememberUpdatedState(select)
    val parts = remember(wall, first, row) { yearRowParts(first, row.count, wall.windowSize) }
    val rowSlots = remember(wall, session, first, row) { Semaphore(3) }
    val retained = remember(wall, session, first, row) { arrayOfNulls<YearRowTiles<ImageBitmap>>(parts.size) }
    val onScreen by remember(viewport, first) {
        derivedStateOf(structuralEqualityPolicy()) { first in viewport.value }
    }
    val previews = remember(retained) { arrayOfNulls<com.hea.cli.mobile.media.YearTilePreview>(parts.size) }
    val layers = Array(parts.size) { index ->
        val part = parts[index]
        // Observe the publication directly while a part is missing. A warmed page
        // belongs to this immutable timeline and need not recompose on other page changes.
        val window = wall.cachedWindow(part.page) ?: pages[part.page]
        val tiles = remember(retained, window, onScreen) {
            part.tiles(window, retained[index], entering = onScreen) { node ->
                (model.cachedThumbnail(node, tiny = true, session = session)
                    ?: (if (allowPreview) previews[index]?.matching(node) else null)
                    ?: model.cachedThumbnail(node, session = session))?.asImageBitmap()
            }
        }
        if (allowPreview && session != null && window == null && tiles == null) {
            val preview = model.cachedYearEdge(session, wall, part.first, part.count)
            SideEffect { previews[index] = preview }
        }
        if (tiles != null && window != null) {
            SideEffect {
                retained[index] = tiles
                previews[index] = null
            }
            // Prefetched compositions can draw memory hits but must not start thumbnail requests.
            if (session != null && tiles.needsLoad && onScreen) LaunchedEffect(tiles) {
                tiles.fill(rowSlots, current = { model.state.value.activeSession == session },
                    local = { holes ->
                        withContext(Dispatchers.Default) {
                            model.localPhotoRow(session, holes).map { it?.asImageBitmap() }
                        }
                    },
                    sources = { holes, ranks, deliver ->
                        val plan = if (year) order.plan(first, row.columns, viewport.value, holes.size) else null
                        val sources = plan?.indices?.map(holes::get) ?: holes
                        model.visiblePhotoSources(session, sources, plan?.priorities ?: ranks, plan?.runSize) { i, tile ->
                            deliver(plan?.indices?.get(i) ?: i, tile.asImageBitmap())
                        }
                    },
                    load = { node, rank ->
                        (model.thumbnail(node, session, tiny = true,
                            rank = if (year) yearTilePriority(first, rank, wall.total) else rank,
                            checkedLocal = true) as? ThumbnailResult.Ready)?.bitmap?.asImageBitmap()
                    })
            }
        }
        tiles
    }
    val gap = with(androidx.compose.ui.platform.LocalDensity.current) { 1.dp.roundToPx() }
    val strip = remember(retained, rtl, placeholder, gap) { DenseRowStrip(row.columns) }
    Canvas(Modifier.fillMaxWidth().height(height).pointerInput(row, first, rtl, gap) {
        detectTapGestures { point ->
            val column = row.column(point.x, size.width, gap, rtl)
            if (column < row.count) onSelect(first + column)
        }
    }) {
        val step = (size.width + gap) / row.columns
        val h = size.height.roundToInt()
        if (h <= 0 || size.width < 1f) return@Canvas
        strip.begin(size.width.roundToInt(), h)
        for ((index, part) in parts.withIndex()) for (offset in 0 until part.count) {
            val col = part.first - first + offset
            val start = (col * step).roundToInt()
            val end = ((col + 1) * step).roundToInt() - gap
            val x = if (rtl) size.width.roundToInt() - end else start
            val bitmap = layers[index]?.get(offset) ?: if (allowPreview && layers[index] == null)
                previews[index]?.image(offset)?.asImageBitmap() else null
            strip.paint(col, x, end - start, bitmap, placeholder)
        }
        drawImage(strip.image)
    }
}

// One strip per composed row. A scroll replays one texture instead of a texture per tile.
// The lifetime follows the account, timeline, row identity and current pixel dimensions.
private class DenseRowStrip(columns: Int) {
    // The decoder uses software bitmaps. Never mutate a cached tile or recycle a submitted strip.
    private val previous = arrayOfNulls<Bitmap>(columns)
    private val drawn = BooleanArray(columns)
    private val filter = Paint(Paint.FILTER_BITMAP_FLAG)
    private val rect = Rect()
    private val dest = Rect()
    private lateinit var canvas: android.graphics.Canvas
    lateinit var image: ImageBitmap
        private set

    fun begin(width: Int, height: Int) {
        if (::image.isInitialized && image.width == width && image.height == height) return
        val buffer = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        image = buffer.asImageBitmap()
        canvas = android.graphics.Canvas(buffer)
        previous.fill(null)
        drawn.fill(false)
    }

    fun paint(col: Int, x: Int, width: Int, tile: ImageBitmap?, placeholder: Color) {
        val bitmap = tile?.asAndroidBitmap()
        if (drawn[col] && bitmap === previous[col]) return
        dest.set(x, 0, x + width, image.height)
        if (bitmap == null || (drawn[col] && bitmap.hasAlpha())) {
            canvas.save()
            canvas.clipRect(dest)
            canvas.drawColor(if (bitmap == null) placeholder.toArgb() else 0, PorterDuff.Mode.SRC)
            canvas.restore()
        }
        if (bitmap != null) {
            val side = minOf(bitmap.width, bitmap.height)
            val left = (bitmap.width - side) / 2
            val top = (bitmap.height - side) / 2
            rect.set(left, top, left + side, top + side)
            canvas.drawBitmap(bitmap, rect, dest, filter)
        }
        previous[col] = bitmap
        drawn[col] = true
    }
}
