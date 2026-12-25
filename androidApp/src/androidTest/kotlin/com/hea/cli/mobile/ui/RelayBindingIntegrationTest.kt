package com.hea.cli.mobile.ui

import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.hea.cli.mobile.miniapp.*
import com.hea.cli.mobile.sdk.miniapp.MiniWebView
import com.hea.cli.mobile.testhost.R
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class RelayBindingIntegrationTest {
 private val i=InstrumentationRegistry.getInstrumentation()
 private val c=i.targetContext
 private val device=UiDevice.getInstance(i)
 private fun web(v:View):WebView?=if(v is WebView)v else if(v is ViewGroup)(0 until v.childCount).firstNotNullOfOrNull{web(v.getChildAt(it))} else null
 private fun js(s:ActivityScenario<MainActivity>,source:String):String {
  val out=AtomicReference<String>();val done=CountDownLatch(1)
  s.onActivity { a -> val w=web(a.window.decorView);if(w==null){out.set("null");done.countDown()}else w.evaluateJavascript(source){out.set(it);done.countDown()} }
  assertTrue(done.await(5,TimeUnit.SECONDS));return out.get()
 }
 private fun await(s:ActivityScenario<MainActivity>,expression:String,seconds:Int=20) {
  val until=System.nanoTime()+seconds*1_000_000_000L
  while(System.nanoTime()<until){if(js(s,expression)=="true")return;Thread.sleep(100)}
  fail("Page condition timed out: $expression")
 }
 private fun click(s:ActivityScenario<MainActivity>,text:String) {
  val label=JSONObject.quote(text)
  await(s,"[...document.querySelectorAll('button')].some(b=>b.textContent.trim()===$label&&!b.disabled)")
  js(s,"[...document.querySelectorAll('button')].find(b=>b.textContent.trim()===$label).click()")
 }
 private fun fill(s:ActivityScenario<MainActivity>,token:String) {
  js(s,"(()=>{const i=document.querySelector('[data-testid=relay-token]');i.value=${JSONObject.quote(token)};i.dispatchEvent(new Event('input',{bubbles:true}));return true})()")
 }
 private fun screenshot(s:ActivityScenario<MainActivity>,name:String) {
  // DOM assertions may precede WebView composition. Wait for the rendered frame too.
  val rendered=CountDownLatch(1)
  s.onActivity { a -> requireNotNull(web(a.window.decorView)).postVisualStateCallback(1,object:WebView.VisualStateCallback(){override fun onComplete(requestId:Long){rendered.countDown()}}) }
  assertTrue(rendered.await(5,TimeUnit.SECONDS));i.waitForIdleSync();Thread.sleep(500)
  assertTrue(device.takeScreenshot(File(c.getExternalFilesDir(null),name)))
 }
 @Test fun signedPageShowsFirstBindingFailureUncertaintyAndSuccessWithoutCloud():Unit=runBlocking {
  ActivityScenario.launch(MainActivity::class.java).use { s ->
   lateinit var model:AppModel;s.onActivity{model=ViewModelProvider(it)[AppModel::class.java]}
   val installed=com.hea.cli.mobile.miniapp.MiniAppLoader(model.miniPackages).open("access");assertFalse(installed.release.preview)
   var state="unbound";var mutations=0;var ready=false;var clipboardReads=0;var clipboardText="Demo-AbC-Token"
   val firstReply=CompletableDeferred<Unit>()
   val host=AccessHost(wire = { method,_,mutation ->
    if(mutation){mutations++;if(mutations==1)firstReply.await();state=when(mutations){1->"failed";2->"uncertain";else->"bound"};if(state!="bound")error("provider_failure")}
    buildJsonObject {put("bindingState",state);put("hasToken",state!="unbound");put("connected",state=="bound");put("autoStart",true);put("enabled",true);put("installed",true);put("errorCode",when(state){"failed"->JsonPrimitive("bindingRejected");"uncertain"->JsonPrimitive("bindingUncertain");else->JsonNull})}
   })
   lateinit var view:MiniWebView
   s.onActivity { a ->view=MiniWebView(a,installed,model.miniPackages,MiniBridge("access","fixture",{"fixture"},host,locale={"zh"},readClipboardText={clipboardReads++;clipboardText}));a.setContentView(view);ready=true }
   assertTrue(ready)
   try {
    await(s,"document.body.innerText.includes('未绑定')");screenshot(s,"relay-binding-first.png");click(s,"开通家外访问");
    assertEquals("true",js(s,"(()=>{const t=document.querySelector('[data-testid=relay-token]');return t.tagName==='TEXTAREA'&&t.rows>=4&&!!t.closest('.full-page')&&getComputedStyle(t).fontSize!=='0px'})()"))
    assertEquals(0,clipboardReads)
    click(s,"粘贴");await(s,"document.querySelector('[data-testid=relay-token]').value==='Demo-AbC-Token'")
    assertEquals(1,clipboardReads);assertEquals(0,mutations)
    clipboardText="";click(s,"粘贴");await(s,"document.querySelector('#relay-paste-notice').textContent.includes('没有文本')")
    assertEquals("true",js(s,"document.querySelector('[data-testid=relay-token]').value==='Demo-AbC-Token'"))
    fill(s,"synthetic-invalid-token");click(s,"绑定并连接")
    await(s,"document.querySelector('.sheet button.primary').disabled")
    js(s,"document.querySelector('.sheet form').dispatchEvent(new Event('submit',{bubbles:true,cancelable:true}))")
    assertEquals(1,mutations);firstReply.complete(Unit)
    await(s,"document.querySelector('.sheet [role=alert]')?.textContent.includes('绑定失败')")
    assertEquals("true",js(s,"document.querySelector('[data-testid=relay-token]').value==='synthetic-invalid-token'") )
    assertEquals(1,mutations)
    screenshot(s,"relay-binding-failed.png")
    // Only explicit cloud-handling confirmation enables a second allocation attempt.
    js(s,"document.querySelector('.sheet input[type=checkbox]').click()")
    click(s,"绑定并连接")
    await(s,"document.querySelector('.sheet [role=alert]')?.textContent.includes('尚未确认')")
    screenshot(s,"relay-binding-uncertain.png")
    js(s,"document.querySelector('.sheet input[type=checkbox]').click()")
    click(s,"绑定并连接")
    await(s,"!document.querySelector('.sheet') && document.body.innerText.includes('已连接')")
    click(s,"管理连接");await(s,"!!document.querySelector('.sheet')")
    assertEquals("true",js(s,"!document.querySelector('[data-testid=relay-token]')"))
    File(c.getExternalFilesDir(null),"relay-binding-presentation.json").writeText(JSONObject().put("passed",true).put("syntheticProvider",true).put("busyDuplicateSuppressed",true).put("firstFailureVisible",true).put("uncertainVisible",true).put("boundHidesToken",true).put("explicitAttempts",mutations).toString(2))
   } finally { s.onActivity{view.release()} }
  }
 }
 @Test fun authorizedLiveBindingThenReuseSavedIdentity() {
  require(InstrumentationRegistry.getArguments().getString("authorizeFirstBinding")=="1")
  val report=JSONObject().put("passed",false)
  val labels=when(c.getString(R.string.mini_locale)){
   "zh"->listOf("管理连接","未绑定","绑定中继服务","绑定并连接","已连接","保存并连接")
   "de"->listOf("Verbindung verwalten","Nicht verknüpft","Relay-Dienst verknüpfen","Verknüpfen und verbinden","Verbunden","Speichern und verbinden")
   else->listOf("Manage connection","Not bound","Bind relay service","Bind and connect","Connected","Save and connect")
  }
  ActivityScenario.launch(MainActivity::class.java).use { s ->
   try {
    requireNotNull(device.wait(Until.findObject(By.text(c.getString(R.string.mobile_more))),20000)).click()
    requireNotNull(device.wait(Until.findObject(By.text(c.getString(R.string.mini_access))),10000)).click()
    await(s,"!!document.querySelector('[data-testid=relay-state]')")
    // Repeat invocations only reuse a confirmed identity; never resubmit a failed live binding.
    val bound=js(s,"[...document.querySelectorAll('button')].some(b=>b.textContent.trim()===${JSONObject.quote(labels[0])})")=="true"
    report.put("alreadyBoundAtEntry",bound)
    if(!bound){
     await(s,"document.querySelector('[data-testid=relay-state]').textContent===${JSONObject.quote(labels[1])}")
     click(s,labels[2])
     val token=JSONObject(File(c.filesDir,"external-live-private.json").readText()).getString("zeroNewsToken")
     fill(s,token);click(s,labels[3])
     report.put("firstBindingSubmitted",true)
    }
    await(s,"document.querySelector('[data-testid=relay-state]')?.textContent===${JSONObject.quote(labels[4])}",90)
    report.put("connected",true)
    click(s,labels[0]);await(s,"!!document.querySelector('.sheet')")
    assertEquals("true",js(s,"!document.querySelector('[data-testid=relay-token]')"))
    click(s,labels[5])
    await(s,"!document.querySelector('.sheet') && document.querySelector('[data-testid=relay-state]').textContent===${JSONObject.quote(labels[4])}",45)
    screenshot(s,"relay-live-bound.png")
    report.put("reuseConnected",true).put("boundHidesToken",true).put("passed",true)
   } finally {File(c.getExternalFilesDir(null),"relay-live-binding.json").writeText(report.toString(2))}
  }
 }
}
