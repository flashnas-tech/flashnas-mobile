package com.hea.cli.mobile.ui

import android.content.Intent
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.hea.cli.mobile.testhost.R
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject
import java.io.File

/** Native scrolling drives actual NAS pages; no direct load-more calls or injected rows. */
@RunWith(AndroidJUnit4::class)
class FilePagingIntegrationTest {
    @Test fun pagingSortingHiddenAndLayoutPreserveExactNames(): Unit = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        lateinit var model: AppModel
        instrumentation.runOnMainSync { model = ViewModelProvider(activity)[AppModel::class.java] }
        suspend fun ready() {
            withTimeout(60000) { while (model.state.value.busy || model.state.value.account == null || model.state.value.filesLoading) delay(100) }
            device.waitForIdle(); instrumentation.uiAutomation.clearCache()
        }
        fun clickText(text: String) {
            device.waitForIdle(); instrumentation.uiAutomation.clearCache()
            requireNotNull(device.wait(Until.findObject(By.text(text)), 20000)).click()
            android.os.SystemClock.sleep(500)
        }
        fun click(id: Int) = clickText(activity.getString(id))
        suspend fun action(id: Int) {
            withTimeout(20000) {
                while (true) {
                    device.waitForIdle(); instrumentation.uiAutomation.clearCache()
                    try {
                        val candidates = device.findObjects(By.desc(activity.getString(id)))
                        if (candidates.isNotEmpty()) {
                            candidates.minBy { it.visibleBounds.top }.click()
                            break
                        }
                    } catch (_: StaleObjectException) { /* Compose replaced nodes during page/layout update. */ }
                    delay(100)
                }
            }
            android.os.SystemClock.sleep(500)
        }
        suspend fun all() {
            withTimeout(180000) {
                while (model.state.value.fileMore) {
                    device.swipe(device.displayWidth/2, device.displayHeight*4/5, device.displayWidth/2, device.displayHeight/4, 8)
                    delay(100); ready()
                }
            }
            ready()
        }
        val expected = (0 until 228).map { "entry-%03d.txt".format(it) }.toSet() + setOf("中文 %23 # file.txt", "旅行记录.txt")
        val report = JSONObject().put("passed", false)
        try {
            ready()
            if (device.hasObject(By.scrollable(true)))
                UiScrollable(UiSelector().scrollable(true)).scrollToBeginning(12)
            device.waitForIdle(); instrumentation.uiAutomation.clearCache()
            // The toolbar also has a Documents filter; choose the folder row below it.
            withTimeout(15000) {
                while (device.findObjects(By.text("Documents")).size < 2) {
                    instrumentation.uiAutomation.clearCache(); delay(100)
                }
            }
            device.findObjects(By.text("Documents")).maxBy { it.visibleBounds.top }.click()
            ready()
            withTimeout(60000) {
                while (!device.hasObject(By.textContains("Native-Paging"))) {
                    requireNotNull(device.findObjects(By.scrollable(true)).maxByOrNull { it.visibleBounds.height() }).fling(Direction.UP)
                    delay(700); instrumentation.uiAutomation.clearCache()
                }
            }
            requireNotNull(device.wait(Until.findObject(By.textContains("Native-Paging")), 20000)).click(); delay(700); ready()
            // Native prefetch may finish another page before the accessibility idle wait.
            assertTrue(model.state.value.filePage >= 1)
            assertTrue(model.state.value.files.size in 100..230)
            all()
            assertEquals(expected, model.state.value.files.map { it.name }.toSet())
            assertEquals(230, model.state.value.files.size)
            val paths = model.state.value.files.map { it.path }.toSet()
            assertEquals(230, paths.size)
            report.put("exactVisibleNames", true).put("visibleCount", paths.size)
            device.takeScreenshot(File(context.getExternalFilesDir(null), "native-file-paging-toolbar.png"))
            action(R.string.mobile_layout); ready()
            assertFalse(device.hasObject(By.text(activity.getString(R.string.mobile_rename))))
            assertEquals(paths, model.state.value.files.map { it.path }.toSet())
            report.put("gridRetainsRows", true)
            click(R.string.mobile_sort); click(R.string.mobile_descending); ready(); all()
            assertEquals(paths, model.state.value.files.map { it.path }.toSet())
            assertTrue(model.state.value.descending)
            val descending = model.state.value.files.map { it.name }
            click(R.string.mobile_sort); click(R.string.mobile_descending); ready(); all()
            assertEquals(descending.reversed(), model.state.value.files.map { it.name })
            report.put("sortGlobalAcrossPages", true)
            action(R.string.mobile_more); click(R.string.mobile_hidden); ready(); all()
            assertEquals(expected + ".acceptance-hidden.txt", model.state.value.files.map { it.name }.toSet())
            assertEquals(231, model.state.value.files.size)
            report.put("hiddenFilteredBeforePaging", true)
            device.takeScreenshot(File(context.getExternalFilesDir(null), "native-file-paging.png"))
            action(R.string.mobile_more); click(R.string.mobile_hidden); ready()
            device.pressBack(); ready()
            assertTrue(model.state.value.directory.endsWith("/Documents"))
            assertTrue(model.state.value.files.any { it.name == "Native-Paging" })
            report.put("backToParent", true).put("passed", true)
        } finally {
            File(context.getExternalFilesDir(null), "native-file-paging.json").writeText(report.toString(2))
            if (!report.getBoolean("passed")) device.takeScreenshot(File(context.getExternalFilesDir(null), "native-file-paging-failed.png"))
            instrumentation.runOnMainSync { activity.finish() }
        }
    }
}
