package com.hea.cli.mobile.ui

import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.hea.cli.common.scope.*
import com.hea.cli.common.session.*
import com.hea.cli.common.routing.Endpoint
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.client.valueOrThrow
import com.hea.cli.mobile.task.AndroidTaskScheduler
import com.hea.cli.protocol.common.*
import com.hea.cli.mobile.testhost.R
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.ServerSocket
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.Executors
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Actual product Compose actions + scoped loopback RPC fixture. No user's NAS or gallery writes. */
@RunWith(AndroidJUnit4::class)
class PreviewPathPresentationTest {
 @Test fun previewMenuAndCompactPath(): Unit = runBlocking {
  val instrumentation=InstrumentationRegistry.getInstrumentation()
  val context=instrumentation.targetContext
  val runtime=(context.applicationContext as AndroidClientApplication).client
  
  val previous=runtime.registry.selected().valueOrThrow()
  check(runtime.currentAccount()==null) { "Do not interrupt active accounts" }
  val scope=AccountScope(ServerIdentity("preview-path-${UUID.randomUUID()}"),"f1e2d3")
  val account=AccountRecord(scope,UserIdentity(scope.userId,"fixture-user"))
  val root="/spaces/sp_${scope.userId}/files"
  val names=listOf("A-permanent.txt","B-recycle.txt","C-unsupported.txt")
  val hostRoot="/spaces/sp_host_root/files"
  val publicRoot="/spaces/sp_public/files"
  val personalGrant="$root/工作/资料"
  val publicGrant="$publicRoot/团队/文档"
  val publicGrant2="$publicRoot/项目/文档"
  val directGrant="$hostRoot/Users/Fixture"
  val childName="子目录 %20"
  val physicalDevice="Physical fixture device"
  val logicalVolume="Logical fixture %20"
  val catalogPhase=AtomicReference("full")
  val catalogFailure=AtomicBoolean(true)
  // Immutable directory facts; unlike the old fixture each location matches its requested parent.
  val directoryFacts=buildMap<String,List<Pair<String,Boolean>>> {
   listOf(root,"$root/Alpha %20","$root/Alpha %20/Beta",
       "$root/Alpha %20/Beta/Current directory with a long readable name").forEach {path ->
    put(path,names.map {it to false})
   }
   put(hostRoot,listOf("Users" to true));put("$hostRoot/Users",listOf("Fixture" to true))
   listOf(personalGrant,publicGrant,publicGrant2,directGrant).forEach {path ->
    put(path,listOf(childName to true,"root-marker.txt" to false))
    put("$path/$childName",listOf("child-marker.txt" to false))
   }
  }
  fun target(path:String):JSONObject {
   val parts=path.removePrefix("/spaces/").split("/files",limit=2)
   require(parts.size==2)
   return JSONObject().put("spaceId",parts[0]).put("path",parts[1].removePrefix("/"))
  }
  fun logicalPath(value:JSONObject):String = "/spaces/${value.getString("spaceId")}/files" +
      value.getString("path").let {if(it.isEmpty()) "" else "/$it"}
  fun space(id:String,name:String,kind:String,relative:String,writable:Boolean=true)=JSONObject().put("spaceId",id)
      .put("name",name).put("kind",kind).put("writable",writable).put("roots",JSONArray().put(relative))
  fun spaces():JSONObject {
   val phase=catalogPhase.get()
   val unknown=phase=="unknown"
   val limited=phase=="restricted" || unknown
   val entries=JSONArray().put(space("sp_${scope.userId}","Personal fixture",if(unknown) "future" else "personal",if(limited) "工作/资料" else ""))
   if(phase!="public-absent") {
    val entry=space("sp_public","Public fixture","public","团队/文档",writable=phase!="public-readonly")
    if(phase=="public-multiple") entry.put("roots",JSONArray().put("团队/文档").put("项目/文档"))
    if(phase=="public-empty-roots") entry.put("roots",JSONArray())
    entries.put(entry)
   }
   entries.put(space("sp_host_root",if(phase=="full") "Host fixture" else logicalVolume,"direct",if(phase=="full") "" else "Users/Fixture"))
   return JSONObject().put("spaces",entries)
  }
  fun storageDevices():JSONObject = JSONObject().put("devices",if(catalogPhase.get()=="devices") JSONArray().put(
      JSONObject().put("deviceId","fixture-volume").put("name",physicalDevice).put("totalBytes",10000).put("availableBytes",4000)
          .put("entries",JSONArray().put(JSONObject().put("name","unparsed entry name")
              .put("target",target(directGrant)).put("writable",true)))) else JSONArray())
  class HeldResponse(val name:String,val method:String,val path:String?,val result:String,val error:String?=null) {
   val claimed=AtomicBoolean(false)
   val entered=CountDownLatch(1)
   val release=CountDownLatch(1)
   val completed=CountDownLatch(1)
   val transport=AtomicReference("pending")
   val failure=AtomicReference<String?>(null)
  }
  val heldResponses=CopyOnWriteArrayList<HeldResponse>()
  val responseLock=Any()
  var activeResponses:List<HeldResponse> = emptyList()
  val fixtureFailures=CopyOnWriteArrayList<String>()
  val fixtureClosing=AtomicBoolean(false)
  val calls=CopyOnWriteArrayList<Pair<String,JSONObject>>()
  val socket=ServerSocket(0,16,java.net.InetAddress.getByName("127.0.0.1"))
  val threads=Executors.newCachedThreadPool()
  val clients=CopyOnWriteArrayList<java.net.Socket>()
  val trace=File(context.getExternalFilesDir(null),"preview-path-${System.currentTimeMillis()}")
  val report=JSONObject().put("passed",false).put("device",android.os.Build.MODEL)
      .put("coverageLimit","UI grant/absent/multiple/readonly/unknown menus, catalog failure page return, device chain and separate model owner checks; notification route Intent injection is not an OS click; one catalog-before-directory barrier; no busy admission, old-request finally barriers, offline, real server permissions or Windows execution")
  fun step(s:String) {File("$trace.txt").appendText("${android.os.SystemClock.elapsedRealtime()} $s\n")}
  fun file(path:String,directory:Boolean=false)=JSONObject().put("itemId",path).put("name",path.substringAfterLast('/'))
   .put("kind",if(directory) "directory" else "file").put("size",if(directory) 0 else 12)
   .put("location",target(path)).put("times",JSONObject().put("modifiedAt",1000))
  val pagination=JSONObject().put("page",1).put("perPage",100).put("hasMore",false)
  val server=JSONObject().put("deviceId",scope.server.deviceId).put("displayName","File fixture NAS")
   .put("brandId","recalquera").put("channel","test").put("serverVersion","fixture")
  threads.submit {
   while(!socket.isClosed) {
    val client=try {socket.accept()} catch(_:Exception) {break};clients.add(client)
    threads.submit {
     var held:HeldResponse?=null
     try {client.use {
      val input=it.getInputStream().buffered()
      fun line():String? {
       val bytes=java.io.ByteArrayOutputStream()
       while(true) {val byte=input.read();if(byte<0)return null;if(byte==10)break;if(byte!=13)bytes.write(byte)}
       return bytes.toString(Charsets.US_ASCII.name())
      }
      val requestLine=line() ?: return@use
      if(requestLine.startsWith("GET ")) {it.getOutputStream().apply {write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray());flush()};return@use}
      var length=0
      while(true) {val header=line() ?: return@use;if(header.isEmpty())break
       if(header.startsWith("Content-Length:",true))length=header.substringAfter(':').trim().toInt()}
      require(length in 0..1_048_576)
      val body=ByteArray(length);var read=0
      while(read<length) {val n=input.read(body,read,length-read);if(n<0)return@use;read+=n}
      val req=JSONObject(body.toString(Charsets.UTF_8));val method=req.getString("method");val p=req.optJSONObject("params") ?: JSONObject()
      calls+=method to p;step("rpc:$method");var error:String?=null
      val plan=synchronized(responseLock) {
       val matched=activeResponses.singleOrNull {candidate -> candidate.method==method &&
           (candidate.path==null || logicalPath(p.getJSONObject("target"))==candidate.path)}
       if(matched!=null && !matched.claimed.compareAndSet(false,true)) {
        val duplicate="duplicate_held_request:${matched.name}"
        fixtureFailures.add(duplicate)
        throw IllegalStateException(duplicate)
       }
       matched
      }
      held=plan // Only the claiming handler owns transport/entered/completed state.
      val result=if(plan!=null) {
       error=plan.error;JSONObject(plan.result)
      } else when(method) {
       "facade.bootstrap" -> JSONObject().put("server",server).put("setup",JSONObject().put("initialized",true).put("registrationAllowed",false))
       "facade.refreshSession" -> JSONObject().put("context",JSONObject().put("server",server)
        .put("user",JSONObject().put("userId",scope.userId).put("userName","fixture-user").put("needChangePassword",false)).put("personalRoot",root))
        .put("session",JSONObject().put("accessToken","fixture-token").put("expiresAt",System.currentTimeMillis()+300000))
       "storage.readdir" -> {
        val requested=logicalPath(p.getJSONObject("target"))
        val rows=directoryFacts[requested]
        if(rows==null)error="NOT_FOUND"
        JSONObject().put("files",JSONArray(rows.orEmpty().map {(name,directory) -> file("$requested/$name",directory)})).put("pagination",pagination)
       }
       "storage.stat" -> logicalPath(p.getJSONObject("target")).let {file(it,directoryFacts.containsKey(it))}
       "gallery.media", "gallery.list" -> JSONObject().put("items",JSONArray()).put("albums",JSONArray()).put("pagination",pagination)
       "storage.spaces" -> {if(catalogFailure.get())error="OPERATION_FAILED";spaces()}
       "facade.storageDevices" -> storageDevices()
       else -> JSONObject()
      }
      val response=JSONObject().put("jsonrpc","2.0").put("id",req.get("id"))
      if(error==null)response.put("result",result) else response.put("error",JSONObject().put("code",if(error=="PERMISSION_DENIED")1002 else 1006)
       .put("message",error).put("data",JSONObject().put("code",error)))
      val bytes=response.toString().toByteArray()
      // Freeze the entire response, including RPC ID, before notifying the controller.
      if(plan!=null) {
       plan.transport.set("waiting");plan.entered.countDown();step("gate_entered:${plan.name}")
       check(plan.release.await(45,TimeUnit.SECONDS)) {"held_response_timeout:${plan.name}"}
       step("gate_released:${plan.name}")
      }
      it.getOutputStream().apply {write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray());write(bytes);flush()}
      plan?.transport?.set("sent") // Transport evidence only, not client consumption/finally.
     }} catch(e:Exception) {
      val failure="${e.javaClass.simpleName}:${e.message}"
      if(held!=null && !fixtureClosing.get()) {
       held?.failure?.compareAndSet(null,failure);fixtureFailures.add(failure)
      }
      held?.transport?.set(if(fixtureClosing.get()) "closed" else "failed")
      step("fixture:$failure")
     } finally {held?.completed?.countDown()}
    }
   }
  }
  val device=UiDevice.getInstance(instrumentation)
  fun label(id:Int)=context.getString(id)
  fun clickText(text:String) {
   device.waitForIdle(1500);instrumentation.uiAutomation.clearCache()
   check(device.wait(Until.hasObject(By.text(text)),8000)) {"Missing text: $text"}
   val node=device.findObjects(By.text(text)).last();step("click:$text:${node.visibleBounds}");node.click()
  }
  fun clickEnabled(text:String) {
   val node=requireNotNull(device.wait(Until.findObject(By.text(text).enabled(true)),10000)) {"No enabled action: $text"}
   step("click_enabled:$text:${node.visibleBounds}");node.click()
  }
  fun iconNear(id:Int,name:String) {
   check(device.wait(Until.hasObject(By.text(name)),8000)) {"Missing row: $name"}
   val rect=device.findObject(By.text(name)).visibleBounds
   val icon=device.findObjects(By.desc(label(id))).minByOrNull {kotlin.math.abs(it.visibleBounds.centerY()-rect.centerY())}
   check(icon!=null) {"Missing icon: ${label(id)}"};icon.click()
  }
  try {
   if(previous!=null)runtime.registry.select(null).valueOrThrow()
   ActivityScenario.launch(MainActivity::class.java).use {scenario ->
    lateinit var model:AppModel
    scenario.onActivity {model=ViewModelProvider(it)[AppModel::class.java]}
    suspend fun ready() {
     withTimeout(15000) {while(!model.state.value.legalReady||model.state.value.busy||model.restoringAccount||
       model.state.value.navigationLoading||model.state.value.filesLoading||model.state.value.mediaLoading)delay(20)}
     instrumentation.waitForIdleSync();device.waitForIdle(1500);instrumentation.uiAutomation.clearCache()
    }
    fun clickCatalogRetry() {
     val selector=By.text(label(R.string.mobile_retry)).enabled(true)
     check(device.wait(Until.hasObject(selector),8000)) {"Missing catalog retry"}
     instrumentation.uiAutomation.clearCache()
     val actions=device.findObjects(selector)
     check(actions.size==1) {"Ambiguous catalog retry: ${actions.size}"}
     actions.single().click()
    }
    fun clickUniqueIcon(id:Int) {
     val selector=By.desc(label(id)).enabled(true)
     check(device.wait(Until.hasObject(selector),5000)) {"Missing action: ${label(id)}"}
     instrumentation.uiAutomation.clearCache()
     val buttons=device.findObjects(selector)
     check(buttons.size==1) {"Expected one action: ${label(id)} (${buttons.size})"}
     buttons.single().click()
    }
    fun clickBottomTab(id:Int) {
     check(device.wait(Until.hasObject(By.text(label(id)).enabled(true)),5000))
     val node=requireNotNull(device.findObjects(By.text(label(id)).enabled(true)).maxByOrNull {it.visibleBounds.bottom})
     check(node.visibleBounds.centerY()>device.displayHeight/2) {"Expected compact bottom tab: ${label(id)}"}
     node.click()
    }
    suspend fun snapshot(name:String) {
     device.dumpWindowHierarchy(File("$trace-$name.xml"))
     val result=CompletableDeferred<android.graphics.Bitmap>()
     scenario.onActivity {activity ->
      val view=activity.window.decorView
      val bitmap=android.graphics.Bitmap.createBitmap(view.width,view.height,android.graphics.Bitmap.Config.ARGB_8888)
      android.view.PixelCopy.request(activity.window,bitmap,{ code ->
       if(code==android.view.PixelCopy.SUCCESS)result.complete(bitmap)
       else {bitmap.recycle();result.completeExceptionally(IllegalStateException("pixel_copy_$code"))}
      },android.os.Handler(android.os.Looper.getMainLooper()))
     }
     val bitmap=result.await();File("$trace-$name.png").outputStream().use {bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)};bitmap.recycle()
    }
    try {
    ready()
    if(!model.state.value.consentAccepted) {scenario.onActivity {model.acceptConsent {}};ready()}
    check(runtime.networks.current().localNetworkAvailable) { "Fixture requires local networking" }
    val ref=runtime.saveCredential(scope,"fixture-token").valueOrThrow()
    runtime.endpoints.replace(scope.server,listOf(Endpoint("fixture",scope.server,ServiceEntry("http://127.0.0.1:${socket.localPort}",AccessKind.LOCAL_NETWORK)))).valueOrThrow()
    runtime.activate(SavedSession(account,ref,System.currentTimeMillis()+300000)).valueOrThrow()
    val checks=JSONArray();report.put("checks",checks)
    fun verified(name:String) {checks.put(name);step(name)}
    suspend fun verifyInitialCatalogFailure() {
     scenario.onActivity {model.restoreAccount(false)};ready()
     assertEquals(scope,model.state.value.account?.scope);assertNull(model.state.value.error)
     assertTrue(model.state.value.navigationFailed);assertEquals("",model.state.value.directory)
     assertEquals(0,calls.count {it.first=="storage.readdir"})
     assertTrue(calls.any {it.first=="gallery.media"});assertTrue(model.state.value.mediaPage>0)
     assertTrue(device.hasObject(By.text(label(R.string.mobile_search_location_failed))))
     snapshot("catalog-first-failure")
     verified("catalog_first_failure_preserves_account_and_media_without_guessing_directory")
     val firstCatalogCount=calls.count {it.first=="storage.spaces"}
     val failedSession=model.state.value.activeSession
     clickBottomTab(R.string.mobile_albums);ready()
     clickText(label(R.string.mobile_grid_all_media))
     assertTrue(device.wait(Until.hasObject(By.text(label(R.string.mobile_video))),5000))
     assertTrue(device.hasObject(By.text(label(R.string.mobile_favorites))))
     assertTrue(device.hasObject(By.text(label(R.string.mobile_photos))))
     device.pressBack();ready()
     assertTrue(device.hasObject(By.text(label(R.string.mobile_no_photos))))
     assertFalse(model.state.value.mediaLoadFailed)
     snapshot("catalog-failure-albums")
     clickBottomTab(R.string.mobile_files);ready()
     assertTrue(device.hasObject(By.text(label(R.string.mobile_search_location_failed))))
     clickUniqueIcon(R.string.mobile_transfers);ready()
     assertTrue(device.hasObject(By.text(label(R.string.mobile_transfers))))
     assertTrue(device.hasObject(By.text(label(R.string.mobile_empty))))
     assertTrue(model.state.value.tasks.isEmpty())
     snapshot("catalog-failure-tasks")
     clickUniqueIcon(R.string.mobile_back);ready()
     assertTrue(device.hasObject(By.text(label(R.string.mobile_search_location_failed))))
     assertTrue(model.state.value.navigationFailed);assertEquals("",model.state.value.directory)
     assertEquals(scope,model.state.value.account?.scope);assertEquals(failedSession,model.state.value.activeSession)
     assertNull(model.state.value.error)
     assertEquals(firstCatalogCount,calls.count {it.first=="storage.spaces"})
     assertEquals(0,calls.count {it.first=="storage.readdir"})
     verified("ui_catalog_failure_allows_albums_and_empty_task_page_return_without_directory_or_catalog_reads")
     catalogFailure.set(false);clickCatalogRetry();ready()
     withTimeout(10000) {while(model.state.value.files.size!=3)delay(20)}
     assertEquals(firstCatalogCount+1,calls.count {it.first=="storage.spaces"})
     assertEquals(root,model.state.value.directory)
     assertTrue(calls.filter {it.first=="storage.readdir"}.all {logicalPath(it.second.getJSONObject("target"))==root})
     verified("catalog_first_retry_reads_only_the_real_initial_root")
    }
    verifyInitialCatalogFailure()
    suspend fun verifyPreviewAndCompactPath() {
     suspend fun openPath(path:String) {scenario.onActivity {model.files(path)};ready()}
     val deep="$root/Alpha %20/Beta/Current directory with a long readable name"
     openPath(deep)
     clickText("…")
     assertTrue(device.wait(Until.hasObject(By.text("Alpha %20")),5000))
     assertTrue(device.hasObject(By.text("Beta")))
     verified("compact_path_expands_all_literal_segments")
     clickText("Alpha %20");ready()
     assertEquals("$root/Alpha %20",model.state.value.directory)
     verified("ancestor_navigation_preserves_percent_literal")
     openPath(deep)
     snapshot("compact")
     val pathBar=requireNotNull(device.wait(Until.findObject(By.desc(label(R.string.mobile_directory_path))),5000))
     requireNotNull(pathBar.findObject(By.text("Current directory with a long readable name"))).click()
     assertTrue(device.wait(Until.hasObject(By.text("Beta")),5000))
     clickText("Beta");ready()
     assertEquals("$root/Alpha %20/Beta",model.state.value.directory)
     scenario.onActivity {model.backFiles()};ready()
     assertEquals("$root/Alpha %20",model.state.value.directory)
     verified("current_name_opens_levels_and_back_is_one_level")
     val sample=model.state.value.files.first().copy(
         path=com.hea.cli.fs.AccessPath("$root/Alpha %20/Beta/sample.txt"))
     scenario.onActivity {model.preview(sample,PreviewOrigin.MEDIA)};ready()
     if(!device.hasObject(By.text(label(R.string.mobile_more)))) UiScrollable(UiSelector().scrollable(true)).scrollIntoView(UiSelector().text(label(R.string.mobile_more)))
     clickText(label(R.string.mobile_more))
     assertTrue(device.wait(Until.hasObject(By.text(label(R.string.mobile_open_containing_folder))),5000))
     assertTrue(device.hasObject(By.text(label(R.string.mobile_rename))))
     assertTrue(device.hasObject(By.text(label(R.string.mobile_trash))))
     assertFalse(device.hasObject(By.text(label(R.string.mobile_delete_permanently))))
     assertFalse(device.hasObject(By.text(label(R.string.mobile_details))))
     snapshot("gallery-menu")
     verified("gallery_menu_has_three_actions_without_file_extras")
     clickEnabled(label(R.string.mobile_open_containing_folder));ready()
     assertEquals("$root/Alpha %20/Beta",model.state.value.directory)
     assertNull(model.state.value.preview)
     assertFalse(model.state.value.documentsOnly)
     verified("gallery_opens_actual_containing_folder")
     iconNear(R.string.mobile_more,"A-permanent.txt")
     assertTrue(device.wait(Until.hasObject(By.text(label(R.string.mobile_delete_permanently))),5000))
     assertTrue(device.hasObject(By.text(label(R.string.mobile_details))))
     assertFalse(device.hasObject(By.text(label(R.string.mobile_open_containing_folder))))
     device.pressBack()
     verified("file_menu_remains_separate")
     val directSample=sample.copy(path=com.hea.cli.fs.AccessPath("/spaces/sp_host_root/files/Users/Fixture/sample.txt"))
     scenario.onActivity {model.preview(directSample,PreviewOrigin.MEDIA)};ready()
     if(!device.hasObject(By.text(label(R.string.mobile_more)))) UiScrollable(UiSelector().scrollable(true)).scrollIntoView(UiSelector().text(label(R.string.mobile_more)))
     clickText(label(R.string.mobile_more))
     clickEnabled(label(R.string.mobile_open_containing_folder));ready()
     assertEquals("/spaces/sp_host_root/files",model.state.value.root)
     assertEquals("/spaces/sp_host_root/files/Users/Fixture",model.state.value.directory)
     val crumb=device.wait(Until.findObject(By.desc(label(R.string.mobile_directory_path))),5000)
     assertNotNull(crumb)
     assertNull(crumb!!.findObject(By.text(label(R.string.mobile_personal_space))))
     verified("direct_storage_navigation_has_no_personal_prefix")
     clickText("…")
     assertTrue(device.wait(Until.hasObject(By.text("Host fixture")),5000))
     clickText("Host fixture");ready()
     assertEquals("/spaces/sp_host_root/files",model.state.value.directory)
     verified("direct_root_is_selectable_from_path_levels")
     openPath("/spaces/sp_host_root/files/Users")
     val oneLevelCrumb=requireNotNull(device.wait(Until.findObject(By.desc(label(R.string.mobile_directory_path))),5000))
     assertNull(oneLevelCrumb.findObject(By.text(label(R.string.mobile_personal_space))))
     snapshot("direct-one-level-collapsed")
     requireNotNull(oneLevelCrumb.findObject(By.text("…"))) {"Direct child must expose its folded volume"}.click()
     assertTrue(device.wait(Until.hasObject(By.text("Host fixture")),5000))
     snapshot("direct-one-level")
     clickText("Host fixture");ready()
     assertEquals("/spaces/sp_host_root/files",model.state.value.directory)
     verified("direct_first_child_exposes_folded_volume_and_navigates_to_it")
     // This is a model receipt/session assertion, separate from UI presentation ownership.
     // No visible preview may start a competing catalog request while the receipt is captured.
     assertNull(model.state.value.preview)
     val oldSession=requireNotNull(model.state.value.activeSession)
     val oldLocation=withContext(Dispatchers.Main) {model.fileLocation(sample,oldSession)}
     assertNotNull(oldLocation.location)
     assertEquals("$root/Alpha %20/Beta",oldLocation.location?.directoryPath)
     runtime.activate(SavedSession(account,ref,System.currentTimeMillis()+300000)).valueOrThrow()
     var acceptedBeforeUi=true
     withContext(Dispatchers.Main) {acceptedBeforeUi=model.openContainingFolder(oldLocation) {true}}
     assertFalse(acceptedBeforeUi)
     verified("old_receipt_rejected_before_ui_receives_new_session")
     scenario.onActivity {model.restoreAccount(false)};ready()
     var accepted=true
     withContext(Dispatchers.Main) {accepted=model.openContainingFolder(oldLocation) {true}}
     assertFalse(accepted)
     verified("old_receipt_cannot_navigate_new_session")
    }
    verifyPreviewAndCompactPath()
    // New grant-navigation cases use the same real product; catalog/session changes below are fixture preparation.
    fun readdirTargets(from:Int=0):List<String> = calls.drop(from).filter {it.first=="storage.readdir"}
        .map {logicalPath(it.second.getJSONObject("target"))}
    fun pathBar():UiObject2 = requireNotNull(device.wait(Until.findObject(By.desc(label(R.string.mobile_directory_path))),5000))
    fun clickTop(text:String) {
     check(device.wait(Until.hasObject(By.text(text).enabled(true)),5000)) {"Missing top control: $text"}
     val candidates=device.findObjects(By.text(text).enabled(true))
     requireNotNull(candidates.minByOrNull {it.visibleBounds.top}).click()
    }
    fun clickLevel(text:String) {
     check(device.wait(Until.hasObject(By.text(label(R.string.mobile_directory_path))),5000))
     val heading=device.findObjects(By.text(label(R.string.mobile_directory_path))).maxByOrNull {it.visibleBounds.bottom}!!
     val candidates=device.findObjects(By.text(text).enabled(true)).filter {it.visibleBounds.centerY()>heading.visibleBounds.bottom}
     check(candidates.size==1) {"Expected one path level below sheet heading: $text (${candidates.size})"}
     candidates.single().click()
    }
    fun clickBack() {
     clickUniqueIcon(R.string.mobile_back)
    }
    suspend fun reloadCatalog(phase:String) {
     catalogPhase.set(phase)
     runtime.activate(SavedSession(account,ref,System.currentTimeMillis()+300000)).valueOrThrow()
     scenario.onActivity {model.restoreAccount(false)};ready()
     assertFalse(model.restoreFailed);assertNull(model.state.value.error)
    }
    suspend fun prepareRoot(path:String) {
     // Setup only. Subsequent directory/menu/device actions must use actual UI controls.
     var accepted=false
     scenario.onActivity {val current=model.state.value;accepted=model.root(current.roots.single {it.path==path},current)}
     assertTrue(accepted);ready();assertEquals(path,model.state.value.directory)
    }
    fun assertReadBoundary(from:Int,boundary:String) {
     val targets=readdirTargets(from)
     assertTrue("Expected real directory read",targets.isNotEmpty())
     assertTrue("Unexpected fixture directory: $targets",targets.all {it==boundary || it.startsWith("$boundary/")})
    }
    val personalLabel=label(R.string.mobile_personal_space)+" / 工作 / 资料"
    val publicLabel=label(R.string.mobile_public_space)+" / 团队 / 文档"
    val publicLabel2=label(R.string.mobile_public_space)+" / 项目 / 文档"
    fun activeWindowId():Int = requireNotNull(instrumentation.uiAutomation.rootInActiveWindow).let { node ->
     try {node.windowId} finally {node.recycle()}
    }
    suspend fun awaitSpaceMenu(previousWindow:Int,expectedLabel:String) {
     // Popup owns a new accessibility window; do not assume underlying windows remain exposed.
     withTimeout(5000) {while(true) {
      instrumentation.uiAutomation.clearCache()
      val popup=instrumentation.uiAutomation.rootInActiveWindow
      val opened=if(popup==null) false else try {
       popup.windowId!=previousWindow && popup.findAccessibilityNodeInfosByText(expectedLabel).let { nodes ->
        try {nodes.any {it.text?.toString()==expectedLabel && it.isEnabled}} finally {nodes.forEach {it.recycle()}}
       }
      } finally {popup.recycle()}
      if(opened)break
      delay(20)
     }}
    }
    suspend fun assertMenuDoesNotRead(currentLabel:String,expectedLabel:String) {
     val beforeCatalog=calls.count {it.first=="storage.spaces"}
     val beforeReads=readdirTargets().size
     val sourceWindow=activeWindowId()
     clickTop(currentLabel);awaitSpaceMenu(sourceWindow,expectedLabel)
     assertEquals(beforeCatalog,calls.count {it.first=="storage.spaces"})
     assertEquals(beforeReads,readdirTargets().size)
    }
    fun assertOptionalReadsWithin(from:Int,boundary:String) {
     // Cached roots may have no HTTP reads. Actual directory state is asserted separately.
     assertTrue(readdirTargets(from).all {it==boundary || it.startsWith("$boundary/")})
    }
    suspend fun verifySpaceMenus() {
     for(phase in listOf("public-absent","public-empty-roots")) {
      reloadCatalog(phase);prepareRoot(root)
      val currentLabel=label(R.string.mobile_personal_space)
      val sourceWindow=activeWindowId()
      val beforeCatalog=calls.count {it.first=="storage.spaces"};val beforeReads=readdirTargets().size
      clickTop(currentLabel);awaitSpaceMenu(sourceWindow,currentLabel)
      val popup=requireNotNull(instrumentation.uiAutomation.rootInActiveWindow)
      try {
       assertNotEquals(sourceWindow,popup.windowId)
       val publicNodes=popup.findAccessibilityNodeInfosByText(label(R.string.mobile_public_space))
       try {assertTrue(publicNodes.isEmpty())} finally {publicNodes.forEach {it.recycle()}}
      } finally {popup.recycle()}

      assertFalse(model.state.value.roots.any {it.path.startsWith("$publicRoot/") || it.path==publicRoot})
      snapshot("space-menu-$phase")
      device.pressBack();ready();assertEquals(root,model.state.value.directory)
      assertEquals(beforeCatalog,calls.count {it.first=="storage.spaces"})
      assertEquals(beforeReads,readdirTargets().size)
      verified("ui_space_menu_${phase}_hides_public_after_positive_menu_open")
     }
     reloadCatalog("public-multiple");prepareRoot(root)
     assertMenuDoesNotRead(label(R.string.mobile_personal_space),publicLabel)
     assertTrue(device.hasObject(By.text(publicLabel2)))
     snapshot("space-menu-multiple")
     var selectedReads=calls.size
     clickEnabled(publicLabel);ready();assertEquals(publicGrant,model.state.value.directory)
     assertEquals(publicGrant,model.state.value.navigationRoot)
     clickText(childName);ready();assertEquals("$publicGrant/$childName",model.state.value.directory)
     clickBack();ready();assertEquals(publicGrant,model.state.value.directory)
     assertOptionalReadsWithin(selectedReads,publicGrant)
     clickText(childName);ready();assertEquals("$publicGrant/$childName",model.state.value.directory)
     // Source preparation only: leave A with a child as its last visited location.
     // The subsequent selection of B then A is actual menu UI, not a full UI exit journey.
     prepareRoot(root)
     assertMenuDoesNotRead(label(R.string.mobile_personal_space),publicLabel2)
     selectedReads=calls.size
     clickEnabled(publicLabel2);ready();assertEquals(publicGrant2,model.state.value.directory)
     assertEquals(publicGrant2,model.state.value.navigationRoot)
     assertEquals(com.hea.cli.mobile.client.ClientSpaceKind.PUBLIC,model.state.value.fileBoundary?.kind)
     assertOptionalReadsWithin(selectedReads,publicGrant2)
     assertMenuDoesNotRead(publicLabel2,publicLabel)
     selectedReads=calls.size
     clickEnabled(publicLabel);ready();assertEquals(publicGrant,model.state.value.directory)
     assertEquals(publicGrant,model.state.value.navigationRoot)
     assertOptionalReadsWithin(selectedReads,publicGrant)
     verified("ui_multiple_public_roots_with_same_leaf_remain_distinct_and_enter_selected_root")
     reloadCatalog("public-readonly");prepareRoot(root)
     assertMenuDoesNotRead(label(R.string.mobile_personal_space),publicLabel)
     selectedReads=calls.size
     clickEnabled(publicLabel);ready();assertEquals(publicGrant,model.state.value.directory)
     assertFalse(model.state.value.roots.single {it.path==publicGrant}.writable)
     clickText(childName);ready();assertEquals("$publicGrant/$childName",model.state.value.directory)
     clickBack();ready();assertEquals(publicGrant,model.state.value.directory)
     assertEquals(publicGrant,model.state.value.navigationRoot)
     assertOptionalReadsWithin(selectedReads,publicGrant)
     snapshot("space-menu-readonly-browse")
     verified("ui_readonly_public_root_remains_browsable_without_claiming_write_permission")
    }
    verifySpaceMenus()
    suspend fun verifyCatalogDirectoryInterleaving() {
     // Model setup selects the grant; subsequent descent and path checks use real UI.
     reloadCatalog("restricted");prepareRoot(personalGrant)
     clickText(childName);ready()
     val inflightPath="$personalGrant/$childName"
     val beforeInflight=model.state.value
     assertEquals(inflightPath,beforeInflight.directory);assertEquals(personalGrant,beforeInflight.navigationRoot)
     assertFalse(beforeInflight.documentsOnly);assertFalse(beforeInflight.localFileSource)
     val marker="catalog-inflight-${UUID.randomUUID()}.txt"
     val narrowCatalog=spaces().also {it.getJSONArray("spaces").getJSONObject(0)
         .put("roots",JSONArray().put("工作/资料/$childName"))}
     val directoryResponse=JSONObject().put("files",JSONArray().put(file("$inflightPath/$marker")))
         .put("pagination",pagination)
     val catalogPlan=HeldResponse("catalog-during-directory","storage.spaces",null,narrowCatalog.toString())
     val directoryPlan=HeldResponse("directory-during-catalog","storage.readdir",inflightPath,directoryResponse.toString())
     val plans=listOf(catalogPlan,directoryPlan)
     heldResponses.addAll(plans)
     synchronized(responseLock) {
      check(activeResponses.isEmpty()) {"Another response plan is still armed"}
      activeResponses=plans
     }
     val inflightCalls=calls.size
     try {
      withTimeout(30000) {
       runtime.activate(SavedSession(account,ref,System.currentTimeMillis()+300000)).valueOrThrow()
       scenario.onActivity {model.restoreAccount(false)}
       withTimeout(10000) {while(plans.any {it.entered.count!=0L} ||
           !model.state.value.navigationLoading || !model.state.value.filesLoading)delay(20)}
       val waiting=model.state.value
       assertEquals(inflightPath,waiting.directory);assertEquals(beforeInflight.files,waiting.files)
       assertNull(waiting.fileNavigation?.target);assertNotNull(waiting.fileNavigation)
       val identity=waiting.fileNavigation?.identity
       val request=waiting.navigationRequest;assertNotNull(request)
       val session=waiting.activeSession;assertNotNull(session)
       assertFalse(waiting.files.any {it.name==marker})
       assertEquals(listOf(inflightPath),readdirTargets(inflightCalls))
       assertEquals(1,calls.drop(inflightCalls).count {it.first=="storage.spaces"})
       catalogPlan.release.countDown()
       withTimeout(10000) {while(model.state.value.navigationLoading ||
           model.state.value.fileBoundary?.authorizedRoot!=inflightPath)delay(20)}
       val resolved=model.state.value
       assertEquals(identity,resolved.fileNavigation?.identity);assertEquals(request,resolved.navigationRequest)
       assertEquals(session,resolved.activeSession);assertFalse(resolved.navigationFailed)
       assertEquals(inflightPath,resolved.directory);assertEquals(inflightPath,resolved.navigationRoot)
       assertEquals(beforeInflight.files,resolved.files);assertTrue(resolved.filesLoading)
       assertEquals(1L,directoryPlan.release.count)
       assertFalse(resolved.files.any {it.name==marker})
       assertEquals(listOf(inflightPath),readdirTargets(inflightCalls))
       step("client_catalog_facts_published_with_directory_still_held")
       directoryPlan.release.countDown()
       withTimeout(10000) {while(model.state.value.files.none {it.name==marker} ||
           model.state.value.filesLoading || model.state.value.busy)delay(20)}
       val delivered=model.state.value
       assertFalse(delivered.fileLoadFailed);assertNull(delivered.error)
       assertEquals(identity,delivered.fileNavigation?.identity);assertEquals(session,delivered.activeSession)
       assertEquals(inflightPath,delivered.directory);assertEquals(inflightPath,delivered.navigationRoot)
       assertEquals(listOf(inflightPath),readdirTargets(inflightCalls))
       assertEquals(1,calls.drop(inflightCalls).count {it.first=="storage.spaces"})
       withTimeout(5000) {while(plans.any {it.completed.count!=0L})delay(20)}
       assertTrue(plans.all {it.claimed.get() && it.failure.get()==null && it.transport.get()=="sent"})
       assertTrue(fixtureFailures.isEmpty())
       step("client_consumed_unique_inflight_directory_marker")
      }
     } finally {
      plans.forEach {it.release.countDown()}
      synchronized(responseLock) {
       if(activeResponses===plans)activeResponses=emptyList()
      }
     }
     ready()
     assertTrue(device.wait(Until.hasObject(By.text(marker)),5000))
     val narrowLabel=personalLabel+" / "+childName
     requireNotNull(pathBar().findObject(By.text(narrowLabel))).click()
     assertTrue(device.wait(Until.hasObject(By.text("1")),5000))
     assertFalse(device.hasObject(By.text(personalLabel)))
     assertFalse(device.hasObject(By.text("2")))
     snapshot("catalog-directory-interleaving-narrow-boundary")
     device.pressBack();ready()
     verified("ui_catalog_facts_preserve_inflight_directory_identity_and_publish_marker_with_narrow_boundary")
    }
    verifyCatalogDirectoryInterleaving()
    suspend fun verifyRetainedCatalogAndGrantBoundaries() {
     reloadCatalog("restricted");prepareRoot(personalGrant)
     catalogFailure.set(true)
     runtime.activate(SavedSession(account,ref,System.currentTimeMillis()+300000)).valueOrThrow()
     scenario.onActivity {model.restoreAccount(false)};ready()
     val retained=model.state.value
     assertTrue(retained.navigationFailed);assertNull(retained.error);assertEquals(personalGrant,retained.directory)
     val readsBeforeRetry=calls.count {it.first in setOf("storage.readdir","gallery.media","gallery.list")}
     val catalogBeforeRetry=calls.count {it.first=="storage.spaces"}
     catalogFailure.set(false);clickCatalogRetry();ready()
     val recovered=model.state.value
     assertFalse(recovered.navigationFailed);assertEquals(retained.directory,recovered.directory)
     assertEquals(retained.root,recovered.root);assertEquals(retained.files,recovered.files)
     assertEquals(retained.fileNavigation?.identity,recovered.fileNavigation?.identity)
     assertEquals(readsBeforeRetry,calls.count {it.first in setOf("storage.readdir","gallery.media","gallery.list")})
     assertEquals(catalogBeforeRetry+1,calls.count {it.first=="storage.spaces"})
     snapshot("catalog-retained-retry")
     verified("catalog_retained_retry_preserves_rows_boundary_and_read_identity_without_content_replay")
     assertEquals(com.hea.cli.mobile.client.ClientSpaceKind.PERSONAL,model.state.value.fileBoundary?.kind)
     assertNotNull(pathBar().findObject(By.text(personalLabel)))
     val personalCalls=calls.size
     clickText(childName);ready();assertEquals("$personalGrant/$childName",model.state.value.directory)
     requireNotNull(pathBar().findObject(By.text(childName))).click()
     assertTrue(device.wait(Until.hasObject(By.text("2")),5000))
     assertFalse(device.hasObject(By.text("工作")));assertFalse(device.hasObject(By.text("资料")))
     snapshot("personal-subroot-levels")
     clickLevel(personalLabel);ready();assertEquals(personalGrant,model.state.value.directory)
     assertReadBoundary(personalCalls,personalGrant)
     verified("ui_personal_subroot_is_one_compound_level_and_navigates_within_grant")

     clickTop(personalLabel);clickEnabled(publicLabel);ready()
     assertEquals(publicGrant,model.state.value.directory)
     assertEquals(com.hea.cli.mobile.client.ClientSpaceKind.PUBLIC,model.state.value.fileBoundary?.kind)
     assertNotNull(pathBar().findObject(By.text(publicLabel)))
     assertNull(pathBar().findObject(By.text(label(R.string.mobile_storage_devices))))
     assertNull(pathBar().findObject(By.text(label(R.string.mobile_personal_space))))
     val publicCalls=calls.size
     clickText(childName);ready();assertEquals("$publicGrant/$childName",model.state.value.directory)
     requireNotNull(pathBar().findObject(By.text(childName))).click()
     assertTrue(device.wait(Until.hasObject(By.text("2")),5000))
     assertFalse(device.hasObject(By.text("团队")));assertFalse(device.hasObject(By.text("文档")))
     snapshot("public-subroot-levels")
     clickLevel(publicLabel);ready();assertEquals(publicGrant,model.state.value.directory)
     assertReadBoundary(publicCalls,publicGrant)
     verified("ui_public_subroot_menu_and_levels_preserve_public_kind")

     // A fresh explicit entry into the same path replaces ownership. These are model assertions, not UI/barrier tests.
     val oldOwner=model.state.value
     val publicEntry=oldOwner.roots.single {it.path==publicGrant}
     var reopened=false
     scenario.onActivity {reopened=model.root(publicEntry,oldOwner)}
     assertTrue(reopened);ready()
     val newOwner=model.state.value
     assertEquals(oldOwner.directory,newOwner.directory)
     assertNotSame(oldOwner.fileNavigation,newOwner.fileNavigation)
     val readCount=readdirTargets().size
     withContext(Dispatchers.Main) {
      model.navigateFilePath("$publicGrant/$childName",oldOwner)
      assertFalse(model.root(publicEntry,oldOwner))
      assertFalse(model.beginDevices(oldOwner))
      assertFalse(model.restoreDeviceOrigin(oldOwner) {true})
     }
     ready();assertSame(newOwner.fileNavigation,model.state.value.fileNavigation)
     assertEquals(publicGrant,model.state.value.directory);assertEquals(readCount,readdirTargets().size)
     verified("model_same_path_new_owner_rejects_four_old_entry_callbacks")

    }
    verifyRetainedCatalogAndGrantBoundaries()
    suspend fun verifyDeviceAndUnknownLocation() {
     // The device page is actually reachable from the complete personal-space root.
     reloadCatalog("devices")
     clickTop(publicLabel);clickEnabled(label(R.string.mobile_personal_space));ready()
     assertEquals(root,model.state.value.directory)
     val origin=model.state.value
     clickText(label(R.string.mobile_storage_devices));ready()
     assertTrue(device.wait(Until.hasObject(By.text(physicalDevice)),5000))
     assertTrue(device.hasObject(By.text(label(R.string.mobile_refresh))))
     assertEquals(root,model.state.value.directory)
     clickText(physicalDevice);ready()
     assertEquals(directGrant,model.state.value.directory)
     val directLabel="$logicalVolume / Users / Fixture"
     assertNotNull(pathBar().findObject(By.text(directLabel)))
     assertEquals(com.hea.cli.mobile.client.ClientSpaceKind.DIRECT,model.state.value.fileBoundary?.kind)
     clickText(childName);ready();assertEquals("$directGrant/$childName",model.state.value.directory)
     snapshot("device-subroot-child")
     clickBack();ready();assertEquals(directGrant,model.state.value.directory)
     clickBack();ready()
     assertTrue(device.wait(Until.hasObject(By.text(physicalDevice)),5000))
     scenario.recreate();scenario.onActivity {model=ViewModelProvider(it)[AppModel::class.java]};ready()
     assertTrue(device.wait(Until.hasObject(By.text(physicalDevice)),5000))
     clickBack();ready()
     assertEquals(origin.directory,model.state.value.directory);assertEquals(origin.root,model.state.value.root)
     assertNotEquals(origin.fileNavigation?.identity,model.state.value.fileNavigation?.identity)
     assertEquals(origin.fileBoundary?.kind,model.state.value.fileBoundary?.kind)
     assertEquals(origin.fileBoundary?.spaceName,model.state.value.fileBoundary?.spaceName)
     assertEquals(origin.files.map {it.path.value},model.state.value.files.map {it.path.value})
     assertEquals(origin.sort,model.state.value.sort);assertEquals(origin.descending,model.state.value.descending)
     assertEquals(origin.hidden,model.state.value.hidden);assertEquals(origin.documentsOnly,model.state.value.documentsOnly)
     assertTrue(device.hasObject(By.text(label(R.string.mobile_storage_devices))))
     assertFalse(device.hasObject(By.text(physicalDevice)))
     snapshot("device-return-source")
     verified("ui_device_subroot_journey_and_configuration_return_restore_source")

     reloadCatalog("restricted");prepareRoot(personalGrant)
     clickText(childName);ready()
     val known=model.state.value
     val knownPaths=known.files.map {it.path.value}
     reloadCatalog("unknown")
     assertEquals(known.directory,model.state.value.directory)
     assertNull(model.state.value.fileBoundary)
     assertEquals(known.directory,model.state.value.navigationRoot)
     assertEquals(knownPaths,model.state.value.files.map {it.path.value})
     requireNotNull(pathBar().findObject(By.text("—"))).click()
     assertTrue(device.wait(Until.hasObject(By.text("1")),5000))
     assertFalse(device.hasObject(By.text("2")))
     assertFalse(device.hasObject(By.text(personalLabel)))
     assertFalse(device.hasObject(By.text("工作")));assertFalse(device.hasObject(By.text("资料")))
     snapshot("unknown-location-levels")
     device.pressBack();ready()
     val unknownReads=readdirTargets().size
     scenario.onActivity {model.navigateFilePath(personalGrant,known)}
     ready();assertEquals(known.directory,model.state.value.directory)
     assertNull(model.state.value.fileBoundary);assertEquals(unknownReads,readdirTargets().size)
     verified("ui_unknown_catalog_preserves_directory_and_has_no_guessed_parent")
     assertMenuDoesNotRead("—",publicLabel)
     assertFalse(device.hasObject(By.text(personalLabel)))
     val exitReads=calls.size
     clickEnabled(publicLabel);ready()
     assertEquals(publicGrant,model.state.value.directory);assertEquals(publicGrant,model.state.value.navigationRoot)
     assertEquals(com.hea.cli.mobile.client.ClientSpaceKind.PUBLIC,model.state.value.fileBoundary?.kind)
     assertOptionalReadsWithin(exitReads,publicGrant)
     snapshot("unknown-location-exit")
     verified("ui_unknown_current_location_can_exit_to_a_real_authorized_public_root")
     clickText(childName);ready();assertEquals("$publicGrant/$childName",model.state.value.directory)
    }
    verifyDeviceAndUnknownLocation()
    suspend fun verifyNotificationReturns() {
     // Inject the existing notification route Intent, not an OS notification or a task execution.
     val noticeSource=model.state.value.directory
     suspend fun injectNotice(task:String,deviceId:String=scope.server.deviceId) {
      val intent=android.content.Intent(com.hea.cli.mobile.task.AndroidTaskNotifications.OPEN_TASK)
          .putExtra("device",deviceId).putExtra("user",scope.userId).putExtra("task",task)
      scenario.onActivity {instrumentation.callActivityOnNewIntent(it,intent);assertNull(it.intent.action)}
      ready()
     }
     suspend fun assertNoticeSource() {
      ready();assertEquals(noticeSource,model.state.value.directory)
      assertNotNull(pathBar())
      assertTrue(device.wait(Until.hasObject(By.text("child-marker.txt")),5000))
      assertNull(model.state.value.noticeNavigation)
     }
     val summaries=listOf(
         com.hea.cli.mobile.task.AndroidTaskNotifications.TRANSFER_SUMMARY to R.string.mobile_transfers,
         com.hea.cli.mobile.task.AndroidTaskNotifications.BACKUP_SUMMARY to R.string.mobile_backup_records)
     assertTrue(model.state.value.tasks.isEmpty())
     repeat(2) {attempt ->
      for((summary,title) in summaries) {
       injectNotice(summary)
       assertTrue(device.wait(Until.hasObject(By.text(label(title))),8000))
       withTimeout(5000) {while(model.state.value.noticeNavigation!=null || model.state.value.noticeRequest!=null)delay(20)}
       assertNull(model.state.value.noticeTask)
       snapshot("notice-${if(title==R.string.mobile_transfers) "transfer" else "backup"}-$attempt")
       clickBack()
       if(title==R.string.mobile_backup_records) {
        ready();assertTrue(device.wait(Until.hasObject(By.text(label(R.string.mobile_backup))),5000))
        clickBack()
       }
       assertNoticeSource()
       scenario.recreate();scenario.onActivity {model=ViewModelProvider(it)[AppModel::class.java]}
       assertNoticeSource()
       verified("ui_notice_${if(title==R.string.mobile_transfers) "transfer" else "backup"}_${attempt}_return_recreate")
      }
     }
     // Model admission outcomes; these do not replace cross-account OS click or delayed resolver tests.
     val noticeSession=model.state.value.activeSession
     injectNotice(com.hea.cli.mobile.task.AndroidTaskNotifications.TRANSFER_SUMMARY,"unselected-${UUID.randomUUID()}")
     withTimeout(5000) {while(!model.state.value.noticeNeedsAccount)delay(20)}
     assertNull(model.state.value.noticeNavigation);assertSame(noticeSession,model.state.value.activeSession)
     scenario.onActivity {model.dismissTaskNotice()};assertNoticeSource()
     injectNotice("missing-task-${UUID.randomUUID()}")
     withTimeout(5000) {while(model.state.value.error!="notice_task_missing")delay(20)}
     assertNull(model.state.value.noticeRequest);assertNull(model.state.value.noticeNavigation)
     scenario.onActivity {model.dismissError()};assertNoticeSource()
     assertTrue(model.state.value.tasks.isEmpty())
     verified("model_notice_wrong_scope_and_missing_task_do_not_navigate")
    }
    verifyNotificationReturns()
    assertTrue(calls.all {it.first in setOf("facade.bootstrap","facade.refreshSession","facade.storageDevices",
        "storage.stat","storage.spaces","storage.readdir","gallery.media","gallery.list")})
    verified("navigation_has_zero_mutations")
    assertTrue("Held fixture requests failed: $fixtureFailures",fixtureFailures.isEmpty())
    assertTrue(heldResponses.all {it.claimed.get() && it.completed.count==0L && it.failure.get()==null})
    report.put("passed",true).put("checks",checks)
    } catch(e:Throwable) {report.put("passed",false);runCatching {snapshot("failure")};throw e}

   }
  } catch(e:Throwable) {
   report.put("passed",false)
   step("failed:${e.javaClass.simpleName}:${e.message}");device.dumpWindowHierarchy(File("$trace.xml"));device.takeScreenshot(File("$trace.png"));throw e
  } finally {
   fixtureClosing.set(true)
   heldResponses.forEach {it.release.countDown()}
   try {
   report.put("fixtureSnapshot","cleanup_start_not_worker_join")
   report.put("heldResponses",JSONArray(heldResponses.map {plan -> JSONObject()
       .put("name",plan.name).put("claimed",plan.claimed.get()).put("entered",plan.entered.count==0L)
       .put("completed",plan.completed.count==0L).put("transport",plan.transport.get())
       .put("failure",plan.failure.get() ?: JSONObject.NULL)}))
   report.put("fixtureFailures",JSONArray(fixtureFailures))
   // Preserve controlled target evidence even when an intermediate assertion fails.
   report.put("readdirTargets",JSONArray(calls.filter {it.first=="storage.readdir"}.map {
       val target=it.second.optJSONObject("target")
       JSONObject().put("spaceId",target?.opt("spaceId") ?: JSONObject.NULL)
           .put("path",target?.opt("path") ?: JSONObject.NULL)
   }))
   File("$trace.json").writeText(report.toString(2))
   runtime.currentAccount()?.takeIf {it.session.account.scope==scope}?.let {runtime.close(it.session)}
   AndroidTaskScheduler(context).cancelAccount(scope)
   runtime.credentials.remove(scope);runtime.sessions.remove(scope);runtime.registry.removeAccount(scope)
   runtime.endpoints.replace(scope.server,emptyList());if(previous!=null)runtime.registry.select(previous).valueOrThrow()
   } finally {
    runCatching {socket.close()}
    clients.forEach {runCatching {it.close()}}
    threads.shutdownNow()
   }
   // Keep diagnostics and fixture local files; never delete logs or unrelated accounts.
  }
 }
}
