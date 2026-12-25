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
import java.util.concurrent.Executors
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/** Actual product Compose actions + scoped loopback RPC fixture. No user's NAS or gallery writes. */
@RunWith(AndroidJUnit4::class)
class QueryCachePresentationTest {
 @Test fun cachedQueriesSurviveRestartAndExplicitOffline(): Unit = runBlocking {
  val instrumentation=InstrumentationRegistry.getInstrumentation()
  val context=instrumentation.targetContext
  val runtime=(context.applicationContext as AndroidClientApplication).client
  val previous=runtime.registry.selected().valueOrThrow()
  check(runtime.currentAccount()==null) { "Do not interrupt active accounts" }
  val args=InstrumentationRegistry.getArguments()
  val fixture=UUID.fromString(args.getString("fixtureId")).toString()
  val phase=args.getString("restartPhase")
  require(phase in listOf("prepare","verify"))
  val scope=AccountScope(ServerIdentity("query-ui-$fixture"),"f1e2d3")
  val account=AccountRecord(scope,UserIdentity(scope.userId,"fixture-user"))
  val root="/spaces/sp_${scope.userId}/files"
  val names=CopyOnWriteArrayList(listOf("A-permanent.txt","B-recycle.txt","C-unsupported.txt"))
  val trash=CopyOnWriteArrayList<String>()
  val system=CopyOnWriteArrayList(listOf("native-known","native-unknown","native-delete"))
  val calls=CopyOnWriteArrayList<Pair<String,JSONObject>>()
  val denySystem=AtomicBoolean(true)
  val failQueries=AtomicBoolean(false)
  val socket=ServerSocket(0,16,java.net.InetAddress.getByName("127.0.0.1"))
  val threads=Executors.newCachedThreadPool()
  val clients=CopyOnWriteArrayList<java.net.Socket>()
  val trace=File(context.getExternalFilesDir(null),"query-cache-$fixture-$phase")
  val report=JSONObject().put("passed",false).put("device",android.os.Build.MODEL)
  fun step(s:String) {File("$trace.txt").appendText("${android.os.SystemClock.elapsedRealtime()} $s\n")}
  fun file(name:String)=JSONObject().put("itemId",name).put("name",name).put("kind","file").put("size",12)
   .put("location",JSONObject().put("spaceId","sp_${scope.userId}").put("path",name)).put("times",JSONObject().put("modifiedAt",1000))
  val pagination=JSONObject().put("page",1).put("perPage",100).put("hasMore",false)
  val server=JSONObject().put("deviceId",scope.server.deviceId).put("displayName","File fixture NAS")
   .put("brandId","recalquera").put("channel","test").put("serverVersion","fixture")
  threads.submit {
   while(!socket.isClosed) {
    val client=try {socket.accept()} catch(_:Exception) {break};clients.add(client)
    threads.submit {
     try {client.use {
      val input=it.getInputStream().bufferedReader();val requestLine=input.readLine() ?: return@use
      if(requestLine.startsWith("GET ")) {it.getOutputStream().apply {write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray());flush()};return@use}
      var length=0
      while(true) {val line=input.readLine() ?: return@use;if(line.isEmpty())break
       if(line.startsWith("Content-Length:",true))length=line.substringAfter(':').trim().toInt()}
      val chars=CharArray(length);var read=0
      while(read<length) {val n=input.read(chars,read,length-read);if(n<0)return@use;read+=n}
      val req=JSONObject(String(chars));val method=req.getString("method");val p=req.optJSONObject("params") ?: JSONObject()
      calls+=method to p;step("rpc:$method");var error:String?=null
      val result=when(method) {
       "facade.bootstrap" -> JSONObject().put("server",server).put("setup",JSONObject().put("initialized",true).put("registrationAllowed",false))
       "facade.refreshSession" -> JSONObject().put("context",JSONObject().put("server",server)
        .put("user",JSONObject().put("userId",scope.userId).put("userName","fixture-user").put("needChangePassword",false)).put("personalRoot",root))
        .put("session",JSONObject().put("accessToken","fixture-token").put("expiresAt",System.currentTimeMillis()+300000))
       "storage.readdir" -> JSONObject().put("files",JSONArray(names.map(::file))).put("pagination",pagination)
       "storage.stat" -> file(p.optJSONObject("target")?.optString("path") ?: "fixture.txt")
       "gallery.list" -> {
        if(failQueries.get())error="UNAVAILABLE"
        val page=p.optJSONObject("pagination")?.optInt("page",1) ?: 1
        JSONObject().put("albums",JSONArray(listOf(JSONObject().put("albumId","cached-album-$page").put("name","Saved Album $page").put("mediaCount",1))))
         .put("pagination",JSONObject(pagination.toString()).put("hasMore",page==1))
       }
       "gallery.media" -> {
        if(failQueries.get())error="UNAVAILABLE"
        JSONObject().put("items",JSONArray(listOf(file("Saved photo.png").put("format",JSONObject().put("mimeType","image/png"))))).put("pagination",pagination)
       }
       "search.query" -> {
        if(failQueries.get())error="UNAVAILABLE"
        JSONObject().put("items",JSONArray(listOf(JSONObject().put("kind","file").put("file",file("B-recycle.txt"))))).put("pagination",pagination)
       }
       "storage.spaces" -> JSONObject().put("spaces",JSONArray())
       "facade.storageDevices" -> JSONObject().put("devices",JSONArray())
       "storage.remove" -> {
        val name=p.getJSONObject("target").getString("path")
        if(name=="C-unsupported.txt")error="UNSUPPORTED" else {names.remove(name);if(!p.optBoolean("permanent"))trash.add(name)}
        JSONObject().put("permanent",p.optBoolean("permanent")).put("systemTrash",false)
       }
       "storage.trashList" -> JSONObject().put("items",JSONArray(trash.map {name -> JSONObject().put("trashId",name)
        .put("original",JSONObject().put("spaceId","sp_${scope.userId}").put("path",name)).put("deletedBy",JSONObject().put("userId",scope.userId).put("userName","fixture-user").put("nickname","Fixture User")).put("deletedAt",1000).put("systemTrash",false)})).put("pagination",pagination)
       "storage.trashRestore" -> {val name=p.getString("trashId");trash.remove(name);names.add(name);file(name)}
       "storage.systemTrashList" -> {
        if(denySystem.get())error="PERMISSION_DENIED"
        JSONObject().put("items",JSONArray(system.map {id -> JSONObject().put("trashId",id).put("name","$id.txt")
         .put("originalPath",if(id=="native-unknown")JSONObject.NULL else "/original/$id.txt")})).put("pagination",pagination)
       }
       "storage.systemTrashRestore" -> {
        check(!p.has("destination"));val id=p.getString("trashId")
        if(id=="native-unknown")error="UNSUPPORTED" else system.remove(id)
        JSONObject().put("file",file("original/$id (1).txt"))
       }
       "storage.systemTrashDelete" -> {system.remove(p.getString("trashId"));JSONObject()}
       else -> JSONObject()
      }
      val response=JSONObject().put("jsonrpc","2.0").put("id",req.get("id"))
      if(error==null)response.put("result",result) else response.put("error",JSONObject().put("code",if(error=="PERMISSION_DENIED")1002 else 1006)
       .put("message",error).put("data",JSONObject().put("code",error)))
      val bytes=response.toString().toByteArray()
      it.getOutputStream().apply {write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray());write(bytes);flush()}
     }} catch(e:Exception) {step("fixture:${e.javaClass.simpleName}:${e.message}")}
    }
   }
  }
  var appDisplayId=0
  val device=UiDevice.getInstance(instrumentation)
  fun text(id:Int)=context.getString(id)
  fun click(label:String, first:Boolean=false) {
   check(device.wait(Until.hasObject(By.text(label)),8000)){"Missing $label"}
   val windows=instrumentation.uiAutomation.windowsOnAllDisplays
   val nodes=mutableListOf<android.view.accessibility.AccessibilityNodeInfo>()
   fun visit(node:android.view.accessibility.AccessibilityNodeInfo?) {
    if(node==null)return
    if(node.packageName==context.packageName && node.text?.toString()==label)nodes+=node
    for(i in 0 until node.childCount)visit(node.getChild(i))
   }
   for(i in 0 until windows.size()) if(windows.keyAt(i)==appDisplayId) windows.valueAt(i).forEach { visit(it.root) }
   val ordered=nodes.filter { it.isVisibleToUser && !android.graphics.Rect().also(it::getBoundsInScreen).isEmpty }.sortedBy { android.graphics.Rect().also(it::getBoundsInScreen).top }
   step("click:$label display=$appDisplayId candidates="+ordered.joinToString { android.graphics.Rect().also(it::getBoundsInScreen).toString() })
   var target:android.view.accessibility.AccessibilityNodeInfo?=if(first)ordered.firstOrNull() else ordered.lastOrNull()
   while(target!=null && !target.isClickable)target=target.parent
   if(target==null || !target.isEnabled || !target.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)) {
    device.dumpWindowHierarchy(File("$trace-missing.xml"));error("Cannot click $label")
   }
   device.waitForIdle()
  }
  val record=File(context.getExternalFilesDir(null),"query-cache-$fixture.json")
  try {
   if(phase=="prepare") {
    check(previous==null){"Do not replace existing selection"}
    ActivityScenario.launch(MainActivity::class.java).use {scenario ->
     lateinit var model:AppModel
     scenario.onActivity {model=ViewModelProvider(it)[AppModel::class.java]}
     suspend fun ready()=withTimeout(15000){while(!model.state.value.legalReady||model.state.value.busy||model.restoringAccount)delay(20)}
     ready();if(!model.state.value.consentAccepted){scenario.onActivity{model.acceptConsent{}};ready()}
     check(runtime.networks.current().localNetworkAvailable)
     runtime.registry.saveServer(ServerRecord(scope.server,null,"Query fixture NAS")).valueOrThrow()
     val credential=runtime.saveCredential(scope,"fixture-token").valueOrThrow()
     runtime.endpoints.replace(scope.server,listOf(Endpoint("fixture",scope.server,ServiceEntry("http://127.0.0.1:${socket.localPort}",AccessKind.LOCAL_NETWORK)))).valueOrThrow()
     runtime.activate(SavedSession(account,credential,System.currentTimeMillis()+300000)).valueOrThrow()
     scenario.onActivity{model.restoreAccount(false)};ready()
     assertNull(model.state.value.error);assertEquals(1,model.state.value.media.size)
     val mediaCalls=calls.count{it.first=="gallery.media"}
     scenario.onActivity{model.media()};ready();assertEquals(mediaCalls,calls.count{it.first=="gallery.media"})
     scenario.onActivity{model.albums()};ready();assertEquals(1,model.state.value.albums.size)
     scenario.onActivity{model.albums(true)};ready();assertEquals(2,model.state.value.albums.size)
     val client=model.contentSearch()
     val found=client.query("B-recycle",com.hea.cli.mobile.client.ClientSearchScope.FILES)
     assertEquals("B-recycle.txt",found.single().items.single().file!!.name)
     val searches=calls.count{it.first=="search.query"}
     assertEquals(found,client.query("B-recycle",com.hea.cli.mobile.client.ClientSearchScope.FILES));assertEquals(searches,calls.count{it.first=="search.query"})
     failQueries.set(true)
     scenario.onActivity{model.refreshContent(files=false,albumList=true)};ready()
     assertTrue(model.state.value.refreshFailed);assertEquals(2,model.state.value.albums.size)
     val failed=client.query("B-recycle",com.hea.cli.mobile.client.ClientSearchScope.FILES,refresh=true)
     assertTrue(failed.single().failed)
     assertEquals(found,client.query("B-recycle",com.hea.cli.mobile.client.ClientSearchScope.FILES))
     // Explicit revocation stops business; later phase can only enter retained content manually.
     runtime.requireAuthentication(scope)
     withTimeout(10000){while(model.state.value.account!=null)delay(20)}
     record.writeText(JSONObject().put("preparePid",android.os.Process.myPid()).put("prepared",true).toString())
     report.put("passed",true).put("cacheHitNetworkRequests",0).put("refreshFailurePreserved",true)
    }
   } else {
    assertEquals(scope,previous)
    // Keep the fixture reachable after process restart so forbidden requests cannot hide on a dead port.
    runtime.endpoints.replace(scope.server,listOf(Endpoint("fixture",scope.server,ServiceEntry("http://127.0.0.1:${socket.localPort}",AccessKind.LOCAL_NETWORK)))).valueOrThrow()
    assertNotEquals(JSONObject(record.readText()).getInt("preparePid"),android.os.Process.myPid())
    ActivityScenario.launch(MainActivity::class.java).use {scenario ->
     lateinit var model:AppModel
     scenario.onActivity{model=ViewModelProvider(it)[AppModel::class.java];appDisplayId=it.window.decorView.display.displayId}
     suspend fun ready()=withTimeout(15000){while(!model.state.value.legalReady||model.state.value.busy||model.restoringAccount)delay(20)}
     ready();withTimeout(10000){while(model.state.value.offlineAccount?.scope!=scope)delay(20)}
     click(text(R.string.mobile_browse_cached));ready();assertTrue(model.state.value.offlineBrowsing)
     // Real navigation shows saved album rows; automatic continuation reads the second saved page.
     click(text(R.string.mobile_albums));ready();device.waitForIdle()
     assertEquals("Saved photo.png",model.state.value.media.single().name)
     withTimeout(8000) { while(device.findObjects(By.text(text(R.string.mobile_album_list))).size<2)delay(20) }
     click(text(R.string.mobile_album_list),first=true)
     withTimeout(8000) { while(model.state.value.albumPage<1 && !model.state.value.albumsLoadFailed)delay(20) };ready()
     val albumVisible=device.wait(Until.hasObject(By.text("Saved Album 1")),5000)
     device.dumpWindowHierarchy(File("$trace-albums.xml"))
     step("albums:visible=$albumVisible count=${model.state.value.albums.size} failed=${model.state.value.albumsLoadFailed}")
     assertTrue(albumVisible)
     withTimeout(10000){while(model.state.value.albums.size!=2||model.state.value.busy)delay(20)}
     assertTrue(device.wait(Until.hasObject(By.text("Saved Album 2")),5000))
     click("Saved Album 1");ready()
     // This album was not viewed while online: explicit unavailable state, never fake empty success.
     assertTrue(model.state.value.mediaLoadFailed)
     scenario.onActivity{model.media()};ready();assertEquals("Saved photo.png",model.state.value.media.single().name)
     val client=model.contentSearch()
     val cached=client.query("B-recycle",com.hea.cli.mobile.client.ClientSearchScope.FILES)
     assertEquals("B-recycle.txt",cached.single().items.single().file!!.name)
     // New keywords search saved file/album names without a server query.
     assertEquals("Saved photo.png",client.query("photo",com.hea.cli.mobile.client.ClientSearchScope.MEDIA).single().items.single().file!!.name)
     assertEquals(2,client.query("Saved Album",com.hea.cli.mobile.client.ClientSearchScope.ALBUMS).single().items.size)
     assertTrue(client.query("uncached words",com.hea.cli.mobile.client.ClientSearchScope.DOCUMENTS).single().failed)
     assertTrue(client.history().contains("B-recycle"))
     val refreshed=client.query("B-recycle",com.hea.cli.mobile.client.ClientSearchScope.FILES,refresh=true)
     assertTrue(refreshed.single().failed)
     assertTrue(calls.isEmpty());assertEquals(SessionMode.OFFLINE,runtime.currentAccount()!!.session.mode)
     val resources=runtime.currentAccount()!!
     resources.querySnapshots.invalidate()
     scenario.onActivity{model.albums()};ready();assertTrue(model.state.value.albumsLoadFailed)
     assertTrue(calls.isEmpty())
     report.put("passed",true).put("crossProcess",true).put("networkRequests",0).put("offlineNewKeywordNames",true)
    }
   }
  } catch(e:Throwable) {step("failed:${e.javaClass.simpleName}:${e.message}");throw e}
  finally {
   File("$trace.json").writeText(report.toString(2))
   runtime.currentAccount()?.takeIf{it.session.account.scope==scope}?.let{runtime.close(it.session)}
   if(phase=="verify") {
    AndroidTaskScheduler(context).cancelAccount(scope);runtime.credentials.remove(scope);runtime.sessions.remove(scope);runtime.registry.removeAccount(scope)
    runtime.endpoints.replace(scope.server,emptyList());runtime.registry.select(null).valueOrThrow()
   }
   socket.close();clients.forEach{runCatching{it.close()}};threads.shutdownNow()
  }
 }
}
