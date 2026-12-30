package com.hea.cli.mobile.sdk.miniapp

import android.content.Intent
import android.graphics.Bitmap
import android.os.ParcelFileDescriptor
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.common.logging.*
import com.hea.cli.mobile.miniapp.*
import com.hea.cli.mobile.network.AndroidNetworkMonitor
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** CONN-04/05/06: packaged production page and real WebView/bridge; controlled NAS replies.
 * No user account, provider credentials or production application data are used. */
@RunWith(AndroidJUnit4::class)
class RemoteAccessPublishedPageTest {
    @Test fun explicitPreparationStableRefreshAndIndependentChannels() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.context
        val packages = AndroidMiniPackages(context, AndroidNetworkMonitor(context, Logger("fixture", LogSink {})))
        val app = requireNotNull(packages.bundled("access")) { "Supply current packages with -PminiTestAssets" }
        packages.stage(app.release.ui, MiniPackageSource.BUNDLED)
        packages.stage(app.release.app, MiniPackageSource.BUNDLED)
        val installed = AtomicBoolean(false)
        val reachable = AtomicBoolean(true)
        val channels = java.util.concurrent.ConcurrentHashMap<String, Boolean>().apply { put("cloudflare", true) }
        val calls = CopyOnWriteArrayList<String>()
        val console = CopyOnWriteArrayList<String>()
        val providers = listOf("zeronews", "tailcat", "cloudflare", "ngrok", "custom")
        fun state() = buildJsonObject {
            put("reachable", reachable.get()); put("canManage", reachable.get()); put("uncertain", false)
            put("operationFailed", false); put("selected", JsonNull); put("pending", JsonNull)
            put("channels", buildJsonObject { channels.forEach { (id, enabled) -> put(id, buildJsonObject {
                put("enabled", enabled); put("autoStart", true); put("connectionFailure", JsonNull)
                put("active", if (enabled) buildJsonObject { put("provider", id); put("url", if (id == "tailcat") JsonNull else JsonPrimitive("https://fixture.invalid/")) } else JsonNull)
            }) } })
            put("providers", buildJsonArray { providers.forEach { id -> add(buildJsonObject {
                put("provider", id); put("available", true); put("installed", installed.get() || id == "custom")
                put("configured", channels.containsKey(id)); put("componentId", if (id == "custom") JsonNull else JsonPrimitive(id))
                put("canPrepare", reachable.get() && !installed.get() && id != "custom")
                put("canConfigure", reachable.get() && (installed.get() || id == "custom"))
                put("canDisable", reachable.get() && channels[id] == true)
            }) } })
        }
        val activity = instrumentation.startActivitySync(Intent(context, MiniProbeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        var view: MiniWebView? = null
        fun js(source: String): String {
            val done = CountDownLatch(1); val result = AtomicReference<String>()
            instrumentation.runOnMainSync { requireNotNull(view).evaluateJavascript(source) { result.set(it); done.countDown() } }
            assertTrue("JavaScript callback", done.await(5, TimeUnit.SECONDS)); return result.get()
        }
        fun until(expression: String) {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12)
            while (js("Boolean($expression)") != "true") {
                assertTrue("Timed out: $expression; calls=$calls; console=$console; body=" + js("document.body?.innerText"), System.nanoTime() < deadline)
                Thread.sleep(60)
            }
        }
        fun click(selector: String) { js("document.querySelector(${JsonPrimitive(selector)}).click()") }
        fun touch(selector: String) {
            val expression = "document.querySelector(${JsonPrimitive(selector)}).getBoundingClientRect()"
            val x = js("(()=>{const r=$expression;return r.x+r.width/2})()").toFloat()
            val y = js("(()=>{const r=$expression;return r.y+r.height/2})()").toFloat()
            val scale = js("window.devicePixelRatio").toFloat()
            val origin = IntArray(2)
            instrumentation.runOnMainSync { requireNotNull(view).getLocationOnScreen(origin) }
            val now = android.os.SystemClock.uptimeMillis()
            for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
                val event = android.view.MotionEvent.obtain(now, android.os.SystemClock.uptimeMillis(), action,
                    origin[0] + x * scale, origin[1] + y * scale, 0)
                event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                assertTrue("Touch delivered", instrumentation.uiAutomation.injectInputEvent(event, true))
                event.recycle()
            }
        }
        fun screenshot(name: String) {
            // Let the native tap highlight and WebView compositor settle before visual review.
            Thread.sleep(400)
            instrumentation.uiAutomation.waitForIdle(100, 3_000)
            assertEquals("Screenshot must show the test page, not a system overlay", context.packageName,
                instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString())
            val bitmap = instrumentation.uiAutomation.takeScreenshot()
            val output = File(context.getExternalFilesDir(null), name)
            output.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            // The Gradle runner uninstalls the isolated test APK. Keep only these
            // task-owned screenshots long enough for the host's local-Qwen review.
            ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(
                "cp ${output.absolutePath} /data/local/tmp/connectivity-20261202-$name")).use { it.readBytes() }
            bitmap.recycle()
        }
        try {
            instrumentation.runOnMainSync {
                val bridge = MiniBridge("access", "fixture", { "fixture" }, MiniHost { _, params ->
                    val method = params["method"]?.jsonPrimitive?.content.orEmpty(); calls += method
                    when (method) {
                        "access.get" -> buildJsonObject { put("name", "nas-fixture"); put("enabled", true); put("revision", 1); put("uncertain", false) }
                        "remote.view" -> state()
                        "remote.preparation", "remote.prepare" -> {
                            if (method == "remote.prepare") installed.set(true)
                            buildJsonObject { put("phase", if (installed.get()) "ready" else "idle"); put("canCancel", false) }
                        }
                        "remote.configure", "remote.disable" -> {
                            val provider = params.getValue("provider").jsonPrimitive.content
                            channels[provider] = method == "remote.configure"; state()
                        }
                        else -> error("Unexpected method: $method")
                    }
                }, locale = { "zh" })
                view = MiniWebView(activity, app, packages, bridge).also { web ->
                    web.webChromeClient = object : WebChromeClient() {
                        override fun onConsoleMessage(message: ConsoleMessage): Boolean { console += message.message(); return true }
                    }
                    activity.setContentView(web)
                }
            }
            until("document.querySelector('[data-testid=remote-access] button')?.disabled === false")
            screenshot("remote-entry.png")
            touch("[data-testid=remote-access] button")
            until("document.querySelectorAll('.remote-option').length === 4")
            assertEquals("3", js("document.querySelectorAll('.remote-official').length"))
            assertEquals("false", js("!!document.querySelector('[data-provider=cloudflare]') || /cloudflare/i.test(document.body.innerText)"))
            screenshot("remote-overview.png")
            touch("[data-provider=zeronews] button")
            until("document.querySelector('#remote-token') && document.querySelector('[data-testid=remote-download]')")
            js("window.savedInput=document.querySelector('#remote-token');savedInput.value='fixture-token';savedInput.dispatchEvent(new Event('input',{bubbles:true}));window.savedY=savedInput.getBoundingClientRect().y")
            repeat(20) {
                val previous = calls.count { it == "remote.preparation" }
                click("[data-testid=remote-refresh]")
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                while(calls.count { it == "remote.preparation" } <= previous) { assertTrue(System.nanoTime() < deadline); Thread.sleep(30) }
                Thread.sleep(30)
                assertEquals("true", js("savedInput===document.querySelector('#remote-token') && savedInput.value==='fixture-token' && Math.abs(savedInput.getBoundingClientRect().y-savedY)<1"))
            }
            assertFalse(calls.contains("remote.prepare")); assertFalse(calls.contains("remote.configure"))
            reachable.set(false); click("[data-testid=remote-refresh]")
            until("document.querySelector('#remote-token').disabled")
            assertEquals("true", js("savedInput===document.querySelector('#remote-token') && savedInput.value==='fixture-token' && Math.abs(savedInput.getBoundingClientRect().y-savedY)<1"))
            reachable.set(true); click("[data-testid=remote-refresh]")
            until("!document.querySelector('#remote-token').disabled")
            screenshot("remote-preparation.png")
            click("[data-testid=remote-download]")
            until("!document.querySelector('[data-testid=remote-enable]').disabled")
            assertEquals(1, calls.count { it == "remote.prepare" }); assertFalse(calls.contains("remote.configure"))
            click("[data-testid=remote-enable]"); until("document.querySelector('.remote-saved')")
            run {
                click(".remote-back"); click("[data-provider=tailcat] button"); click("[data-testid=remote-enable]")
                until("document.querySelector('[data-testid=remote-stop]')")
            }
            assertEquals(3, channels.values.count { it })
            click("[data-testid=remote-stop]"); click(".remote-content > button.danger")
            until("document.querySelector('[data-testid=remote-enable]')")
            assertEquals(false, channels["tailcat"]); assertEquals(true, channels["cloudflare"]); assertEquals(true, channels["zeronews"])
            assertEquals("false", js("document.querySelector('.remote-content').scrollWidth>document.querySelector('.remote-content').clientWidth+1"))
            File(context.getExternalFilesDir(null), "remote-webview-evidence.txt").writeText("calls=$calls\nconsole=$console\nchannels=$channels\nbody=" + js("document.body.innerText"))
            assertTrue(console.toString(), console.isEmpty())
        } finally {
            instrumentation.runOnMainSync { view?.release(); activity.finish() }
            packages.close()
        }
    }
}
