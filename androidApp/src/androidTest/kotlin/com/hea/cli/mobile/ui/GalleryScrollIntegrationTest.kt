package com.hea.cli.mobile.ui

import android.content.Intent
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.hea.cli.mobile.testhost.R
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject
import java.io.File

/** Native media/album scroll container regression after adding the refresh viewport clip. */
@RunWith(AndroidJUnit4::class)
class GalleryScrollIntegrationTest {
 @Test fun mediaPagingFiltersAndAlbumNavigationRemainReachable(): Unit = runBlocking {
  val i=InstrumentationRegistry.getInstrumentation(); val c=i.targetContext; val d=UiDevice.getInstance(i)
  val activity=i.startActivitySync(Intent(c,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
  lateinit var model:AppModel;i.runOnMainSync { model=ViewModelProvider(activity)[AppModel::class.java] }
  val report=JSONObject().put("passed",false)
  val args=InstrumentationRegistry.getArguments()
  val albumName=requireNotNull(args.getString("acceptanceAlbum"))
  val expectedMembers=requireNotNull(args.getString("acceptanceAlbumMembers")).toInt().also { require(it>100) }
  suspend fun ready(){withTimeout(60000){while(model.state.value.busy||model.state.value.account==null||model.state.value.mediaLoading||model.state.value.albumsLoading)delay(100)};d.waitForIdle();i.uiAutomation.clearCache()}
  suspend fun click(text:String, bottom:Boolean=false){ready();requireNotNull(d.wait(Until.findObject(By.text(text)),20000));val nodes=d.findObjects(By.text(text));(if(bottom)nodes.maxBy{it.visibleBounds.top}else nodes.minBy{it.visibleBounds.top}).click();delay(600);ready()}
  fun scroll(direction:Direction){d.wait(Until.hasObject(By.scrollable(true)),10000);d.findObjects(By.scrollable(true)).maxByOrNull { it.visibleBounds.height() }?.fling(direction)}
  try {
   ready();click(c.getString(R.string.mobile_albums),true)
   withTimeout(60000){while(model.state.value.mediaPage<1)delay(100)}
   val first=model.state.value.media.map{it.id}.toSet();assertTrue(first.size>=100)
   withTimeout(180000){while(model.state.value.mediaPage<2){scroll(Direction.DOWN);delay(500);ready()}}
   val after=model.state.value.media;assertTrue(after.map{it.id}.toSet().containsAll(first));assertEquals(after.size,after.map{it.id}.toSet().size)
   report.put("mediaPage",model.state.value.mediaPage).put("uniqueLoadedMedia",after.size)
   click(c.getString(R.string.mobile_grid_all_media));click(c.getString(R.string.mobile_video))
   suspend fun visibleRows() = withContext(Dispatchers.Main) {
    val state = model.state.value
    if (state.mediaFilter != 2) return@withContext null
    val mounted = model.visibleTimeline?.invoke()
    if (mounted == null) return@withContext state.media.takeIf { !state.timelineFilterOnly && state.mediaPage > 0 }
    val (wall, range) = mounted
    if (wall !== model.cachedAlbumTimeline(state, java.time.ZoneId.systemDefault().id)) return@withContext null
    wall.cachedWindow(range.first / wall.windowSize)
   }
   withTimeout(60_000) { while (visibleRows().isNullOrEmpty()) delay(100) }
   val videoRows = requireNotNull(visibleRows())
   assertTrue(videoRows.isNotEmpty())
   assertTrue(videoRows.all { com.hea.cli.mobile.client.ClientMediaFilter.VIDEO.matches(it) })
   report.put("videoWindowRows", videoRows.size).put("timeline", model.state.value.timelineFilterOnly)
   report.put("videoFilterAfterScroll",true)
   var guardedClicks=0
   withTimeout(60000) {
    while(model.state.value.albumPage<1) {
     click(c.getString(R.string.mobile_album_list))
     if(model.state.value.albumPage<1) {
      assertFalse("Busy tap must not select an unloaded empty album page", d.hasObject(By.text(c.getString(R.string.mobile_my_albums))))
      guardedClicks++
     }
    }
   }
   report.put("busyGuardedTabClicks",guardedClicks)
   assertTrue(model.state.value.albums.isNotEmpty())
   report.put("albumCount",model.state.value.albums.size)
   withTimeout(60000){while(!d.hasObject(By.textContains(albumName))){scroll(Direction.DOWN);delay(500);ready()}}
   requireNotNull(d.findObject(By.textContains(albumName))).click();delay(700);ready()
   assertEquals(albumName,model.state.value.album?.name)
   withTimeout(60000){while(model.state.value.mediaPage<1)delay(100)}
   withTimeout(180000){while(model.state.value.mediaMore){scroll(Direction.DOWN);delay(500);ready()}}
   assertEquals(expectedMembers,model.state.value.media.size)
   assertEquals(expectedMembers,model.state.value.media.map{it.id}.toSet().size)
   report.put("albumName",albumName).put("verifiedAlbumMembers",expectedMembers)
   d.takeScreenshot(File(c.getExternalFilesDir(null),"gallery-scroll.png"))
   d.pressBack();ready();assertNull(model.state.value.album)
   assertTrue(model.state.value.albums.any{it.name==albumName})
   click(c.getString(R.string.mobile_files),true);report.put("backToAlbumList",true).put("passed",true)
  } finally {
   report.put("finalAlbumPage",model.state.value.albumPage).put("finalAlbumCount",model.state.value.albums.size).put("finalBusy",model.state.value.busy).put("finalAlbumLoadFailed",model.state.value.albumsLoadFailed)
   val runtime=(c.applicationContext as com.hea.cli.mobile.app.AndroidClientApplication).client
   runCatching { com.hea.cli.mobile.client.AndroidServerClient(runtime).albums(1) }.onSuccess { report.put("directServerAlbumCount",it.items.size) }.onFailure { report.put("directServerErrorType",it.javaClass.simpleName) }
   if(!report.getBoolean("passed")) d.takeScreenshot(File(c.getExternalFilesDir(null),"gallery-scroll-failed.png"));File(c.getExternalFilesDir(null),"gallery-scroll.json").writeText(report.toString(2));i.runOnMainSync{activity.finish()}}
 }
}
