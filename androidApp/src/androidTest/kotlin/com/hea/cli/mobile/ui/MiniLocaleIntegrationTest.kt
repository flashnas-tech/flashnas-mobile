package com.hea.cli.mobile.ui

import android.content.res.Configuration
import android.os.LocaleList
import android.webkit.WebView
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.hea.cli.mobile.app.AndroidAppLocale
import com.hea.cli.mobile.miniapp.*
import com.hea.cli.mobile.sdk.miniapp.MiniWebView
import com.hea.cli.mobile.testhost.R
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Real signed pages + localized native resource context. No provider mutations. */
@RunWith(AndroidJUnit4::class)
class MiniLocaleIntegrationTest {
 @Test fun everyMiniAppFollowsNativeResourceLanguage():Unit=runBlocking {
  val i=InstrumentationRegistry.getInstrumentation();val device=UiDevice.getInstance(i)
  val rows=JSONArray();val report=JSONObject().put("passed",false)
  ActivityScenario.launch(MainActivity::class.java).use { s ->
   lateinit var model:AppModel;s.onActivity {model=ViewModelProvider(it)[AppModel::class.java]}
   try {
    for(tag in AndroidAppLocale.supported) for(id in MiniAppOrder.defaults) {
     val language = when(tag) {
      "zh-CN" -> "zh"
      "zh-TW" -> "zh-Hant"
      "pt-BR" -> "pt-BR"
      else -> Locale.forLanguageTag(tag).language
     }
     val catalog = i.context.assets.open("$language.json").bufferedReader().use { JSONObject(it.readText()) }
     val key = when(id) {
      "access" -> "设置名称"
      "management" -> "登录与安全"
      "sync" -> "尚未添加同步文件夹"
      "network" -> "目录示例"
      "nvr" -> "暂无摄像头"
      "download" -> "暂无任务"
      else -> error("Missing locale assertion for $id")
     }
     val sentinel = catalog.getString(key)
     val checkHan = language !in setOf("zh", "zh-Hant", "ja")
     val installed=com.hea.cli.mobile.miniapp.MiniAppLoader(model.miniPackages).open(id)
     lateinit var view:MiniWebView;var expected=""
     val host=MiniHost { operation,params ->
      val method = params["method"]?.jsonPrimitive?.content
      when {
       operation=="context" -> buildJsonObject { put("admin",true) }
       operation=="fs.list" -> buildJsonObject { put("spaces",JsonArray(emptyList())) }
       method=="management.overview" -> buildJsonObject {
        put("user",buildJsonObject {put("role","admin");put("userName","Fixture");put("nickname","Fixture")})
       }
       method=="access.get" -> buildJsonObject {
        put("name",""); put("enabled",false); put("revision",0); put("uncertain",false)
       }
       method=="remote.view" -> buildJsonObject {
        put("channels",buildJsonObject {}); put("providers",JsonArray(emptyList()))
        put("reachable",true); put("canManage",true); put("uncertain",false)
       }
       method in setOf("nvr.capability","download.capability","sync.capability") -> buildJsonObject {
        put("installed",true); put("enabled",true); put("available",true); put("canPrepare",false)
       }
       method=="sync.list" -> buildJsonObject { put("folders",JsonArray(emptyList())); put("available",true) }
       method=="network.sharing" -> buildJsonObject {
        put("serverName","NAS"); put("userName","Fixture"); put("platform",buildJsonObject { put("os","linux") })
        for (service in listOf("smb","webdav")) put(service,buildJsonObject {
         put("enabled",false); put("ready",false); put("addresses",JsonArray(emptyList()))
        })
       }
       else -> buildJsonObject { put("items",JsonArray(emptyList())); put("total",0) }
      }
     }
     s.onActivity { a ->
      val config=Configuration(a.resources.configuration).apply {setLocales(LocaleList(Locale.forLanguageTag(tag)))}
      val context=a.createConfigurationContext(config);expected=context.getString(R.string.mini_locale)
      assertEquals("Native resources for $tag",language,expected)
      view=MiniWebView(context,installed,model.miniPackages,MiniBridge(id,"fixture",{"fixture"},host,
       locale={expected}, localServerName=true))
      a.setContentView(view)
     }
     fun js(source:String):String {
      val result=AtomicReference<String>();val done=CountDownLatch(1)
      s.onActivity {view.evaluateJavascript(source){result.set(it);done.countDown()}}
      assertTrue(done.await(5,TimeUnit.SECONDS));return result.get()
     }
     try {
      val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(20)
      while(js("document.body.innerText.includes(${JSONObject.quote(sentinel)})")!="true"&&System.nanoTime()<deadline)Thread.sleep(100)
      assertEquals("$tag/$id", "true",js("document.body.innerText.includes(${JSONObject.quote(sentinel)})"))
      assertEquals(JSONObject.quote(expected),js("document.documentElement.lang"))
      if(checkHan)assertEquals("false",js("/[\\u3400-\\u9fff]/u.test(document.body.innerText)"))
      assertEquals("true",js("document.documentElement.scrollWidth<=innerWidth+1"))
      // Open the actual first form, including translated labels/placeholders/close affordance.
      if(id=="access"||id=="nvr") {
       if(id=="access") {
        val waitForData = System.nanoTime()+TimeUnit.SECONDS.toNanos(5)
        while(js("!!document.querySelector('[data-testid=quick-access] button.primary:enabled')")!="true"&&System.nanoTime()<waitForData)Thread.sleep(50)
       }
       js("document.querySelector(${JSONObject.quote(if(id=="access")"[data-testid=quick-access] button.primary" else ".empty button.primary")}).click()")
       val until=System.nanoTime()+TimeUnit.SECONDS.toNanos(5)
       while(js("!!document.querySelector('.sheet')")!="true"&&System.nanoTime()<until)Thread.sleep(50)
       assertEquals("true",js("!!document.querySelector('.sheet')"))
       if(id=="access") {
        assertEquals("true",js("!!document.querySelector('.sheet [data-testid=access-name]')"))
        assertEquals("false",js("!!document.querySelector('.sheet input[type=checkbox]')"))
       }
       if(checkHan)assertEquals("false",js("/[\\u3400-\\u9fff]/u.test(document.querySelector('.sheet').innerText)"))
       assertEquals("true",js("document.documentElement.scrollWidth<=innerWidth+1"))
      }
      val rendered=CountDownLatch(1);s.onActivity {view.postVisualStateCallback(1,object:WebView.VisualStateCallback(){override fun onComplete(requestId:Long){rendered.countDown()}})}
      assertTrue(rendered.await(5,TimeUnit.SECONDS));i.waitForIdleSync();Thread.sleep(150)
      device.takeScreenshot(File(i.targetContext.getExternalFilesDir(null),"mini-locale-$tag-$id.png"))
      rows.put(JSONObject().put("requested",tag).put("resolved",expected).put("app",id).put("passed",true))
     } finally {s.onActivity {view.release()}}
    }
    report.put("passed",true)
   } finally {File(i.targetContext.getExternalFilesDir(null),"mini-locales.json").writeText(report.put("pages",rows).toString(2))}
  }
 }
}
