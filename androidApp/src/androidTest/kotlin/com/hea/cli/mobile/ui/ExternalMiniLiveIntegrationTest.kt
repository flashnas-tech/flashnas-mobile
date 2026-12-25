package com.hea.cli.mobile.ui

import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.testhost.R
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Explicitly authorized real providers. Secrets are read from the app-private fixture only. */
@RunWith(AndroidJUnit4::class)
class ExternalMiniLiveIntegrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private fun web(view: View): WebView? = if(view is WebView) view else if(view is ViewGroup)
        (0 until view.childCount).firstNotNullOfOrNull { web(view.getChildAt(it)) } else null
    private fun js(scenario: ActivityScenario<MainActivity>, source: String): String {
        val value=AtomicReference<String>();val done=CountDownLatch(1)
        scenario.onActivity { a -> val v=web(a.window.decorView)
            if(v==null){value.set("null");done.countDown()} else v.evaluateJavascript(source){value.set(it);done.countDown()} }
        assertTrue("JS callback",done.await(5,TimeUnit.SECONDS));return value.get()
    }
    private fun await(s: ActivityScenario<MainActivity>, expression: String, seconds: Long=45) {
        val end=System.nanoTime()+TimeUnit.SECONDS.toNanos(seconds)
        while(System.nanoTime()<end){if(js(s,expression)=="true")return;Thread.sleep(150)}
        fail("Expected page state was not reached") // Never print forms/credentials.
    }
    private fun click(s: ActivityScenario<MainActivity>, label: String) {
        val q=JSONObject.quote(label)
        val find="[...document.querySelectorAll('button')].find(b=>b.textContent.trim()===$q||b.getAttribute('aria-label')===$q)"
        await(s,"(()=>{const b=$find;return !!b&&!b.disabled})()")
        js(s,"(()=>{($find).click();return true})()")
    }
    private fun openNvr(s: ActivityScenario<MainActivity>) {
        val runtime=(context.applicationContext as AndroidClientApplication).client
        runBlocking { kotlinx.coroutines.withTimeout(30000) {
            while(runtime.currentAccount()==null) kotlinx.coroutines.delay(100)
        } }
        val more=device.wait(Until.findObject(By.text("More")),10000)?:device.wait(Until.findObject(By.text("更多")),5000)
        requireNotNull(more).click()
        requireNotNull(device.wait(Until.findObject(By.text(context.getString(R.string.mini_nvr))),10000)).click()
        await(s,"!!document.querySelector('main .page-heading')")
        val activation=File(context.filesDir,"mini-apps/nvr-active.json").readText()
        assertFalse("Real NVR must not activate preview",JSONObject(JSONObject(activation).getString("payload")).getBoolean("preview"))
    }
    @Test fun catalogAndRecordingRoot() {
        val runtime=(context.applicationContext as AndroidClientApplication).client
        val report=JSONObject().put("passed",false)
        val output=File(context.getExternalFilesDir(null),"nvr-catalog-root.json")
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            try {
                openNvr(s)
                js(s,"document.querySelector('.page-heading button[aria-label]:nth-of-type(2)').click()")
                await(s,"!!document.querySelector('.sheet input[type=search]')")
                val count=js(s,"document.querySelectorAll('.sheet .row-button').length").toInt()
                assertEquals("All 37 providers and 78 catalog models",115,count)
                report.put("catalogEntries",count)
                js(s,"(()=>{const i=document.querySelector('.sheet input');i.value='CMSXJ19E';i.dispatchEvent(new Event('input',{bubbles:true}))})()")
                await(s,"document.querySelectorAll('.sheet .row-button').length===1")
                js(s,"document.querySelector('.sheet .row-button').click()")
                await(s,"!!document.querySelector('.sheet input[type=checkbox]')")
                assertEquals("true",js(s,"document.querySelector('.sheet button[type=submit],.sheet form button.primary').disabled"))
                js(s,"document.querySelector('.sheet header button').click()")
                await(s,"!document.querySelector('.sheet')")
                report.put("aliasSearchAndLimitedConfirmation",true)
                // Exercise the real stored Tuya camera; no fixture import or new account login.
                js(s,"[...document.querySelectorAll('.camera-list button')].find(b=>b.textContent.includes('Tuya')).click()")
                await(s,"document.querySelector('.camera-content h2')?.textContent.includes('Tuya')")
                js(s,"document.querySelector('.camera-content .section-heading button').click()")
                await(s,"!!document.querySelector('.sheet .row-button')")
                js(s,"document.querySelectorAll('.sheet .row-button')[1].click()")
                await(s,"!!document.querySelector('.sheet .section-heading')")
                val bridge=runBlocking {com.hea.cli.mobile.miniapp.androidNvrHost(runtime,com.hea.cli.mobile.miniapp.MiniHost { _,_->kotlinx.serialization.json.JsonNull })}
                val scope=runBlocking { requireNotNull(runtime.currentAccount()).session.account.scope }
                val spaces=runBlocking { bridge.invoke("fs.list",kotlinx.serialization.json.buildJsonObject {}) }.toString()
                val own=JSONObject(spaces).getJSONArray("spaces").let { a -> (0 until a.length()).map {a.getJSONObject(it)}.single {it.getString("spaceId")=="sp_${scope.userId}"} }
                // Browse back to the space list before selecting its root.
                js(s,"document.querySelector('.sheet .section-heading button').click()")
                await(s,"[...document.querySelectorAll('.sheet .row-button')].some(b=>b.textContent.trim()===${JSONObject.quote(own.getString("name"))})")
                js(s,"[...document.querySelectorAll('.sheet .row-button')].find(b=>b.textContent.trim()===${JSONObject.quote(own.getString("name"))}).click()")
                await(s,"!!document.querySelector('.sheet .primary')&&!document.querySelector('.sheet .primary').disabled")
                assertEquals("true",js(s,"(()=>{const b=document.querySelector('.sheet .primary');b.scrollIntoView({block:'center'});const r=b.getBoundingClientRect();return document.elementFromPoint(r.x+r.width/2,r.y+r.height/2)===b})()"))
                js(s,"document.querySelector('.sheet .primary').click()")
                await(s,"!document.querySelector('.sheet')")
                val cameras=runBlocking { bridge.invoke("rpc",kotlinx.serialization.json.buildJsonObject {put("method",kotlinx.serialization.json.JsonPrimitive("nvr.cameras.list"))}) }
                val rows=JSONObject(cameras.toString()).getJSONArray("items")
                val camera=(0 until rows.length()).map {rows.getJSONObject(it)}.single {it.getString("cameraId")=="acceptance_real_tuya"}
                assertEquals("sp_${scope.userId}",camera.getJSONObject("destination").getString("spaceId"))
                assertEquals("",camera.getJSONObject("destination").getString("path"))
                report.put("rootSelectedAndPersisted",true)
                assertEquals("true",js(s,"document.documentElement.scrollWidth<=innerWidth+1"))
                report.put("passed",true)
            } finally {output.writeText(report.toString(2))}
        }
    }
    @Test fun remoteDownloadUsesRealTasks() {
        val origin=requireNotNull(InstrumentationRegistry.getArguments().getString("acceptanceDownloadOrigin"))
        require(origin.startsWith("http://127.0.0.1:"))
        val runtime=(context.applicationContext as AndroidClientApplication).client
        val filename="mini-download-${System.currentTimeMillis()}.bin"
        val report=JSONObject().put("passed",false)
        val output=File(context.getExternalFilesDir(null),"mini-real-download.json")
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            try {
                runBlocking {kotlinx.coroutines.withTimeout(30000){while(runtime.currentAccount()==null)kotlinx.coroutines.delay(100)}}
                val wire=runBlocking {com.hea.cli.mobile.miniapp.androidMiniWire(runtime)}
                fun tasks():org.json.JSONArray=JSONObject(runBlocking {wire.call("remoteDownloader.query",kotlinx.serialization.json.buildJsonObject {},false)}.toString()).getJSONArray("items")
                val more=device.wait(Until.findObject(By.text("More")),10000)?:device.wait(Until.findObject(By.text("更多")),5000)
                requireNotNull(more).click()
                requireNotNull(device.wait(Until.findObject(By.text(context.getString(R.string.mini_download))),10000)).click()
                await(s,"!!document.querySelector('main .page-heading')")
                assertFalse(JSONObject(JSONObject(File(context.filesDir,"mini-apps/download-active.json").readText()).getString("payload")).getBoolean("preview"))
                await(s,"!document.querySelector('main .error')")
                assertEquals(tasks().length(),js(s,"document.querySelectorAll('article.task').length").toInt())
                assertEquals("false",js(s,"document.body.innerText.includes('旅行素材.zip')||document.body.innerText.includes('8.6 MB/s')"))
                js(s,"document.querySelector('.page-heading .primary').click()")
                await(s,"!!document.querySelector('.sheet textarea')")
                js(s,"(()=>{const i=document.querySelector('.sheet textarea');i.value=${JSONObject.quote(origin+"/"+filename)};i.dispatchEvent(new Event('input',{bubbles:true}))})()")
                js(s,"document.querySelector('.sheet form .primary').click()")
                await(s,"!document.querySelector('.sheet')&&document.body.innerText.includes(${JSONObject.quote(filename)})")
                fun task():JSONObject {val a=tasks();return (0 until a.length()).map {a.getJSONObject(it)}.single {it.getString("fileName")==filename}}
                val id=task().getString("taskId");report.put("taskId",id).put("createdByPage",true)
                // Pause via the row, then assert the actual server state.
                js(s,"[...document.querySelectorAll('article.task')].find(e=>e.textContent.includes(${JSONObject.quote(filename)})).querySelector('.task-controls button').click()")
                val pauseUntil=System.nanoTime()+TimeUnit.SECONDS.toNanos(30)
                while(task().getString("status")!="paused"&&System.nanoTime()<pauseUntil)Thread.sleep(200)
                assertEquals("paused",task().getString("status"))
                report.put("pauseByPage",true)
                await(s,"[...document.querySelectorAll('article.task')].find(e=>e.textContent.includes(${JSONObject.quote(filename)}))?.querySelector('.task-controls button')?.getAttribute('aria-label')==='Resume'||[...document.querySelectorAll('article.task')].find(e=>e.textContent.includes(${JSONObject.quote(filename)}))?.querySelector('.task-controls button')?.getAttribute('aria-label')==='继续'")
                js(s,"[...document.querySelectorAll('article.task')].find(e=>e.textContent.includes(${JSONObject.quote(filename)})).querySelector('.task-controls button').click()")
                val until=System.nanoTime()+TimeUnit.SECONDS.toNanos(120)
                while((task().getString("status")!="completed"||!task().getBoolean("registered"))&&System.nanoTime()<until)Thread.sleep(300)
                val done=task();assertEquals("completed",done.getString("status"));assertTrue(done.getBoolean("registered"));assertEquals(8*1024*1024,done.getLong("downloadedBytes").toInt())
                val location=done.getJSONObject("destination")
                val path=location.getString("path").trimEnd('/')+"/"+done.getString("fileName")
                val stat=runBlocking {wire.call("storage.stat",kotlinx.serialization.json.buildJsonObject {put("target",kotlinx.serialization.json.buildJsonObject {put("spaceId",kotlinx.serialization.json.JsonPrimitive(location.getString("spaceId")));put("path",kotlinx.serialization.json.JsonPrimitive(path))})},false)}
                assertEquals(8*1024*1024,JSONObject(stat.toString()).getLong("size").toInt())
                assertEquals("true",js(s,"document.documentElement.scrollWidth<=innerWidth+1"))
                await(s,"(()=>{const row=[...document.querySelectorAll('article.task')].find(e=>e.textContent.includes(${JSONObject.quote(filename)}));return row?.querySelectorAll('.task-controls button').length===1})()")
                report.put("resumeAndIndexedFile",true).put("completionShownByPage",true).put("passed",true)
                device.takeScreenshot(File(context.getExternalFilesDir(null),"mini-real-download.png"))
            } finally {output.writeText(report.toString(2))}
        }
    }
    @Test fun recordRealCameraAndListPlayback() {
        val runtime=(context.applicationContext as AndroidClientApplication).client
        val report=JSONObject().put("passed",false)
        val output=File(context.getExternalFilesDir(null),"mini-real-recording.json")
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            try {
                openNvr(s)
                js(s,"[...document.querySelectorAll('.camera-list button')].find(b=>b.textContent.includes('Tuya')).click()")
                await(s,"!!document.querySelector('.camera-content .two.actions button')&&!document.querySelector('.camera-content .two.actions button').disabled")
                val wire=runBlocking {com.hea.cli.mobile.miniapp.androidMiniWire(runtime)}
                fun camera():JSONObject {
                    val a=JSONObject(runBlocking {wire.call("nvr.cameras.list",kotlinx.serialization.json.buildJsonObject {},false)}.toString()).getJSONArray("items")
                    return (0 until a.length()).map {a.getJSONObject(it)}.single {it.getString("cameraId")=="acceptance_real_tuya"}
                }
                if(!camera().getBoolean("recording"))js(s,"document.querySelector('.camera-content .two.actions button').click()")
                val until=System.nanoTime()+TimeUnit.SECONDS.toNanos(45)
                while(!camera().getBoolean("recording")&&System.nanoTime()<until)Thread.sleep(200)
                assertTrue(camera().getBoolean("recording"));report.put("recordStartedByPage",true)
                Thread.sleep(12000)
                await(s,"!document.querySelector('.camera-content .two.actions button').disabled")
                js(s,"document.querySelector('.camera-content .two.actions button').click()")
                val stopUntil=System.nanoTime()+TimeUnit.SECONDS.toNanos(45)
                while(camera().getBoolean("recording")&&System.nanoTime()<stopUntil)Thread.sleep(200)
                assertFalse(camera().getBoolean("recording"))
                js(s,"document.querySelectorAll('.camera-content .tabs button')[1].click()")
                await(s,"document.querySelectorAll('.camera-content .row-button').length>0")
                val rows=runBlocking {wire.call("nvr.recordings.list",kotlinx.serialization.json.buildJsonObject {put("cameraId",kotlinx.serialization.json.JsonPrimitive("acceptance_real_tuya"))},false)}
                assertTrue(JSONObject(rows.toString()).getJSONArray("items").length()>0)
                report.put("closedRecordingListed",true).put("passed",true)
            } finally {output.writeText(report.toString(2))}
        }
    }
    @Test fun miniFailureAndDirectoryUi() {
        val runtime=(context.applicationContext as AndroidClientApplication).client
        val report=JSONObject().put("passed",false)
        val out=File(context.getExternalFilesDir(null),"mini-failure-ui.json")
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            try {
                runBlocking {kotlinx.coroutines.withTimeout(30000){while(runtime.currentAccount()==null)kotlinx.coroutines.delay(100)}}
                val more=device.wait(Until.findObject(By.text("More")),10000)?:device.wait(Until.findObject(By.text("更多")),5000)
                requireNotNull(more).click();requireNotNull(device.wait(Until.findObject(By.text(context.getString(R.string.mini_download))),10000)).click()
                await(s,"!!document.querySelector('.page-heading .primary')")
                js(s,"document.querySelector('.page-heading .primary').click()")
                await(s,"!!document.querySelector('.sheet textarea')")
                js(s,"(()=>{const i=document.querySelector('.sheet textarea');i.value='invalid-download-link';i.dispatchEvent(new Event('input',{bubbles:true}));document.querySelector('.sheet form .primary').click()})()")
                await(s,"!!document.querySelector('.sheet .error')")
                assertEquals("true",js(s,"document.querySelector('.sheet textarea').value==='invalid-download-link'"))
                Thread.sleep(2500)
                assertEquals("true",js(s,"!!document.querySelector('.sheet .error')"))
                report.put("invalidLinkVisibleAndRetained",true)
                js(s,"document.querySelector('.sheet .row-button').click()")
                await(s,"!!document.querySelector('.sheet .section-heading')&&!!document.querySelector('.sheet .row-button')&&!document.querySelector('.sheet .row-button').disabled")
                js(s,"document.querySelector('.sheet .row-button').click()")
                await(s,"!!document.querySelector('.sheet .primary')&&!document.querySelector('.sheet .primary').disabled")
                js(s,"document.querySelector('.sheet .primary').click()")
                await(s,"!!document.querySelector('.sheet textarea')")
                assertEquals("true",js(s,"document.documentElement.scrollWidth<=innerWidth+1"))
                report.put("rootPickerWorks",true)
                js(s,"document.querySelector('.sheet header button').click()")
                await(s,"!document.querySelector('.sheet')")
                val taskCount=js(s,"document.querySelectorAll('article.task').length").toInt()
                assertTrue(taskCount>0)
                js(s,"document.querySelector('.task-copy').click()")
                await(s,"!!document.querySelector('.sheet dl')")
                assertEquals("false",js(s,"document.querySelector('.sheet').innerText.includes('09:30')"))
                assertEquals("true",js(s,"document.documentElement.scrollWidth<=innerWidth+1"))
                report.put("detailUsesRealTimestamp",true).put("passed",true)
                device.takeScreenshot(File(context.getExternalFilesDir(null),"mini-download-detail.png"))
            } finally {out.writeText(report.toString(2))}
        }
    }
    @Test fun xiaomiRealCaptchaPage() {
        val secret=JSONObject(File(context.filesDir,"external-live-private.json").readText())
        val report=JSONObject().put("passed",false)
        val out=File(context.getExternalFilesDir(null),"xiaomi-real-report.json")
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            try {
                openNvr(s);click(s,"添加摄像头")
                await(s,"[...document.querySelectorAll('button')].some(b=>b.textContent.includes('小米 / 米家'))")
                js(s,"[...document.querySelectorAll('button')].find(b=>b.textContent.includes('小米 / 米家')).click()")
                await(s,"!!document.querySelector('input[type=password]')")
                fun fill(label: String, value: String) {
                    val script="(()=>{const l=[...document.querySelectorAll('label')].find(l=>l.textContent.trim()===${JSONObject.quote(label)});const i=l.querySelector('input');i.value=${JSONObject.quote(value)};i.dispatchEvent(new Event('input',{bubbles:true}));return true})()"
                    assertEquals("true",js(s,script))
                }
                fill("账号",secret.getString("xiaomiUsername"));fill("密码",secret.getString("xiaomiPassword"))
                click(s,"连接并发现")
                await(s,"!!document.querySelector('img[alt=验证码]')",90)
                await(s,"(()=>{const i=document.querySelector('img[alt=验证码]');return i.complete&&i.naturalWidth>0&&i.naturalHeight>0})()")
                report.put("realCaptchaDecoded",true)
                fill("账号","");fill("密码","") // Sanitize screenshots, preserve challenge.
                assertEquals("true",js(s,"[...document.querySelectorAll('label')].filter(l=>['账号','密码'].includes(l.textContent.trim())).every(l=>l.querySelector('input').value==='')"))
                js(s,"document.querySelector('img[alt=验证码]').scrollIntoView({block:'center'})")
                device.waitForIdle();Thread.sleep(1000)
                assertEquals("true",js(s,"(()=>{const r=document.querySelector('img[alt=验证码]').getBoundingClientRect();return r.top>=0&&r.bottom<=innerHeight})()"))
                report.put("captchaVisibleInViewport",true)
                assertEquals("true",js(s,"document.documentElement.scrollWidth<=window.innerWidth+1"))
                report.put("noHorizontalOverflow",true)
                assertEquals("true",js(s,"[...document.querySelectorAll('button')].some(b=>b.textContent.trim()==='验证'&&!b.disabled)"))
                device.takeScreenshot(File(context.getExternalFilesDir(null),"xiaomi-real-captcha.png"))
                device.pressBack();await(s,"!document.querySelector('.sheet')")
                report.put("backClosesSheet",true).put("passed",true)
            } finally { out.writeText(report.toString(2)) }
        }
    }
    @Test fun tuyaSavedAccountDecodesRealFrames() {
        val runtime=(context.applicationContext as AndroidClientApplication).client
        if(InstrumentationRegistry.getArguments().getString("acceptanceReauthenticate")=="1") {
            val credentials=instrumentation.uiAutomation.executeShellCommand("cat /data/local/tmp/acceptance-login.json").use {
                JSONObject(java.io.FileInputStream(it.fileDescriptor).bufferedReader().readText())
            }
            runBlocking { com.hea.cli.mobile.client.AndroidServerClient(runtime).login("http://10.0.2.2:39090",credentials.getString("userA"),credentials.getString("passwordA")) }
        }
        val report=JSONObject().put("passed",false)
        val out=File(context.getExternalFilesDir(null),"tuya-real-report.json")
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            try {
                val name = InstrumentationRegistry.getArguments().getString("acceptanceCameraName") ?: "Tuya 真实摄像头验收"
                openNvr(s);await(s,"document.body.innerText.includes(${JSONObject.quote(name)})")
                js(s,"[...document.querySelectorAll('.camera-list button')].find(b=>b.querySelector('strong')?.textContent===${JSONObject.quote(name)}).click()")
                await(s,"document.querySelector('.camera-content h2')?.textContent===${JSONObject.quote(name)}")
                report.put("cameraName", name).put("syntheticSource", InstrumentationRegistry.getArguments().getString("acceptanceCameraSynthetic")=="1")
                var originalOrientation=0;s.onActivity { originalOrientation=it.requestedOrientation }
                await(s,"!!document.querySelector('.camera-toolbar button') && !document.querySelector('.camera-toolbar button').disabled")
                js(s,"document.querySelector('.camera-toolbar button').click()")
                val end=System.nanoTime()+TimeUnit.SECONDS.toNanos(90)
                var frames=0;var width=0;var height=0;var position=0L
                while(System.nanoTime()<end && (frames==0||position==0L)) {
                    val player=runBlocking{runtime.currentAccount()?.activePlayback()}
                    instrumentation.runOnMainSync {player?.nativePlayer()?.let {p ->
                        if(p.playerError==null){frames=p.videoDecoderCounters?.renderedOutputBufferCount?:0;width=p.videoSize.width;height=p.videoSize.height;position=p.currentPosition}
                    }}
                    Thread.sleep(150)
                }
                report.put("renderedFrames",frames).put("width",width).put("height",height).put("positionMs",position)
                assertTrue("Real camera frames must decode",frames>0&&width>0&&height>0&&position>0)
                val originalPlayer=runBlocking {runtime.currentAccount()?.activePlayback()}
                requireNotNull(device.wait(Until.findObject(By.desc(context.getString(R.string.mobile_force_landscape))),10000)).click()
                val rotateUntil=System.nanoTime()+TimeUnit.SECONDS.toNanos(15)
                var landscape=false
                while(!landscape&&System.nanoTime()<rotateUntil){s.onActivity {landscape=it.resources.configuration.orientation==android.content.res.Configuration.ORIENTATION_LANDSCAPE};Thread.sleep(100)}
                assertTrue(landscape)
                assertSame(originalPlayer,runBlocking {runtime.currentAccount()?.activePlayback()})
                report.put("forcedLandscapePreservesPlayer",true)
                device.takeScreenshot(File(context.getExternalFilesDir(null),"tuya-real-native.png"))
                requireNotNull(device.wait(Until.findObject(By.desc(context.getString(R.string.mobile_auto_rotate))),5000)).click()
                s.onActivity {assertEquals(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_FULL_USER,it.requestedOrientation)}
                device.pressBack();await(s,"document.querySelectorAll('.camera-toolbar button').length===1")
                s.onActivity { assertEquals(originalOrientation,it.requestedOrientation) }
                assertEquals("true",js(s,"document.documentElement.scrollWidth<=window.innerWidth+1"))
                report.put("backClosesLive",true).put("autoRotationRestored",true).put("exitRestoresOrientation",true).put("passed",true)
                if(InstrumentationRegistry.getArguments().getString("acceptanceReplay")=="1") {
                    report.put("passed",false)
                    js(s,"document.querySelector('.camera-content .tabs button:last-child').click()")
                    await(s,"!!document.querySelector('input[type=date]')")
                    // Include recordings across midnight; current local day is not the fixture identity.
                    js(s,"(()=>{const date=document.querySelector('input[type=date]');date.value='';date.dispatchEvent(new Event('input',{bubbles:true}));date.dispatchEvent(new Event('change',{bubbles:true}))})()")
                    await(s,"document.querySelectorAll('.camera-content .row-button').length>0")
                    js(s,"document.querySelector('.camera-content .row-button').click()")
                    await(s,"!document.querySelector('.camera-toolbar button').disabled")
                    js(s,"document.querySelector('.camera-toolbar button').click()")
                    val replayUntil=System.nanoTime()+TimeUnit.SECONDS.toNanos(30)
                    var replayFrames=0
                    while(replayFrames==0&&System.nanoTime()<replayUntil){
                        val player=runBlocking {runtime.currentAccount()?.activePlayback()}
                        instrumentation.runOnMainSync {player?.nativePlayer()?.let {replayFrames=it.videoDecoderCounters?.renderedOutputBufferCount?:0}}
                        Thread.sleep(100)
                    }
                    assertTrue("Recorded camera video decodes",replayFrames>0)
                    val replayPlayer=runBlocking {runtime.currentAccount()?.activePlayback()}
                    requireNotNull(device.wait(Until.findObject(By.desc(context.getString(R.string.mobile_force_landscape))),10000)).click()
                    val until=System.nanoTime()+TimeUnit.SECONDS.toNanos(15);var rotated=false
                    while(!rotated&&System.nanoTime()<until){s.onActivity {rotated=it.resources.configuration.orientation==android.content.res.Configuration.ORIENTATION_LANDSCAPE};Thread.sleep(100)}
                    assertTrue(rotated);assertSame(replayPlayer,runBlocking {runtime.currentAccount()?.activePlayback()})
                    device.takeScreenshot(File(context.getExternalFilesDir(null),"nvr-replay-landscape.png"))
                    device.pressBack();await(s,"!!document.querySelector('.camera-screen')")
                    s.onActivity {assertEquals(originalOrientation,it.requestedOrientation)}
                    report.put("replayFrames",replayFrames).put("replayRotationPreservesPlayer",true).put("replayExitRestoresOrientation",true).put("passed",true)
                }
            } finally {out.writeText(report.toString(2))}
        }
    }
}
