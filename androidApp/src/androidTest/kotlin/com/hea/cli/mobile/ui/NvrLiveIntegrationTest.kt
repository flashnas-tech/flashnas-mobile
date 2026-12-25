package com.hea.cli.mobile.ui

import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.client.AndroidServerClient
import com.hea.cli.mobile.testhost.R
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Real packaged mini-app -> account bridge -> Server -> shared HLS -> native Media3.
 * Requires an isolated fixture server; never clears app data or creates a production camera.
 */
@RunWith(AndroidJUnit4::class)
class NvrLiveIntegrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private fun web(view: View): WebView? = if(view is WebView) view else if(view is ViewGroup)
        (0 until view.childCount).firstNotNullOfOrNull { web(view.getChildAt(it)) } else null
    private fun js(scenario: ActivityScenario<MainActivity>, source: String): String {
        val result=AtomicReference<String>();val done=CountDownLatch(1)
        scenario.onActivity { activity ->
            val view=web(activity.window.decorView)
            if(view==null) {result.set("null");done.countDown()}
            else view.evaluateJavascript(source) {result.set(it);done.countDown()}
        }
        assertTrue(done.await(5,TimeUnit.SECONDS));return result.get()
    }
    private fun await(scenario: ActivityScenario<MainActivity>, expression: String) {
        val until=System.nanoTime()+TimeUnit.SECONDS.toNanos(40)
        while(System.nanoTime()<until) {if(js(scenario,expression)=="true")return;Thread.sleep(150)}
        fail("Page condition failed: $expression; body="+js(scenario,"document.body.innerText"))
    }
    private fun click(scenario: ActivityScenario<MainActivity>, label: String) {
        await(scenario,"(() => {const b=[...document.querySelectorAll('button')].find(b=>b.textContent.trim()==='$label'||b.getAttribute('aria-label')==='$label');return !!b&&!b.disabled})()")
        assertEquals("true",js(scenario,"(() => {const b=[...document.querySelectorAll('button')].find(b=>b.textContent.trim()==='$label'||b.getAttribute('aria-label')==='$label');if(!b)return false;b.click();return true})()"))
    }
    @Test fun packagedNvrControlsAndNativeLivePlayback() {
        val args=InstrumentationRegistry.getArguments()
        val endpoint=requireNotNull(args.getString("nvrEndpoint"))
        val username=requireNotNull(args.getString("nvrUser"))
        val password=requireNotNull(args.getString("nvrPassword"))
        // Reuse an ongoing soak recording without stopping its workload.
        val observeOnly=args.getString("nvrObserveOnly")=="1"
        val runtime=(instrumentation.targetContext.applicationContext as AndroidClientApplication).client
        val client=AndroidServerClient(runtime)
        val previous=runBlocking {runtime.currentAccount()?.session?.account?.scope}
        try {
            runBlocking {
                assertFalse(client.login(endpoint,username,password))
                if (!observeOnly) com.hea.cli.mobile.miniapp.androidNvrHost(runtime, com.hea.cli.mobile.miniapp.MiniHost { _, _ -> kotlinx.serialization.json.JsonNull }).invoke("rpc", kotlinx.serialization.json.Json.parseToJsonElement("""{"method":"nvr.cameras.record","cameraId":"mini_fixture","recording":false}""").let { it as kotlinx.serialization.json.JsonObject })
            }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                val title=instrumentation.targetContext.getString(R.string.mini_nvr)
                val more=device.wait(Until.findObject(By.text("More")),10000) ?: device.wait(Until.findObject(By.text("更多")),3000)
                requireNotNull(more).click()
                requireNotNull(device.wait(Until.findObject(By.text(title)),10000)).click()
                await(scenario,"document.body.innerText.includes('MiniApp 验收摄像头')")
                if (!observeOnly) click(scenario,"开始录像")
                await(scenario,"document.body.innerText.includes('暂停录像')")
                click(scenario,"播放")
                val until=System.nanoTime()+TimeUnit.SECONDS.toNanos(45)
                var decoded=false
                while(System.nanoTime()<until&&!decoded) {
                    val player=runBlocking {runtime.currentAccount()?.activePlayback()}
                    instrumentation.runOnMainSync {
                        player?.takeUnless { it.state.value.phase == com.hea.cli.mobile.media.PlaybackPhase.CLOSED }?.nativePlayer()?.let { decoded=it.playerError==null && it.videoSize.width>0 && it.currentPosition>0 && (it.videoDecoderCounters?.renderedOutputBufferCount ?: 0)>0 }
                    }
                    if(!decoded)Thread.sleep(200)
                }
                assertTrue("Native player must decode actual HLS frames",decoded)
                device.waitForIdle();Thread.sleep(800)
                device.takeScreenshot(File(instrumentation.targetContext.getExternalFilesDir(null),"nvr-live-native.png"))
                device.pressBack()
                await(scenario,"!!document.querySelector('.camera-screen') && !document.body.innerText.includes('结束实时')")
                if (!observeOnly) {
                    click(scenario,"暂停录像")
                    await(scenario,"document.body.innerText.includes('开始录像')")
                }
                click(scenario,"回放")
                await(scenario,"!!document.querySelector('.replay-collection .recording-play')")
                device.waitForIdle();Thread.sleep(500)
                device.takeScreenshot(File(instrumentation.targetContext.getExternalFilesDir(null),"nvr-recordings.png"))
                assertEquals("true",js(scenario,"(() => {const b=document.querySelector('.recording-play');if(!b)return false;b.click();return true})()"))
                val replayUntil=System.nanoTime()+TimeUnit.SECONDS.toNanos(30)
                var replayed=false
                while(System.nanoTime()<replayUntil&&!replayed) {
                    val player=runBlocking {runtime.currentAccount()?.activePlayback()}
                    instrumentation.runOnMainSync {player?.takeUnless { it.state.value.phase == com.hea.cli.mobile.media.PlaybackPhase.CLOSED }?.nativePlayer()?.let {replayed=it.playerError==null&&(it.videoDecoderCounters?.renderedOutputBufferCount?:0)>0}}
                    if(!replayed)Thread.sleep(150)
                }
                assertTrue("Recorded file must render",replayed)
                device.pressBack()
                assertEquals("true",js(scenario,"document.documentElement.scrollWidth<=window.innerWidth+1"))
            }
        } finally {
            if(previous!=null)runBlocking {client.switchAccount(previous)}
        }
    }
}
