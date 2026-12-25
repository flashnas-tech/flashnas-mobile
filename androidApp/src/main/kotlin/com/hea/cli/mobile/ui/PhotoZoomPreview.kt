package com.hea.cli.mobile.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.IntSize
import com.hea.cli.common.session.AccountSession
import com.hea.cli.fs.FsNode
import com.hea.cli.mobile.client.AlbumTimeline
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** One temporary, memory-only projection of the denser layout, behind the fingers.
 * The foreground stays at the actual finger scale. No row subscription, fetch or scroll. */
internal class PhotoZoomPreview(val image: ImageBitmap, val viewport: IntSize,
                                val focus: PhotoAnchor, val target: PhotoAnchor) {
    fun transform(pose: PhotoTransform): PhotoTransform {
        val scale = (pose.scale * focus.width / target.width).coerceAtLeast(1f)
        val offset = pose.apply(focus.center) - target.center * scale
        return PhotoTransform(scale, Offset(offset.x.coerceIn(viewport.width * (1f - scale), 0f),
            offset.y.coerceIn(viewport.height * (1f - scale), 0f)))
    }
}

internal suspend fun AppModel.zoomPreview(
    focus: PhotoAnchor, size: IntSize, columns: Int, gap: Int, header: Int, rtl: Boolean,
    wall: AlbumTimeline, level: Int, session: AccountSession,
): PhotoZoomPreview? = withContext(Dispatchers.Default) {
    if (size.width <= 0 || size.height <= 0 || size.width.toLong() * size.height > 4_194_304L) return@withContext null
    val rank = focus.key.removePrefix("@").toIntOrNull() ?: return@withContext null
    if (rank !in 0 until wall.total) return@withContext null
    val sections = wall.sections(level)
    val step = (size.width + gap).toFloat() / columns
    val stride = step.roundToInt()
    if (stride <= gap) return@withContext null
    var position = 0L
    var anchorY = 0L
    for (section in sections) {
        position += header
        if (rank in section.offset until section.offset + section.count)
            anchorY = position + (rank - section.offset) / columns * stride.toLong()
        position += ((section.count + columns - 1) / columns) * stride.toLong()
    }
    val scroll = (anchorY - (focus.center.y - (stride - gap) / 2f).roundToInt())
        .coerceIn(0L, (position - size.height - gap).coerceAtLeast(0L))
    // A half-resolution backdrop is enough outside the live viewport (at most 4 MiB).
    val image = Bitmap.createBitmap((size.width + 1) / 2, (size.height + 1) / 2, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(image).apply { scale(image.width.toFloat() / size.width, image.height.toFloat() / size.height) }
    val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    val src = Rect()
    val dst = Rect()
    var target: PhotoAnchor? = null
    var hits = 0
    position = -scroll
    var page = -1
    var members: List<FsNode>? = null
    for (section in sections) {
        position += header
        if (position >= size.height) break
        val rows = (section.count + columns - 1) / columns
        val firstRow = (-position / stride).coerceIn(0L, rows.toLong()).toInt()
        for (row in firstRow until rows) {
            val y = position + row * stride.toLong()
            if (y >= size.height) break
            ensureActive()
            val first = section.offset + row * columns
            val count = minOf(columns, section.count - row * columns)
            for (column in 0 until count) {
                val ordinal = first + column
                if (rank == ordinal) target = PhotoRow(columns, count).anchor(first, column,
                    Offset(0f, y.toFloat()), size.width, stride - gap, gap, rtl)
                if (page != ordinal / wall.windowSize) {
                    page = ordinal / wall.windowSize
                    members = wall.cachedWindow(page)
                }
                val node = members?.getOrNull(ordinal % wall.windowSize) ?: continue
                val tile = cachedThumbnail(node, tiny = true, session = session)
                    ?: cachedThumbnail(node, session = session) ?: continue
                if (tile.config == Bitmap.Config.HARDWARE) continue
                val side = minOf(tile.width, tile.height)
                val x = (column * step).roundToInt()
                val end = ((column + 1) * step).roundToInt() - gap
                val left = (tile.width - side) / 2
                val top = (tile.height - side) / 2
                src.set(left, top, left + side, top + side)
                dst.set(if (rtl) size.width - end else x, y.toInt(),
                    if (rtl) size.width - x else end, y.toInt() + stride - gap)
                canvas.drawBitmap(tile, src, dst, paint)
                hits++
            }
        }
        position += rows * stride.toLong()
    }
    if (hits == 0 || state.value.activeSession != session) return@withContext null
    target?.let { PhotoZoomPreview(image.asImageBitmap(), size, focus, it) }
}
