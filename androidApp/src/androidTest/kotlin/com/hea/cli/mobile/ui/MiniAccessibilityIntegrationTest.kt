package com.hea.cli.mobile.ui

import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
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
import org.json.JSONArray
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class MiniAccessibilityIntegrationTest {
    @Test fun packagedPagesRespectActualSystemTextScale(): Unit = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        lateinit var model: AppModel
        instrumentation.runOnMainSync { model = ViewModelProvider(activity)[AppModel::class.java] }
        fun web(view: View): WebView? = if (view is WebView) view else if (view is ViewGroup)
            (0 until view.childCount).firstNotNullOfOrNull { web(view.getChildAt(it)) } else null
        fun js(source: String): String {
            val result = AtomicReference<String>(); val done = CountDownLatch(1)
            instrumentation.runOnMainSync {
                val current = web(activity.window.decorView)
                if (current == null) { result.set("null"); done.countDown() }
                else current.evaluateJavascript(source) { result.set(it); done.countDown() }
            }
            assertTrue(done.await(5, TimeUnit.SECONDS)); return result.get()
        }
        fun click(id: Int) {
            device.waitForIdle(); instrumentation.uiAutomation.clearCache()
            requireNotNull(device.wait(Until.findObject(By.text(activity.getString(id))), 20000)).click()
            android.os.SystemClock.sleep(500)
        }
        val report = JSONObject().put("passed", false)
        val args = InstrumentationRegistry.getArguments()
        val expectedDark = args.getString("acceptanceMiniDark") == "1"
        val appearance = args.getString("acceptanceMiniAppearance")?.let { com.hea.cli.mobile.app.Appearance.valueOf(it) }
        val rows = JSONArray()
        val dir = File(context.getExternalFilesDir(null), "mini-accessibility").apply { mkdirs() }
        try {
            withTimeout(60000) { while (model.state.value.busy || model.state.value.account == null) delay(100) }
            assertEquals(2f, activity.resources.configuration.fontScale, .01f)
            if (appearance != null) {
                instrumentation.runOnMainSync { model.appearance(appearance) }
                withTimeout(15000) { while (model.state.value.busy || model.state.value.appearance != appearance) delay(100) }
                delay(500)
            }
            click(R.string.mobile_more)
            for ((id, name) in listOf(R.string.mini_access to "access", R.string.mini_download to "download", R.string.mini_nvr to "nvr", R.string.mini_management to "management")) {
                click(id)
                withTimeout(45000) { while (js("!!document.querySelector('main') && document.querySelector('main').innerText.trim().length > 0") != "true") delay(200) }
                delay(1500)
                val row = JSONObject().put("page", name)
                instrumentation.runOnMainSync { row.put("textZoom", requireNotNull(web(activity.window.decorView)).settings.textZoom) }
                row.put("noHorizontalOverflow", js("document.documentElement.scrollWidth <= innerWidth + 1") == "true")
                row.put("darkMedia", js("matchMedia('(prefers-color-scheme: dark)').matches"))
                row.put("bodyFont", js("getComputedStyle(document.body).fontSize"))
                rows.put(row)
                device.takeScreenshot(File(dir, "$name.png"))
                File(dir, "$name-body.json").writeText(js("document.body.innerText"))
                device.pressBack()
                assertTrue(device.wait(Until.hasObject(By.text(activity.getString(R.string.mobile_more))), 15000))
            }
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                assertEquals(row.getString("page"), 200, row.getInt("textZoom"))
                assertTrue(row.getString("page"), row.getBoolean("noHorizontalOverflow"))
                assertEquals(row.getString("page"), expectedDark.toString(), row.getString("darkMedia"))
            }
            report.put("passed", true)
        } finally {
            report.put("pages", rows)
            File(dir, "report.json").writeText(report.toString(2))
            if (appearance != null) {
                instrumentation.runOnMainSync { model.appearance(com.hea.cli.mobile.app.Appearance.SYSTEM) }
                withTimeout(15000) { while (model.state.value.busy) delay(100) }
            }
            instrumentation.runOnMainSync { activity.finish() }
        }
    }
}
