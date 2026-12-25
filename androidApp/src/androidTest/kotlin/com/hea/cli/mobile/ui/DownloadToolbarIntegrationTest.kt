package com.hea.cli.mobile.ui

import android.content.res.Configuration
import android.os.LocaleList
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.hea.cli.mobile.miniapp.*
import com.hea.cli.mobile.sdk.miniapp.MiniWebView
import com.hea.cli.mobile.testhost.R
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Real signed mini-app and Android WebView; fixture provider never creates a remote download. */
@RunWith(AndroidJUnit4::class)
class DownloadToolbarIntegrationTest {
    @Test fun compactToolbarAcrossStatesAndLocales(): Unit = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        val rows = JSONArray()
        val report = JSONObject().put("passed", false).put("provider", "fixture")
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var model: AppModel
            scenario.onActivity { model = ViewModelProvider(it)[AppModel::class.java] }
            val installed = com.hea.cli.mobile.miniapp.MiniAppLoader(model.miniPackages).open("download")
            val manifest = instrumentation.targetContext.assets.open("mini-apps/download/latest.json").bufferedReader().use { it.readText() }
            assertEquals(JSONObject(JSONObject(manifest).getString("payload")).getJSONObject("app").getString("version"), installed.release.app.version)
            report.put("version", installed.release.app.version)
            try {
                val screenshotsOnly = InstrumentationRegistry.getArguments().getString("screenshotsOnly") == "true"
                for (tag in if (screenshotsOnly) listOf("zh-CN") else listOf("zh-CN", "en-US", "de-DE")) {
                    for (width in if (screenshotsOnly) listOf(320) else listOf(320, 700)) for (state in if (screenshotsOnly) listOf("empty", "error") else listOf("empty", "error", "loading", "active", "completed")) {
                        val queries = AtomicInteger()
                        val writes = AtomicInteger()
                        val held = CompletableDeferred<Unit>()
                        val host = MiniHost { operation, params ->
                            when (operation) {
                                "fs.list" -> buildJsonObject { put("spaces", JsonArray(emptyList())) }
                                "rpc" -> {
                                    val method = params["method"]!!.jsonPrimitive.content
                                    if (method != "remoteDownloader.query") { writes.incrementAndGet(); error("unexpected_mutation") }
                                    queries.incrementAndGet()
                                    if (state == "loading") held.await()
                                    if (state == "error") error("service_unavailable")
                                    val status = if (state == "active") "running" else "completed"
                                    val filters = params["statuses"]!!.jsonArray.map { it.jsonPrimitive.content }
                                    val present = state in listOf("active", "completed") && (filters.isEmpty() || status in filters)
                                    buildJsonObject {
                                        put("total", if (present) 1 else 0)
                                        put("items", buildJsonArray { if (present) add(buildJsonObject {
                                            put("taskId", "fixture"); put("fileName", "example.zip"); put("status", status)
                                            put("destination", buildJsonObject { put("spaceId", "sp_fixture"); put("path", "Downloads") })
                                            put("downloadedBytes", 512); put("totalBytes", 1024); put("speedBytesPerSecond", 100)
                                            put("createdAt", 1); put("finishedAt", JsonNull); put("errorCode", JsonNull); put("registered", true)
                                        }) })
                                    }
                                }
                                else -> error("unexpected_operation")
                            }
                        }
                        lateinit var view: MiniWebView
                        var locale = ""
                        scenario.onActivity { activity ->
                            val config = Configuration(activity.resources.configuration).apply { setLocales(LocaleList(Locale.forLanguageTag(tag))) }
                            val context = activity.createConfigurationContext(config)
                            locale = context.getString(R.string.mini_locale)
                            view = MiniWebView(context, installed, model.miniPackages, MiniBridge("download", "fixture", { "fixture" }, host, locale = { locale }))
                            view.settings.textZoom = 130
                            val holder = FrameLayout(activity)
                            holder.addView(view, FrameLayout.LayoutParams((width * context.resources.displayMetrics.density).toInt(), ViewGroup.LayoutParams.MATCH_PARENT))
                            activity.setContentView(holder)
                        }
                        fun js(source: String): String {
                            val result = AtomicReference<String>(); val done = CountDownLatch(1)
                            scenario.onActivity { view.evaluateJavascript(source) { result.set(it); done.countDown() } }
                            assertTrue(done.await(5, TimeUnit.SECONDS)); return result.get()
                        }
                        fun await(expression: String) {
                            val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
                            while (System.nanoTime() < end) { if (js(expression) == "true") return; Thread.sleep(60) }
                            fail("$tag/$width/$state: $expression")
                        }
                        try {
                            await("!!document.querySelector('.download-toolbar')")
                            if (state != "loading") await(when (state) {
                                "error" -> "!!document.querySelector('main>.error')"
                                "empty" -> "!!document.querySelector('main>.empty')"
                                else -> "!!document.querySelector('main>.task')"
                            })
                            assertEquals(JSONObject.quote(locale), js("document.documentElement.lang"))
                            assertEquals("true", js("document.documentElement.scrollWidth<=innerWidth+1"))
                            if (locale != "zh") assertEquals("false", js("/[\\u3400-\\u9fff]/u.test(document.body.textContent)"))
                            assertEquals("1", js("document.querySelectorAll('.download-toolbar>.icon-button').length"))
                            assertEquals("0", js("document.querySelectorAll('main>.page-heading,main>.empty button,main>.bulk>.icon-button').length"))
                            assertEquals(if (state == "active") "1" else "0", js("document.querySelectorAll('main>.bulk').length"))
                            assertEquals("true", js("(()=>{const b=document.querySelector('.download-toolbar>.icon-button'),r=b.getBoundingClientRect(),t=document.querySelector('.download-toolbar>.tabs').getBoundingClientRect();return r.width>=48&&r.height>=48&&Math.abs((r.top+r.bottom)-(t.top+t.bottom))<2&&r.left>=t.right&&!!b.getAttribute('aria-label')&&b.textContent.trim()===''})()"))
                            val selected = js("document.querySelector('.tabs button.active').textContent")
                            js("document.querySelector('.download-toolbar>.icon-button').click()")
                            await("!!document.querySelector('.sheet textarea')")
                            js("document.querySelector('.sheet header button').click()")
                            await("!document.querySelector('.sheet')")
                            assertEquals(selected, js("document.querySelector('.tabs button.active').textContent"))
                            if (state != "loading") {
                                for (index in 0..3) {
                                    js("document.querySelectorAll('.tabs button')[$index].click()")
                                    await("document.querySelectorAll('.tabs button')[$index].classList.contains('active')")
                                    assertEquals("1", js("document.querySelectorAll('.download-toolbar>.icon-button').length"))
                                }
                            }
                            if (locale == "zh" && width == 320 && state == "error") {
                                // No polling on an error page: a new query proves actual pull-to-refresh.
                                await("!!document.querySelector('main>.error')")
                                val before = queries.get(); val location = IntArray(2); var density = 1f
                                scenario.onActivity { view.getLocationOnScreen(location); density = it.resources.displayMetrics.density }
                                device.swipe(location[0] + (160 * density).toInt(), location[1] + (210 * density).toInt(),
                                    location[0] + (160 * density).toInt(), location[1] + (360 * density).toInt(), 24)
                                val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                                while (queries.get() <= before && System.nanoTime() < end) Thread.sleep(50)
                                assertTrue("Native swipe must refresh after removing the toolbar refresh button", queries.get() > before)
                            }
                            assertEquals("Opening/cancelling never creates a download", 0, writes.get())
                            if (locale == "zh" && width == 320 && state in listOf("empty", "error")) {
                                val draw = CountDownLatch(1)
                                scenario.onActivity { view.postVisualStateCallback(1, object : WebView.VisualStateCallback() {
                                    override fun onComplete(requestId: Long) { view.postOnAnimation { draw.countDown() } }
                                }) }
                                assertTrue(draw.await(5, TimeUnit.SECONDS)); instrumentation.waitForIdleSync()
                                Thread.sleep(250) // Let SurfaceFlinger present the frame acknowledged by WebView.
                                device.takeScreenshot(File(instrumentation.targetContext.getExternalFilesDir(null), "download-compact-$state.png"))
                            }
                            rows.put(JSONObject().put("language", locale).put("widthCssDp", width).put("textZoom", 130).put("state", state).put("passed", true))
                        } finally { held.complete(Unit); scenario.onActivity { view.release() } }
                    }
                }
                report.put("passed", true)
            } finally { File(instrumentation.targetContext.getExternalFilesDir(null), "download-toolbar.json").writeText(report.put("cases", rows).toString(2)) }
        }
    }
}
