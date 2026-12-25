package com.hea.cli.mobile.ui

import android.content.Intent
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.testhost.R
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject
import java.io.File

/** Native A parent / B child navigation; only reads the dedicated acceptance watch tree. */
@RunWith(AndroidJUnit4::class)
class WatchedDirectoryIntegrationTest {
    @Test fun parentChildNavigationAndOfflineAccountCache(): Unit = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val runtime = (context.applicationContext as AndroidClientApplication).client
        val device = UiDevice.getInstance(instrumentation)
        val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        lateinit var model: AppModel
        instrumentation.runOnMainSync { model = ViewModelProvider(activity)[AppModel::class.java] }
        suspend fun ready() {
            withTimeout(60000) { while (model.state.value.busy || model.state.value.account == null) delay(100) }
            device.waitForIdle(); instrumentation.uiAutomation.clearCache()
        }
        fun click(text: String) {
            device.waitForIdle(); instrumentation.uiAutomation.clearCache()
            requireNotNull(device.wait(Until.findObject(By.text(text)), 20000)).click()
            android.os.SystemClock.sleep(600)
        }
        fun label(id: Int) = activity.getString(id)
        fun shot(name: String) = device.takeScreenshot(File(context.getExternalFilesDir(null), name))
        val report = JSONObject().put("passed", false)
        try {
            ready()
            assertEquals("accepta", model.state.value.account?.user?.userName)
            click(label(R.string.mobile_storage_devices)); ready()
            val aRoot = model.state.value.roots.single { it.direct && it.path.endsWith("/NAS-Acceptance-20261021") }
            click(aRoot.name); ready()
            assertEquals(aRoot.path, model.state.value.directory)
            assertEquals(setOf("child", "sibling"), model.state.value.files.filterNot { it.name.startsWith(".") }.map { it.name }.toSet())
            click("child"); ready()
            assertEquals(listOf("shared.jpg"), model.state.value.files.map { it.name })
            shot("watch-a-child.png")
            device.pressBack(); ready(); assertEquals(aRoot.path, model.state.value.directory)
            device.pressBack(); ready()
            assertTrue(device.hasObject(By.text(aRoot.name)))
            device.pressBack(); ready()
            click("A"); click("acceptb"); ready()
            assertEquals("acceptb", model.state.value.account?.user?.userName)
            click(label(R.string.mobile_storage_devices)); ready()
            val bRoot = model.state.value.roots.single { it.direct }
            assertTrue(bRoot.path.endsWith("/NAS-Acceptance-20261021/child"))
            assertFalse(device.hasObject(By.text(aRoot.name)))
            click(bRoot.name); ready()
            assertEquals(listOf("shared.jpg"), model.state.value.files.map { it.name })
            shot("watch-b-child.png")
            instrumentation.runOnMainSync { model.revokeConsent() }; ready()
            assertFalse(model.state.value.consentAccepted)
            assertEquals(com.hea.cli.common.session.SessionMode.OFFLINE, runtime.currentAccount()?.session?.mode)
            assertEquals(listOf("shared.jpg"), model.state.value.files.map { it.name })
            assertFalse(model.state.value.files.any { it.name == "MobileBackup" || it.name == "private.txt" })
            report.put("bOfflineCachedOnly", true)
            shot("watch-b-offline-cache.png")
            instrumentation.runOnMainSync { model.acceptConsent {} }
            withTimeout(60000) { while (model.state.value.consentSaving || !model.state.value.consentAccepted) delay(100) }
            ready(); click("A"); click("accepta"); ready()
            assertEquals("accepta", model.state.value.account?.user?.userName)
            report.put("parentAndChildRootsIsolated", true).put("backNavigation", true).put("passed", true)
        } finally {
            File(context.getExternalFilesDir(null), "watched-directory-ui.json").writeText(report.toString(2))
            if (!model.state.value.consentAccepted) {
                instrumentation.runOnMainSync { model.acceptConsent {} }
                withTimeout(60000) { while (model.state.value.consentSaving || !model.state.value.consentAccepted) delay(100) }
            }
            instrumentation.runOnMainSync { activity.finish() }
        }
    }
}
