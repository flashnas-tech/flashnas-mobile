package com.hea.cli.mobile.ui

import android.webkit.WebView
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.hea.cli.mobile.client.*
import com.hea.cli.mobile.miniapp.*
import com.hea.cli.mobile.sdk.miniapp.MiniWebView
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Production Compose and packaged mini-app UI with explicit synthetic data, no user NAS mutation. */
@RunWith(AndroidJUnit4::class)
class AndroidUiSixFixesTest {
    private val ins=InstrumentationRegistry.getInstrumentation()
    private val device=UiDevice.getInstance(ins)
    private val context=ins.targetContext
    private fun shot(name:String) { device.waitForIdle();Thread.sleep(500);assertTrue(device.takeScreenshot(File(context.getExternalFilesDir(null),"ui6-$name.png"))) }
    private fun js(s:ActivityScenario<MainActivity>,w:WebView,source:String):String {
        val out=AtomicReference<String>();val latch=CountDownLatch(1)
        s.onActivity{w.evaluateJavascript(source){out.set(it);latch.countDown()}}
        assertTrue(latch.await(5,TimeUnit.SECONDS));return out.get()
    }
    private fun await(s:ActivityScenario<MainActivity>,w:WebView,expression:String) {
        val until=System.nanoTime()+TimeUnit.SECONDS.toNanos(15)
        while(System.nanoTime()<until){if(js(s,w,expression)=="true")return;Thread.sleep(100)}
        fail(expression+"; body="+js(s,w,"document.body.innerText"))
    }
    private fun click(s:ActivityScenario<MainActivity>,w:WebView,text:String) {
        val q=JSONObject.quote(text)
        await(s,w,"[...document.querySelectorAll('button')].some(b=>b.textContent.trim()===$q&&!b.disabled)")
        js(s,w,"[...document.querySelectorAll('button')].find(b=>b.textContent.trim()===$q).click()")
    }
    @Test fun productionSearchShowsCompactBoxAndLiteralHighlights() {
        val style=androidx.compose.ui.text.SpanStyle(fontWeight=androidx.compose.ui.text.font.FontWeight.Bold)
        assertEquals(listOf(0,6), markedSearchText("NAS / nas", "nas", style).spanStyles.map { it.start })
        assertEquals(1, markedSearchText("相册相机", "相册", style).spanStyles.size)
        assertEquals(listOf(0,4), markedSearchText("a.* a.*", "a.*", style).spanStyles.map { it.start })
        assertTrue(markedSearchText("NAS", "", style).spanStyles.isEmpty())
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            s.onActivity { a ->
                val model=ViewModelProvider(a)[AppModel::class.java]
                a.setContent { MaterialTheme {
                    val state=androidx.compose.runtime.remember { SearchPresentation(model,kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main),null,false).apply {
                        draft="nas";term="nas";groups=listOf(ClientSearchGroup(ClientSearchScope.ALBUMS,listOf(
                            ClientSearchHit("album",album=ClientAlbum("fixture","NAS 相册 · nas 家庭备份",12),excerpt="NAS 相册与 nas 文件查询")),1,false))
                    } }
                    Box(Modifier.safeDrawingPadding()) { SearchPage(state,model,{}, { _, _ -> }) }
                } }
            }
            assertNotNull(device.wait(Until.findObject(By.text("NAS 相册 · nas 家庭备份")),10000))
            shot("search")
        }
    }
    @Test fun drawerDoesNotStealContentSwipeAndStillOpensExplicitly() {
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            Thread.sleep(1200)
            device.findObject(By.text(context.getString(com.hea.cli.mobile.testhost.R.string.mobile_agree_continue)))?.click()
            Thread.sleep(500)
            s.onActivity { a ->
                val model=ViewModelProvider(a)[AppModel::class.java]
                val field=AppModel::class.java.getDeclaredField("mutable").apply{isAccessible=true}
                @Suppress("UNCHECKED_CAST") val flow=field.get(model) as kotlinx.coroutines.flow.MutableStateFlow<AppModel.State>
                val scope=com.hea.cli.common.scope.AccountScope(com.hea.cli.common.scope.ServerIdentity("ui6"),"fixture")
                val account=com.hea.cli.common.scope.AccountRecord(scope,com.hea.cli.protocol.common.UserIdentity("fixture","Fixture"))
                flow.value=flow.value.copy(account=account,personalRoot="/fixture",nickname="Fixture",cachedSession=true)
            }
            val title=context.getString(com.hea.cli.mobile.testhost.R.string.mobile_accounts_computers)
            device.waitForIdle();device.swipe(device.displayWidth/4,device.displayHeight/2,device.displayWidth*3/4,device.displayHeight/2,30)
            assertFalse(device.hasObject(By.text(title)))
            assertNotNull(device.wait(Until.findObject(By.text("F")),5000));device.findObject(By.text("F")).click()
            assertNotNull(device.wait(Until.findObject(By.text(title)),5000))
            shot("drawer")
            device.pressBack();assertTrue(device.wait(Until.gone(By.text(title)),5000))
        }
    }
    @Test fun registeredMiniQueriesSurviveReopenWithoutContactingNas(): Unit = runBlocking {
        val storage = com.hea.cli.mobile.storage.AndroidPlatformStorage(context)
        val caches = com.hea.cli.mobile.storage.AndroidCacheManager(storage)
        val server = com.hea.cli.common.scope.ServerIdentity("mini-offline-" + java.util.UUID.randomUUID())
        val reachability = NasReachability()
        var address = "smb://192.168.1.2"
        var calls = 0
        var deny = false
        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            lateinit var model: AppModel
            activity.onActivity { model = ViewModelProvider(it)[AppModel::class.java] }
            for (id in listOf("network", "management")) {
                val installed = MiniAppLoader(model.miniPackages).open(id)
                suspend fun open(user: String, expected: String, nas: com.hea.cli.common.scope.ServerIdentity = server) {
                    val account = com.hea.cli.common.scope.AccountScope(nas, user)
                    val locations = (storage.locate(account) as com.hea.cli.protocol.common.Outcome.Success).value
                    val disk = com.hea.cli.mobile.storage.AndroidQuerySnapshots(locations, caches, miniApps = true)
                    val cache = MiniQueryCache(disk, { !reachability.cacheOnly.value }, {})
                    fun live(): JsonObject {
                        calls++
                        check(!reachability.cacheOnly.value) { "unexpected_offline_read" }
                        if (deny) error("permission_denied")
                        return if (id == "network") Json.parseToJsonElement("""{"serverName":"home","userName":"alice","platform":{"os":"linux"},"smb":{"enabled":true,"ready":true,"addresses":["$address"]},"webdav":{"enabled":false,"ready":false,"addresses":[]}}""").jsonObject
                        else Json.parseToJsonElement("""{"userName":"alice","role":"admin"}""").jsonObject
                    }
                    val host = if (id == "network") NetworkHost { _,_,_ -> live() }.withOfflineSharing(cache)
                        else ManagementHost(object : ManagementWire {
                            override suspend fun call(method:String, params:JsonObject, mutation:Boolean) = live()
                            override fun sha256(value:String) = error("unexpected_mutation")
                        }).withOfflineOverview(cache) { "home" }
                    lateinit var view: MiniWebView
                    activity.onActivity { a ->
                        view = MiniWebView(a,installed,model.miniPackages,MiniBridge(id,"fixture",{"fixture"},host,locale={"zh"}))
                        a.setContentView(view)
                    }
                    try {
                        await(activity,view,"document.body.innerText.includes("+JSONObject.quote(expected)+")")
                        if (expected.contains("显示上次")) {
                            if(id=="network") assertEquals(address, Json.parseToJsonElement(js(activity,view,"document.querySelector('input').value")).jsonPrimitive.content)
                            else {
                                await(activity,view,"document.body.innerText.includes('home') && document.body.innerText.includes('alice')")
                                assertEquals("false",js(activity,view,"document.body.innerText.includes('用户管理')"))
                            }
                        }
                        if(expected.contains("没有保存")) assertEquals("false",js(activity,view,"document.body.innerText.includes('alice') || !!document.querySelector('input')"))
                    } finally { activity.onActivity { view.release() } }
                }
                reachability.useCache(false);deny=false
                open("alice",if(id=="network") "SMB" else "用户管理")
                reachability.useCache(true)
                val before = calls
                open("alice","显示上次信息")
                open("bob","没有保存")
                open("alice","没有保存",com.hea.cli.common.scope.ServerIdentity("other-" + server.deviceId))
                assertEquals(before,calls)
                reachability.useCache(false);address="smb://192.168.1.3"
                open("alice",if(id=="network") "SMB" else "用户管理")
                reachability.useCache(true);open("alice","显示上次信息")
                reachability.useCache(false);deny=true
                open("alice","没有执行此操作的权限")
                reachability.useCache(true);open("alice","没有保存")
            }
        }
    }
    @Test fun offlineSyncShowsBoundFoldersAndLocalFilesWithoutNas(): Unit = runBlocking {
        val storage = com.hea.cli.mobile.storage.AndroidPlatformStorage(context)
        val account = com.hea.cli.common.scope.AccountScope(com.hea.cli.common.scope.ServerIdentity("offline-sync-" + java.util.UUID.randomUUID()), "fixture")
        val locations = (storage.locate(account) as com.hea.cli.protocol.common.Outcome.Success).value
        val disk = com.hea.cli.mobile.storage.AndroidQuerySnapshots(locations, com.hea.cli.mobile.storage.AndroidCacheManager(storage), miniApps = true)
        val cache = MiniQueryCache(disk, { false }, {})
        val device = object : SyncDevice by UnavailableSyncDevice {
            override suspend fun localFolders() = Json.parseToJsonElement(
                """[{"folderId":"notes","localPath":"/Documents/Notes","state":"paused"},{"folderId":"photos","localPath":"/Pictures","state":"syncing","receiveItems":2}]"""
            ).jsonArray
            override fun folder(folderId: String) = this
            override suspend fun files(path:String,page:Int) = Json.parseToJsonElement(
                """{"files":[{"name":"Offline.md","path":"Offline.md","directory":false}],"hasMore":false}"""
            ).jsonObject
        }
        var calls = 0
        val host = SyncHost(AccessWire { _,_,_ -> calls++;error("unexpected NAS request") },device).withOfflineFolders(cache) { "Office NAS" }
        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            lateinit var model: AppModel
            activity.onActivity { model=ViewModelProvider(it)[AppModel::class.java] }
            val installed = MiniAppLoader(model.miniPackages).open("sync")
            lateinit var view: MiniWebView
            activity.onActivity { a ->
                view=MiniWebView(a,installed,model.miniPackages,MiniBridge("sync","fixture",{"fixture"},host,locale={"zh"}))
                a.setContentView(view)
            }
            try {
                await(activity,view,"['Office NAS','/Documents/Notes','/Pictures','已暂停','正在同步'].every(s=>document.body.innerText.includes(s))")
                assertEquals("false",js(activity,view,"document.body.innerText.includes('重试')"))
                click(activity,view,"查看文件")
                await(activity,view,"document.body.innerText.includes('Offline.md')")
                assertEquals(0,calls)
            } finally { activity.onActivity { view.release() } }
        }
    }

    @Test fun packagedQuickAccessReadsAndSavesWithoutRelayDependency():Unit=runBlocking {
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            lateinit var model:AppModel;s.onActivity{model=ViewModelProvider(it)[AppModel::class.java]}
            val installed=MiniAppLoader(model.miniPackages).open("access")
            var config=buildJsonObject {put("name", "home-nas");put("enabled",true);put("revision",1)}
            var writes=0
            val host=AccessHost(wire = { method, params, mutation ->
                when(method){
                    "cloudDiscovery.get" -> config
                    "cloudDiscovery.configure" -> {assertTrue(mutation);writes++;config=buildJsonObject{put("name",params.getValue("name"));put("enabled",params.getValue("enabled"));put("revision",2)};config}
                    "remoteAccessor.status" -> buildJsonObject {put("bindingState","unbound");put("hasToken",false);put("connected",false);put("enabled",true);put("installed",true)}
                    else -> error("unexpected_method")
                }
            })
            lateinit var view:MiniWebView
            s.onActivity { a ->view=MiniWebView(a,installed,model.miniPackages,MiniBridge("access","fixture",{"fixture"},host,locale={"zh"}));a.setContentView(view)}
            try {
                await(s,view,"document.body.innerText.includes('home-nas')")
                assertEquals("false",js(s,view,"document.body.innerText.includes('访问码')"));shot("access")
                click(s,view,"编辑")
                js(s,view,"(()=>{let e=document.querySelector('[data-testid=access-name]');e.value='new-home';e.dispatchEvent(new Event('input',{bubbles:true}))})()")
                click(s,view,"保存")
                await(s,view,"!document.querySelector('.sheet')&&document.body.innerText.includes('new-home')")
                assertEquals(1,writes)
            } finally {s.onActivity{view.release()}}
        }
    }
    @Test fun watchedDirectoryUsesFullPagePickerAndPreservesSelection():Unit=runBlocking {
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            lateinit var model:AppModel;s.onActivity{model=ViewModelProvider(it)[AppModel::class.java]}
            val installed=MiniAppLoader(model.miniPackages).open("management")
            val space=buildJsonObject{put("spaceId","sp_host_root");put("kind","direct");put("name","/");put("roots",JsonArray(listOf(JsonPrimitive("Users/fixture"))))}
            var selected:JsonObject?=null
            val host=MiniHost { operation,params ->
                when {
                    operation=="fs.list" && params["target"]==null -> buildJsonObject {put("spaces",JsonArray(listOf(space)))}
                    operation=="fs.list" -> buildJsonObject {
                        val target=params["target"]!!.jsonObject
                        put("files",JsonArray((1..35).map { buildJsonObject{put("name","Folder-$it");put("location",buildJsonObject{put("spaceId","sp_host_root");put("path",target["path"]!!.jsonPrimitive.content+"/Folder-$it")})} }))
                        put("pagination",buildJsonObject{put("hasMore",false)})
                    }
                    params["method"]?.jsonPrimitive?.content=="management.overview" -> buildJsonObject{put("user",buildJsonObject{put("userId","fixture");put("userName","Fixture");put("nickname","Fixture");put("role","admin")})}
                    params["method"]?.jsonPrimitive?.content=="management.watchedDirectories" -> buildJsonObject{put("directories",JsonArray(listOf(buildJsonObject{put("spaceId","sp_host_root");put("path","Users/fixture/Downloads/long-directory-name/docs-res")})))}
                    params["method"]?.jsonPrimitive?.content=="management.watchDirectory" -> { selected=params["target"]!!.jsonObject;buildJsonObject{} }
                    else -> buildJsonObject{put("items",JsonArray(emptyList()))}
                }
            }
            lateinit var view:MiniWebView
            s.onActivity{a->view=MiniWebView(a,installed,model.miniPackages,MiniBridge("management","fixture",{"fixture"},host,locale={"zh"}));a.setContentView(view)}
            try {
                click(s,view,"关注目录")
                await(s,view,"document.querySelector('.watched-copy strong')?.textContent==='docs-res'")
                assertEquals("true",js(s,view,"document.documentElement.scrollWidth<=innerWidth+1"));shot("watched")
                js(s,view,"document.querySelector('[aria-label=添加关注目录]').click()")
                await(s,view,"!!document.querySelector('.full-page .directory-picker')")
                js(s,view,"document.querySelector('.directory-entry').click()")
                await(s,view,"document.querySelectorAll('.directory-entry').length===35")
                assertEquals("true",js(s,view,"(()=>{const r=document.querySelector('.directory-confirm').getBoundingClientRect();return r.bottom<=innerHeight+1&&r.top>0})()"))
                device.swipe(device.displayWidth/2,device.displayHeight*3/4,device.displayWidth/2,device.displayHeight/3,30)
                assertEquals("true",js(s,view,"!!document.querySelector('.full-page')&&document.querySelector('.directory-entries').scrollTop>0"))
                shot("directory")
                click(s,view,"关注此目录")
                await(s,view,"!document.querySelector('.sheet')")
                assertEquals("Users/fixture",selected?.get("path")?.jsonPrimitive?.content)
            } finally {s.onActivity{view.release()}}
        }
    }
}
