package com.hea.cli.mobile.ui

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.view.descendants
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.fs.*
import com.hea.cli.mobile.testhost.R
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Real Compose grid and two-pointer events, without a NAS, existing session or gallery permissions. */
@RunWith(AndroidJUnit4::class)
class PhotoGridDensityDeviceTest {
    @Test fun denseRowKeepsPhysicalColumnAndWindowOffsets() {
        val row = PhotoRow(30, 30)
        assertEquals(0, row.column(1f, 1080, 3, false))
        assertEquals(29, row.column(1f, 1080, 3, true))
        assertEquals(12, row.column(450f, 1080, 3, false))
        assertEquals(17, row.column(450f, 1080, 3, true))
        val periods = listOf(com.hea.cli.mobile.client.PhotoPeriod("2026", 0, 1300),
            com.hea.cli.mobile.client.PhotoPeriod("2025", 1300, 962))
        assertEquals(7, periods.gridIndex(191, 30))
        assertEquals(7, periods.gridIndex(192, 30))
        assertEquals(44, periods.gridIndex(1299, 30))
        assertEquals(46, periods.gridIndex(1300, 30))
        assertEquals(1302, periods.gridIndex(1300, 1))
        assertEquals(78, periods.gridIndex(2261, 30))
    }

    @OptIn(androidx.compose.ui.InternalComposeUiApi::class)
    @Test fun individualTilesFollowThePinchAndRemainAddressableAcrossYears() {
        val nodes = (0 until 81).map { i ->
            val year = if (i < 60) 2026 else 2025
            FsNode("id$i", null, "Zoom-$i.jpg", AccessPath("photos/$i.jpg"), FsNodeKind.FILE,
                128L, "image/jpeg", takenAt = java.time.Instant.parse("${year}-06-01T12:00:00Z").toEpochMilli().toString())
        }
        val state = AppModel.State(media = nodes, offlineBrowsing = true)
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { host ->
                val model = ViewModelProvider(host)[AppModel::class.java]
                host.setContent {
                    CompositionLocalProvider(LocalDensity provides Density(2f)) {
                        MaterialTheme { Box(Modifier.width(360.dp)) { MediaGrid(state, model, null) } }
                    }
                }
            }
            fun inspect(block: (List<SemanticsNode>) -> Unit) {
                val fence = CountDownLatch(1)
                scenario.onActivity { host ->
                    host.window.decorView.postOnAnimation { host.window.decorView.postOnAnimation { fence.countDown() } }
                }
                assertTrue(fence.await(12, TimeUnit.SECONDS))
                scenario.onActivity { host ->
                    val root = (host.window.decorView as android.view.ViewGroup).descendants.filterIsInstance<RootForTest>().first()
                    root.measureAndLayoutForTest()
                    fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
                    block(flatten(root.semanticsOwner.rootSemanticsNode))
                }
            }
            fun List<SemanticsNode>.photos() = filter { tile ->
                tile.config.getOrNull(SemanticsProperties.ContentDescription)?.any { it.startsWith("Zoom-") } == true
            }
            fun checkColumns(expected: Int) = inspect { tree ->
                val tiles = tree.photos()
                val row = tiles.groupBy { it.positionInRoot.y }.values.maxOf { it.size }
                assertEquals("Photos per row", expected, row)
                assertEquals(720.0 / expected, tiles.first().size.width.toDouble(), 5.0)
            }
            fun pinch(from: Float, to: Float, live: Boolean = false) {
                val start = SystemClock.uptimeMillis()
                fun dispatch(action: Int, radius: Float, count: Int = 2) = scenario.onActivity { host ->
                    val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, count,
                        Array(count) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = MotionEvent.TOOL_TYPE_FINGER } },
                        Array(count) { i -> MotionEvent.PointerCoords().apply {
                            x = 360f + (if (i == 0) -radius else radius); y = 540f; pressure = 1f; size = 1f
                        } }, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
                    try { host.dispatchTouchEvent(event) } finally { event.recycle() }
                }
                val index = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
                dispatch(MotionEvent.ACTION_DOWN, from, 1)
                dispatch(MotionEvent.ACTION_POINTER_DOWN or index, from)
                dispatch(MotionEvent.ACTION_MOVE, (from + to) / 2)
                if (live) inspect { tree ->
                    val tile = tree.photos().first { it.boundsInRoot.top > 205 && it.boundsInRoot.left > 20 }
                    val ratio = tile.boundsInRoot.width / tile.size.width
                    assertTrue("Intermediate tile scale $ratio", ratio in 0.60f..0.90f)
                }
                dispatch(MotionEvent.ACTION_MOVE, to)
                dispatch(MotionEvent.ACTION_POINTER_UP or index, to)
                dispatch(MotionEvent.ACTION_UP, to, 1)
            }
            checkColumns(3)
            pinch(160f, 80f, live = true)
            checkColumns(7)
            pinch(160f, 80f)
            checkColumns(12)
            pinch(160f, 80f)
            // Month is the lower bound. A pinch never opens the year picker.
            checkColumns(12)
            inspect { tree ->
                val names = tree.photos().flatMap { it.config[SemanticsProperties.ContentDescription] }.toSet()
                assertEquals(nodes.map { it.name }.toSet(), names)
                val years = tree.flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }
                assertTrue(years.any { "2025" in it } && years.any { "2026" in it })
                assertTrue(tree.photos().first().config[SemanticsActions.OnClick].action?.invoke() == true)
            }
            // A month tile zooms one step to compact, which still uses the month label.
            checkColumns(7)
            inspect { tree ->
                val label = target.getString(R.string.mobile_grid_month)
                val menu = tree.last { it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == label } == true }
                assertTrue(menu.config[SemanticsActions.OnClick].action?.invoke() == true)
            }
            val label = target.getString(R.string.mobile_grid_photos)
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                requireNotNull(MotionTestHost(scenario).visibleText(label, click = true, popup = true))
            } else {
                val device = androidx.test.uiautomator.UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
                val options = androidx.test.uiautomator.Until.findObjects(androidx.test.uiautomator.By.text(label))
                requireNotNull(device.wait(options, 4000)).maxBy { it.visibleBounds.top }.click()
            }
            SystemClock.sleep(300)
            checkColumns(3)
            pinch(80f, 160f)
            checkColumns(2)
        }
    }
}
