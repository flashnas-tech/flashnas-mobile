package com.hea.cli.mobile.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.motionEventSpy
import kotlin.math.roundToInt
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import com.hea.cli.fs.FsNode
import com.hea.cli.mobile.client.PhotoGridZoom
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

private fun FsNode.photoTime() = takenAt?.toLongOrNull() ?: modifiedAt?.toLongOrNull()

internal fun List<FsNode>.inPhotoOrder(): List<FsNode> =
    if (all { it.takenAt?.toLongOrNull() != null }) this else sortedByDescending { it.photoTime() }

internal fun photoSections(nodes: List<FsNode>, zone: ZoneId, level: Int): Map<LocalDate?, List<FsNode>> =
    nodes.inPhotoOrder().groupBy { node ->
        val millis = node.photoTime() ?: return@groupBy null
        val date = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()
        when (level) {
            PhotoGridZoom.day -> date
            else -> date.withDayOfMonth(1)
        }
    }

internal fun LazyGridState.restorePhoto(
    sections: Map<LocalDate?, List<FsNode>>, key: String, centerY: Float, columns: Int, gap: Int
) {
    var index = 0
    for (items in sections.values) {
        index++ // Full-width date header
        val member = items.indexOfFirst { it.path.value == key }
        if (member >= 0) {
            val tile = (layoutInfo.viewportSize.width - gap * (columns - 1)) / columns
            requestScrollToItem(index + member, tile / 2 - centerY.toInt())
            return
        }
        index += items.size
    }
}

/** Coordinates are in the unscaled content viewport, independent of the row drawing cache. */
internal data class PhotoAnchor(val key: String, val center: Offset, val width: Float)
internal data class PhotoTransform(val scale: Float = 1f, val offset: Offset = Offset.Zero) {
    fun apply(point: Offset) = point * scale + offset
    fun settle(fraction: Float) = PhotoTransform(1f + (scale - 1f) * (1f - fraction), offset * (1f - fraction))

    companion object {
        fun between(start: Offset, end: Offset, scale: Float) = PhotoTransform(scale, end - start * scale)
    }
}

internal data class PhotoHandoff(val from: Int, val to: Int, val anchor: PhotoAnchor,
                                 val released: PhotoTransform) {
    val destination get() = released.apply(anchor.center)
    fun align(next: PhotoAnchor) = PhotoTransform.between(next.center, destination,
        released.scale * anchor.width / next.width)
}

internal class PhotoPinch {
    var pose by mutableStateOf<PhotoTransform?>(null)
    var handoff by mutableStateOf<PhotoHandoff?>(null)
    var progress by mutableFloatStateOf(0f)
    var pointerUp = false
    var snapshot: ImageBitmap? = null
    var focus by mutableStateOf<PhotoAnchor?>(null)
    var preview by mutableStateOf<PhotoZoomPreview?>(null)

    fun clear() {
        pose = null
        handoff = null
        snapshot = null
        focus = null
        preview = null
        progress = 1f
    }
}

internal fun PhotoRow.anchor(first: Int, column: Int, origin: Offset, width: Int, height: Int,
                             gap: Int, rtl: Boolean): PhotoAnchor {
    val step = (width + gap).toFloat() / columns
    val left = (column * step).roundToInt()
    val right = ((column + 1) * step).roundToInt() - gap
    val mid = (left + right) / 2f
    return PhotoAnchor("@${first + column}", origin + Offset(if (rtl) width - mid else mid, height / 2f),
        (right - left).coerceAtLeast(1).toFloat())
}

// Evaluate the nearest *valid* column in each row. The centre of an incomplete row can
// be well outside the photos, especially next to a date header or in a two-pane layout.
private fun LazyGridState.photoAnchor(point: Offset, gap: Int, rtl: Boolean, key: String? = null): PhotoAnchor? {
    var nearest: PhotoAnchor? = null
    var best = Float.POSITIVE_INFINITY
    val rank = key?.removePrefix("@")?.toIntOrNull()
    for (item in layoutInfo.visibleItemsInfo) {
        if (!item.isPhoto) continue
        val id = item.key as? String ?: continue
        val row = item.contentType as? PhotoRow
        val origin = Offset(item.offset.x.toFloat(), item.offset.y.toFloat())
        val width = item.size.width
        val height = item.size.height
        val tile = if (row != null) {
            val first = id.removePrefix("@").toIntOrNull() ?: continue
            val column = if (key == null) row.column(point.x - origin.x, width, gap, rtl).coerceAtMost(row.count - 1)
                else (rank ?: continue) - first
            if (column !in 0 until row.count) continue
            row.anchor(first, column, origin, width, height, gap, rtl)
        } else {
            if (key != null && id != key || width < 1) continue
            PhotoAnchor(id, origin + Offset(width / 2f, height / 2f), width.toFloat())
        }
        if (key != null) return tile
        val distance = (tile.center - point).getDistanceSquared()
        if (distance < best) {
            best = distance
            nearest = tile
        }
    }
    return nearest
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun Modifier.photoGridPinch(
    grid: LazyGridState, enabled: Boolean, motion: PhotoPinch, level: Int, width: Int,
    preview: suspend (PhotoAnchor, Int, Boolean) -> PhotoZoomPreview?,
    onInterrupt: () -> Unit, onPinch: (PhotoHandoff) -> Unit
): Modifier {
    if (!enabled) return this
    val applyZoom by rememberUpdatedState(onPinch)
    val makePreview by rememberUpdatedState(preview)
    val background = androidx.compose.material3.MaterialTheme.colorScheme.surface
    val interrupt by rememberUpdatedState(onInterrupt)
    val currentLevel by rememberUpdatedState(level)
    val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    val gap = with(androidx.compose.ui.platform.LocalDensity.current) { 1.dp.roundToPx() }
    val handoff = motion.handoff
    val tracking by remember(motion) { derivedStateOf { motion.pose != null } }
    val arrival = handoff?.takeIf { it.to == level && it.from != level }
    // Do not project another layout for a reduced-motion transition or a stale viewport.
    val animations = android.animation.ValueAnimator.areAnimatorsEnabled()
    val shrinking by remember(motion) { derivedStateOf { (motion.pose?.scale ?: 1f) < .995f } }
    val focus = motion.focus
    if (animations && shrinking && focus != null && level > PhotoGridZoom.month && arrival == null) {
        LaunchedEffect(motion, focus, level, width, rtl) {
            if (motion.preview == null) {
                val preview = makePreview(focus, level - 1, rtl)
                if (motion.focus === focus) motion.preview = preview
            }
        }
    }
    // Lazy grids reuse their child render nodes when the column count changes. Retain
    // only this viewport once, before relayout, never a window or full-library image.
    val old = if (animations && tracking && arrival == null) rememberGraphicsLayer() else null
    if (old != null) LaunchedEffect(motion, old) {
        withFrameNanos { }
        val size = old.size
        if (size.width <= 0 || size.height <= 0 || size.width.toLong() * size.height > 4_194_304L)
            return@LaunchedEffect
        if (motion.handoff == null && animations) {
            try {
                val frame = old.toImageBitmap()
                if (motion.pose != null && motion.handoff == null) motion.snapshot = frame
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: IllegalStateException) {
                // A detached layer can no longer be recorded. Align the new grid directly.
            }
        }
    }
    LaunchedEffect(motion, handoff, level) {
        if (handoff == null || handoff.to != level) return@LaunchedEffect
        if (animations) {
            animate(0f, 1f, animationSpec = tween(190)) { fraction, _ -> motion.progress = fraction }
        }
        if (motion.handoff === handoff) motion.clear()
    }
    return clipToBounds().motionEventSpy {
        // Compose may synthesize two releases on ACTION_CANCEL. Require a real final UP.
        motion.pointerUp = it.actionMasked == android.view.MotionEvent.ACTION_UP
    }.pointerInput(grid, motion, rtl, gap, width) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (motion.handoff != null) {
                interrupt()
                motion.clear()
            }
            var span = 0f
            var start = Offset.Zero
            var scale = 1.0
            var anchor: PhotoAnchor? = null
            var interrupted = false
            var lifted = false
            var finished = false
            val source = currentLevel
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val fingers = event.changes.filter { it.pressed }
                    if (fingers.size > 2 || lifted && fingers.size >= 2 || currentLevel != source) interrupted = true
                    if (fingers.size >= 2 || anchor != null || interrupted) event.changes.forEach { it.consume() }
                    if (fingers.isEmpty()) {
                        finished = motion.pointerUp
                        break
                    }
                    if (fingers.size < 2) {
                        if (anchor != null) lifted = true
                        continue
                    }
                    if (interrupted) continue
                    val a = fingers[0].position
                    val b = fingers[1].position
                    val center = (a + b) / 2f
                    val distance = (a - b).getDistance()
                    if (anchor == null) {
                        if (distance < viewConfiguration.touchSlop) continue
                        anchor = grid.photoAnchor(center, gap, rtl) ?: return@awaitEachGesture
                        motion.focus = anchor
                        motion.progress = 0f
                        start = center
                        span = distance
                    }
                    scale = distance.toDouble() / span
                    motion.pose = PhotoTransform.between(start, center, scale.toFloat().coerceIn(.5f, 2f))
                }
            } finally {
                val tile = anchor
                val pose = motion.pose
                if (tile != null && pose != null && source == currentLevel) {
                    val target = if (!interrupted && finished) PhotoGridZoom.afterPinch(source, scale) else source
                    val release = PhotoHandoff(source, target, tile, pose)
                    motion.handoff = release
                    if (target != source) applyZoom(release)
                } else if (tile != null) motion.clear()
            }
        }
    }.drawWithContent {
        val previous = motion.snapshot
        val backdrop = motion.preview
        val frame = motion.pose
        if (backdrop != null && frame != null) {
            val pose = if (arrival == null) frame.settle(motion.progress) else frame
            val projected = backdrop.transform(pose).settle(if (arrival == null) 0f else motion.progress)
            val alpha = ((1f - pose.scale) * 6f).coerceIn(0f, 1f)
            if (alpha > 0f) withTransform({
                translate(projected.offset.x, projected.offset.y)
                scale(projected.scale, projected.scale, Offset.Zero)
            }) { drawImage(backdrop.image, dstSize = backdrop.viewport, alpha = alpha) }
        }
        if (arrival != null && previous != null) {
            val tile = grid.photoAnchor(arrival.destination, gap, rtl, arrival.anchor.key)
            val progress = motion.progress
            val end = tile?.let { PhotoTransform.between(arrival.anchor.center, it.center,
                it.width / arrival.anchor.width) } ?: arrival.released
            val start = arrival.released
            val shift = start.offset + (end.offset - start.offset) * progress
            val factor = start.scale + (end.scale - start.scale) * progress
            val opacity = ((1f - progress) * 2f).coerceIn(0f, 1f)
            withTransform({
                translate(shift.x, shift.y)
                scale(factor, factor, Offset.Zero)
            }) { drawImage(previous, alpha = opacity) }
        }
        drawContent()
    }.graphicsLayer {
        // Animate a single render node. Keep the input modifier outside it so the next
        // pointer event remains in the same, unscaled coordinate space.
        val progress = motion.progress
        val live = if (arrival == null) {
            motion.pose?.settle(progress) ?: PhotoTransform()
        } else {
            val tile = grid.photoAnchor(arrival.destination, gap, rtl, arrival.anchor.key)
            tile?.let { arrival.align(it).settle(progress) } ?: PhotoTransform()
        }
        transformOrigin = TransformOrigin(0f, 0f)
        scaleX = live.scale
        scaleY = live.scale
        translationX = live.offset.x
        translationY = live.offset.y
        alpha = if (arrival == null || motion.snapshot == null) 1f else progress
    }.drawWithContent {
        if (old != null) {
            old.record {
                drawRect(background)
                this@drawWithContent.drawContent()
            }
            drawLayer(old)
        } else drawContent()
    }
}
