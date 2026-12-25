package com.hea.cli.mobile.ui

import android.content.res.Configuration
import android.os.LocaleList
import android.view.ViewGroup
import android.widget.FrameLayout
import android.webkit.WebView
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.hea.cli.mobile.miniapp.*
import com.hea.cli.mobile.sdk.miniapp.MiniWebView
import com.hea.cli.mobile.testhost.R
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Signed production UI in the emulator WebView, deterministic provider states, no cloud binding. */
@RunWith(AndroidJUnit4::class)
class ZeroNewsPresentationIntegrationTest {
    @Test fun promotionStatesLanguagesAndExistingBinding(): Unit = runBlocking {
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        val device=UiDevice.getInstance(instrumentation)
        val rows=JSONArray();val report=JSONObject().put("passed",false).put("provider","fixture")
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var model:AppModel
            scenario.onActivity {model=ViewModelProvider(it)[AppModel::class.java]}
            val installed=com.hea.cli.mobile.miniapp.MiniAppLoader(model.miniPackages).open("access")
            report.put("version",installed.release.app.version)
            val manifest=instrumentation.targetContext.assets.open("mini-apps/access/latest.json").bufferedReader().use { it.readText() }
            val packaged=JSONObject(JSONObject(manifest).getString("payload")).getJSONObject("app").getString("version")
            assertEquals(packaged,installed.release.app.version)
            val arguments=InstrumentationRegistry.getArguments()
            val languages=arguments.getString("znLanguages")?.split(',') ?: listOf("zh-CN","en-US","de-DE")
            val states=arguments.getString("znStates")?.split(',') ?: listOf("unbound","connected","connecting","failed","uncertain","unavailable")
            try {
                for(tag in languages) for(state in states) {
                    val configured=state in listOf("connected","connecting")
                    val hasToken=state !in listOf("unbound","unavailable")
                    val calls=CopyOnWriteArrayList<String>();val external=CopyOnWriteArrayList<String>()
                    var savedWithOriginalBinding=false
                    val host=MiniHost { operation,params ->
                        check(operation=="rpc")
                        val method=params["method"]!!.jsonPrimitive.content;calls+=method
                        if(method=="relay.save") {
                            check(configured)
                            savedWithOriginalBinding=params["token"]?.jsonPrimitive?.content=="" && params["retryBinding"]?.jsonPrimitive?.boolean==false
                        } else check(method=="access.status")
                        buildJsonObject {put("relay",buildJsonObject {
                            put("configured",configured);put("hasToken",hasToken);put("connected",state=="connected")
                            put("bindingState",if(configured) "bound" else if(state=="unavailable") "unbound" else state)
                            put("enabled",true);put("installed",state!="unavailable");put("auto",true)
                            if(state=="connected")put("address","https://"+"long-node-".repeat(16)+"example.invalid/")
                            if(state=="failed")put("errorCode","bindingRejected")
                            if(state=="uncertain")put("errorCode","bindingUncertain")
                        })}
                    }
                    lateinit var view:MiniWebView;var locale=""
                    scenario.onActivity { activity ->
                        val config=Configuration(activity.resources.configuration).apply {setLocales(LocaleList(Locale.forLanguageTag(tag)))}
                        val context=activity.createConfigurationContext(config);locale=context.getString(R.string.mini_locale)
                        view=MiniWebView(context,installed,model.miniPackages,MiniBridge("access","fixture",{"fixture"},host,locale={locale}),openExternal={external+=it})
                        view.settings.textZoom=130
                        val holder=FrameLayout(activity)
                        holder.addView(view,FrameLayout.LayoutParams((320*context.resources.displayMetrics.density).toInt(),ViewGroup.LayoutParams.MATCH_PARENT))
                        activity.setContentView(holder)
                    }
                    fun js(source:String):String {
                        val result=AtomicReference<String>();val done=CountDownLatch(1)
                        scenario.onActivity {view.evaluateJavascript(source){result.set(it);done.countDown()}}
                        assertTrue(done.await(5,TimeUnit.SECONDS));return result.get()
                    }
                    fun await(expression:String) {
                        val end=System.nanoTime()+TimeUnit.SECONDS.toNanos(15)
                        while(System.nanoTime()<end){if(js(expression)=="true")return;Thread.sleep(75)}
                        fail("$tag/$state: $expression")
                    }
                    try {
                        await("!!document.querySelector('[data-testid=zeronews-intro]')")
                        assertEquals(JSONObject.quote(locale),js("document.documentElement.lang"))
                        assertEquals((!hasToken).toString(),js("document.querySelector('details').open"))
                        assertEquals("true",js("document.body.innerText.includes('ZeroNews')"))
                        if(locale!="zh")assertEquals("false",js("/[\\u3400-\\u9fff]/u.test(document.body.textContent)"))
                        assertEquals("true",js("document.documentElement.scrollWidth<=innerWidth+1"))
                        assertEquals("1",js("document.querySelectorAll('.card>button.primary').length"))
                        assertEquals((state=="unavailable").toString(),js("document.querySelector('.card>button.primary').disabled"))
                        js("document.querySelector('details').open=true")
                        await("document.querySelector('details').open")
                        assertEquals("4",js("document.querySelectorAll('.zeronews-benefits>div').length"))
                        assertEquals("true",js("document.querySelector('.zeronews-quota').innerText.includes('1 Mbps')"))
                        assertEquals("true",js("document.documentElement.scrollWidth<=innerWidth+1"))
                        val reads=calls.count{it=="access.status"}
                        js("document.querySelector('.page-heading button').click()")
                        val until=System.nanoTime()+TimeUnit.SECONDS.toNanos(5)
                        while(calls.count{it=="access.status"}<=reads&&System.nanoTime()<until)Thread.sleep(50)
                        assertTrue(calls.count{it=="access.status"}>reads)
                        await("!document.querySelector('.page-heading button').disabled")
                        assertEquals("true",js("document.querySelector('details').open"))
                        assertTrue("Render/refresh must never bind",calls.none{it=="relay.save"})
                        assertTrue("Render must not launch browser",external.isEmpty())
                        if(state=="connected") {
                            js("document.querySelector('.card>button.primary').click()")
                            await("!!document.querySelector('.sheet')")
                            assertEquals("false",js("!!document.querySelector('[data-testid=relay-token]')"))
                            js("document.querySelector('.sheet button.primary').click()")
                            await("!document.querySelector('.sheet')")
                            assertTrue(savedWithOriginalBinding)
                            assertEquals(1,calls.count{it=="relay.save"})
                            if(locale=="zh") {
                                js("document.querySelector('details').open=true;document.querySelector('[data-testid=zeronews-official]').scrollIntoView({block:'center'})")
                                val link=device.wait(Until.findObject(By.text("访问官网")),5000)
                                requireNotNull(link).click()
                                val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5)
                                while(external.isEmpty()&&System.nanoTime()<deadline)Thread.sleep(50)
                                assertEquals(listOf(MiniExternalLinks.ZERO_NEWS_OFFICIAL_SITE),external.toList())
                                assertEquals("true",js("location.hostname==='access.mini.local'"))
                            }
                        }
                        js("document.querySelector('details').open="+(!hasToken)+";scrollTo(0,0)")
                        await("scrollY===0")
                        val rendered=CountDownLatch(1)
                        scenario.onActivity {view.postVisualStateCallback(1,object:WebView.VisualStateCallback(){
                            override fun onComplete(requestId:Long){view.postOnAnimation {rendered.countDown()}}
                        })}
                        assertTrue("WebView draw completed",rendered.await(5,TimeUnit.SECONDS))
                        instrumentation.waitForIdleSync()
                        Thread.sleep(150)
                        device.takeScreenshot(File(instrumentation.targetContext.getExternalFilesDir(null),"zeronews-$tag-$state.png"))
                        rows.put(JSONObject().put("language",locale).put("state",state).put("widthDp",320).put("textZoom",130).put("passed",true))
                    } finally {scenario.onActivity {view.release()}}
                }
                report.put("passed",true)
            } finally {File(instrumentation.targetContext.getExternalFilesDir(null),"zeronews-presentation.json").writeText(report.put("cases",rows).toString(2))}
        }
    }
}
