package com.hea.cli.mobile.ui

import android.os.SystemClock
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.hea.cli.mobile.app.Appearance
import com.hea.cli.mobile.testhost.R
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.URL

/** UX-TIME-08. Use an isolated application and a fresh ios_auth_fixture.py --mixed-photo-wall via adb reverse. */
@RunWith(AndroidJUnit4::class)
class PhotoWallFilterDeviceTest {
    @Test fun mixedYearsKeepFiltersAndVisiblePagesThroughRefresh(): Unit = runBlocking {
        val i = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        val port = requireNotNull(args.getString("fixturePort")).toInt()
        val context = i.targetContext
        require(port in 1024..65535 && context.packageName.contains(".localqa"))
        val device = UiDevice.getInstance(i)
        val out = File(context.getExternalFilesDir(null), "wall-check").apply { mkdirs() }
        fun capture(name: String) {
            if (args.getString("captureWall") == "true") {
                check(device.takeScreenshot(File(out, "$name.png")))
            }
        }
        suspend fun stats() = withContext(Dispatchers.IO) {
            JSONObject(URL("http://127.0.0.1:$port/stats").readText())
        }
        val baseline = stats()
        require(baseline.getString("deviceId").startsWith("ios-auth-"))
        val summaries = baseline.getInt("timelines")
        fun label(id: Int) = context.getString(id)
        ActivityScenario.launch(MainActivity::class.java).use { lifecycle ->
            val host = MotionTestHost(lifecycle)
            lateinit var model: AppModel
            host.onActivity { model = ViewModelProvider(it)[AppModel::class.java] }
            suspend fun await(predicate: (AppModel.State) -> Boolean) {
                withTimeout(25_000) { while (!predicate(model.state.value)) delay(30) }
            }
            fun press(id: Int, popup: Boolean = false) {
                checkNotNull(host.visibleText(label(id), click = true, timeout = 6000, popup = popup)) { "Missing: ${label(id)}" }
            }
            fun count(n: Int, timeout: Long = 10000) =
                host.visibleText(context.getString(R.string.mobile_items_count, n), timeout = timeout, stateOnly = true)
            suspend fun choose(from: Int, to: Int, index: Int) {
                press(from)
                press(to, popup = true)
                await { it.mediaFilter == index }
                delay(220)
            }
            try {
                await { it.legalReady && !it.busy && !model.restoringAccount }
                if (model.state.value.account == null) {
                    if (!model.state.value.consentAccepted) host.onActivity { model.acceptConsent {} }
                    await { it.consentAccepted && !it.busy }
                    host.onActivity { model.prepareConnection("127.0.0.1", port.toString(), false, null) }
                    await { it.connectionSetup != null && !it.busy }
                    host.onActivity { model.connectAddress("127.0.0.1", port.toString(), false, null,
                        "fixture-user", "fixture-password", null, null) }
                }
                await { it.account != null && !it.busy && !it.mediaLoading && it.media.isNotEmpty() }
                assertEquals(baseline.getString("deviceId"), model.state.value.account!!.scope.server.deviceId)
                host.onActivity { model.appearance(Appearance.DARK) }
                await { !it.busy && it.appearance == Appearance.DARK }
                delay(450)
                press(R.string.mobile_albums)
                assertNotNull(host.visibleText(label(R.string.mobile_grid_all_media)))
                // Folded, expanded and landscape must all start with a single density menu.
                for (other in listOf(R.string.mobile_jump_to_year, R.string.mobile_grid_month, R.string.mobile_grid_day)) {
                    assertNull(host.visibleText(label(other), timeout = 300))
                }
                suspend fun openYears(snapshot: Int) {
                    press(R.string.mobile_grid_photos)
                    assertNotNull(host.visibleText(label(R.string.mobile_jump_to_year), popup = true))
                    assertEquals("Opening the menu must not query the timeline", snapshot, stats().getInt("timelines"))
                    press(R.string.mobile_jump_to_year, popup = true)
                    val recent = requireNotNull(host.visibleText("2026", popup = true, timeout = 6000))
                    val older = requireNotNull(host.visibleText("2025", popup = true))
                    assertTrue("Newest year first", recent.top < older.top)
                    assertEquals(snapshot + 1, stats().getInt("timelines"))
                }
                val windows = stats().getJSONArray("windows").length()
                openYears(summaries)
                press(R.string.mobile_cancel, popup = true)
                assertNotNull(host.visibleText(label(R.string.mobile_grid_photos)))
                assertEquals(windows, stats().getJSONArray("windows").length())
                openYears(summaries + 1)
                assertNotNull(host.visibleText("2025", click = true, popup = true))
                assertNotNull(count(935))
                assertEquals(1330 / 192, stats().getJSONArray("windows").getInt(windows))
                openYears(summaries + 2)
                assertNotNull(host.visibleText("2026", click = true, popup = true))
                assertNotNull(count(1330))
                press(R.string.mobile_grid_photos)
                press(R.string.mobile_grid_month, popup = true)
                assertNotNull(host.visibleText(label(R.string.mobile_grid_month)))
                assertNotNull(count(1330))
                assertNull(host.visibleText(context.getString(R.string.mobile_items_count, 1330), timeout = 0))
                delay(6000)
                capture("01-all")
                val before = stats()
                assertEquals(summaries + 3, before.getInt("timelines"))
                repeat(3) { cycle ->
                    press(R.string.mobile_more)
                    delay(450)
                    press(R.string.mobile_albums)
                    assertNotNull("Month missing on return", count(1330, 1400))
                    capture("02-return-$cycle")
                }
                assertEquals(before.getInt("timelines"), stats().getInt("timelines"))
                assertEquals(before.getJSONArray("windows").length(), stats().getJSONArray("windows").length())
                device.swipe(500, 1650, 500, 690, 42)
                delay(1700)
                capture("03-scroll")
                device.swipe(500, 690, 500, 1650, 30)
                delay(1100)
                val priorReads = stats().getInt("pageReads")
                choose(R.string.mobile_grid_all_media, R.string.mobile_photos, 1)
                capture("04-loading")
                assertNotNull(count(1200))
                delay(2200)
                capture("05-photos")
                choose(R.string.mobile_photos, R.string.mobile_video, 2)
                assertNotNull(count(130))
                // In month density a short viewport may not reach the second section.
                val secondVisible = count(83, 500) != null
                if (!secondVisible) {
                    press(R.string.mobile_grid_month)
                    press(R.string.mobile_jump_to_year, popup = true)
                    assertNotNull(host.visibleText("2025", click = true, popup = true, timeout = 6000))
                    assertNotNull(count(83))
                }
                delay(500)
                capture("06-video")
                choose(R.string.mobile_video, R.string.mobile_favorites, 3)
                assertNotNull(host.visibleText(label(R.string.mobile_media_favorites_empty)))
                capture("07-empty")
                choose(R.string.mobile_favorites, R.string.mobile_motion_photo, 4)
                assertNotNull(count(1))
                capture("08-motion")
                val visited = stats()
                assertEquals(summaries + 7 + (if (secondVisible) 0 else 1), visited.getInt("timelines"))
                choose(R.string.mobile_motion_photo, R.string.mobile_video, 2)
                assertNotNull(count(130, 1200))
                choose(R.string.mobile_video, R.string.mobile_video, 2)
                press(R.string.mobile_all)
                assertNotNull(count(130, 1200))
                if (secondVisible) assertNotNull(count(83, 1200))
                assertEquals(visited.getInt("timelines"), stats().getInt("timelines"))
                assertEquals(visited.getJSONArray("windows").length(), stats().getJSONArray("windows").length())
                assertEquals(priorReads, stats().getInt("pageReads"))
                val revision = model.state.value.timelineRevision
                host.onActivity { model.refreshContent(files = false) }
                await { it.refreshing }
                val start = SystemClock.elapsedRealtime()
                var samples = 0
                while (model.state.value.refreshing && SystemClock.elapsedRealtime() - start < 8000) {
                    assertNotNull("Missing 2026 during refresh", count(130, 0))
                    if (secondVisible) assertNotNull("Missing 2025 during refresh", count(83, 0))
                    if (++samples == 6) capture("09-refresh")
                    delay(70)
                }
                await { !it.busy && !it.refreshing }
                assertTrue(samples > 5)
                assertFalse(model.state.value.refreshFailed)
                assertEquals(revision + 1, model.state.value.timelineRevision)
                assertNotNull(count(130))
                if (secondVisible) assertNotNull(count(83))
                capture("10-refreshed")
                val last = stats()
                assertEquals(visited.getInt("timelines") + 1, last.getInt("timelines"))
                assertEquals(priorReads, last.getInt("pageReads"))
                File(out, "counts.json").writeText(JSONObject().put("refreshSamples", samples)
                    .put("filters", last.getJSONArray("filters")).put("windows", last.getJSONArray("windowReads"))
                    .put("thumbnails", last.getInt("thumbnails")).put("pageReads", priorReads).toString())
            } catch (e: Throwable) {
                capture("failure")
                throw e
            }
        }
    }
}
