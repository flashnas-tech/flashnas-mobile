package com.hea.cli.mobile.ui

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.hea.cli.mobile.app.AndroidClientApplication
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Actual Compose search and live NAS; requires this run's named fixtures. */
@RunWith(AndroidJUnit4::class)
class NativeSearchIntegrationTest {
    @Test fun realScopesChineseResultNavigationAndHistoryLimit() {
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        val device=UiDevice.getInstance(instrumentation)
        val runtime=(instrumentation.targetContext.applicationContext as AndroidClientApplication).client
        fun click(text:String) = requireNotNull(device.wait(Until.findObject(By.text(text)),15000)).click()
        fun visible(text:String) = assertTrue(text,device.wait(Until.hasObject(By.text(text)),15000))
        fun query(text:String) {
            val input=requireNotNull(device.wait(Until.findObject(By.clazz("android.widget.EditText")),10000))
            input.text=text
            requireNotNull(device.findObject(By.desc("Search"))).click()
            device.waitForIdle()
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            val account=runBlocking {withTimeout(60000) {while(runtime.currentAccount()==null)delay(100);requireNotNull(runtime.currentAccount())}}
            click("Files")
            requireNotNull(device.wait(Until.findObject(By.desc("Search")),15000)).click()
            query("Camera")
            visible("Camera-Test")
            assertFalse(device.hasObject(By.clazz("android.webkit.WebView")))
            click("Camera-Test")
            visible("Camera-Test")
            device.pressBack()
            visible("Camera")
            visible("Camera-Test")
            query("验收正文")
            visible("验收搜索-中文.txt")
            device.takeScreenshot(File(instrumentation.targetContext.getExternalFilesDir(null),"native-chinese-search.png"))
            query("Acceptance-Files")
            visible("Acceptance-Files-Rena")
            query("0079")
            // The editable query itself is not evidence of a media result.
            assertTrue(device.wait(Until.hasObject(By.clazz("android.widget.TextView").textContains("0079")),15000))
            val history=File(account.content.locations.metadata.value,"search-history.json")
            for(index in 0..10) {
                query("history-$index")
                runBlocking {withTimeout(15000) {while(!history.isFile || !history.readText().contains("history-$index"))delay(100)}}
            }
            val terms=org.json.JSONArray(history.readText())
            assertEquals(10,terms.length())
            assertEquals("history-10",terms.getString(0))
            assertFalse((0 until terms.length()).any{terms.getString(it)=="history-0"})
            query("HISTORY-10")
            runBlocking {withTimeout(15000) {while(!history.readText().contains("HISTORY-10"))delay(100)}}
            assertEquals(10,org.json.JSONArray(history.readText()).length())
            click("Cancel")
            visible("Personal space")
        }
    }
}
