package com.hea.cli.mobile.ui

import android.os.SystemClock
import android.view.MotionEvent
import androidx.compose.runtime.CompositionLocalProvider
import com.hea.cli.mobile.client.WaitScene
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.remember
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.geometry.Rect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.core.view.descendants
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.mobile.client.FeedbackStage
import com.hea.cli.mobile.testhost.R
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Drives the actual label without a network request or access to the user's logs. */
@RunWith(AndroidJUnit4::class)
class FeedbackMotionDeviceTest {
    /** PAGE-02. Compose may generate a release when the system cancels a drag. */
    @OptIn(ExperimentalMaterial3Api::class)
    @Test fun cancelledPullDoesNotRefreshAndNextReleaseKeepsItsLineWhileWaiting() {
        org.junit.Assume.assumeTrue(isFlashNas)
        ActivityScenario.launch(MainActivity::class.java).use { lifecycle ->
            val host = MotionTestHost(lifecycle)
            lateinit var pull: FilePull
            var calls = 0
            var readingShown = false
            val waiting = mutableStateOf(false)
            val reading = mutableStateOf(false)
            host.onActivity { activity ->
                activity.setContent {
                    val state = rememberPullToRefreshState()
                    pull = remember(state) { FilePull(state) }
                    Box(Modifier.fillMaxSize()) {
                        FileRefreshSurface(pull, reading.value, {
                            calls++
                            waiting.value = true
                        }) {
                            LazyColumn(Modifier.fillMaxSize()) {
                                items(40) { Text("file-$it", Modifier.height(48.dp)) }
                            }
                        }
                        pull.Indicator(reading.value, waitingForRead = waiting.value)
                        val active = reading.value
                        SideEffect { readingShown = active }
                    }
                }
            }
            requireNotNull(host.visibleText("file-0"))
            fun awaitState(reason: String, check: () -> Boolean) {
                val deadline = SystemClock.uptimeMillis() + 3000
                do {
                    var matches = false
                    host.onActivity { matches = check() }
                    if (matches) return
                    SystemClock.sleep(16)
                } while (SystemClock.uptimeMillis() < deadline)
                fail(reason)
            }
            fun drag(end: Int) {
                val start = SystemClock.uptimeMillis()
                fun event(action: Int, fraction: Float) {
                    host.onActivity { activity ->
                        val view = activity.window.decorView
                        val touch = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action,
                            view.width * .5f, view.height * fraction, 0)
                        try { view.dispatchTouchEvent(touch) } finally { touch.recycle() }
                    }
                }
                event(MotionEvent.ACTION_DOWN, .15f)
                for (step in 1..10) {
                    SystemClock.sleep(24)
                    event(MotionEvent.ACTION_MOVE, .15f + .07f * step)
                }
                awaitState("Pull never reached the threshold") { pull.touching && pull.state.distanceFraction >= 1f }
                event(end, .85f)
            }
            drag(MotionEvent.ACTION_CANCEL)
            awaitState("Cancelled drag must settle without a read") {
                !pull.touching && !pull.state.isAnimating && pull.state.distanceFraction == 0f
            }
            host.onActivity {
                assertEquals(0, calls)
                assertFalse(pull.handingOff)
            }
            drag(MotionEvent.ACTION_UP)
            awaitState("Real release did not trigger") { calls == 1 }
            // Give the obsolete two-frame timeout a chance to run before marking the read active.
            SystemClock.sleep(250)
            host.onActivity {
                assertTrue(pull.handingOff)
                assertTrue(pull.triggered)
                reading.value = true
                waiting.value = false
            }
            awaitState("Read was skipped") { readingShown }
            host.onActivity { reading.value = false }
            awaitState("Released line did not finish") { !pull.handingOff && !pull.triggered }
            host.onActivity { assertEquals(1, calls) }
        }
    }

    /** BRAND-MOTION-15. Sample only this test's opaque surface, with real Android drawing. */
    @Test fun recoveryArtworkPrecedesSignatureAndKeepsStatusAtBottom() {
        org.junit.Assume.assumeTrue(isFlashNas)
        val scene = mutableStateOf(0)
        val intro = mutableStateOf(true)
        var area = Rect.Zero
        var line = Rect.Zero
        ActivityScenario.launch(MainActivity::class.java).use { lifecycle ->
            val host = MotionTestHost(lifecycle)
            lateinit var window: android.view.Window
            var density = 0f
            host.onActivity { activity ->
                window = activity.window
                density = activity.resources.displayMetrics.density
                activity.setContent {
                    MaterialTheme(colorScheme = lightColorScheme()) {
                        Box(Modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.Center) {
                            Surface(Modifier.size(320.dp, 400.dp).onGloballyPositioned { area = it.boundsInWindow() },
                                color = androidx.compose.ui.graphics.Color.White) {
                                if (scene.value == 0) {
                                    RecoveryWait(intro.value) {
                                        Text("test-status", Modifier.onGloballyPositioned { line = it.boundsInWindow() })
                                    }
                                } else Box {
                                    Text("test-row", Modifier.onGloballyPositioned { line = it.boundsInWindow() })
                                    PageRefreshLine(scene.value == 1)
                                }
                            }
                        }
                    }
                }
            }
            fun art(): Rect? {
                var result: Rect? = null
                host.onActivity {
                    val view = (it.window.decorView as android.view.ViewGroup).descendants
                        .filterIsInstance<FlashMotionView>().singleOrNull { v -> v.isShown && v.height > 0 }
                    if (view != null) {
                        val location = IntArray(2).also(view::getLocationInWindow)
                        result = Rect(location[0].toFloat(), location[1].toFloat(),
                            (location[0] + view.width).toFloat(), (location[1] + view.height).toFloat())
                    }
                }
                return result
            }
            fun waitForArt(): Rect {
                val limit = SystemClock.elapsedRealtime() + 5000
                while (SystemClock.elapsedRealtime() < limit) {
                    art()?.let { return it }
                    SystemClock.sleep(20)
                }
                error("No rendered artwork")
            }
            fun capture(): android.graphics.Bitmap {
                val copy = android.graphics.Bitmap.createBitmap(area.width.toInt(), area.height.toInt(),
                    android.graphics.Bitmap.Config.ARGB_8888)
                val result = java.util.concurrent.CompletableFuture<Int>()
                android.view.PixelCopy.request(window,
                    android.graphics.Rect(area.left.toInt(), area.top.toInt(), area.right.toInt(), area.bottom.toInt()),
                    copy, { result.complete(it) }, android.os.Handler(android.os.Looper.getMainLooper()))
                assertEquals(android.view.PixelCopy.SUCCESS, result.get(3, java.util.concurrent.TimeUnit.SECONDS))
                return copy
            }
            requireNotNull(host.visibleText("test-status"))
            val status = line
            assertEquals(16f, (area.bottom - status.bottom) / density, 1f)
            assertNull("Nothing behind the intro", art())
            host.onActivity { intro.value = false }
            SystemClock.sleep(120)
            val early = capture()
            assertNull("Expected the placeholder before the first frame", art())
            val mark = waitForArt()
            SystemClock.sleep(400)
            val late = capture()
            val start = (mark.bottom - area.top).toInt() + 1
            val end = (status.top - area.top).toInt() - 1
            fun firstInk(image: android.graphics.Bitmap): Int? = (start until end).firstOrNull { y ->
                (1 until image.width - 1).any { x -> android.graphics.Color.red(image.getPixel(x, y)) < 200 }
            }
            try {
                assertNull("Signature visible before artwork", firstInk(early))
                val gap = (requireNotNull(firstInk(late)) + area.top - mark.bottom) / density
                assertTrue("Visible signature gap = $gap dp", gap in 15.5f..30f)
                assertEquals(status, line)
                assertTrue("Art and signature belong together above the status", status.top - mark.bottom > 48 * density)
            } finally {
                early.recycle()
                late.recycle()
            }
            if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
                host.onActivity { scene.value = 1 }
                requireNotNull(host.visibleText("test-row"))
                fun topInk(): Int {
                    val pixels = capture()
                    return (0 until pixels.width).count { pixels.getPixel(it, 0) != android.graphics.Color.WHITE }
                }
                SystemClock.sleep(350)
                host.onActivity { }
                assertTrue("Expect one short segment under the title", topInk() in 1..(area.width * .26f).toInt())
                assertNull(art())
                assertEquals(area.top, line.top, 1f)
                host.onActivity { scene.value = 2 }
                SystemClock.sleep(200)
                host.onActivity { }
                assertEquals(0, topInk())
                assertNull(art())
                assertEquals(area.top, line.top, 1f)
            }
        }
    }

    @Test fun fiveIconTapsHoldReplayAndRefreshFliesUntilCompletion() {
        if (!isFlashNas) return
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val prefs = instrumentation.targetContext.getSharedPreferences("installation", android.content.Context.MODE_PRIVATE)
        val refresh = mutableStateOf(false)
        val replay = mutableStateOf(false)
        var plays = 0
        ActivityScenario.launch(MainActivity::class.java).use { lifecycle ->
            val scenario = MotionTestHost(lifecycle)
            val first = prefs.getBoolean("brandIntroShown", false)
            scenario.onActivity { host ->
                host.setContent {
                    MaterialTheme {
                        Box {
                            CompositionLocalProvider(LocalReplayOpening provides { plays++; replay.value = true }) {
                                AboutIdentity()
                            }
                            if (replay.value) FirstOpenMark(manual = true) { replay.value = false }
                            if (refresh.value) DelayedWaitMark(WaitScene.REFRESH)
                        }
                    }
                }
            }
            SystemClock.sleep(250)
            fun tap() {
                scenario.onActivity { host ->
                    val view = host.window.decorView.findViewById<android.view.View>(android.R.id.content)
                    val now = SystemClock.uptimeMillis()
                    for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                        val event = MotionEvent.obtain(now, now, action, view.width / 2f, 77f * view.resources.displayMetrics.density, 0)
                        view.dispatchTouchEvent(event)
                        event.recycle()
                    }
                }
                SystemClock.sleep(45)
            }
            fun count(): Int {
                var value = 0
                scenario.onActivity { host ->
                    value = (host.window.decorView as android.view.ViewGroup).descendants.filterIsInstance<FlashMotionView>().count { it.isShown }
                }
                return value
            }
            fun waitFor(value: Int) {
                val end = SystemClock.uptimeMillis() + 5000
                while (count() != value && SystemClock.uptimeMillis() < end) SystemClock.sleep(25)
                assertEquals(value, count())
            }
            repeat(4) { tap() }
            assertEquals(0, plays)
            SystemClock.sleep(750)
            repeat(5) { tap() }
            assertEquals(1, plays)
            waitFor(1)
            SystemClock.sleep(3300)
            assertEquals("Manual replay must hold the final frame", 1, count())
            if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
                val replayLabel = instrumentation.targetContext.getString(R.string.mobile_replay)
                requireNotNull(scenario.visibleText(replayLabel, click = true))
                SystemClock.sleep(230)
                assertNull(scenario.visibleText(replayLabel, timeout = 0))
                waitFor(1)
            }
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            waitFor(0)
            assertEquals(first, prefs.getBoolean("brandIntroShown", false))
            if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
                scenario.onActivity { refresh.value = true }
                SystemClock.sleep(150)
                assertEquals(0, count())
                waitFor(1)
                SystemClock.sleep(2800)
                assertEquals(1, count())
                scenario.onActivity { refresh.value = false }
                waitFor(0)
                SystemClock.sleep(720)
                assertEquals(0, count())
            }
        }
    }

    @Test fun upgradeFollowsRealProgressAndDisappearsOnDismissal() {
        if (!isFlashNas || !android.animation.ValueAnimator.areAnimatorsEnabled()) return
        val progress = mutableStateOf<Float?>(0f)
        ActivityScenario.launch(MainActivity::class.java).use { lifecycle ->
            val scenario = MotionTestHost(lifecycle)
            scenario.onActivity { host ->
                host.setContent {
                    MaterialTheme { progress.value?.let { DelayedWaitMark(WaitScene.UPGRADE, it) } }
                }
            }
            fun x(): Int? {
                var coordinate: Int? = null
                scenario.onActivity { host ->
                    val view = (host.window.decorView as android.view.ViewGroup).descendants
                        .filterIsInstance<FlashMotionView>().singleOrNull { it.isShown }
                    if (view != null) coordinate = IntArray(2).also(view::getLocationOnScreen)[0]
                }
                return coordinate
            }
            fun positionAfter(previous: Int?): Int {
                val deadline = SystemClock.uptimeMillis() + 5000
                while (SystemClock.uptimeMillis() < deadline) {
                    x()?.let { if (previous == null || it > previous) return it }
                    SystemClock.sleep(25)
                }
                error("Upgrade illustration did not advance beyond $previous (x=${x()})")
            }
            SystemClock.sleep(150)
            assertNull(x())
            val start = positionAfter(null)
            scenario.onActivity { progress.value = .5f }
            val middle = positionAfter(start)
            scenario.onActivity { progress.value = 1f }
            val end = positionAfter(middle)
            assertEquals((start + end) / 2f, middle.toFloat(), 2f)
            scenario.onActivity { progress.value = null }
            SystemClock.sleep(180)
            assertNull(x())
        }
    }

    @Test fun longFeedbackRemainsVisibleInCompactWindowAndDarkMode() {
        if (!isFlashNas) return
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val stage = mutableStateOf<FeedbackStage?>(null)
        val dark = mutableStateOf(false)
        val long = (1..80).joinToString("\n") { "Report $it / Camera feed and photo library" }
        val label = instrumentation.targetContext.getString(R.string.mobile_submit_feedback)
        ActivityScenario.launch(MainActivity::class.java).use { lifecycle ->
            val scenario = MotionTestHost(lifecycle)
            scenario.onActivity { host ->
                host.setContent {
                    MaterialTheme(colorScheme = if (dark.value) darkColorScheme() else lightColorScheme()) {
                        Surface(Modifier.fillMaxWidth().height(374.dp)) {
                            FeedbackLayout({}, stage.value, true, { stage.value = FeedbackStage.SENDING }) {
                                FeedbackEditor(long, stage.value == null) {}
                                Text("Technical information\n".repeat(18))
                                BrandSupportSection()
                            }
                        }
                    }
                }
            }
            val before = requireNotNull(scenario.visibleText(label, click = true))
            assertTrue(before.height >= 45 * instrumentation.targetContext.resources.displayMetrics.density)
            val sending = instrumentation.targetContext.getString(R.string.mobile_feedback_transmitting)
            val status = requireNotNull(scenario.visibleText(sending))
            assertTrue(status.center.y in before.top..before.bottom)
            if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
                for (night in listOf(false, true)) {
                    scenario.onActivity { dark.value = night }
                    SystemClock.sleep(1150)
                    scenario.onActivity { host ->
                        val plane = (host.window.decorView as android.view.ViewGroup).descendants
                            .filterIsInstance<FlashMotionView>().single { it.isShown }
                        val position = IntArray(2).also(plane::getLocationOnScreen)
                        assertTrue(position[1] + plane.height / 2f in before.top..before.bottom)
                    }
                }
            }
            scenario.onActivity { stage.value = null }
            val after = requireNotNull(scenario.visibleText(label))
            assertEquals(before, after)
        }
    }

    @Test fun planReadWriteAndRetryKeepTheNextRowInPlace() {
        val step = mutableStateOf(0)
        var next = Rect.Zero
        ActivityScenario.launch(MainActivity::class.java).use { lifecycle ->
            val scenario = MotionTestHost(lifecycle)
            scenario.onActivity { host ->
                host.setContent {
                    MaterialTheme {
                        Column(Modifier.width(320.dp)) {
                            NasPlanRow("Studio NAS", step.value > 0, if (step.value > 1) true else null,
                                step.value == 3, step.value == 4, step.value == 5, true, {}, {})
                            Box(Modifier.fillMaxWidth().height(48.dp).onGloballyPositioned { next = it.boundsInWindow() })
                        }
                    }
                }
            }
            fun position(state: Int): Rect {
                scenario.onActivity { step.value = state }
                SystemClock.sleep(250)
                return next
            }
            val before = position(0)
            assertTrue(before.top > 0)
            for (state in 1..5) assertEquals("Layout changed at phase $state", before, position(state))
        }
    }

    @Test fun fastCompletionSlowSubmissionAndDismissal() {
        if (!isFlashNas) return
        val prefs = InstrumentationRegistry.getInstrumentation().targetContext
            .getSharedPreferences("installation", android.content.Context.MODE_PRIVATE)
        val stage = mutableStateOf<FeedbackStage?>(null)
        var size = IntSize.Zero
        ActivityScenario.launch(MainActivity::class.java).use { lifecycle ->
            val scenario = MotionTestHost(lifecycle)
            scenario.onActivity { host ->
                host.setContent {
                    MaterialTheme {
                        Box(Modifier.onSizeChanged { size = it }) { FeedbackSubmitLabel(stage.value) }
                    }
                }
            }
            fun planes(): Int {
                var count = -1
                scenario.onActivity { host ->
                    count = (host.window.decorView as android.view.ViewGroup).descendants
                        .filterIsInstance<FlashMotionView>().count { it.isShown }
                }
                return count
            }
            fun change(next: FeedbackStage?) = scenario.onActivity { stage.value = next }
            fun waitFor(count: Int) {
                val limit = SystemClock.uptimeMillis() + 5000
                while (planes() != count && SystemClock.uptimeMillis() < limit) SystemClock.sleep(30)
                assertEquals(count, planes())
            }
            SystemClock.sleep(250)
            // MainActivity may have displayed its own recovery while starting.
            // Measure only the feedback scene installed above.
            val turn = prefs.getInt("recoveryMotion", 0)
            change(FeedbackStage.COLLECTING)
            SystemClock.sleep(180)
            assertEquals(0, planes())
            change(null)
            SystemClock.sleep(780)
            assertEquals(0, planes())
            change(FeedbackStage.SENDING)
            SystemClock.sleep(200)
            assertEquals(0, planes())
            val before = size
            assertTrue(before.height > 0)
            waitFor(1)
            assertEquals("No layout jump when the plane replaces the spinner", before, size)
            change(FeedbackStage.UPLOADING)
            SystemClock.sleep(120)
            assertEquals(1, planes())
            change(FeedbackStage.WAITING_FOR_NAS)
            SystemClock.sleep(120)
            assertEquals(1, planes())
            change(null)
            waitFor(0)
            assertEquals(turn, prefs.getInt("recoveryMotion", 0))
        }
    }
}
