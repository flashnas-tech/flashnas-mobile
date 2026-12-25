package com.hea.cli.mobile.ui

import androidx.activity.compose.setContent
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.runtime.*
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.hea.cli.mobile.miniapp.*
import com.hea.cli.mobile.testhost.R
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class MiniDirectoryPresentationTest {
 @Test fun featureCardClickAndLongPressAreSeparate() {
  val i=InstrumentationRegistry.getInstrumentation();val device=UiDevice.getInstance(i)
  var opens=0;var details=0
  ActivityScenario.launch(MainActivity::class.java).use { scenario ->
   scenario.onActivity { a ->a.setContent { ProductTheme {
    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
     MiniFeatureCard("download",null,open={opens++},details={details++})
    }
   }}}
   val title=i.targetContext.getString(R.string.mini_download)
   val card=requireNotNull(device.wait(Until.findObject(By.text(title)),5000))
   assertFalse(device.hasObject(By.desc(i.targetContext.getString(R.string.mobile_mini_details))))
   card.click()
   scenario.onActivity {assertEquals(1,opens);assertEquals(0,details)}
   card.longClick()
   device.waitForIdle()
   scenario.onActivity {assertEquals(1,opens);assertEquals(1,details)}
  }
 }

 @Test fun inlineSearchClearFailureRetryAndDetail() {
  val i=InstrumentationRegistry.getInstrumentation();val device=UiDevice.getInstance(i)
  val metadata=MiniCatalogMetadata("Downloads",mapOf("en" to "Downloads","zh" to "远程下载"),"download","Download files to your NAS",listOf("download"),true,1,emptyList())
  val entry=MiniCatalogEntry("download","release-new","1.0.2","test",metadata)
  var opened:String?=null;var selected by mutableStateOf<String?>(null)
  var calls=0;var fail=true
  ActivityScenario.launch(MainActivity::class.java).use { scenario ->
   scenario.onActivity { a ->a.setContent { ProductTheme {
    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
     FeatureDirectory(search={q->calls++;if(q=="fail" && fail) error("unavailable");MiniCatalogPage(if(q=="missing")emptyList()else listOf(entry),1)},onDetail={selected=it}) {
      item {Text("Local features")};items(20){Text("Feature $it")}
     }
     selected?.let { MiniDetailSheet(it,detail={entry},localVersion={MiniLocalVersion("1.0.1","test",false)},connected=true,open={opened=it},dismiss={selected=null}) }
    }
   }}}
   assertTrue(device.wait(Until.hasObject(By.text("Local features")),5000))
   assertFalse(device.hasObject(By.clazz("android.widget.EditText")))
   scenario.onActivity {assertEquals(0,calls)}
   device.swipe(device.displayWidth/2,device.displayHeight/4,device.displayWidth/2,device.displayHeight*3/4,40)
   val input=requireNotNull(device.wait(Until.findObject(By.clazz("android.widget.EditText")),5000))
   assertEquals(1,device.findObjects(By.clazz("android.widget.EditText")).size)
   assertFalse(device.hasObject(By.text("Hide")))
   assertTrue(input.visibleBounds.height() <= (52*i.targetContext.resources.displayMetrics.density).toInt())
   input.click();input.text="missing"
   assertTrue(device.wait(Until.hasObject(By.text(i.targetContext.getString(R.string.mobile_mini_empty))),5000))
   assertEquals(1,device.findObjects(By.clazz("android.widget.EditText")).size)
   input.text="fail"
   assertTrue(device.wait(Until.hasObject(By.text(i.targetContext.getString(R.string.mobile_feature_search_failed))),5000))
   assertFalse(device.hasObject(By.text(i.targetContext.getString(R.string.mobile_mini_version_failed))))
   scenario.onActivity {fail=false}
   requireNotNull(device.findObject(By.text(i.targetContext.getString(R.string.mobile_retry)))).click()
   assertTrue(device.wait(Until.hasObject(By.text("Download files to your NAS")),5000))
   input.text="download"
   assertTrue(device.wait(Until.hasObject(By.text("Download files to your NAS")),5000))
   assertFalse(device.hasObject(By.textContains("1.0.2")))
   device.takeScreenshot(File(i.targetContext.getExternalFilesDir(null),"inline-results.png"))
   requireNotNull(device.findObject(By.text("Download files to your NAS"))).click()
   val update=i.targetContext.getString(R.string.mobile_mini_update_open)
   assertTrue(device.wait(Until.hasObject(By.text(update)),5000))
   assertTrue(device.hasObject(By.textContains("1.0.1")))
   assertTrue(device.hasObject(By.textContains("1.0.2")))
   assertEquals(2,device.findObjects(By.text("test")).size)
   requireNotNull(device.findObject(By.desc(i.targetContext.getString(R.string.mobile_back)))).click()
   assertTrue(device.wait(Until.hasObject(By.text("download")),5000))
   assertFalse(device.hasObject(By.text(update)))
   requireNotNull(device.findObject(By.desc(i.targetContext.getString(R.string.mobile_search_clear)))).click()
   assertTrue(device.wait(Until.hasObject(By.text("Local features")),5000))
   requireNotNull(device.findObject(By.clazz("android.widget.EditText"))).text="download"
   requireNotNull(device.wait(Until.findObject(By.text("Download files to your NAS")),5000)).click()
   requireNotNull(device.wait(Until.findObject(By.text(update)),5000)).click()
   scenario.onActivity {assertEquals("download",opened)}
   device.pressBack()
   assertTrue(device.wait(Until.gone(By.clazz("android.widget.EditText")),5000))
  }
 }
}
