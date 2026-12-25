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

/** Read-only real packaged management history, pagination, search and detail sheets. */
@RunWith(AndroidJUnit4::class)
class ManagementHistoryIntegrationTest {
 private val i=InstrumentationRegistry.getInstrumentation()
 private val d=UiDevice.getInstance(i)
 private fun web(v:View):WebView?=if(v is WebView)v else if(v is ViewGroup)(0 until v.childCount).firstNotNullOfOrNull{web(v.getChildAt(it))} else null
 private fun js(s:ActivityScenario<MainActivity>,code:String):String {
  val result=AtomicReference<String>();val done=CountDownLatch(1)
  s.onActivity { a->val w=web(a.window.decorView);if(w==null){result.set("null");done.countDown()}else w.evaluateJavascript(code){result.set(it);done.countDown()} }
  assertTrue(done.await(5,TimeUnit.SECONDS));return result.get()
 }
 private fun await(s:ActivityScenario<MainActivity>,code:String){val end=System.nanoTime()+TimeUnit.SECONDS.toNanos(60);while(System.nanoTime()<end){if(js(s,code)=="true")return;Thread.sleep(100)};fail("Management condition: $code")}
 private fun click(s:ActivityScenario<MainActivity>,text:String){val q=JSONObject.quote(text);val find="[...document.querySelectorAll('button')].find(b=>b.textContent.trim()===$q||b.getAttribute('aria-label')===$q)";await(s,"(()=>{const b=$find;return !!b&&!b.disabled})()");js(s,"$find.click()")}
 @Test fun realHistoryPagingSearchAndDetails() {
  val c=i.targetContext;val runtime=(c.applicationContext as AndroidClientApplication).client
  val report=JSONObject().put("passed",false);val file=File(c.getExternalFilesDir(null),"management-history.json")
  ActivityScenario.launch(MainActivity::class.java).use { s ->
   val host=runBlocking { withTimeout(60000){while(runtime.currentAccount()==null)delay(100)};androidManagementHost(runtime) }
   fun rpc(section:String,page:Int=1,text:String="")=runBlocking{host.invoke("rpc",buildJsonObject{put("method","management.$section");put("page",page);put("text",text)}).jsonObject}
   fun count()=js(s,"document.querySelectorAll('.management-content .management-list > .row-button').length").toInt()
   try {
    d.waitForIdle();i.uiAutomation.clearCache()
    requireNotNull(d.wait(Until.findObject(By.text("More")),30000)).click()
    requireNotNull(d.wait(Until.findObject(By.text("Management")),30000)).click()
    await(s,"document.body.innerText.includes('登录与安全')")
    assertEquals("false",js(s,"document.body.innerText.includes('配置变更')"))
    for((section,title) in listOf("sessions" to "登录设备","loginHistory" to "登录记录","operations" to "操作记录","accessHistory" to "访问历史")) {
     report.put("stage",section);file.writeText(report.toString(2))
     val idle="!document.querySelector('.management-heading button')?.disabled && !document.querySelector('.empty[role=status]')"
     val expected=rpc(section);val key=if(section=="sessions")"sessions" else "items";val first=expected[key]!!.jsonArray.size
     assertTrue(first>0);click(s,title)
     await(s,"document.querySelectorAll('.management-content .management-list > .row-button').length === $first && $idle && !document.querySelector('[role=alert]')")
     val row=JSONObject().put("firstPageRows",count())
     if(section=="sessions") assertEquals("true",js(s,"document.querySelectorAll('.management-badge').length===1"))
     if(expected["pagination"]?.jsonObject?.get("hasMore")?.jsonPrimitive?.boolean==true) {
      val second=rpc(section,2)["items"]!!.jsonArray.size;assertTrue(second>0)
      click(s,"加载更多");await(s,"document.querySelectorAll('.management-content .management-list > .row-button').length === ${first+second} && $idle")
      row.put("secondPageRows",count())
     }
     if(section=="operations"||section=="accessHistory") {
      val term=if(section=="operations")"Management-History-Actions" else "transfer-random-8m"
      val matches=rpc(section,text=term)["items"]!!.jsonArray;assertTrue(matches.isNotEmpty())
      js(s,"(()=>{const x=document.querySelector('[role=search] input');x.value=${JSONObject.quote(term)};x.dispatchEvent(new Event('input',{bubbles:true}))})()")
      click(s,"搜索");await(s,"document.querySelector('[aria-label=清除筛选]')!==null && document.querySelectorAll('.management-content .management-list > .row-button').length === ${matches.size} && $idle")
      val record=matches.first().jsonObject
      val expectedText=if(section=="operations") record["original"]!!.jsonObject["path"]!!.jsonPrimitive.content else record["target"]!!.jsonObject.let { (it["name"]?:it["path"])!!.jsonPrimitive.content }
      await(s,"document.querySelector('.management-content .management-list > .row-button').innerText.includes(${JSONObject.quote(expectedText)})")
      row.put("searchRows",count()).put("firstSearchRecordMatches",true)
      if(section=="operations") {
       val labels=mapOf("recycle" to "移入回收站","restore" to "还原","delete" to "彻底删除")
       val expectedLabels=matches.map { labels.getValue(it.jsonObject["action"]!!.jsonPrimitive.content) }
       val actualLabels=org.json.JSONArray(js(s,"JSON.stringify([...document.querySelectorAll('.management-content .management-list > .row-button strong')].map(x=>x.textContent))").let { org.json.JSONArray("[$it]").getString(0) })
       assertEquals(expectedLabels,(0 until actualLabels.length()).map { actualLabels.getString(it) })
       row.put("actualStorageActionsLocalized",true)
      }
      js(s,"document.querySelector('.management-content .management-list > .row-button').click()")
      await(s,"document.querySelector('.sheet .management-detail')!==null")
      assertEquals("true",js(s,"document.querySelector('.sheet .management-detail').innerText.length>20"))
      val heading=if(section=="operations")"操作详情" else "传输详情"
      d.waitForIdle();i.uiAutomation.clearCache()
      assertTrue("Detail must reach Android accessibility",d.wait(Until.hasObject(By.textContains(heading)),15000))
      Thread.sleep(1000)
      d.takeScreenshot(File(c.getExternalFilesDir(null),"management-$section-detail.png"))
      d.pressBack();await(s,"!document.querySelector('.sheet')")
      click(s,"清除筛选");await(s,"!document.querySelector('[aria-label=清除筛选]') && document.querySelectorAll('.management-content .management-list > .row-button').length===$first && $idle")
      row.put("detailAndClear",true)
     }
     report.put(section,row);d.pressBack();await(s,"document.body.innerText.includes('登录与安全')")
    }
    report.put("passed",true)
   } finally {
    if(!report.getBoolean("passed"))d.takeScreenshot(File(c.getExternalFilesDir(null),"management-history-failed.png"))
    file.writeText(report.toString(2))
   }
  }
 }
}
