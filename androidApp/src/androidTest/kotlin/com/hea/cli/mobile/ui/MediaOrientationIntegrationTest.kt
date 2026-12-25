package com.hea.cli.mobile.ui

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.ui.Modifier
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.hea.cli.fs.*
import com.hea.cli.mobile.testhost.R
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class MediaOrientationIntegrationTest {
 @Test fun imageViewerForcesLandscapeAndRestoresOwnerOrientation() {
  val i=InstrumentationRegistry.getInstrumentation();val device=UiDevice.getInstance(i)
  val report=JSONObject().put("passed",false)
  ActivityScenario.launch(MainActivity::class.java).use { s ->
   var original=ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
   var visible by mutableStateOf(true)
   val image=Bitmap.createBitmap(640,360,Bitmap.Config.ARGB_8888).apply {eraseColor(android.graphics.Color.GREEN)}
   val node=FsNode("rotation-fixture",null,"Landscape image",AccessPath("/fixture.jpg"),FsNodeKind.FILE,mimeType="image/jpeg")
   val next=node.copy(id="second", name="Second image")
   var state by mutableStateOf(AppModel.State(preview=node,previewItems=listOf(node,next),previewImage=image))
   fun move(delta: Int) {val index=state.previewItems.indexOfFirst {it.id==state.preview?.id};state.previewItems.getOrNull(index+delta)?.let {state=state.copy(preview=it)}}
   fun waitFor(predicate:(MainActivity)->Boolean) {
    val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(15);var matches=false
    while(!matches&&System.nanoTime()<deadline){s.onActivity {matches=predicate(it)};if(!matches)Thread.sleep(100)}
    assertTrue("Orientation transition",matches)
   }
   try {
    device.setOrientationNatural()
    s.onActivity {a -> original=a.requestedOrientation;val model=ViewModelProvider(a)[AppModel::class.java]
     a.setContent {MaterialTheme {Box(Modifier.safeDrawingPadding()) {if(visible)Preview(state,model,{},close={visible=false},location=rememberFileLocation(null,state,model),move=::move)else Text("Viewer closed")}}}
    }
    var force="";var auto="";s.onActivity {force=it.getString(R.string.mobile_force_landscape);auto=it.getString(R.string.mobile_auto_rotate)}
    report.put("forceLabel",force)
    requireNotNull(device.wait(Until.findObject(By.desc(node.name)),10000)).click()
    device.wait(Until.findObject(By.res("android:id/ok")),1500)?.click()
    device.wait(Until.findObject(By.text("Got it")),1500)?.click()
    Thread.sleep(800); device.waitForIdle()
    var picture=requireNotNull(device.wait(Until.findObject(By.desc(node.name)),5000))
    assertTrue("Fullscreen height",picture.visibleBounds.height() >= device.displayHeight - 4)
    assertTrue("Fullscreen width",picture.visibleBounds.width() >= device.displayWidth - 4)
    device.takeScreenshot(File(i.targetContext.getExternalFilesDir(null),"image-fullscreen-portrait.png"))
    device.click(device.displayWidth/2,device.displayHeight/2)
    assertTrue(device.wait(Until.gone(By.desc(force)),5000))
    device.click(device.displayWidth/2,device.displayHeight/2)
    assertTrue(device.wait(Until.hasObject(By.desc(force)),5000))
    device.swipe(device.displayWidth*4/5,device.displayHeight/2,device.displayWidth/5,device.displayHeight/2,25)
    assertTrue("Swipe next",device.wait(Until.hasObject(By.desc(next.name)),5000))
    device.swipe(device.displayWidth/5,device.displayHeight/2,device.displayWidth*4/5,device.displayHeight/2,25)
    assertTrue("Swipe previous",device.wait(Until.hasObject(By.desc(node.name)),5000))
    device.pressBack()
    device.waitForIdle()
    picture=requireNotNull(device.wait(Until.findObject(By.desc(node.name)),5000))
    assertTrue("Back returns to detail",picture.visibleBounds.height()<device.displayHeight/2)
    report.put("tapFullscreen",true).put("swipeBothDirections",true).put("toggleControls",true).put("backToDetail",true)
    requireNotNull(device.wait(Until.findObject(By.desc(force)),10000)).click()
    waitFor {it.requestedOrientation==ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE&&it.resources.configuration.orientation==Configuration.ORIENTATION_LANDSCAPE}
    assertTrue(device.wait(Until.hasObject(By.text(node.name)),5000))
    Thread.sleep(800); device.waitForIdle()
    picture=requireNotNull(device.wait(Until.findObject(By.desc(node.name)),5000))
    assertTrue("Landscape fills height",picture.visibleBounds.height() >= device.displayHeight - 4)
    assertFalse(image.isRecycled)
    device.takeScreenshot(File(i.targetContext.getExternalFilesDir(null),"image-forced-landscape.png"))
    requireNotNull(device.wait(Until.findObject(By.desc(auto)),5000)).click()
    waitFor {it.requestedOrientation==ActivityInfo.SCREEN_ORIENTATION_FULL_USER}
    requireNotNull(device.wait(Until.findObject(By.desc(force)),5000)).click()
    waitFor {it.requestedOrientation==ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE}
    s.onActivity {visible=false}
    waitFor {it.requestedOrientation==original}
    report.put("passed",true).put("forcedLandscape",true).put("automaticRestored",true).put("exitRestoresPreviousOrientation",true).put("bitmapPreserved",true)
   } finally {device.takeScreenshot(File(i.targetContext.getExternalFilesDir(null),"image-orientation-final.png"));device.dumpWindowHierarchy(File(i.targetContext.getExternalFilesDir(null),"image-orientation-final.xml"));s.onActivity {visible=false};device.unfreezeRotation();File(i.targetContext.getExternalFilesDir(null),"image-orientation.json").writeText(report.toString(2))}
  }
 }
}
