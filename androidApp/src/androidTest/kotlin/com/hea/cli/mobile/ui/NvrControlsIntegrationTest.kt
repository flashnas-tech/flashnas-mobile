package com.hea.cli.mobile.ui

import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.miniapp.*
import com.hea.cli.mobile.testhost.R
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Real packaged page binds its own synthetic RTSP camera and controls its complete lifecycle.
 * Page DOM events are used; assertions independently read the account-bound production bridge.
 */
@RunWith(AndroidJUnit4::class)
class NvrControlsIntegrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private fun web(view: View): WebView? = if(view is WebView) view else if(view is ViewGroup)
        (0 until view.childCount).firstNotNullOfOrNull { web(view.getChildAt(it)) } else null
    private fun js(scenario: ActivityScenario<MainActivity>, source: String): String {
        val result=AtomicReference<String>(); val done=CountDownLatch(1)
        scenario.onActivity { activity ->
            val current = web(activity.window.decorView)
            if(current == null) { result.set("null"); done.countDown() }
            else current.evaluateJavascript(source) { result.set(it); done.countDown() }
        }
        assertTrue(done.await(5,TimeUnit.SECONDS)); return result.get()
    }
    private fun await(s:ActivityScenario<MainActivity>, expression:String, seconds:Long=60) {
        val end=System.nanoTime()+TimeUnit.SECONDS.toNanos(seconds)
        while(System.nanoTime()<end) { if(js(s,expression)=="true") return; Thread.sleep(200) }
        fail("Page condition failed: $expression")
    }
    private fun click(s:ActivityScenario<MainActivity>, label:String) {
        val q=JSONObject.quote(label)
        val find="[...document.querySelectorAll('button')].find(b=>b.textContent.trim()===$q||b.getAttribute('aria-label')===$q||b.querySelector('strong')?.textContent===$q)"
        await(s,"(()=>{const b=$find;return !!b&&!b.disabled})()")
        js(s,"(()=>{const b=$find;b.click()})()")
    }
    @Test fun bindDestinationRecordExportAndRemove() {
        val source=requireNotNull(InstrumentationRegistry.getArguments().getString("nvrFixtureSource"))
        require(source.startsWith("rtsp://127.0.0.1:"))
        val context=instrumentation.targetContext
        val runtime=(context.applicationContext as AndroidClientApplication).client
        lateinit var bridge: MiniHost
        fun rpc(method:String, vararg args:Pair<String,JsonElement>):JsonObject = runBlocking {
            bridge.invoke("rpc",buildJsonObject { put("method",method);args.forEach { put(it.first,it.second) } }).jsonObject
        }
        fun cameras()=rpc("nvr.cameras.list")["items"]!!.jsonArray.map { it.jsonObject }
        val name="Native-Controls-"+System.currentTimeMillis()
        val report=JSONObject().put("passed",false).put("syntheticRtsp",true)
        val output=File(context.getExternalFilesDir(null),"nvr-controls.json")
        fun stage(value:String) { report.put("stage",value); output.writeText(report.toString(2)) }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            runBlocking { withTimeout(60000) { while(runtime.currentAccount()==null) delay(100) }; bridge=androidNvrHost(runtime,MiniHost { _,_->JsonNull }) }
        val ownId=runBlocking { requireNotNull(runtime.currentAccount()).session.account.scope.userId }
        val spaces=runBlocking { bridge.invoke("fs.list", buildJsonObject {}).jsonObject["spaces"]!!.jsonArray }
        val ownName=spaces.map { it.jsonObject }.single { it["spaceId"]!!.jsonPrimitive.content=="sp_$ownId" }["name"]!!.jsonPrimitive.content
            try {
                stage("open-page")
                requireNotNull(device.wait(Until.findObject(By.text("More")),30000)).click()
                requireNotNull(device.wait(Until.findObject(By.text(context.getString(R.string.mini_nvr))),30000)).click()
                await(scenario,"!!document.querySelector('.camera-screen')")
                stage("bind-camera")
                click(scenario,"添加摄像头");click(scenario,"视频源地址")
                await(scenario,"document.querySelectorAll('.sheet input').length===2")
                js(scenario,"(()=>{const a=document.querySelectorAll('.sheet input');a[0].value=${JSONObject.quote(name)};a[0].dispatchEvent(new Event('input',{bubbles:true}));a[1].value=${JSONObject.quote(source)};a[1].dispatchEvent(new Event('input',{bubbles:true}))})()")
                click(scenario,"连接并发现")
                await(scenario,"document.body.innerText.includes(${JSONObject.quote(name)})&&!document.querySelector('.sheet')")
                val camera=cameras().single { it["name"]?.jsonPrimitive?.content==name }
                val id=camera["cameraId"]!!.jsonPrimitive.content
                report.put("cameraId",id).put("boundByPage",true);output.writeText(report.toString(2))
                js(scenario,"[...document.querySelectorAll('.camera-list button')].find(b=>b.textContent.includes(${JSONObject.quote(name)})).click()")
                stage("choose-destination")
                click(scenario,"选择录像存储目录")
                await(scenario,"document.querySelectorAll('.sheet .row-button').length>0")
                // Select only this test account's personal space, never a host/direct root.
                click(scenario,ownName)
                await(scenario,"[...document.querySelectorAll('.sheet .row-button')].some(b=>b.textContent.trim()==='Documents')")
                click(scenario,"Documents");click(scenario,"选择此目录")
                await(scenario,"!document.querySelector('.sheet')")
                val configured=cameras().single { it["cameraId"]!!.jsonPrimitive.content==id }
                assertEquals("sp_$ownId",configured["destination"]!!.jsonObject["spaceId"]!!.jsonPrimitive.content)
                assertEquals("Documents",configured["destination"]!!.jsonObject["path"]!!.jsonPrimitive.content)
                report.put("destinationByPage",true)
                stage("start-recording")
                click(scenario,"开始录像");await(scenario,"document.body.innerText.includes('暂停录像')")
                assertTrue(cameras().single { it["cameraId"]!!.jsonPrimitive.content==id }["recording"]!!.jsonPrimitive.boolean)
                Thread.sleep(12000)
                stage("stop-recording")
                click(scenario,"暂停录像");await(scenario,"document.body.innerText.includes('开始录像')")
                assertFalse(cameras().single { it["cameraId"]!!.jsonPrimitive.content==id }["recording"]!!.jsonPrimitive.boolean)
                stage("open-recording")
                click(scenario,"回放");await(scenario,"!!document.querySelector('.camera-content .recording-play')")
                val records=rpc("nvr.recordings.list","cameraId" to JsonPrimitive(id))["items"]!!.jsonArray
                assertTrue(records.isNotEmpty())
                js(scenario,"document.querySelector('.camera-content .recording-play').click()")
                assertTrue(device.wait(Until.hasObject(By.desc(context.getString(R.string.mobile_back))), 10000))
                device.pressBack()
                await(scenario,"!!document.querySelector('.camera-content .recording-play')")
                js(scenario,"document.querySelector('.replay-collection .more-action').click()")
                stage("export-clip")
                click(scenario,"另存片段");click(scenario,"保存到电脑")
                await(scenario,"!document.querySelector('.sheet')&&document.body.innerText.includes('已保存片段')")
                val after=rpc("nvr.recordings.list","cameraId" to JsonPrimitive(id))["items"]!!.jsonArray
                val exported=after.map { it.jsonObject }.single { it["clip"]?.jsonPrimitive?.boolean==true }
                assertTrue(exported["bytes"]!!.jsonPrimitive.long>0)
                report.put("recordStopAndExportByPage",true).put("exportedRecord",JSONObject(exported.toString()))
                device.takeScreenshot(File(context.getExternalFilesDir(null),"nvr-controls-export.png"))
                stage("remove-camera")
                click(scenario,"实时");click(scenario,"管理");click(scenario,"移除摄像头");click(scenario,"移除")
                await(scenario,"!document.querySelector('.sheet')&&!document.body.innerText.includes(${JSONObject.quote(name)})")
                assertTrue(cameras().none { it["cameraId"]!!.jsonPrimitive.content==id })
                report.put("removedByPage",true).put("passed",true)
            } finally {
                if(!report.getBoolean("passed")) device.takeScreenshot(File(context.getExternalFilesDir(null),"nvr-controls-failed.png"))
                output.writeText(report.toString(2))
            }
        }
    }
}
