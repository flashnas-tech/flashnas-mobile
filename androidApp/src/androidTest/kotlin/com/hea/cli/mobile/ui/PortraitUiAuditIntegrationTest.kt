package com.hea.cli.mobile.ui

import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.client.BrandSupport
import com.hea.cli.mobile.client.valueOrThrow
import com.hea.cli.common.storage.CacheTarget
import com.hea.cli.mobile.testhost.R
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Real portrait UI. Existing data is preserved; mutation tests own explicitly named artifacts. */
@RunWith(AndroidJUnit4::class)
class PortraitUiAuditIntegrationTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val ctx = ins.targetContext
    private val device = UiDevice.getInstance(ins)
    private val runtime get() = (ctx.applicationContext as AndroidClientApplication).client
    private val dir = File(ctx.getExternalFilesDir(null), "portrait-audit").apply { mkdirs() }
    private val steps = JSONArray()
    private lateinit var scenario: ActivityScenario<MainActivity>
    private lateinit var model: AppModel
    private lateinit var activity: MainActivity
    private fun text(id: Int) = activity.getString(id)
    private fun ready() = runBlocking { withTimeout(45000) { while(model.state.value.busy || model.restoringAccount || model.state.value.account == null) delay(80) } }
    private fun click(label: String) {
        device.waitForIdle();ins.uiAutomation.clearCache()
        requireNotNull(device.wait(Until.findObject(By.text(label)),10000)) { "Missing control: $label" }.click()
        device.waitForIdle()
    }
    private fun click(id: Int) = click(text(id))
    private fun back() { device.pressBack();device.waitForIdle() }
    private fun screen(id: String, waitReady:Boolean=true) {
        if(waitReady)ready();device.waitForIdle();ins.uiAutomation.clearCache()
        val visual=CountDownLatch(1)
        scenario.onActivity { a -> val w=web(a.window.decorView)
            if(w==null)visual.countDown() else w.postVisualStateCallback(System.nanoTime(),object:WebView.VisualStateCallback(){override fun onComplete(requestId:Long){w.postOnAnimation {w.postOnAnimation {visual.countDown()}}}})
        }
        assertTrue("WebView visual state must reach compositor",visual.await(5,TimeUnit.SECONDS))
        // Emulator screencap can lag WebView's visual-state callback by a compositor frame.
        android.os.SystemClock.sleep(400)
        device.takeScreenshot(File(dir,"$id.png"));device.dumpWindowHierarchy(File(dir,"$id.xml"))
        steps.put(JSONObject().put("screen",id).put("status","CAPTURED"))
    }
    private fun runAudit(name:String, body:()->Unit) {
        val report=JSONObject().put("passed",false).put("steps",steps)
        scenario=ActivityScenario.launch(MainActivity::class.java)
        try {
            scenario.onActivity { activity=it;model=ViewModelProvider(it)[AppModel::class.java] }
            ready();assertTrue("Straight portrait required",device.displayHeight>device.displayWidth)
            body();report.put("passed",true)
        } catch (error: Throwable) {
            report.put("failure",error.toString())
            device.takeScreenshot(File(dir,"$name-failure.png"));device.dumpWindowHierarchy(File(dir,"$name-failure.xml"))
            throw error
        } finally { File(dir,"$name.json").writeText(report.toString(2));scenario.close() }
    }
    private fun web(view:View):WebView? = if(view is WebView)view else if(view is ViewGroup)(0 until view.childCount).firstNotNullOfOrNull{web(view.getChildAt(it))} else null
    private fun js(source:String):String {
        val result=AtomicReference<String>();val done=CountDownLatch(1)
        scenario.onActivity { a -> val w=web(a.window.decorView);if(w==null){result.set("null");done.countDown()}else w.evaluateJavascript(source){result.set(it);done.countDown()} }
        assertTrue(done.await(5,TimeUnit.SECONDS));return result.get()
    }
    private fun waitJs(expression:String) {
        val until=System.nanoTime()+TimeUnit.SECONDS.toNanos(30)
        while(System.nanoTime()<until){if(js(expression)=="true")return;Thread.sleep(100)}
        fail("Web condition failed: $expression")
    }
    private fun webClick(label:String) {
        val find="[...document.querySelectorAll('button')].find(b=>b.textContent.trim()===${JSONObject.quote(label)}||b.getAttribute('aria-label')===${JSONObject.quote(label)}||b.querySelector('strong')?.textContent.trim()===${JSONObject.quote(label)})"
        waitJs("(()=>{const b=$find;return !!b&&!b.disabled})()")
        js("($find).click()")
    }
    private fun openMini(id:Int) { click(R.string.mobile_more);click(id);waitJs("!!document.querySelector('main')&&!document.body.innerText.includes('正在加载…')") }
    private fun closeSheet() { js("document.querySelector('.sheet header button').click()");waitJs("!document.querySelector('.sheet')") }
    private fun assertCleanMini() { assertEquals("false",js("!!document.querySelector('.error')"));assertEquals("true",js("document.documentElement.scrollWidth<=window.innerWidth+1")) }

    @Test fun localStorageLayoutOnly() = runAudit("local-storage-layout") {
        click(R.string.mobile_mine);click(R.string.mobile_offline_storage)
        runBlocking { withTimeout(15000) { while(model.state.value.cacheLoading)delay(50) } }
        assertFalse(model.state.value.cacheFailed)
        val usage=requireNotNull(model.state.value.appStorageUsage)
        val system=requireNotNull(usage.system)
        assertEquals(system.installedBytes+system.dataIncludingCacheBytes,system.totalBytes)
        assertTrue(device.hasObject(By.text(android.text.format.Formatter.formatFileSize(ctx,system.totalBytes))))
        assertFalse(device.hasObject(By.text(text(R.string.mobile_saved_offline))))
        for(id in listOf(R.string.mobile_storage_installed,R.string.mobile_storage_data,R.string.mobile_storage_system_cache))
            assertTrue(device.hasObject(By.text(text(id))))
        screen("local-storage-collapsed")
        click(R.string.mobile_storage_details)
        assertTrue(device.hasObject(By.text(text(R.string.mobile_saved_offline))))
        assertFalse(device.hasObject(By.text("服务器缓存")))
        screen("local-storage-expanded")
        val location=runBlocking {runtime.storage.locate(model.state.value.account!!.scope).valueOrThrow()}
        val fixture=File(location.cache.value,"buckets/decode_temp/local-layout-${java.util.UUID.randomUUID()}")
        fixture.parentFile!!.mkdirs();fixture.writeBytes(ByteArray(4096){5})
        try {
            click(R.string.mobile_refresh)
            runBlocking {withTimeout(15000){while(model.state.value.cacheLoading)delay(50)}}
            assertTrue(requireNotNull(model.state.value.appStorageUsage).reclaimableBytes>=fixture.length())
            click(R.string.mobile_clear_account_cache)
            assertNotNull(device.wait(Until.findObject(By.text(text(R.string.mobile_storage_clear_all))),5000))
            click(R.string.mobile_cancel);assertArrayEquals(ByteArray(4096){5},fixture.readBytes())
        }finally{fixture.delete()}
    }

    @Test fun unifiedLoginDevices() = runAudit("unified-login-devices") {
        openMini(R.string.mini_management)
        assertEquals("false",js("[...document.querySelectorAll('button')].some(b=>b.textContent.trim()==='登录记录')"))
        webClick("登录设备")
        waitJs("document.body.innerText.includes('已登录设备')&&document.body.innerText.includes('近期登录活动')")
        waitJs("document.querySelectorAll('.login-devices .row-button').length>0&&!document.querySelector('[aria-busy=true]')")
        assertCleanMini()
        assertEquals("center",js("getComputedStyle(document.querySelector('.page-end')).textAlign").trim('"'))
        screen("unified-login-devices")
        js("document.querySelector('.login-devices .management-badge').closest('button').click()")
        waitJs("!!document.querySelector('.sheet')")
        assertEquals("false",js("document.body.innerText.includes('加载更多')"))
        assertEquals("false",js("[...document.querySelectorAll('.sheet button')].some(b=>b.textContent.trim()==='退出登录')"))
        waitJs("!!document.querySelector('.sheet .row-button')")
        js("document.querySelector('.sheet .row-button').click()")
        waitJs("document.querySelectorAll('.sheet').length===2")
        screen("login-nested-activity-detail");back()
        waitJs("document.querySelectorAll('.sheet').length===1&&!document.querySelector('.sheet .management-detail')")
        screen("login-device-detail");back()
        waitJs("!document.querySelector('.sheet')&&!!document.querySelector('.login-devices')")
        js("[...document.querySelectorAll('.login-devices h3')].find(h=>h.textContent==='近期登录活动').nextElementSibling.click()")
        waitJs("!!document.querySelector('.sheet .management-detail')")
        screen("login-activity-detail");back()
        waitJs("!document.querySelector('.sheet')&&!!document.querySelector('.login-devices')")
    }

    @Test fun offlineLocalStorage() = runAudit("storage-offline") {
        fun shell(command:String)=ins.uiAutomation.executeShellCommand(command).use { java.io.FileInputStream(it.fileDescriptor).bufferedReader().readText().trim() }
        val wifi=shell("settings get global wifi_on");val mobile=shell("settings get global mobile_data")
        try {
            shell("svc wifi disable");shell("svc data disable")
            runBlocking {withTimeout(10000){while(runtime.networks.current().let {it.internetAvailable||it.localNetworkAvailable})delay(50)}}
            click(R.string.mobile_mine);click(R.string.mobile_offline_storage)
            runBlocking {withTimeout(15000){while(model.state.value.cacheLoading)delay(50)}}
            assertFalse(model.state.value.cacheFailed);assertNotNull(model.state.value.appStorageUsage)
            screen("local-storage-offline")
        }finally{
            shell("svc wifi "+if(wifi=="1")"enable" else "disable")
            shell("svc data "+if(mobile=="1")"enable" else "disable")
        }
    }

    @Test fun devicesAndLocalStorage() = runAudit("devices-storage") {
        click(R.string.mobile_storage_devices);ready();screen("devices")
        assertFalse("Personal account must not appear under a disk",device.hasObject(By.text("Alice")))
        click("Macintosh HD");ready()
        assertEquals("/spaces/sp_host_root/files",model.state.value.root)
        assertTrue(model.state.value.files.isNotEmpty());assertNotNull(device.wait(Until.findObject(By.text("Applications")),5000));screen("host-root")
        back();screen("devices-return");back()
        click(R.string.mobile_mine);click(R.string.mobile_offline_storage);ready()
        runBlocking { withTimeout(15000) { while(model.state.value.cacheLoading)delay(50) } }
        assertFalse(model.state.value.cacheFailed)
        val usage = requireNotNull(model.state.value.appStorageUsage)
        val managed = runBlocking { runtime.caches.usage(CacheTarget.All).valueOrThrow() }
        assertEquals(managed.offlineBytes, usage.savedBytes)
        usage.system?.let { system ->
            assertEquals(system.installedBytes + system.dataIncludingCacheBytes, system.totalBytes)
            assertTrue(device.hasObject(By.text(android.text.format.Formatter.formatFileSize(ctx, system.totalBytes))))
        }
        click(R.string.mobile_storage_details)
        assertTrue(device.hasObject(By.text(text(R.string.mobile_saved_offline))))
        assertFalse(device.hasObject(By.text("缩略图")));screen("local-storage")
        // Own disposable cache fixture enables confirmation even when real cache is empty.
        val accountStorage = runBlocking { runtime.storage.locate(model.state.value.account!!.scope).valueOrThrow() }
        val fixture = File(accountStorage.cache.value, "buckets/decode_temp/ui-audit-${java.util.UUID.randomUUID()}")
        fixture.parentFile!!.mkdirs();fixture.writeBytes(ByteArray(4096) { 7 })
        try {
            click(R.string.mobile_refresh)
            runBlocking { withTimeout(15000) { while(model.state.value.cacheLoading)delay(50) } }
            val refreshed = requireNotNull(model.state.value.appStorageUsage)
            assertTrue(refreshed.reclaimableBytes >= fixture.length())
            click(R.string.mobile_clear_account_cache)
            assertNotNull("Cache confirmation must appear",device.wait(Until.findObject(By.text(text(R.string.mobile_storage_clear_all))),5000))
            screen("clear-cache-confirmation");click(R.string.mobile_cancel)
            assertArrayEquals(ByteArray(4096) { 7 }, fixture.readBytes())
        } finally { fixture.delete() }
    }

    @Test fun miniPagesAndSpacePickers() = runAudit("mini-pages") {
        openMini(R.string.mini_access);waitJs("!!document.querySelector('[data-testid=relay-state]')")
        assertCleanMini();assertEquals("false",js("document.querySelector('main').innerText.includes('已保存绑定记录')||document.querySelector('main').innerText.includes('随电脑自动启动')"));screen("access")
        webClick("管理连接");waitJs("!!document.querySelector('.sheet input[type=checkbox]')")
        assertEquals("null",js("document.querySelector('.sheet input[type=password]')"));screen("access-manage");closeSheet();back()
        openMini(R.string.mini_download);assertCleanMini();screen("download-all")
        assertEquals("false",js("document.body.innerText.includes('保存到家庭电脑')"))
        for(label in listOf("进行中","已完成","失败","全部")){webClick(label);screen("download-filter-$label")}
        webClick("新建");waitJs("!!document.querySelector('.sheet textarea')");screen("download-new")
        js("document.querySelector('.sheet .row-button').click()");waitJs("document.querySelector('.sheet')?.innerText.includes('选择空间')")
        for(label in listOf("个人空间","Macintosh HD")) {
            webClick(label);waitJs("!!document.querySelector('.sheet .primary')");screen("download-directory-$label")
            assertEquals("false",js("document.querySelector('.sheet .primary').disabled"))
            webClick("选择空间");waitJs("[...document.querySelectorAll('.sheet .row-button')].some(b=>b.textContent.includes('Macintosh HD'))")
        }
        assertEquals("false",js("[...document.querySelectorAll('.sheet button')].some(b=>b.textContent.trim()==='上一级')"))
        webClick("Macintosh HD");webClick("选择此目录");waitJs("!!document.querySelector('.sheet textarea')");screen("download-selected-root")
        val chosenLabel=js("document.querySelector('.sheet .row-button').innerText")
        js("document.querySelector('.sheet .row-button').click()");webClick("个人空间");webClick("Downloads")
        waitJs("document.querySelector('.sheet .section-heading').innerText.includes('个人空间 / Downloads')")
        js("document.querySelector('.sheet header button').click()");waitJs("!!document.querySelector('.sheet textarea')")
        assertEquals(chosenLabel,js("document.querySelector('.sheet .row-button').innerText"));closeSheet();back()
        openMini(R.string.mini_nvr);assertCleanMini();screen("nvr")
        webClick("添加摄像头");waitJs("!!document.querySelector('.sheet input[type=search]')")
        assertEquals(115,js("document.querySelectorAll('.sheet .row-button').length").toInt());screen("camera-catalog")
        js("document.querySelector('.sheet .row-button').click()");waitJs("!!document.querySelector('.sheet form')");screen("camera-connect-form");closeSheet()
        if(js("!!document.querySelector('.camera-content')")=="true") {
            js("document.querySelector('.camera-content .section-heading button').click()");waitJs("!!document.querySelector('.sheet .row-button')");screen("camera-menu")
            webClick("录像设置");waitJs("!!document.querySelector('.sheet select')");screen("camera-policy");closeSheet()
            js("document.querySelector('.camera-content .section-heading button').click()");webClick("录像存储")
            waitJs("!!document.querySelector('.sheet .section-heading')")
            if(js("[...document.querySelectorAll('.sheet button')].some(b=>b.textContent.trim()==='选择空间')")=="true")webClick("选择空间")
            for(label in listOf("个人空间","Macintosh HD")){webClick(label);waitJs("!!document.querySelector('.sheet .primary')");assertEquals("false",js("document.querySelector('.sheet .primary').disabled"));screen("nvr-directory-$label");webClick("选择空间")}
            closeSheet()
            Thread.sleep(400)
            assertEquals("Directory response must not reopen dismissed picker","false",js("!!document.querySelector('.sheet')"))
        }
        back()
        assertNotNull(device.wait(Until.findObject(By.text(text(R.string.mobile_more))),5000))
        for(label in listOf("登录设备","访问历史","操作记录","用户管理")) {
            openMini(R.string.mini_management);waitJs("!!document.querySelector('.management-entry')")
            val found=js("[...document.querySelectorAll('.management-entry')].some(b=>b.textContent.trim()===${JSONObject.quote(label)})")
            assertEquals("Management entry exists: $label","true",found)
            webClick(label);waitJs("!!document.querySelector('.management-content')&&!document.body.innerText.includes('正在加载…')")
            assertCleanMini();screen("management-$label")
            if(label=="用户管理"){webClick("添加用户");screen("management-create-form");closeSheet()}
            back();if(js("!!document.querySelector('main')")=="true")back()
        }
    }

    @Test fun nativePagesMenusAndSettings() = runAudit("native-pages") {
        screen("files-home")
        click(R.string.mobile_sort);screen("files-sort");back()
        click(R.string.mobile_documents);screen("files-documents");click(R.string.mobile_all)
        device.findObject(By.desc(text(R.string.mobile_search)))!!.click();screen("files-search");back()
        click(R.string.mobile_recycle_bin);screen("trash");back()
        click(R.string.mobile_mine);screen("mine")
        click(R.string.mobile_my_computers);screen("computers");back()
        click(R.string.mobile_transfer_history);screen("tasks");back()
        click(R.string.mobile_album_backup);ready();screen("backup")
        assertNotNull(device.wait(Until.findObject(By.text(text(R.string.mobile_photo_sources))),5000));screen("backup-ready");click(R.string.mobile_photo_sources);screen("backup-albums");back()
        click(R.string.mobile_backup_target);screen("backup-location");back();back()
        click(R.string.mobile_help);screen("help");back()
        val support = BrandSupport.content(activity.resources.configuration.locales[0].toLanguageTag())
        click(support?.labels?.get("title") ?: text(R.string.mobile_feedback))
        screen("feedback");back()
        click(R.string.mobile_settings);screen("settings")
        click(R.string.mobile_display_mode);screen("appearance");back()
        click(R.string.mobile_network_consent);screen("consent-confirmation");click(R.string.mobile_cancel)
        click(activity.getString(R.string.mobile_about_app,activity.getString(R.string.app_name)));screen("about")
        click(R.string.mobile_privacy);screen("privacy");back()
        click(R.string.mobile_terms);screen("terms");back();back();back()
        click(R.string.mobile_albums);ready();screen("photos")
    }
    private fun waitState(check:()->Boolean) = runBlocking { withTimeout(20000) { while(!check())delay(100) } }
    private fun icon(id:Int) { requireNotNull(device.wait(Until.findObject(By.desc(text(id))),5000)).click();device.waitForIdle() }
    private fun enterName(value:String) {
        requireNotNull(device.wait(Until.findObject(By.clazz("android.widget.EditText")),5000)).text=value
        click(R.string.mobile_confirm);ready()
    }
    private fun fileMenu(name:String) {
        device.waitForIdle();ins.uiAutomation.clearCache()
        var row=requireNotNull(device.wait(Until.findObject(By.text(name)),5000))
        repeat(5) {
            val more=row.findObject(By.desc(text(R.string.mobile_more)))
            if(more!=null){more.click();device.waitForIdle();return}
            row=row.parent?:error("File menu absent: $name")
        }
        error("File menu absent: $name")
    }
    @Test fun fileMutationAndNavigation() = runAudit("file-operations") {
        val folder=InstrumentationRegistry.getArguments().getString("auditFolder")?:"UI-audit-"+System.currentTimeMillis()
        icon(R.string.mobile_add);click(R.string.mobile_new_folder);enterName(folder)
        waitState{model.state.value.files.any{it.name==folder}};screen("file-created")
        fileMenu(folder);click(R.string.mobile_details);assertNotNull(device.wait(Until.findObject(By.textContains(folder)),5000));screen("file-details");back()
        fileMenu(folder);click(R.string.mobile_rename);enterName(folder+"-renamed")
        val renamed=folder+"-renamed"
        waitState{model.state.value.files.any{it.name==renamed}&&model.state.value.files.none{it.name==folder}}
        click(renamed);waitState{model.state.value.directory.endsWith(renamed)};screen("file-empty-folder");back();ready()
        icon(R.string.mobile_layout);screen("file-grid");icon(R.string.mobile_layout)
        fileMenu(renamed);click(R.string.mobile_trash);waitState{model.state.value.files.none{it.name==renamed}}
        click(R.string.mobile_recycle_bin);waitState{model.state.value.trash.any{it.name==renamed}};screen("file-trash")
        // Target only this test's entry, never empty a user's recycle bin.
        var row=requireNotNull(device.wait(Until.findObject(By.text(renamed)),5000))
        while(row.findObject(By.text(text(R.string.mobile_restore)))==null)row=row.parent?:error("Restore missing")
        row.findObject(By.text(text(R.string.mobile_restore)))!!.click()
        waitState{model.state.value.trash.none{it.name==renamed}};back();ready()
        waitState{model.state.value.files.any{it.name==renamed}};screen("file-restored")
        fileMenu(renamed);click(R.string.mobile_trash);waitState{model.state.value.files.none{it.name==renamed}}
        click(R.string.mobile_recycle_bin);waitState{model.state.value.trash.any{it.name==renamed}}
        row=requireNotNull(device.wait(Until.findObject(By.text(renamed)),5000))
        while(row.findObject(By.desc(text(R.string.mobile_delete_permanently)))==null)row=row.parent?:error("Delete missing")
        row.findObject(By.desc(text(R.string.mobile_delete_permanently)))!!.click()
        assertNotNull(device.wait(Until.findObject(By.text(text(R.string.mobile_confirm))),5000));screen("file-delete-confirmation")
        click(R.string.mobile_confirm);waitState{model.state.value.trash.none{it.name==renamed}};back()
        icon(R.string.mobile_add);click(R.string.mobile_upload_file);device.waitForIdle();screen("system-file-picker",false);back()
        icon(R.string.mobile_add);click(R.string.mobile_upload_media);device.waitForIdle();screen("system-photo-picker",false);back()
    }

    @Test fun photoPreviewAndAlbumMenus() = runAudit("photo-operations") {
        click(R.string.mobile_albums);click(R.string.mobile_photos);waitState{model.state.value.media.isNotEmpty()&&model.state.value.media.all{it.mimeType?.startsWith("image/")==true}};ready()
        val initial=model.state.value.media.first{!it.motionPhoto}
        requireNotNull(device.wait(Until.findObject(By.desc(initial.name)),10000)).click()
        waitState{model.state.value.preview!=null&&!model.state.value.busy}
        assertNotNull("Preview decodes real content",model.state.value.previewImage?:model.state.value.player);screen("photo-preview")
        val first=model.state.value.preview!!.id
        icon(R.string.mobile_next);waitState{model.state.value.preview?.id!=first&&!model.state.value.busy};screen("photo-next")
        icon(R.string.mobile_previous);waitState{model.state.value.preview?.id==first&&!model.state.value.busy}
        icon(R.string.mobile_zoom);assertNotNull(device.wait(Until.findObject(By.desc(text(R.string.mobile_fit_image))),5000));icon(R.string.mobile_fit_image)
        // Native share sheet is inspected and cancelled, no message is sent.
        device.swipe(device.displayWidth/2,device.displayHeight*3/4,device.displayWidth/2,device.displayHeight/3,20)
        click(R.string.mobile_share);device.waitForIdle();screen("photo-share-sheet",false);back()
        back();ready();screen("photo-return")
    }

    @Test fun remoteDownloadLifecycle() = runAudit("remote-download") {
        val name="mini-download-ui-"+System.currentTimeMillis()+".bin"
        openMini(R.string.mini_download);webClick("新建")
        waitJs("!!document.querySelector('.sheet textarea')")
        js("(()=>{const field=document.querySelector('.sheet textarea');field.value='http://127.0.0.1:39123/$name';field.dispatchEvent(new Event('input',{bubbles:true}))})()")
        webClick("添加下载")
        waitJs("[...document.querySelectorAll('.task')].some(t=>t.innerText.includes('$name'))")
        waitJs("[...document.querySelectorAll('.task')].some(t=>t.innerText.includes('$name')&&t.innerText.includes('已完成'))")
        assertCleanMini();screen("download-completed")
        js("[...document.querySelectorAll('.task')].find(t=>t.innerText.includes('$name')).querySelector('.task-copy').click()")
        waitJs("!!document.querySelector('.sheet dl')");assertEquals("true",js("document.querySelector('.sheet dl').innerText.includes('个人空间 / Downloads')"));screen("download-details")
        webClick("仅移除记录");waitJs("!!document.querySelector('.sheet .primary')");screen("download-remove-confirmation")
        js("document.querySelector('.sheet .primary').click()")
        waitJs("!document.querySelector('.sheet')&&![...document.querySelectorAll('.task')].some(t=>t.innerText.includes('$name'))")
        screen("download-removed")
        File(dir,"download-artifact.txt").writeText(name)
    }

    @Test fun albumLifecycleAndNvrMenus() = runAudit("albums-nvr") {
        click(R.string.mobile_albums)
        icon(R.string.mobile_add);click(R.string.mobile_new_album)
        val name="UI-album-"+System.currentTimeMillis();enterName(name)
        waitState{model.state.value.album?.name==name};screen("album-created")
        icon(R.string.mobile_more);click(R.string.mobile_rename);enterName(name+"-renamed")
        waitState{model.state.value.album?.name==name+"-renamed"};screen("album-renamed")
        icon(R.string.mobile_more);click(R.string.mobile_remove_album)
        assertNotNull(device.wait(Until.findObject(By.text(text(R.string.mobile_remove_album_note))),5000));screen("album-delete-confirmation")
        click(R.string.mobile_cancel);assertEquals(name+"-renamed",model.state.value.album?.name)
        icon(R.string.mobile_more);click(R.string.mobile_remove_album);click(R.string.mobile_confirm)
        waitState{model.state.value.album==null};screen("album-removed")
        openMini(R.string.mini_nvr);waitJs("!!document.querySelector('.camera-content')")
        webClick("回放");waitJs("!!document.querySelector('input[type=date]')");assertCleanMini();screen("nvr-replay")
        webClick("实时");js("document.querySelector('.camera-content .section-heading button').click()")
        webClick("移除摄像头");waitJs("!!document.querySelector('.sheet .danger')");screen("nvr-remove-confirmation");closeSheet()
        webClick("添加摄像头");waitJs("!!document.querySelector('.sheet input[type=search]')")
        js("(()=>{const field=document.querySelector('.sheet input[type=search]');field.value='xiaomi';field.dispatchEvent(new Event('input',{bubbles:true}))})()")
        waitJs("document.querySelectorAll('.sheet .row-button').length>0&&document.querySelectorAll('.sheet .row-button').length<115");screen("camera-search")
        js("document.querySelector('.sheet .row-button').click()");waitJs("!!document.querySelector('.sheet form')");screen("camera-vendor-form");closeSheet();back()
    }

}
