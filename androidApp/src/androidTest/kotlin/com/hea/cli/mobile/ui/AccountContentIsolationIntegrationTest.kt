package com.hea.cli.mobile.ui

import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.protocol.common.*
import com.hea.cli.mobile.task.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject
import java.io.File

@RunWith(AndroidJUnit4::class)
class AccountContentIsolationIntegrationTest {
    @Test fun historiesPhotosAndOldNotificationStayScoped(): Unit = runBlocking {
        require(InstrumentationRegistry.getArguments().getString("acceptanceAccounts") == "1")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val runtime = (context.applicationContext as AndroidClientApplication).client
        lateinit var model: AppModel
        fun click(text: String) {
            device.waitForIdle(); instrumentation.uiAutomation.clearCache()
            requireNotNull(device.wait(Until.findObject(By.text(text)), 30000)).click()
        }
        suspend fun ready(user: String) {
            withTimeout(60000) { while (runtime.currentAccount()?.session?.account?.user?.userName != user || model.state.value.busy) delay(100) }
            device.waitForIdle(); instrumentation.uiAutomation.clearCache()
        }
        fun search() { requireNotNull(device.wait(Until.findObject(By.desc("Search")), 15000)).click() }
        fun query(value: String) {
            instrumentation.uiAutomation.clearCache()
            requireNotNull(device.wait(Until.findObject(By.clazz("android.widget.EditText")), 15000)).text = value
            requireNotNull(device.findObject(By.desc("Search"))).click()
        }
        fun shot(name: String) = device.takeScreenshot(File(context.getExternalFilesDir(null), name))
        val output = File(context.getExternalFilesDir(null), "account-content-isolation.json")
        val report = JSONObject().put("passed", false)
        try {
            val activity = instrumentation.startActivitySync(android.content.Intent(context, MainActivity::class.java)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            try {
                instrumentation.runOnMainSync { model = ViewModelProvider(activity)[AppModel::class.java] }
                withTimeout(60000) { while (runtime.currentAccount() == null || model.state.value.busy) delay(100) }
                if (runtime.currentAccount()?.session?.account?.user?.userName != "accepta") {
                    click("A"); click("accepta")
                }
                ready("accepta"); click("Files")
                val a = requireNotNull(runtime.currentAccount())
                val aScope = a.session.account.scope
                val aHistory = File(a.content.locations.metadata.value, "search-history.json")
                val aToken = "account-a-isolation-only"
                search(); query(aToken)
                withTimeout(20000) { while (!aHistory.isFile || !aHistory.readText().contains(aToken)) delay(100) }
                click("Cancel")
                val oldTask = (a.tasks.list(PageRequest(1, 1000), emptySet()) as Outcome.Success).value.items.first { it.state == TaskState.SUCCEEDED }
                val oldIntent = a.notifications.build(oldTask).contentIntent
                click("A"); click("acceptb"); ready("acceptb")
                val b = requireNotNull(runtime.currentAccount())
                val bHistory = File(b.content.locations.metadata.value, "search-history.json")
                assertNotEquals(a.content.locations.metadata, b.content.locations.metadata)
                assertFalse(bHistory.isFile && bHistory.readText().contains(aToken))
                search(); device.waitForIdle(); instrumentation.uiAutomation.clearCache()
                assertFalse(device.hasObject(By.text(aToken)))
                query("account-b-isolation-only")
                withTimeout(20000) { while (!bHistory.isFile || !bHistory.readText().contains("account-b-isolation-only")) delay(100) }
                assertFalse(aHistory.readText().contains("account-b-isolation-only"))
                shot("account-b-search-history.png"); click("Cancel")
                click("Photos")
                withTimeout(30000) { while (model.state.value.busy || model.state.value.mediaLoading || model.state.value.albumsLoading) delay(100) }
                assertEquals(listOf("shared.jpg"), model.state.value.media.map { it.name })
                assertTrue(model.state.value.albums.isEmpty())
                shot("account-b-photos-authorized-only.png")
                click("Files"); ready("acceptb")
                assertFalse(model.state.value.files.any { it.name == "MobileBackup" })
                assertTrue((b.tasks.list(PageRequest(), emptySet()) as Outcome.Success).value.items.isEmpty())
                oldIntent.send()
                withTimeout(15000) { while (!model.state.value.noticeNeedsAccount) delay(100) }
                assertEquals(aScope, model.state.value.noticeRequest?.scope)
                assertNull(model.state.value.noticeTask)
                assertEquals("acceptb", runtime.currentAccount()?.session?.account?.user?.userName)
                shot("account-b-old-a-notification.png"); click("Cancel")
                assertNull(model.state.value.noticeRequest)
                report.put("historyIsolated", true).put("bMedia", 1).put("bMediaOnlyAuthorizedWatch", true).put("bTasks", 0)
                    .put("oldNotificationRequiresAccount", true)
                click("A"); click("accepta"); ready("accepta")
                search(); device.waitForIdle(); instrumentation.uiAutomation.clearCache()
                assertTrue(device.wait(Until.hasObject(By.text(aToken)), 10000))
                assertFalse(device.hasObject(By.text("account-b-isolation-only")))
                click("Cancel")
                report.put("passed", true)
            } finally { instrumentation.runOnMainSync { activity.finish() } }
        } finally { output.writeText(report.toString(2)) }
    }
}
