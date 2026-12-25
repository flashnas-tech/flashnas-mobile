package com.hea.cli.mobile.ui

import android.widget.Toast
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.hea.cli.fs.FsNode
import com.hea.cli.mobile.client.AlbumTimeline
import com.hea.cli.mobile.client.PhotoPeriod
import com.hea.cli.mobile.client.AlbumYearSelection
import com.hea.cli.mobile.client.isTimelineMethodMissing
import com.hea.cli.mobile.testhost.R
import com.hea.cli.mobile.ui.localization.stringResource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.isActive
import java.time.ZoneId

/** One request belongs to this composition, query and scroll position. A later choice always wins. */
internal class PhotoYearJump {
    class Read(val source: AlbumYearSelection?, val year: String?, val index: Int, val offset: Int)
    var reading by mutableStateOf<Read?>(null)
        private set
    var picker by mutableStateOf<AlbumYearSelection?>(null)
        private set

    fun begin(grid: LazyGridState, source: AlbumYearSelection? = null, year: String? = null) {
        picker = null
        reading = Read(source, year, grid.firstVisibleItemIndex, grid.firstVisibleItemScrollOffset)
    }

    fun cancel() {
        reading = null
        picker = null
    }

    fun show(wall: AlbumYearSelection) {
        reading = null
        picker = wall
    }
}

internal fun LazyGridState.browsingOrdinal(ranks: Map<String, Int>): Int? {
    for (item in layoutInfo.visibleItemsInfo) {
        if (item.offset.y + item.size.height <= layoutInfo.viewportStartOffset) continue
        val key = item.key as? String ?: continue
        if (key.startsWith("period:")) return key.substringAfterLast(':').toIntOrNull()
        if (item.isPhoto) return ranks[key] ?: key.removePrefix("@").toIntOrNull()
    }
    return null
}

@Composable internal fun PhotoYearJump.Host(
    model: AppModel, state: AppModel.State, zone: ZoneId, grid: LazyGridState,
    currentYear: () -> String?, unsupported: () -> Unit, arrive: (AlbumTimeline, Int, List<FsNode>) -> Unit
) {
    val context = LocalContext.current
    val offline = stringResource(R.string.mobile_year_jump_offline)
    val empty = stringResource(R.string.mobile_empty)
    val failure = stringResource(R.string.mobile_page_failed)
    val latestArrival by rememberUpdatedState(arrive)
    val pending = reading
    if (pending != null) {
        fun unchanged(): Boolean {
            val live = model.state.value
            return reading === pending && live.activeSession == state.activeSession &&
                live.account?.scope == state.account?.scope && !live.needsPassword &&
                live.album?.id == state.album?.id && live.mediaFilter == state.mediaFilter &&
                live.timelineRevision == state.timelineRevision && live.localFileSource == state.localFileSource &&
                live.preview == null && live.refreshing == state.refreshing &&
                ZoneId.systemDefault() == zone && !grid.isScrollInProgress &&
                grid.firstVisibleItemIndex == pending.index && grid.firstVisibleItemScrollOffset == pending.offset
        }
        LaunchedEffect(pending, grid) {
            snapshotFlow { grid.isScrollInProgress }.collect { if (it && reading === pending) cancel() }
        }
        LaunchedEffect(pending) {
            fun message(text: String) {
                if (unchanged()) Toast.makeText(context, text, Toast.LENGTH_LONG).show()
            }
            try {
                val online = state.canUseAlbumTimeline
                val source = pending.source ?: model.openAlbumYears(state, zone.id)
                if (!isActive || !unchanged()) return@LaunchedEffect
                if (source == null) {
                    message(if (online) failure else offline)
                    return@LaunchedEffect
                }
                val year = pending.year
                if (year == null) {
                    if (source.summary.jumpYears.isEmpty()) message(empty) else show(source)
                    return@LaunchedEffect
                }
                val target = source.resolve(year)
                if (!isActive || !unchanged()) return@LaunchedEffect
                if (target == null || !target.publish()) message(if (online) failure else offline)
                else latestArrival(target.timeline, target.position.index, target.members)
            } catch (e: CancellationException) {
                throw e
            } catch (error: Exception) {
                // An older server may not implement the timeline. Never replace its ordinary grid.
                if (isActive && unchanged()) {
                    if (isTimelineMethodMissing(error)) unsupported()
                    message(if (state.canUseAlbumTimeline) failure else offline)
                }
            } finally {
                if (reading === pending) cancel()
            }
        }
    }
    picker?.let { source ->
        val current = remember(source) { currentYear() }
        val years = remember(source) { source.summary.jumpYears.mapNotNull { it.date } }
        PhotoYearPicker(years, current, ::cancel) { year -> begin(grid, source, year) }
    }
}

/** Only a short final year needs extra scroll range. Stop counting as soon as it fills the viewport. */
internal fun yearEndSpace(
    periods: List<PhotoPeriod>, offset: Int, columns: Int, height: Float,
    stride: Float, header: Float, gap: Float
): Float {
    if (offset < 0 || columns <= 0) return 0f
    val first = periods.binarySearchBy(offset) { it.offset }
    if (first < 0) return 0f
    var available = height + gap
    for (i in first until periods.size) {
        available -= header + (1 + (periods[i].count - 1) / columns) * stride
        if (available <= 0f) return 0f
    }
    return available
}
