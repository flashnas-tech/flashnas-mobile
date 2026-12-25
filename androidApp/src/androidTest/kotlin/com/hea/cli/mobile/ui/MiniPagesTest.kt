package com.hea.cli.mobile.ui

import androidx.lifecycle.ViewModelProvider
import com.hea.cli.protocol.common.UserIdentity
import com.hea.cli.common.scope.*
import com.hea.cli.common.session.*
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.client.valueOrThrow
import com.hea.cli.mobile.miniapp.*
import kotlinx.coroutines.*
import org.json.JSONObject
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.hea.cli.mobile.testhost.BuildConfig
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class MiniPagesTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private fun web(view: View): WebView? = if(view is WebView) view else if(view is ViewGroup) (0 until view.childCount).firstNotNullOfOrNull { web(view.getChildAt(it)) } else null
    private fun js(scenario: ActivityScenario<MainActivity>, source: String): String {
        val result=AtomicReference<String>();val done=CountDownLatch(1)
        scenario.onActivity { activity -> val view=web(activity.window.decorView); if(view == null) { result.set("null");done.countDown() } else view.evaluateJavascript(source) { result.set(it);done.countDown() } }
        assertTrue("JS callback",done.await(5,TimeUnit.SECONDS));return result.get()
    }
    private fun await(scenario: ActivityScenario<MainActivity>, expression: String) {
        val until=System.nanoTime()+TimeUnit.SECONDS.toNanos(20)
        while(System.nanoTime()<until) { if(js(scenario,expression)=="true")return;Thread.sleep(100) }
        fail("Page condition failed: $expression")
    }
    private fun click(scenario: ActivityScenario<MainActivity>, label: String) {
        assertEquals("true",js(scenario,"(() => { const b = [...document.querySelectorAll('button')].find(b => b.textContent.trim() === '$label' || b.getAttribute('aria-label') === '$label'); if (!b) return false; b.click(); return true; })()"))
    }
    @Test fun upgradeInstalledSyncAndRepairWhileNasIsOffline(): Unit = runBlocking {
        val context = instrumentation.targetContext
        check(context.packageName == "tech.flashnas.test.offlineminitest")
        val runtime = (context.applicationContext as AndroidClientApplication).client
        val scope = AccountScope(ServerIdentity("mini-offline-fixture"), "a1b2c3")
        check(runtime.registry.selected().valueOrThrow() == null)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var model: AppModel
            scenario.onActivity { model = ViewModelProvider(it)[AppModel::class.java] }
            withTimeout(30_000) { while (!model.state.value.legalReady) delay(50) }
            if (!model.state.value.consentAccepted) scenario.onActivity { model.acceptConsent {} }
            withTimeout(30_000) { while (!model.state.value.consentAccepted || model.state.value.busy) delay(50) }
            val settings = runtime.appStore.load().valueOrThrow()
            runtime.appStore.save(settings.copy(miniTestUpdates = true), settings.revision).valueOrThrow()
            val identity = AccountRecord(scope, UserIdentity(scope.userId, "Offline fixture"))
            runtime.registry.saveServer(ServerRecord(scope.server, null, "Fixture NAS")).valueOrThrow()
            runtime.registry.saveAccount(identity).valueOrThrow()
            runtime.sessions.save(SavedSession(identity, null, 0, AuthorizationState.LOGIN_REQUIRED)).valueOrThrow()
            runtime.openOffline(scope).valueOrThrow()

            val packages = model.miniPackages
            val seed = requireNotNull(packages.bundled("sync"))
            if (packages.installed("sync") == null) {
                val payload = JSONObject(seed.payload)
                payload.getJSONObject("app").put("version", "0.0.1")
                val old = InstalledMiniApp(MiniRelease.parse(payload.toString(), "sync"), payload.toString())
                packages.stage(seed.release.ui, MiniPackageSource.BUNDLED)
                packages.stage(seed.release.app, MiniPackageSource.BUNDLED)
                packages.directory(seed.release.app).copyRecursively(packages.directory(old.release.app), overwrite = true)
                packages.activate(old)
            }
            val previous = requireNotNull(packages.installed("sync"))
            assertTrue(isNewerMiniVersion(seed.release.app.version, previous.release.app.version))
            assertNull(model.miniPreflight("sync"))
            var guard: (suspend () -> Boolean)? = null
            val opened = model.openMiniResources("sync") { guard = it }
            assertEquals(seed.release, opened.release)
            assertNotNull(guard)
            val updated = model.openMiniResources("sync", update = true)
            assertFalse(isNewerMiniVersion(seed.release.app.version, updated.release.app.version))
            val fresh = model.openMiniResources("sync", redownload = true)
            assertEquals("test", fresh.cloud?.label)
            assertNotNull(fresh.storageRevision)
            assertEquals(fresh, packages.installed("sync"))
            assertEquals(SessionMode.OFFLINE, runtime.currentAccount()!!.session.mode)
        }
    }

    @Test fun downloadedPagesAndNativeBridge() {
        assertTrue(instrumentation.targetContext.assets.list("mini-apps/access").orEmpty().contains("latest.json"))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            // The test preserves the installed account and all application data.
            var more=device.wait(Until.findObject(By.text("更多")),5000)
            if(more==null) { device.pressBack();more=device.wait(Until.findObject(By.text("更多")),5000) }
            requireNotNull(more).click()
            val entries=listOf("远程与家外访问","远程下载","NVR 看家")
            entries.forEachIndexed { index,title ->
                requireNotNull(device.wait(Until.findObject(By.text(title)),5000)).click()
                await(scenario,"!!document.querySelector('main') && document.querySelector('main').innerText.length > 80")
                when(index) {
                    0 -> {
                        click(scenario,"编辑连接信息");await(scenario,"!!document.querySelector('.sheet')")
                        device.pressBack();await(scenario,"!document.querySelector('.sheet')")
                        click(scenario,"显示访问码");await(scenario,"document.body.innerText.includes('826391')")
                        click(scenario,"访问地址");await(scenario,"document.body.innerText.includes('192.168.1.8')")
                        device.pressBack()
                    }
                    1 -> {
                        click(scenario,"全部暂停");await(scenario,"!document.body.innerText.includes('下载中')")
                        click(scenario,"新建");await(scenario,"!!document.querySelector('textarea')")
                        click(scenario,"个人空间 / Downloads");await(scenario,"document.body.innerText.includes('最近')")
                        click(scenario,"公共");click(scenario,"选择此文件夹");await(scenario,"!!document.querySelector('textarea')")
                        assertEquals("true",js(scenario,"(() => {const t=document.querySelector('textarea');t.value='https://example.com/page-test.zip';t.dispatchEvent(new Event('input',{bubbles:true}));return true})()"))
                        click(scenario,"添加下载");await(scenario,"document.body.innerText.includes('page-test.zip') && !document.querySelector('.sheet')")
                    }
                    2 -> {
                        click(scenario,"录像设置");await(scenario,"document.body.innerText.includes('保留天数')")
                        device.pressBack();await(scenario,"!document.querySelector('.sheet')")
                        click(scenario,"回放");await(scenario,"!!document.querySelector('input[type=date]')")
                        click(scenario,"另存片段");await(scenario,"document.body.innerText.includes('开始时间')")
                        device.pressBack();await(scenario,"!document.querySelector('.sheet')")
                        click(scenario,"添加摄像头");await(scenario,"document.body.innerText.includes('ONVIF')")
                        device.pressBack()
                    }
                }
                assertEquals("true",js(scenario,"document.documentElement.scrollWidth <= window.innerWidth + 1"))
                val output=File(instrumentation.targetContext.getExternalFilesDir(null),"mini-${index}.png")
                device.takeScreenshot(output)
                if(index == 2) {
                    device.setOrientationLeft()
                    await(scenario,"window.innerWidth >= 700 && !!document.querySelector('.camera-screen') && document.documentElement.scrollWidth <= window.innerWidth + 1")
                    device.waitForIdle(); Thread.sleep(500)
                    device.takeScreenshot(File(instrumentation.targetContext.getExternalFilesDir(null),"mini-wide.png"))
                    device.setOrientationNatural()
                    await(scenario,"window.innerWidth < 700 && !!document.querySelector('.camera-screen')")
                    device.unfreezeRotation()
                }
                device.pressBack()
                assertNotNull(device.wait(Until.findObject(By.text("更多")),5000))
            }
            val root=File(instrumentation.targetContext.filesDir,"mini-apps")
            for(id in listOf("access","download","nvr"))assertTrue(File(root,"$id-active.json").isFile)
            assertTrue(File(root,"shared-ui").listFiles().orEmpty().isNotEmpty())
        }
    }
}
