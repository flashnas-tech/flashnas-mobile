package com.hea.cli.mobile.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.abs

/** Long press and single taps belong to tiles. Only a horizontal selection drag owns scrolling. */
@Composable
internal fun Modifier.gridRangeSelection(
    grid: LazyGridState, owner: Any?, keys: List<String>, selection: Set<String>?,
    itemPaths: Map<String, String> = emptyMap(),
    apply: (Set<String>) -> Unit,
): Modifier {
    val order by rememberUpdatedState(keys)
    val selected by rememberUpdatedState(selection)
    val update by rememberUpdatedState(apply)
    val paths by rememberUpdatedState(itemPaths)
    return pointerInput(grid, owner) {
        fun hit(point: Offset): String? {
            val y = point.y + grid.layoutInfo.viewportStartOffset
            val key = grid.layoutInfo.visibleItemsInfo.firstOrNull {
                point.x >= it.offset.x && point.x < it.offset.x + it.size.width &&
                    y >= it.offset.y && y < it.offset.y + it.size.height
            }?.key as? String ?: return null
            return paths[key] ?: key
        }
        coroutineScope {
            val scope = this
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val ids = order
                val start = ids.indexOf(hit(down.position))
                if (start < 0) return@awaitEachGesture
                val before = selected.orEmpty()
                val remove = ids[start] in before
                var dragging = false
                var position = down.position
                var last = -1
                fun extend() {
                    val end = ids.indexOf(hit(position))
                    if (end < 0 || end == last) return
                    last = end
                    val range = ids.subList(minOf(start,end), maxOf(start,end)+1)
                    update(if (remove) before - range.toSet() else before + range)
                }
                var scroll: kotlinx.coroutines.Job? = null
                try {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val finger = event.changes.singleOrNull()?.takeIf { it.id == down.id } ?: break
                        if (!finger.pressed) {
                            if (dragging) finger.consume()
                            break
                        }
                        position = finger.position
                        if (!dragging) {
                            val delta = position - down.position
                            if (maxOf(abs(delta.x),abs(delta.y)) < viewConfiguration.touchSlop) continue
                            if (selected == null || abs(delta.x) <= abs(delta.y)) break
                            dragging = true
                            val edge = 32.dp.toPx()
                            val height = size.height
                            scroll = scope.launch {
                                while (true) {
                                    withFrameNanos { }
                                    val step = when {
                                        position.y < edge -> -8.dp.toPx()
                                        position.y > height - edge -> 8.dp.toPx()
                                        else -> 0f
                                    }
                                    if (step != 0f && grid.scrollBy(step) != 0f) extend()
                                }
                            }
                        }
                        finger.consume()
                        extend()
                    }
                } finally { scroll?.cancel() }
            }
        }
    }
}
