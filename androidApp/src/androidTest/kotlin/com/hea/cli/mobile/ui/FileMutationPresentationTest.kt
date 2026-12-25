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

/** Actual product Compose actions + scoped loopback RPC fixture. No user's NAS or gallery writes. */
@RunWith(AndroidJUnit4::class)
class FileMutationPresentationTest {
 @Test fun deletionModesAndOriginalOnlyRestore(): Unit = runFixture(false)
 @Test fun ordinarySelectionEntryBackRecreationAndBatchResults(): Unit = runFixture(true)
 @Test fun ordinarySelectionAcrossSortedPagesKeepsOffWindowUnion(): Unit = runFixture(false, windowOnly = true)
 private enum class TargetCase { NAVIGATION, RETRY, COPY, MOVE, REOPEN }
 @Test fun ordinarySelectionTargetCancelReopenKeepsNewReadOwner(): Unit = runFixture(false, targetCase = TargetCase.REOPEN)
 @Test fun ordinarySelectionCopyRejectsSelfAndDescendantUsesActualName(): Unit = runFixture(false, targetCase = TargetCase.COPY)
 @Test fun ordinarySelectionMoveRejectsOriginalParentUsesActualName(): Unit = runFixture(false, targetCase = TargetCase.MOVE)
 @Test fun ordinarySelectionTargetNavigationAndCancel(): Unit = runFixture(false, targetCase = TargetCase.NAVIGATION)
 @Test fun ordinarySelectionTargetReadFailuresRetryExactPage(): Unit = runFixture(false, targetCase = TargetCase.RETRY)
 private enum class LifecycleCase { EXIT_SELECTION, LEAVE_RETURN }
 @Test fun ordinarySelectionExitWhileDispatchedKeepsSourceResult(): Unit =
  runFixture(false, lifecycle = LifecycleCase.EXIT_SELECTION)
 @Test fun ordinarySelectionLeaveReturnRejectsOldDispatchedResult(): Unit =
  runFixture(false, lifecycle = LifecycleCase.LEAVE_RETURN)
 private fun runFixture(selectionOnly: Boolean, windowOnly: Boolean = false, lifecycle: LifecycleCase? = null, targetCase: TargetCase? = null): Unit = runBlocking {
  val instrumentation=InstrumentationRegistry.getInstrumentation()
  val context=instrumentation.targetContext
  val runtime=(context.applicationContext as AndroidClientApplication).client
  val sessionOnly=InstrumentationRegistry.getArguments().getString("sessionOnly")=="true"
  val previous=runtime.registry.selected().valueOrThrow()
  check(runtime.currentAccount()==null) { "Do not interrupt active accounts" }
  val scope=AccountScope(ServerIdentity("file-ui-${UUID.randomUUID()}"),"f1e2d3")
  val account=AccountRecord(scope,UserIdentity(scope.userId,"fixture-user"))
  val root="/spaces/sp_${scope.userId}/files"
  val transferCase = targetCase == TargetCase.COPY || targetCase == TargetCase.MOVE
  val directoryPaths = CopyOnWriteArrayList(listOf("Source","Source/Child","Target","Target/Source"))
  val windowNames = (0 until 230).map { "entry-" + it.toString().padStart(3, '0') + ".txt" }
  val names=CopyOnWriteArrayList(if(windowOnly) windowNames else listOf("A-permanent.txt","B-recycle.txt","C-unsupported.txt"))
  val sortedFirstRequested = CountDownLatch(1)
  val releaseSortedFirst = CountDownLatch(1)
  val releaseSortedLater = CountDownLatch(1)
  val fixtureFailures = CopyOnWriteArrayList<String>()
  val removalReceived = CountDownLatch(1)
  val releaseRemoval = CountDownLatch(1)
  val removalHandlerDone = CountDownLatch(1)
  val removalClaimed = AtomicBoolean(false)
  val oldTargetReceived = CountDownLatch(1)
  val releaseOldTarget = CountDownLatch(1)
  val oldTargetDone = CountDownLatch(1)
  val oldTargetClaimed = AtomicBoolean(false)
  val newTargetReceived = CountDownLatch(1)
  val releaseNewTarget = CountDownLatch(1)
  val newTargetDone = CountDownLatch(1)
  val newTargetClaimed = AtomicBoolean(false)
  val failTargetCatalog = AtomicBoolean(false)
  val failTargetFirst = AtomicBoolean(targetCase == TargetCase.RETRY)
  val failTargetSecond = AtomicBoolean(targetCase == TargetCase.RETRY)
  val targetFolders = if(targetCase == TargetCase.RETRY)
   (0 until 110).map { "Folder-" + it.toString().padStart(3,'0') } else listOf("Target Folder")
  val directSpace = "sp_host_fixture"
  val directRoot = "/spaces/$directSpace/files"
  fun fixtureSize(name: String) = if(windowOnly) (windowNames.indexOf(name) + 20) % 230 else 12
  val trash=CopyOnWriteArrayList<String>()
  val system=CopyOnWriteArrayList(listOf("native-known","native-unknown","native-delete"))
  val calls=CopyOnWriteArrayList<Pair<String,JSONObject>>()
  val denySystem=AtomicBoolean(true)
  val socket=ServerSocket(0,16,java.net.InetAddress.getByName("127.0.0.1"))
  val threads=Executors.newCachedThreadPool()
  val clients=CopyOnWriteArrayList<java.net.Socket>()
  val trace=File(context.getExternalFilesDir(null),"file-mutations-${System.currentTimeMillis()}")
  val report=JSONObject().put("passed",false).put("device",android.os.Build.MODEL)
  fun step(s:String) {File("$trace.txt").appendText("${android.os.SystemClock.elapsedRealtime()} $s\n")}
  fun file(name:String)=JSONObject().put("itemId",name).put("name",name).put("kind","file").put("size",fixtureSize(name))
   .put("location",JSONObject().put("spaceId","sp_${scope.userId}").put("path",name)).put("times",JSONObject().put("modifiedAt",1000))
  fun directoryNode(path:String) = JSONObject().put("itemId","dir:$path").put("name",path.substringAfterLast('/'))
   .put("kind","directory").put("location",JSONObject().put("spaceId","sp_${scope.userId}").put("path",path))
  val pagination=JSONObject().put("page",1).put("perPage",100).put("hasMore",false)
  val server=JSONObject().put("deviceId",scope.server.deviceId).put("displayName","File fixture NAS")
   .put("brandId","recalquera").put("channel","test").put("serverVersion","fixture")
  threads.submit {
   while(!socket.isClosed) {
    val client=try {socket.accept()} catch(_:Exception) {break};clients.add(client)
    threads.submit {
     var heldRemoval = false
     var heldTarget = false
     var heldNewTarget = false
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
       "storage.readdir" -> if(transferCase) {
        val target = p.getJSONObject("target")
        check(target.getString("spaceId") == "sp_${scope.userId}")
        val path = target.getString("path")
        check(path.isEmpty() || path in directoryPaths)
        val requestPage = p.getJSONObject("pagination")
        check(requestPage.getInt("page") == 1 && requestPage.getInt("perPage") == 100)
        if(p.has("filter")) check(p.getJSONObject("filter").getJSONArray("kinds").toString() == "[\"directory\"]")
        val children = directoryPaths.filter { it.substringBeforeLast('/',"") == path }.sorted()
        JSONObject().put("files",JSONArray(children.map(::directoryNode))).put("pagination",pagination)
       } else if(targetCase == TargetCase.REOPEN && p.has("filter")) {
        check(p.getJSONObject("filter").getJSONArray("kinds").toString() == "[\"directory\"]")
        val target = p.getJSONObject("target")
        val targetSpace = target.getString("spaceId")
        check(target.getString("path").isEmpty())
        check(p.getJSONObject("pagination").getInt("page") == 1 && p.getJSONObject("pagination").getInt("perPage") == 100)
        val marker = when(targetSpace) {
         directSpace -> {
          check(oldTargetClaimed.compareAndSet(false,true)) { "Duplicate old target read" };heldTarget = true
          oldTargetReceived.countDown()
          check(releaseOldTarget.await(45,TimeUnit.SECONDS)) { "Old target barrier timed out" }
          "Old Disk Folder"
         }
         "sp_public" -> {
          check(newTargetClaimed.compareAndSet(false,true)) { "Duplicate new target read" };heldNewTarget = true
          newTargetReceived.countDown()
          check(releaseNewTarget.await(45,TimeUnit.SECONDS)) { "New target barrier timed out" }
          "New Public Folder"
         }
         else -> error("Unexpected reopened target space")
        }
        JSONObject().put("files",JSONArray().put(JSONObject().put("itemId","$targetSpace:$marker")
         .put("name",marker).put("kind","directory").put("location",JSONObject().put("spaceId",targetSpace).put("path",marker))))
         .put("pagination",pagination)
       } else if(targetCase != null && p.has("filter")) {
        check(p.getJSONObject("filter").getJSONArray("kinds").toString() == "[\"directory\"]")
        val target = p.getJSONObject("target")
        check(target.getString("spaceId") == directSpace)
        val path = target.getString("path")
        val requestedPage = p.getJSONObject("pagination")
        val page = requestedPage.getInt("page");val perPage = requestedPage.getInt("perPage")
        check(page > 0 && perPage == 100)
        if(path.isEmpty() && page == 1 && failTargetFirst.compareAndSet(true,false)) error = "PERMISSION_DENIED"
        if(path.isEmpty() && page == 2 && failTargetSecond.compareAndSet(true,false)) error = "PERMISSION_DENIED"
        val folders = if(path.isEmpty()) targetFolders else { check(path in targetFolders); emptyList() }
        val rows = folders.drop((page-1)*perPage).take(perPage).map { name ->
         val relative = if(path.isEmpty()) name else "$path/$name"
         JSONObject().put("itemId","dir:$relative").put("name",name).put("kind","directory")
          .put("location",JSONObject().put("spaceId",directSpace).put("path",relative))
        }
        JSONObject().put("files",JSONArray(rows)).put("pagination",JSONObject().put("page",page)
         .put("perPage",perPage).put("hasMore",page*perPage < folders.size))
       } else if(!windowOnly) JSONObject().put("files",JSONArray(names.map(::file))).put("pagination",pagination) else {
        val target = p.getJSONObject("target")
        check(target.getString("spaceId") == "sp_${scope.userId}" && target.getString("path").isEmpty())
        check(!p.getBoolean("showHidden"))
        check(p.getString("directoryOrder") in setOf("first", "mixed")) // All fixture rows are files.
        val order = p.getJSONArray("sort").getJSONObject(0)
        val field = order.getString("field")
        check(field in setOf("name", "size"))
        check(order.getString("order") in setOf("asc", "desc"))
        val requestPage = p.getJSONObject("pagination")
        val page = requestPage.getInt("page"); val perPage = requestPage.getInt("perPage")
        check(page > 0 && perPage == 100)
        val sorted = if(field == "size") names.sortedBy(::fixtureSize) else names.sorted()
        val ordered = if(order.getString("order") == "desc") sorted.reversed() else sorted
        if(field == "size") {
         if(page == 1) {
          sortedFirstRequested.countDown()
          check(releaseSortedFirst.await(20, TimeUnit.SECONDS)) { "Sorted first-page barrier timed out" }
         } else check(releaseSortedLater.await(20, TimeUnit.SECONDS)) { "Sorted later-page barrier timed out" }
        }
        JSONObject().put("files", JSONArray(ordered.drop((page - 1) * perPage).take(perPage).map(::file)))
         .put("pagination", JSONObject().put("page",page).put("perPage",perPage).put("hasMore",page * perPage < ordered.size))
       }
       "storage.stat" -> file(p.optJSONObject("target")?.optString("path") ?: "fixture.txt")
       "gallery.media", "gallery.list" -> JSONObject().put("items",JSONArray()).put("albums",JSONArray()).put("pagination",pagination)
       "storage.spaces" -> {
        if(failTargetCatalog.compareAndSet(true,false)) error = "PERMISSION_DENIED"
        val spaces = JSONArray().put(JSONObject().put("spaceId","sp_${scope.userId}").put("name","Personal fixture")
         .put("kind","personal").put("writable",true).put("roots",JSONArray().put("")))
        if(targetCase != null) {
         spaces.put(JSONObject().put("spaceId","sp_public").put("name","Public fixture")
          .put("kind","public").put("writable",true).put("roots",JSONArray().put("")))
         spaces.put(JSONObject().put("spaceId",directSpace).put("name","Fixture Disk")
          .put("kind","direct").put("writable",true).put("roots",JSONArray().put("")))
        }
        JSONObject().put("spaces",spaces)
       }
       "facade.storageDevices" -> JSONObject().put("devices",JSONArray())
       "storage.copy", "storage.move" -> {
        check(transferCase) { "Unexpected transfer" }
        check(method == if(targetCase == TargetCase.MOVE) "storage.move" else "storage.copy")
        val sources = p.getJSONArray("sources");check(sources.length() == 1)
        val source = sources.getJSONObject(0);val destination = p.getJSONObject("destination")
        check(source.getString("spaceId") == "sp_${scope.userId}" && source.getString("path") == "Source")
        check(destination.getString("spaceId") == "sp_${scope.userId}")
        val parent = if(targetCase == TargetCase.MOVE) "Target" else ""
        check(destination.getString("path") == parent && p.getString("conflict") == "autoRename")
        val actual = if(parent.isEmpty()) "Source (1)" else "$parent/Source (1)"
        check(actual !in directoryPaths && "Source" in directoryPaths)
        val originalTree = directoryPaths.filter { it == "Source" || it.startsWith("Source/") }
        directoryPaths.addAll(originalTree.map { actual + it.removePrefix("Source") })
        if(method == "storage.move") directoryPaths.removeAll(originalTree.toSet())
        JSONObject().put("status","completed").put("outcomes",JSONArray().put(JSONObject()
         .put("source",source).put("status","completed").put("file",directoryNode(actual))))
       }
       "storage.remove" -> {
        val name=p.getJSONObject("target").getString("path")
        if(lifecycle != null && name == "A-permanent.txt") {
         check(removalClaimed.compareAndSet(false,true)) { "Duplicate held removal" }
         heldRemoval = true
        }
        if(name=="C-unsupported.txt")error="UNSUPPORTED" else {names.remove(name);if(!p.optBoolean("permanent"))trash.add(name)}
        if(heldRemoval) {
         removalReceived.countDown() // Mutation has happened; only its response is delayed.
         check(releaseRemoval.await(30,TimeUnit.SECONDS)) { "Removal response barrier timed out" }
        }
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
      try {
       it.getOutputStream().apply {write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray());write(bytes);flush()}
      } catch(e:java.net.SocketException) {
       if(heldRemoval && lifecycle == LifecycleCase.LEAVE_RETURN && releaseRemoval.count == 0L)
        step("cancelled_original_removal_response:${e.javaClass.simpleName}")
       else if(heldTarget && targetCase == TargetCase.REOPEN && releaseOldTarget.count == 0L)
        step("cancelled_original_target_response:${e.javaClass.simpleName}")
       else throw e
      }
     }} catch(e:Exception) {fixtureFailures.add("${e.javaClass.simpleName}:${e.message}");step("fixture:${e.javaClass.simpleName}:${e.message}")}
     finally {
      if(heldRemoval) removalHandlerDone.countDown()
      if(heldTarget) oldTargetDone.countDown()
      if(heldNewTarget) newTargetDone.countDown()
     }
    }
   }
  }
  val device=UiDevice.getInstance(instrumentation)
  fun label(id:Int)=context.getString(id)
  fun clickText(text:String) {check(device.wait(Until.hasObject(By.text(text)),8000)) {"Missing text: $text"};device.findObjects(By.text(text)).last().click()}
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
    suspend fun ready()=withTimeout(15000) {while(!model.state.value.legalReady||model.state.value.busy||model.state.value.trashBusy||model.restoringAccount)delay(20)}
    ready()
    if(!model.state.value.consentAccepted) {scenario.onActivity {model.acceptConsent {}};ready()}
    check(runtime.networks.current().localNetworkAvailable) { "Fixture requires local networking" }
    val ref=runtime.saveCredential(scope,"fixture-token").valueOrThrow()
    runtime.endpoints.replace(scope.server,listOf(Endpoint("fixture",scope.server,ServiceEntry("http://127.0.0.1:${socket.localPort}",AccessKind.LOCAL_NETWORK)))).valueOrThrow()
    runtime.activate(SavedSession(account,ref,System.currentTimeMillis()+300000)).valueOrThrow()
    scenario.onActivity {model.restoreAccount(false)};ready();step("restored:account=${model.state.value.account?.scope} error=${model.state.value.error} files=${model.state.value.files.size}")
    withTimeout(10000) {while(model.state.value.files.size != if(windowOnly) 100 else if(transferCase) 2 else 3)delay(20)};step("product_ready")
    suspend fun verifyTarget(targetCase: TargetCase) {
     suspend fun awaitTarget(predicate: () -> Boolean) = withTimeout(15000) { while(!predicate()) delay(20) }
     var dialogRoot: UiObject2? = null
     var dialogOuter: UiObject2? = null
     fun targetDialog(): UiObject2 {
      dialogRoot?.let { return it }
      var node = requireNotNull(device.wait(Until.findObject(By.text(label(R.string.mobile_choose_target))),5000))
      // Title is outside the LazyColumn: its nearest scrollable ancestor is the dialog's outer scroll.
      var ancestor = node.parent
      while(ancestor != null) {
       if(dialogOuter == null && ancestor.isScrollable) dialogOuter = ancestor
       node = ancestor;ancestor = ancestor.parent
      }
      check(!node.hasObject(By.text("A-permanent.txt"))) { "Target node is not an isolated dialog window" }
      dialogRoot = node // Retain only for this open dialog; its title may scroll out of view.
      return node
     }
     fun visibleTarget(text: String): UiObject2 {
      fun visible(): UiObject2? = targetDialog().findObjects(By.text(text)).firstOrNull { !it.visibleBounds.isEmpty }
      visible()?.let { return it }
      // Captured from the title's ancestors; locating it must not require the offscreen action.
      for(direction in listOf(Direction.DOWN, Direction.UP)) repeat(8) {
       requireNotNull(dialogOuter) { "Target control is hidden without an outer scroll container: $text" }.scroll(direction,0.5f)
       visible()?.let { return it }
      }
      error("Target control not visible: $text")
     }
     fun targetClickText(text: String) { visibleTarget(text).click() }
     fun targetClick(id: Int) = targetClickText(label(id))
     fun targetButton(enabled: Boolean) {
      var node = visibleTarget(label(if(targetCase == TargetCase.COPY) R.string.mobile_copy_here else R.string.mobile_move_here))
      var depth = 0
      while(node.className != "android.widget.Button" && depth++ < 3) node = requireNotNull(node.parent)
      assertEquals("android.widget.Button",node.className);assertEquals(enabled,node.isEnabled)
     }
     fun catalogCalls() = calls.count { it.first == "storage.spaces" }
     fun directoryCalls(page: Int) = calls.filter { it.first == "storage.readdir" && it.second.has("filter") &&
      it.second.getJSONObject("target").getString("path").isEmpty() &&
      it.second.getJSONObject("pagination").getInt("page") == page }
     awaitTarget { model.fileSelection != null && !model.state.value.busy && !model.state.value.filesLoading && !model.state.value.navigationLoading }
     val fixedResources = requireNotNull(runtime.currentAccount())
     val initialTasks = fixedResources.tasks.list(PageRequest(1,5000)).valueOrThrow()
     assertTrue(initialTasks.items.isEmpty())
     val presentation = requireNotNull(model.fileSelection)
     if(transferCase) {
      val moving = targetCase == TargetCase.MOVE
      val method = if(moving) "storage.move" else "storage.copy"
      val actual = if(moving) "$root/Target/Source (1)" else "$root/Source (1)"
      val actualLabel = label(R.string.mobile_personal_space) + if(moving) " / Target / Source (1)" else " / Source (1)"
      val treeBefore = directoryPaths.toSet()
      requireNotNull(device.wait(Until.findObject(By.text("Source")),5000)).longClick()
      awaitTarget { presentation.receipt?.count == 1 }
      val receipt = requireNotNull(presentation.receipt)
      assertEquals(listOf("$root/Source"),receipt.items.map { it.path })
      assertTrue(receipt.items.single().directory)
      if(moving) clickText(label(R.string.mobile_move_to)) else {
       // Main navigation has another More tab. Select the action Button role, never the tab.
       val buttons = device.findObjects(By.text(label(R.string.mobile_more))).mapNotNull { textNode ->
        var node: UiObject2? = textNode;var depth = 0
        while(node != null && node.className != "android.widget.Button" && depth++ < 3) node = node.parent
        node?.takeIf { it.className == "android.widget.Button" && it.isEnabled && !it.visibleBounds.isEmpty }
       }.distinctBy { it.visibleBounds.toString() }
       assertEquals(1,buttons.size);buttons.single().click()
       clickText(label(R.string.mobile_copy_to))
      }
      awaitTarget { presentation.destination != null }
      val destination = requireNotNull(presentation.destination)
      suspend fun at(path:String?) = awaitTarget { presentation.destination === destination && destination.path == path &&
       !destination.loading && !destination.failed && destination.page > 0 }
      fun assertNoTransfer() {
       assertTrue(calls.none { it.first == "storage.copy" || it.first == "storage.move" })
       assertEquals(treeBefore,directoryPaths.toSet())
       assertEquals(receipt.owner,presentation.receipt?.owner);assertEquals(receipt.items,presentation.receipt?.items)
      }
      at(null);assertTrue(destination.keepBoth)
      assertEquals(receipt.owner,destination.receipt.owner)
      targetClick(R.string.mobile_personal_space);at(root);targetButton(!moving);assertNoTransfer()
      targetClickText("Source");at("$root/Source");targetButton(false);assertNoTransfer()
      targetClickText("Child");at("$root/Source/Child");targetButton(false);assertNoTransfer()
      device.pressBack();at("$root/Source");targetButton(false)
      device.pressBack();at(root);targetButton(!moving)
      if(moving) { targetClickText("Target");at("$root/Target");targetButton(true) }
      assertNoTransfer()
      targetClick(if(moving) R.string.mobile_move_here else R.string.mobile_copy_here)
      awaitTarget { presentation.result != null && !presentation.busy && presentation.destination == null }
      val result = requireNotNull(presentation.result)
      assertEquals(receipt.owner,result.receipt.owner);assertEquals(receipt.items,result.receipt.items)
      assertEquals(if(moving) "move" else "copy",result.action)
      assertEquals(listOf("$root/Source"),result.value.items.map { it.path })
      assertEquals(listOf("success"),result.value.items.map { it.status })
      assertEquals(listOf(actual),result.value.items.map { it.result })
      assertNull(presentation.receipt)
      assertEquals(1,calls.count { it.first == method })
      val expectedTree = if(moving) setOf("Target","Target/Source","Target/Source (1)","Target/Source (1)/Child")
       else treeBefore + setOf("Source (1)","Source (1)/Child")
      assertEquals(expectedTree,directoryPaths.toSet())
      assertTrue(device.wait(Until.hasObject(By.text(actualLabel)),5000))
      // Require original and actual names in the result surface, not a Source row underneath.
      var resultPanel = requireNotNull(device.wait(Until.findObject(By.text(label(R.string.mobile_batch_results))),5000))
      while(!resultPanel.hasObject(By.text(actualLabel))) resultPanel = requireNotNull(resultPanel.parent)
      assertTrue(resultPanel.hasObject(By.text("Source")))
      assertTrue(resultPanel.hasObject(By.text(label(R.string.mobile_batch_success))))
      clickText(label(R.string.mobile_close));awaitTarget { !presentation.resultVisible }
      instrumentation.runOnMainSync {
       assertSame(presentation,model.fileSelection);assertTrue(presentation.current())
       assertEquals(root,model.state.value.directory);assertSame(result,presentation.result)
       assertNull(presentation.receipt);assertNull(presentation.destination);assertNull(presentation.confirmation)
      }
      assertEquals(androidx.lifecycle.Lifecycle.State.RESUMED,scenario.state)
      val expectedRootNames = if(moving) listOf("Target") else listOf("Source","Source (1)","Target")
      awaitTarget { model.state.value.files.map { it.name } == expectedRootNames && !model.state.value.filesLoading }
      val summary = By.textStartsWith(label(R.string.mobile_batch_results)+" · ")
      requireNotNull(device.wait(Until.findObject(summary),5000)).click()
      awaitTarget { presentation.resultVisible }
      assertTrue(device.wait(Until.hasObject(By.text(actualLabel)),5000))
      device.pressBack();awaitTarget { !presentation.resultVisible }
      instrumentation.runOnMainSync {
       assertSame(presentation,model.fileSelection);assertTrue(presentation.current())
       assertEquals(root,model.state.value.directory);assertSame(result,presentation.result)
       assertNull(presentation.receipt);assertNull(presentation.destination);assertNull(presentation.confirmation)
      }
      assertEquals(androidx.lifecycle.Lifecycle.State.RESUMED,scenario.state)
      val reads = setOf("facade.bootstrap", "facade.refreshSession", "storage.readdir", "storage.stat",
       "storage.spaces", "facade.storageDevices", "gallery.media", "gallery.list")
      assertEquals(listOf(method),calls.map { it.first }.filterNot { it in reads })
      assertEquals(expectedTree,directoryPaths.toSet());assertTrue(trash.isEmpty())
      assertSame(fixedResources,runtime.currentAccount())
      assertEquals(initialTasks,fixedResources.tasks.list(PageRequest(1,5000)).valueOrThrow())
      assertTrue(fixtureFailures.toString(),fixtureFailures.isEmpty())
      step("selection_transfer_actual_name:$targetCase")
      report.put("passed",true).put("targetCase",targetCase.name).put("caseComplete",false).put("actual",actual)
      return
     }
     requireNotNull(device.wait(Until.findObject(By.text("A-permanent.txt")),5000)).longClick()
     awaitTarget { presentation.receipt?.count == 1 }
     clickText("B-recycle.txt");awaitTarget { presentation.receipt?.count == 2 }
     val receipt = requireNotNull(presentation.receipt)
     fun assertSource() {
      instrumentation.runOnMainSync {
       assertSame(presentation,model.fileSelection);assertTrue(presentation.current())
       assertEquals(receipt.owner,presentation.receipt?.owner);assertEquals(receipt.items,presentation.receipt?.items)
       assertEquals(root,model.state.value.directory);assertNull(presentation.result);assertFalse(presentation.busy)
      }
      assertEquals(androidx.lifecycle.Lifecycle.State.RESUMED,scenario.state)
     }
     if(targetCase == TargetCase.RETRY) failTargetCatalog.set(true)
     val catalogsBefore = catalogCalls()
     clickText(label(R.string.mobile_move_to));awaitTarget { presentation.destination != null }
     val destination = requireNotNull(presentation.destination)
     suspend fun settled(path: String?, devices: Boolean = false) {
      awaitTarget { presentation.destination === destination && destination.path == path &&
       destination.devices == devices && !destination.loading && !destination.failed && destination.page > 0 }
     }
     if(targetCase == TargetCase.RETRY) {
      awaitTarget { destination.failed && !destination.loading }
      assertEquals(catalogsBefore+1,catalogCalls());assertTrue(destination.rows.isEmpty())
      targetButton(false)
      assertFalse(targetDialog().hasObject(By.text(label(R.string.mobile_empty))))
      targetClick(R.string.mobile_retry);settled(null)
      assertEquals(catalogsBefore+2,catalogCalls())
     } else settled(null)
     assertEquals(2,destination.receipt.count);assertEquals(receipt.owner,destination.receipt.owner)
     assertTrue(destination.keepBoth)
     assertTrue(targetDialog().hasObject(By.text(context.getString(R.string.mobile_selected_files,2))))
     assertTrue(targetDialog().hasObject(By.text(label(R.string.mobile_personal_space))))
     assertTrue(targetDialog().hasObject(By.text(label(R.string.mobile_public_space))))
     targetButton(false)
     targetClick(R.string.mobile_storage_devices);settled(null,true);targetButton(false)
     targetClickText("Fixture Disk")
     if(targetCase == TargetCase.REOPEN) {
      awaitTarget { oldTargetReceived.count == 0L && destination.path == directRoot && destination.loading }
      assertTrue(destination.rows.isEmpty());assertFalse(destination.failed);targetButton(false)
      var oldCompletion: (suspend () -> Unit)? = null
      scenario.onActivity { oldCompletion = destination.readCompletion() }
      val awaitOldRead = requireNotNull(oldCompletion)
      targetClick(R.string.mobile_cancel);awaitTarget { presentation.destination == null };assertSource()
      assertTrue(device.wait(Until.gone(By.text(label(R.string.mobile_choose_target))),5000))
      dialogRoot = null;dialogOuter = null
      clickText(label(R.string.mobile_move_to))
      awaitTarget { presentation.destination != null && presentation.destination !== destination &&
       presentation.destination?.loading == false && presentation.destination?.failed == false }
      val reopened = requireNotNull(presentation.destination)
      targetClick(R.string.mobile_public_space)
      val publicRoot = "/spaces/sp_public/files"
      awaitTarget { newTargetReceived.count == 0L && reopened.path == publicRoot && reopened.loading }
      val newStack = reopened.stack.toList();val newCatalog = reopened.catalog
      var newCompletion: (suspend () -> Unit)? = null
      scenario.onActivity { newCompletion = reopened.readCompletion() }
      val awaitNewRead = requireNotNull(newCompletion)
      assertEquals(1L,releaseOldTarget.count);assertEquals(1L,releaseNewTarget.count)
      releaseOldTarget.countDown()
      awaitTarget { oldTargetDone.count == 0L };withTimeout(15000) { awaitOldRead() }
      instrumentation.runOnMainSync {
       assertSame(reopened,presentation.destination);assertTrue(reopened.current())
       assertEquals(publicRoot,reopened.path);assertEquals(newStack,reopened.stack);assertSame(newCatalog,reopened.catalog)
       assertTrue(reopened.loading);assertFalse(reopened.failed);assertTrue(reopened.rows.isEmpty())
       assertEquals(0,reopened.page);assertFalse(reopened.more);assertFalse(reopened.canSubmit())
       assertEquals(receipt.owner,reopened.receipt.owner);assertEquals(receipt.items,reopened.receipt.items)
       assertNull(model.state.value.error)
      }
      assertSource();targetButton(false)
      assertFalse(targetDialog().hasObject(By.text("Old Disk Folder")))
      releaseNewTarget.countDown()
      awaitTarget { newTargetDone.count == 0L };withTimeout(15000) { awaitNewRead() }
      awaitTarget { !reopened.loading && !reopened.failed && reopened.page == 1 }
      instrumentation.runOnMainSync {
       assertSame(reopened,presentation.destination);assertTrue(reopened.current())
       assertEquals(publicRoot,reopened.path);assertEquals(newStack,reopened.stack);assertSame(newCatalog,reopened.catalog)
       assertEquals(listOf("New Public Folder"),reopened.rows.map { it.name })
       assertEquals(listOf("$publicRoot/New Public Folder"),reopened.rows.map { it.path })
       assertFalse(reopened.more);assertTrue(reopened.canSubmit());assertTrue(reopened.keepBoth)
       assertNull(model.state.value.error)
      }
      visibleTarget("New Public Folder");targetButton(true)
      assertFalse(targetDialog().hasObject(By.text("Old Disk Folder")))
      val targetReads = calls.filter { it.first == "storage.readdir" && it.second.has("filter") }
      assertEquals(listOf(directSpace,"sp_public"),targetReads.map { it.second.getJSONObject("target").getString("spaceId") })
      assertEquals(catalogsBefore+2,catalogCalls())
      assertSource()
      targetClick(R.string.mobile_cancel);awaitTarget { presentation.destination == null };assertSource()
     } else if(targetCase == TargetCase.RETRY) {
      awaitTarget { destination.path == directRoot && destination.failed && !destination.loading }
      assertEquals(1,directoryCalls(1).size);assertEquals(0,destination.page);assertTrue(destination.rows.isEmpty())
      targetButton(false);assertFalse(targetDialog().hasObject(By.text(label(R.string.mobile_empty))))
      targetClick(R.string.mobile_retry);settled(directRoot,true)
      assertEquals(2,directoryCalls(1).size)
      assertEquals(directoryCalls(1)[0].second.toString(),directoryCalls(1)[1].second.toString())
      val firstRows = destination.rows.toList()
      assertEquals(targetFolders.take(100),firstRows.map { it.name });targetButton(true)
      visibleTarget(firstRows.first().name)
      withTimeout(60000) {
       while(!destination.failed) {
        val dialog = targetDialog()
        val row = requireNotNull(dialog.findObjects(By.textStartsWith("Folder-")).firstOrNull { !it.visibleBounds.isEmpty })
        var list = requireNotNull(row.parent)
        while(!list.isScrollable) list = requireNotNull(list.parent)
        list.scroll(Direction.DOWN,0.8f);delay(50)
       }
      }
      awaitTarget { destination.failed && !destination.loading }
      assertEquals(1,directoryCalls(2).size);assertEquals(1,destination.page)
      assertEquals(firstRows,destination.rows)
      val lastKnownRow = targetDialog().findObjects(By.textStartsWith("Folder-")).lastOrNull()?.text
       ?: error("Missing target directory rows")
      targetButton(false)
      // Prefetch can fail before the footer is visible; scroll the inner list to the actual Retry.
      visibleTarget(lastKnownRow)
      withTimeout(15000) {
       while(targetDialog().findObjects(By.text(label(R.string.mobile_retry))).none { !it.visibleBounds.isEmpty }) {
        val row = requireNotNull(targetDialog().findObjects(By.textStartsWith("Folder-")).firstOrNull { !it.visibleBounds.isEmpty })
        var list = requireNotNull(row.parent)
        while(!list.isScrollable) list = requireNotNull(list.parent)
        list.scroll(Direction.DOWN,0.5f);delay(50)
       }
      }
      targetClick(R.string.mobile_retry);settled(directRoot,true)
      assertEquals(2,directoryCalls(2).size)
      assertEquals(directoryCalls(2)[0].second.toString(),directoryCalls(2)[1].second.toString())
      assertEquals(2,destination.page);assertFalse(destination.more)
      assertEquals(targetFolders,destination.rows.map { it.name })
      assertEquals(110,destination.rows.map { it.path }.toSet().size);targetButton(true)
      targetClick(R.string.mobile_cancel);awaitTarget { presentation.destination == null };assertSource()
     } else {
      settled(directRoot,true);targetButton(true)
      targetClickText("Target Folder");settled("$directRoot/Target Folder",true);targetButton(true)
      assertTrue(destination.rows.isEmpty())
      device.pressBack();settled(directRoot,true);targetButton(true)
      device.pressBack();settled(null,true);targetButton(false)
      device.pressBack();settled(null,false);targetButton(false)
      device.pressBack();awaitTarget { presentation.destination == null };assertSource()
      assertTrue(device.wait(Until.gone(By.text(label(R.string.mobile_choose_target))),5000))
      dialogRoot = null;dialogOuter = null
      clickText(label(R.string.mobile_move_to))
      awaitTarget { presentation.destination != null && presentation.destination !== destination &&
       presentation.destination?.loading == false && presentation.destination?.failed == false }
      val reopened = requireNotNull(presentation.destination)
      targetClick(R.string.mobile_storage_devices)
      awaitTarget { reopened.devices }
      targetClickText("Fixture Disk")
      awaitTarget { reopened.path == directRoot && !reopened.loading && !reopened.failed }
      targetClickText("Target Folder")
      awaitTarget { reopened.path == "$directRoot/Target Folder" && !reopened.loading && !reopened.failed }
      targetClick(R.string.mobile_cancel);awaitTarget { presentation.destination == null };assertSource()
     }
     assertTrue(device.wait(Until.gone(By.text(label(R.string.mobile_choose_target))),5000))
     val reads = setOf("facade.bootstrap", "facade.refreshSession", "storage.readdir", "storage.stat",
      "storage.spaces", "facade.storageDevices", "gallery.media", "gallery.list")
     assertEquals(emptyList<String>(),calls.map { it.first }.filterNot { it in reads })
     assertEquals(listOf("A-permanent.txt","B-recycle.txt","C-unsupported.txt"),names.toList())
     assertTrue(trash.isEmpty());assertSame(fixedResources,runtime.currentAccount())
     assertEquals(initialTasks,fixedResources.tasks.list(PageRequest(1,5000)).valueOrThrow())
     assertTrue(fixtureFailures.toString(),fixtureFailures.isEmpty())
     step("selection_target:$targetCase")
     report.put("passed",true).put("targetCase",targetCase.name).put("caseComplete",false)
     return
    }
    if(targetCase != null) { verifyTarget(targetCase); return@use }
    suspend fun verifyLifecycle(lifecycle: LifecycleCase) {
     suspend fun awaitLifecycle(predicate: () -> Boolean) = withTimeout(15000) { while(!predicate()) delay(20) }
     suspend fun confirmPermanent() {
      clickText(label(R.string.mobile_delete));clickText(label(R.string.mobile_delete_permanently))
      awaitLifecycle { model.fileSelection?.confirmation?.permanent == true }
      clickText(label(R.string.mobile_delete_permanently))
     }
     fun assertRemovals(expected: List<String>) {
      val writes = calls.filter { it.first == "storage.remove" }
      assertEquals(expected,writes.map { it.second.getJSONObject("target").getString("path") })
      assertTrue(writes.all { it.second.getBoolean("permanent") &&
       it.second.getJSONObject("target").getString("spaceId") == "sp_${scope.userId}" })
      val allowed = setOf("facade.bootstrap", "facade.refreshSession", "storage.readdir", "storage.stat",
       "storage.spaces", "facade.storageDevices", "gallery.media", "gallery.list", "storage.remove")
      assertEquals(emptyList<String>(),calls.map { it.first }.filterNot { it in allowed })
     }
     fun mainTab(id: Int) {
      check(device.wait(Until.hasObject(By.text(label(id))),5000))
      device.findObjects(By.text(label(id))).maxBy { it.visibleBounds.bottom }.click()
     }
     suspend fun reopenThenBack(value: FileSelectionPresentation.Result) {
      val presentation = requireNotNull(model.fileSelection)
      val receipt = presentation.receipt
      val directory = model.state.value.directory
      fun assertSourceUnchanged() {
       instrumentation.runOnMainSync {
        assertSame(presentation,model.fileSelection)
        assertTrue(presentation.current())
        assertEquals(directory,model.state.value.directory)
        assertEquals(receipt?.owner,presentation.receipt?.owner)
        assertEquals(receipt?.items,presentation.receipt?.items)
        assertNull(presentation.confirmation);assertNull(presentation.destination)
        assertSame(value,presentation.result)
       }
       assertEquals(androidx.lifecycle.Lifecycle.State.RESUMED,scenario.state)
      }
      clickText(label(R.string.mobile_close));awaitLifecycle { model.fileSelection?.resultVisible == false }
      assertSourceUnchanged()
      val summary = By.textStartsWith(label(R.string.mobile_batch_results)+" · ")
      check(device.wait(Until.hasObject(summary),5000));device.findObject(summary).click()
      awaitLifecycle { model.fileSelection?.resultVisible == true }
      assertTrue(device.wait(Until.hasObject(By.text(label(R.string.mobile_batch_failed))),5000))
      device.pressBack();awaitLifecycle { model.fileSelection?.resultVisible == false }
      assertSourceUnchanged()
     }
     awaitLifecycle { model.fileSelection != null && !model.state.value.busy && !model.state.value.filesLoading }
     val fixedResources = requireNotNull(runtime.currentAccount())
     val initialTasks = fixedResources.tasks.list(PageRequest(1,5000)).valueOrThrow()
     assertTrue(initialTasks.items.isEmpty())
     val oldPresentation = requireNotNull(model.fileSelection)
     if(lifecycle == LifecycleCase.EXIT_SELECTION) {
      device.findObjects(By.desc(label(R.string.mobile_more))).minBy { it.visibleBounds.top }.click()
      clickText(label(R.string.mobile_select_files));awaitLifecycle { oldPresentation.receipt?.count == 0 }
      clickText(label(R.string.mobile_select_loaded));awaitLifecycle { oldPresentation.receipt?.count == 3 }
     } else {
      requireNotNull(device.wait(Until.findObject(By.text("A-permanent.txt")),5000)).longClick()
      awaitLifecycle { oldPresentation.receipt?.count == 1 }
     }
     val submitted = requireNotNull(oldPresentation.receipt)
     confirmPermanent()
     awaitLifecycle { removalReceived.count == 0L }
     assertFalse(names.contains("A-permanent.txt"));assertTrue(trash.isEmpty())
     assertRemovals(listOf("A-permanent.txt"))
     assertTrue(oldPresentation.busy);assertNull(oldPresentation.result)
     var originalCompletion: (suspend () -> Unit)? = null
     scenario.onActivity { originalCompletion = oldPresentation.operationCompletion() }
     val awaitOriginal = requireNotNull(originalCompletion)
     if(lifecycle == LifecycleCase.EXIT_SELECTION) {
      requireNotNull(device.wait(Until.findObject(By.desc(label(R.string.mobile_exit_selection))),5000)).click()
      awaitLifecycle { oldPresentation.receipt == null }
      assertSame(oldPresentation,model.fileSelection)
      assertEquals(root,model.state.value.directory)
      assertTrue(oldPresentation.busy);assertNull(oldPresentation.result)
      assertEquals(1L,releaseRemoval.count)
      releaseRemoval.countDown()
      awaitLifecycle { removalHandlerDone.count == 0L }
      withTimeout(15000) { awaitOriginal() }
      awaitLifecycle { oldPresentation.result != null && !oldPresentation.busy }
      val result = requireNotNull(oldPresentation.result)
      assertEquals(submitted.owner,result.receipt.owner)
      assertEquals(listOf("success","success","failed"),result.value.items.map { it.status })
      assertEquals(submitted.items.map { it.path },result.value.items.map { it.path })
      assertNull(oldPresentation.receipt)
      assertEquals(listOf("C-unsupported.txt"),names.toList())
      assertTrue(trash.isEmpty())
      assertRemovals(listOf("A-permanent.txt","B-recycle.txt","C-unsupported.txt"))
      reopenThenBack(result)
      assertNull(oldPresentation.receipt)
      assertTrue(device.wait(Until.gone(By.desc(label(R.string.mobile_exit_selection))),5000))
      assertRemovals(listOf("A-permanent.txt","B-recycle.txt","C-unsupported.txt"))
     } else {
      mainTab(R.string.mobile_mine);awaitLifecycle { model.fileSelection == null }
      assertFalse(names.contains("A-permanent.txt"))
      mainTab(R.string.mobile_files)
      awaitLifecycle { model.fileSelection != null && model.fileSelection !== oldPresentation &&
       !model.state.value.busy && !model.state.value.filesLoading }
      val current = requireNotNull(model.fileSelection)
      assertNotEquals(oldPresentation.identity,current.identity)
      requireNotNull(device.wait(Until.findObject(By.text("C-unsupported.txt")),5000)).longClick()
      awaitLifecycle { current.receipt?.count == 1 }
      val fresh = requireNotNull(current.receipt)
      assertEquals(listOf("$root/C-unsupported.txt"),fresh.items.map { it.path })
      assertNull(current.result);assertNull(model.state.value.error)
      assertEquals(1L,releaseRemoval.count)
      releaseRemoval.countDown()
      awaitLifecycle { removalHandlerDone.count == 0L }
      withTimeout(15000) { awaitOriginal() }
      instrumentation.runOnMainSync {
       assertSame(current,model.fileSelection)
       assertEquals(fresh.owner,current.receipt?.owner);assertEquals(fresh.items,current.receipt?.items)
       assertNull(current.result);assertFalse(current.resultVisible);assertNull(current.confirmation)
       assertNull(current.destination);assertFalse(current.busy);assertNull(model.state.value.error)
      }
      assertFalse(names.contains("A-permanent.txt"))
      assertTrue(trash.isEmpty());assertRemovals(listOf("A-permanent.txt"))
      confirmPermanent()
      awaitLifecycle { current.result != null && !current.busy }
      val result = requireNotNull(current.result)
      assertEquals(fresh.owner,result.receipt.owner)
      assertEquals(listOf("$root/C-unsupported.txt"),result.value.items.map { it.path })
      assertEquals(listOf("failed"),result.value.items.map { it.status })
      assertEquals(fresh.items,current.receipt?.items)
      assertEquals(listOf("B-recycle.txt","C-unsupported.txt"),names.toList())
      assertRemovals(listOf("A-permanent.txt","C-unsupported.txt"))
      reopenThenBack(result)
      assertRemovals(listOf("A-permanent.txt","C-unsupported.txt"))
     }
     assertSame(fixedResources,runtime.currentAccount())
     assertEquals(initialTasks,fixedResources.tasks.list(PageRequest(1,5000)).valueOrThrow())
     assertTrue(fixtureFailures.toString(),fixtureFailures.isEmpty())
     step("selection_dispatched_lifecycle:$lifecycle")
     report.put("passed",true).put("lifecycle",lifecycle.name).put("caseComplete",false)
     return
    }
    if(lifecycle != null) { verifyLifecycle(lifecycle); return@use }
    suspend fun verifyWindow() {
     suspend fun awaitWindow(predicate: () -> Boolean) = withTimeout(15000) { while(!predicate()) delay(20) }
     awaitWindow { model.fileSelection != null && !model.state.value.busy && !model.state.value.filesLoading }
     val fixedResources = requireNotNull(runtime.currentAccount())
     val initialTasks = fixedResources.tasks.list(PageRequest(1, 5000)).valueOrThrow()
     assertTrue(initialTasks.items.isEmpty())
     val initialNames = model.state.value.files.map { it.name }
     assertEquals(windowNames.take(100), initialNames)
     val selectedName = windowNames[150]; val selectedPath = "$root/$selectedName"
     assertFalse(selectedName in initialNames)
     // Drive LazyColumn paging through the actual accessibility surface, never inject rows or selection.
     withTimeout(60000) {
      while(!device.hasObject(By.text(selectedName))) {
       requireNotNull(device.findObjects(By.scrollable(true)).maxByOrNull { it.visibleBounds.height() })
        .scroll(Direction.DOWN, 0.8f)
       delay(50)
      }
     }
     awaitWindow { model.state.value.filePage >= 2 && !model.state.value.busy && !model.state.value.filesLoading }
     assertTrue(calls.any { it.first == "storage.readdir" && it.second.getJSONObject("pagination").getInt("page") == 2 })
     device.findObject(By.text(selectedName)).longClick()
     awaitWindow { model.fileSelection?.receipt?.count == 1 }
     val original = requireNotNull(model.fileSelection?.receipt)
     assertEquals(listOf(selectedPath), original.items.map { it.path })
     assertNull(model.state.value.preview)
     // The directory's saved scroll position survives sorting: return to top before changing query.
     check(UiScrollable(UiSelector().scrollable(true)).scrollToBeginning(80))
     assertTrue(device.wait(Until.hasObject(By.text(windowNames.first())),5000))
     clickText(label(R.string.mobile_sort)); clickText(label(R.string.mobile_size))
     // Do not wait for busy=false while the response needed to clear busy is held.
     awaitWindow { sortedFirstRequested.count == 0L && model.state.value.sort == "size" && model.state.value.files.isEmpty() }
     assertEquals(original.owner, model.fileSelection?.receipt?.owner)
     assertEquals(original.items, model.fileSelection?.receipt?.items)
     assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.mobile_selected_files,1))),5000))
     var selectButton = requireNotNull(device.wait(Until.findObject(By.text(label(R.string.mobile_select_loaded))),5000))
     // Disabled Compose buttons may be non-clickable; identify the Button role, not clickability.
     var buttonDepth = 0
     while(selectButton.className != "android.widget.Button" && buttonDepth++ < 3)
      selectButton = requireNotNull(selectButton.parent) { "No selection button semantics" }
     assertEquals("android.widget.Button", selectButton.className)
     assertFalse(selectButton.isEnabled)
     releaseSortedFirst.countDown()
     val expectedWindow = windowNames.sortedBy(::fixtureSize).take(100)
     awaitWindow { model.state.value.files.map { it.name } == expectedWindow && !model.state.value.busy && !model.state.value.filesLoading }
     val window = model.state.value.files.toList()
     assertFalse(window.any { it.path.value == selectedPath })
     assertEquals(original.owner, model.fileSelection?.receipt?.owner)
     assertEquals(original.items, model.fileSelection?.receipt?.items)
     clickText(label(R.string.mobile_select_loaded))
     awaitWindow { model.fileSelection?.receipt?.count == 101 }
     val union = requireNotNull(model.fileSelection?.receipt)
     assertEquals(listOf(selectedPath) + window.map { it.path.value }, union.items.map { it.path })
     assertEquals(original.items.single(), union.items.first())
     assertEquals(original.owner.source, union.owner.source)
     assertNotEquals(original.owner.selection, union.owner.selection)
     clickText(label(R.string.mobile_select_loaded))
     awaitWindow { model.fileSelection?.receipt?.count == 0 }
     val cleared = requireNotNull(model.fileSelection?.receipt)
     assertTrue(cleared.items.isEmpty())
     assertEquals(original.owner.source, cleared.owner.source)
     assertNotEquals(union.owner.selection, cleared.owner.selection)
     assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.mobile_selected_files,0))),5000))
     assertFalse(model.state.value.files.any { it.path.value == selectedPath })
     val allowedReads = setOf("facade.bootstrap", "facade.refreshSession", "storage.readdir", "storage.stat",
      "storage.spaces", "facade.storageDevices", "gallery.media", "gallery.list")
     assertEquals(emptyList<String>(), calls.map { it.first }.filterNot { it in allowedReads })
     assertSame(fixedResources, runtime.currentAccount())
     assertEquals(initialTasks, fixedResources.tasks.list(PageRequest(1, 5000)).valueOrThrow())
     assertTrue(fixtureFailures.toString(), fixtureFailures.isEmpty())
     step("selection_sorted_empty_window_union_clear")
     report.put("passed",true).put("windowOnly",true).put("caseComplete",false)
      .put("initialWindow",JSONArray(initialNames)).put("sortedWindow",JSONArray(expectedWindow))
      .put("selectedPath",selectedPath).put("unionCount",union.count)
     return
    }
    if(windowOnly) { verifyWindow(); return@use }
    suspend fun verifySelection() {
     suspend fun selectionReady() = withTimeout(10000) {
      while(model.fileSelection == null || model.state.value.busy || model.fileSelection?.busy == true || model.state.value.filesLoading) delay(20)
     }
     suspend fun awaitUi(predicate: () -> Boolean) = withTimeout(10000) { while(!predicate()) delay(20) }
     selectionReady()
     // Real top-level More, not a direct presentation method call.
     device.findObjects(By.desc(label(R.string.mobile_more))).minByOrNull { it.visibleBounds.top }!!.click()
     clickText(label(R.string.mobile_select_files));awaitUi { model.fileSelection?.receipt?.count == 0 }
     assertEquals(0,model.fileSelection?.receipt?.count)
     assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.mobile_selected_files,0))),5000))
     clickText("A-permanent.txt");awaitUi { model.fileSelection?.receipt?.count == 1 };assertEquals(1,model.fileSelection?.receipt?.count)
     assertNull(model.state.value.preview)
     val owner=requireNotNull(model.fileSelection?.receipt).owner
     clickText(label(R.string.mobile_sort));clickText(label(R.string.mobile_size));awaitUi { model.state.value.sort == "size" && !model.state.value.busy && !model.state.value.filesLoading };selectionReady()
     assertEquals(owner,model.fileSelection?.receipt?.owner)
     clickText(label(R.string.mobile_select_loaded));awaitUi { model.fileSelection?.receipt?.count == 3 };assertEquals(3,model.fileSelection?.receipt?.count)
     clickText(label(R.string.mobile_select_loaded));awaitUi { model.fileSelection?.receipt?.count == 0 };assertEquals(0,model.fileSelection?.receipt?.count)
     device.pressBack();awaitUi { model.fileSelection?.receipt == null };selectionReady();assertNull(model.fileSelection?.receipt)
     assertEquals(root,model.state.value.directory)
     assertEquals(androidx.lifecycle.Lifecycle.State.RESUMED,scenario.state)
     assertEquals(0,calls.count {it.first=="storage.remove"})
     device.findObject(By.text("A-permanent.txt")).longClick();awaitUi { model.fileSelection?.receipt?.count == 1 };selectionReady()
     assertEquals(listOf("$root/A-permanent.txt"),model.fileSelection?.receipt?.items?.map {it.path})
     assertNull(model.state.value.preview)
     check(context.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT) { "Selection rotation fixture requires a natural-portrait device" }
     val held=requireNotNull(model.fileSelection?.receipt).owner
     try {
      device.setOrientationLeft();awaitUi { context.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE };device.waitForIdle();selectionReady()
      assertEquals(held,model.fileSelection?.receipt?.owner)
      device.setOrientationNatural();awaitUi { context.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT };device.waitForIdle();selectionReady()
      scenario.recreate();scenario.onActivity {model=ViewModelProvider(it)[AppModel::class.java]};selectionReady()
      assertEquals(held,model.fileSelection?.receipt?.owner)
     } finally {device.unfreezeRotation()}
     clickText(label(R.string.mobile_select_loaded));awaitUi { model.fileSelection?.receipt?.count == 3 };assertEquals(3,model.fileSelection?.receipt?.count)
     clickText(label(R.string.mobile_delete));clickText(label(R.string.mobile_delete_permanently))
     awaitUi { model.fileSelection?.confirmation?.permanent == true }
     assertEquals(0,calls.count {it.first=="storage.remove"})
     clickText(label(R.string.mobile_delete_permanently))
     withTimeout(10000) {while(model.fileSelection?.result==null || model.fileSelection?.busy==true)delay(20)}
     val outcome=requireNotNull(model.fileSelection?.result)
     assertEquals(listOf("success","success","failed"),outcome.value.items.map {it.status})
     assertEquals(3,calls.count {it.first=="storage.remove"})
     assertTrue(calls.filter {it.first=="storage.remove"}.all {it.second.getBoolean("permanent")})
     assertEquals(listOf("$root/C-unsupported.txt"),model.fileSelection?.receipt?.items?.map {it.path})
     clickText(label(R.string.mobile_close));awaitUi { model.fileSelection?.resultVisible == false }
     check(device.wait(Until.hasObject(By.textStartsWith(label(R.string.mobile_batch_results)+" · ")),5000))
     device.findObject(By.textStartsWith(label(R.string.mobile_batch_results)+" · ")).click()
     awaitUi { model.fileSelection?.resultVisible == true }
     assertTrue(device.wait(Until.hasObject(By.text(label(R.string.mobile_batch_failed))),5000))
     assertEquals(3,calls.count {it.first=="storage.remove"})
     clickText(label(R.string.mobile_close));step("ordinary_selection_entry_back_recreate_result")
     report.put("passed",true).put("selectionOnly",true).put("caseComplete",false)
     File("$trace.json").writeText(report.toString(2))
     return
    }
    if(selectionOnly) { verifySelection(); return@use }
    if(!sessionOnly) {
    iconNear(R.string.mobile_more,"A-permanent.txt");clickText(label(R.string.mobile_delete_permanently));clickText(label(R.string.mobile_cancel))
    assertEquals(0,calls.count {it.first=="storage.remove"});step("permanent_cancel")
    iconNear(R.string.mobile_more,"A-permanent.txt");clickText(label(R.string.mobile_delete_permanently));clickText(label(R.string.mobile_delete_permanently));ready()
    assertFalse(names.contains("A-permanent.txt"));assertTrue(calls.single {it.first=="storage.remove"}.second.getBoolean("permanent"));assertTrue(trash.isEmpty());step("permanent_one_request")
    val row=device.findObject(By.text("B-recycle.txt")).visibleBounds
    device.swipe(device.displayWidth*9/10,row.centerY(),device.displayWidth/10,row.centerY(),30)
    clickText(label(R.string.mobile_trash));ready()
    assertEquals(listOf("B-recycle.txt"),trash.toList());assertEquals(2,calls.count {it.first=="storage.remove"});step("swipe_recycle")
    iconNear(R.string.mobile_more,"C-unsupported.txt");clickText(label(R.string.mobile_delete_permanently));clickText(label(R.string.mobile_delete_permanently));ready()
    assertEquals(3,calls.count {it.first=="storage.remove"});assertTrue(names.contains("C-unsupported.txt"));assertNotNull(model.state.value.error)
    scenario.onActivity {model.dismissError()};step("unsupported_no_fallback")
    clickText(label(R.string.mobile_recycle_bin));ready()
    assertNotNull(model.state.value.trashScope)
    assertEquals("sp_${scope.userId}",model.state.value.trashScope?.application?.spaceId)
    assertEquals("B-recycle.txt",model.state.value.trash.single().name)
    iconNear(R.string.mobile_restore,"B-recycle.txt");ready();assertTrue(names.contains("B-recycle.txt"));assertTrue(trash.isEmpty())
    clickText(label(R.string.mobile_close));step("personal_original")
    clickText(label(R.string.mobile_system_trash));ready();assertTrue(model.state.value.trashLoadFailed);assertNotNull(model.state.value.error)
    scenario.onActivity {model.dismissError()};assertTrue(device.wait(Until.gone(By.text(label(R.string.mobile_trash_empty))),5000));step("permission_not_empty")
    denySystem.set(false);scenario.onActivity {model.trash()};ready();assertEquals(3,model.state.value.systemTrash.size)
    iconNear(R.string.mobile_restore,"native-unknown.txt");ready()
    assertNotNull(model.state.value.error);assertEquals(3,model.state.value.systemTrash.size)
    assertEquals(setOf("trashId"),calls.last {it.first=="storage.systemTrashRestore"}.second.keys().asSequence().toSet())
    scenario.onActivity {model.dismissError()};step("unknown_original_retained_no_picker")
    iconNear(R.string.mobile_restore,"native-known.txt");ready()
    assertEquals("$root/original/native-known (1).txt",model.state.value.restoredPath);assertEquals(2,model.state.value.systemTrash.size)
    clickText(label(R.string.mobile_close));step("original_collision_actual_name")
    iconNear(R.string.mobile_delete_permanently,"native-delete.txt");clickText(label(R.string.mobile_cancel))
    assertEquals(0,calls.count {it.first=="storage.systemTrashDelete"})
    iconNear(R.string.mobile_delete_permanently,"native-delete.txt");clickText(label(R.string.mobile_delete_permanently));ready()
    assertEquals(1,calls.count {it.first=="storage.systemTrashDelete"});assertEquals(listOf("native-unknown"),system.toList());step("system_delete_cancel_confirm")
    } else {
     denySystem.set(false);scenario.onActivity {check(model.beginTrash(model.state.value) {true});model.trash()};ready()
     assertNotNull(model.state.value.trashScope)
     scenario.onActivity {model.selectTrash(true)};ready()
    }
    // A confirmation or restore captured before re-login cannot use the new session, even for the same account.
    val staleSystemEntry=model.state.value.systemTrash.first {it.id=="native-unknown"}
    val api=com.hea.cli.mobile.client.AndroidServerClient(runtime).fileOperations()
    api.removeFile("$root/B-recycle.txt")
    scenario.onActivity {model.selectTrash(false)};ready()
    scenario.onActivity {model.prepareTrashDeletion(model.state.value.trash.single())};ready()
    val oldConfirmation=requireNotNull(model.state.value.trashConfirmation)
    val oldSession=runtime.currentAccount()!!.session
    val deletesBefore=calls.count {it.first=="storage.trashDelete"}
    runtime.activate(SavedSession(account,ref,System.currentTimeMillis()+300000)).valueOrThrow()
    scenario.onActivity {model.confirmTrashDeletion(oldConfirmation)};ready()
    assertNull(model.state.value.error)
    assertEquals(deletesBefore,calls.count {it.first=="storage.trashDelete"});assertEquals(listOf("B-recycle.txt"),trash.toList())
    val restoresBefore=calls.count {it.first=="storage.trashRestore"}
    scenario.onActivity {model.restoreTrash("B-recycle.txt",oldSession)};ready()
    assertNull(model.state.value.error);assertEquals(restoresBefore,calls.count {it.first=="storage.trashRestore"})
    val systemRestoresBefore=calls.count {it.first=="storage.systemTrashRestore"}
    scenario.onActivity {model.restoreSystemTrash(staleSystemEntry,oldSession)};ready()
    assertNull(model.state.value.error);assertEquals(systemRestoresBefore,calls.count {it.first=="storage.systemTrashRestore"})
    step("old_session_confirm_and_restores_rejected")
    report.put("passed",true).put("checks",if(sessionOnly)3 else 13).put("sessionOnly",sessionOnly).put("removeRequests",calls.count {it.first=="storage.remove"}).put("restoreRequests",calls.count {it.first=="storage.systemTrashRestore"})
   }
  } catch(e:Throwable) {
   step("failed:${e.javaClass.simpleName}:${e.message}");device.dumpWindowHierarchy(File("$trace.xml"));device.takeScreenshot(File("$trace.png"));throw e
  } finally {
   releaseSortedFirst.countDown(); releaseSortedLater.countDown(); releaseRemoval.countDown()
   releaseOldTarget.countDown();releaseNewTarget.countDown()
   File("$trace.json").writeText(report.toString(2))
   runtime.currentAccount()?.takeIf {it.session.account.scope==scope}?.let {runtime.close(it.session)}
   AndroidTaskScheduler(context).cancelAccount(scope)
   runtime.credentials.remove(scope);runtime.sessions.remove(scope);runtime.registry.removeAccount(scope)
   runtime.endpoints.replace(scope.server,emptyList());if(previous!=null)runtime.registry.select(previous).valueOrThrow()
   socket.close();clients.forEach {runCatching {it.close()}};threads.shutdownNow()
   // Keep diagnostics and fixture local files; never delete logs or unrelated accounts.
  }
 }
}
