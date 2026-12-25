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

/** Real system locale/font/theme; screenshots are reviewed separately from reachability assertions. */
@RunWith(AndroidJUnit4::class)
class LocaleLayoutIntegrationTest {
    @Test fun corePagesRemainReachable(): Unit = runBlocking {
        val language = requireNotNull(InstrumentationRegistry.getArguments().getString("acceptanceLanguage"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        lateinit var model: AppModel
        instrumentation.runOnMainSync { model = ViewModelProvider(activity)[AppModel::class.java] }
        val report = JSONObject().put("passed", false)
        val dir = File(context.getExternalFilesDir(null), "layout-$language").apply { mkdirs() }
        fun text(id: Int) = activity.getString(id)
        suspend fun ready() {
            withTimeout(60000) { while (model.state.value.account == null || model.state.value.busy) delay(100) }
            device.waitForIdle(); instrumentation.uiAutomation.clearCache()
        }
        fun click(id: Int) {
            instrumentation.uiAutomation.clearCache()
            val label = text(id)
            var node = device.findObjects(By.text(label)).lastOrNull()
            repeat(5) {
                if (node == null) {
                    device.swipe(device.displayWidth / 2, device.displayHeight * 4 / 5, device.displayWidth / 2, device.displayHeight / 3, 20)
                    device.waitForIdle(); instrumentation.uiAutomation.clearCache()
                    node = device.findObjects(By.text(label)).lastOrNull()
                }
            }
            assertNotNull("Reachable: $label", node)
            val bounds = requireNotNull(node).visibleBounds
            assertTrue(label, bounds.width() > 0 && bounds.height() > 0 && bounds.bottom <= device.displayHeight)
            node!!.click()
            android.os.SystemClock.sleep(600) // Compose navigation and sheet transition must settle before reading state.
        }
        fun visible(id: Int) { assertTrue(text(id), device.wait(Until.hasObject(By.text(text(id))), 15000)) }
        fun capture(name: String) { device.waitForIdle(); device.takeScreenshot(File(dir, "$name.png")); device.dumpWindowHierarchy(File(dir, "$name.xml")) }
        try {
            ready()
            assertEquals(language, activity.resources.configuration.locales[0].language)
            assertEquals(2f, activity.resources.configuration.fontScale, .01f)
            for ((id, name) in listOf(R.string.mobile_files to "files", R.string.mobile_albums to "photos", R.string.mobile_more to "more", R.string.mobile_mine to "me")) {
                click(id); ready(); capture(name)
            }
            click(R.string.mobile_album_backup); ready(); capture("backup")
            assertNotNull(device.findObject(By.text(text(R.string.mobile_backup_now))))
            click(R.string.mobile_photo_sources); ready()
            assertTrue(device.wait(Until.hasObject(By.text("Camera-Test")), 15000)); capture("backup-sources")
            device.pressBack(); device.pressBack(); ready()
            click(R.string.mobile_settings); ready(); visible(R.string.mobile_photo_permission); capture("settings")
            click(R.string.mobile_display_mode); visible(R.string.mobile_dark); visible(R.string.mobile_light); capture("appearance")
            device.pressBack(); device.pressBack(); ready()
            click(R.string.mobile_offline_storage); ready(); visible(R.string.mobile_cache_thumbnails); capture("storage")
            report.put("language", language).put("fontScale", activity.resources.configuration.fontScale)
                .put("nightMode", activity.resources.configuration.uiMode and 0x30).put("passed", true)
        } finally {
            File(dir, "report.json").writeText(report.toString(2))
            instrumentation.runOnMainSync { activity.finish() }
        }
    }
}
