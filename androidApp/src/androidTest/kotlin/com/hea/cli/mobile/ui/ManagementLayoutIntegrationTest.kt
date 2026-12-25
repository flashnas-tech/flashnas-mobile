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
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.delay
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Existing acceptance administrator; no user creation or password persistence. */
@RunWith(AndroidJUnit4::class)
class ManagementLayoutIntegrationTest {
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
    @Test fun packagedManagementSheetSurvivesRotationAndScrolls() {
        val runtime=(instrumentation.targetContext.applicationContext as AndroidClientApplication).client
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            runBlocking { withTimeout(60000) { while(runtime.currentAccount()==null) delay(100) } }
            requireNotNull(device.wait(Until.findObject(By.text("More")),15000)).click()
            requireNotNull(device.wait(Until.findObject(By.text("Management")),10000)).click()
            await(scenario,"document.body.innerText.includes('用户管理')")
            click(scenario,"用户管理")
            val args=InstrumentationRegistry.getArguments()
            val userA=org.json.JSONObject.quote(requireNotNull(args.getString("acceptanceUserA")))
            val userB=org.json.JSONObject.quote(requireNotNull(args.getString("acceptanceUserB")))
            await(scenario,"document.body.innerText.includes($userA) && document.body.innerText.includes($userB)")
            click(scenario,"添加用户")
            await(scenario,"document.querySelector('.sheet')?.clientHeight>100")
            js(scenario,"(() => {const i=document.querySelector('.sheet input');i.value='rotation-draft';i.dispatchEvent(new Event('input',{bubbles:true}));return true})()")
            try {
                device.setOrientationLeft()
                await(scenario,"innerWidth>innerHeight && document.querySelector('.sheet input')?.value==='rotation-draft'")
                assertEquals("true",js(scenario,"document.documentElement.scrollWidth<=innerWidth+1"))
                js(scenario,"(() => {const s=document.querySelector('.sheet');s.scrollTop=s.scrollHeight;return true})()")
                await(scenario,"(() => {const r=document.querySelector('.sheet .primary').getBoundingClientRect();return r.top>=0&&r.bottom<=innerHeight+1})()")
                device.waitForIdle()
                device.takeScreenshot(File(instrumentation.targetContext.getExternalFilesDir(null),"management-rotation-sheet.png"))
                device.setOrientationNatural()
                await(scenario,"innerWidth<innerHeight && document.querySelector('.sheet input')?.value==='rotation-draft'")
                device.pressBack()
                await(scenario,"!document.querySelector('.sheet') && document.body.innerText.includes('用户管理')")
                device.pressBack()
                await(scenario,"document.body.innerText.includes('登录与安全')")
            } finally { device.setOrientationNatural();device.unfreezeRotation() }
        }
    }
}
