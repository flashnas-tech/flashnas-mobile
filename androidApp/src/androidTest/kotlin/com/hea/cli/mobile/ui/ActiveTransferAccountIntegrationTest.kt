package com.hea.cli.mobile.ui

import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.app.AndroidAccountResources
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import com.hea.cli.protocol.filecenter.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream

/** A throttled real NAS transfer is seeded through the core, then native UI switches/logs out. */
@RunWith(AndroidJUnit4::class)
class ActiveTransferAccountIntegrationTest {
    @Test fun switchAndLogoutQuiesceDownloadUntilExplicitResume() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val source = requireNotNull(args.getString("acceptanceDownloadPath"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        val runtime = (instrumentation.targetContext.applicationContext as AndroidClientApplication).client
        lateinit var model: AppModel
        val credentials = instrumentation.uiAutomation.executeShellCommand("cat /data/local/tmp/acceptance-login.json").use {
            JSONObject(FileInputStream(it.fileDescriptor).bufferedReader().readText())
        }
        fun click(text: String) {
            device.waitForIdle()
            instrumentation.uiAutomation.clearCache()
            requireNotNull(device.wait(Until.findObject(By.text(text)), 45000)).click()
        }
        suspend fun ready() {
            withTimeout(60000) { while (model.state.value.busy || runtime.currentAccount() == null) delay(100) }
            instrumentation.uiAutomation.clearCache()
            val loaded = device.wait(Until.hasObject(By.desc("Add")), 60000)
            if (!loaded) device.takeScreenshot(File(instrumentation.targetContext.getExternalFilesDir(null), "active-account-failure.png"))
            assertTrue("Files page did not become ready", loaded)
            val header = device.wait(Until.hasObject(By.text("Personal space")), 15000)
            if (!header) {
                device.takeScreenshot(File(instrumentation.targetContext.getExternalFilesDir(null), "active-account-header-failure.png"))
                device.dumpWindowHierarchy(File(instrumentation.targetContext.getExternalFilesDir(null), "active-account-header-failure.xml"))
            }
            assertTrue("Personal space header did not become ready", header)
        }
        fun shot(name: String) = device.takeScreenshot(File(instrumentation.targetContext.getExternalFilesDir(null), name))
        suspend fun loginA() {
            click("Connect computer"); click("Find nearby computers"); click("fanping的MacBook Pro 14")
            assertTrue(device.wait(Until.hasObject(By.text("Sign in and connect")), 45000))
            withTimeout(30000) { while (model.state.value.busy || model.state.value.connectionSetup == null) delay(100) }
            device.waitForIdle()
            val fields = device.findObjects(By.clazz("android.widget.EditText"))
            assertEquals(4, fields.size)
            assertEquals("", fields[3].text)
            fields[2].text = credentials.getString("userA")
            fields[3].text = credentials.getString("passwordA")
            assertTrue(device.findObjects(By.clazz("android.widget.EditText"))[2].text == credentials.getString("userA"))
            shot("active-account-login-filled.png")
            click("Sign in and connect"); ready()
        }
        val report = JSONObject().put("passed", false)
        val output = File(instrumentation.targetContext.getExternalFilesDir(null), "active-transfer-account.json")
        fun save() = output.writeText(report.toString(2))
        save()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { model = ViewModelProvider(it)[AppModel::class.java] }
            if (device.wait(Until.hasObject(By.text("Connect computer")), 3000)) loginA()
            ready()
            var account = requireNotNull(runtime.currentAccount())
            assertEquals("accepta", account.session.account.user.userName)
            val originalScope = account.session.account.scope
            val task = (account.taskCenter.enqueue(TaskRequest(originalScope,
                TaskPayload.Download(DownloadRequest(DownloadSource.File(RemotePath(source))), null, null),
                "active-account-" + System.currentTimeMillis(), limits = TransferLimits(maxBytesPerSecond = 262144, allowMeteredNetwork = true)),
                userInitiated = true) as Outcome.Success).value
            report.put("taskId", task.ref.id); save()
            suspend fun read(resources: AndroidAccountResources) = requireNotNull((resources.tasks.get(task.ref) as Outcome.Success).value)
            withTimeout(60000) { while ((read(account).progress?.completedBytes ?: 0) < 262144) delay(100) }
            report.put("beforeSwitchBytes", read(account).progress?.completedBytes); save()
            click("A"); click("acceptb"); ready()
            withTimeout(30000) { while (runtime.currentAccount()?.session?.account?.scope == originalScope) delay(100) }
            val b = requireNotNull(runtime.currentAccount())
            assertTrue((b.tasks.list(PageRequest(), emptySet()) as Outcome.Success).value.items.isEmpty())
            shot("active-transfer-b-isolation.png")
            click("A"); click("accepta"); ready()
            withTimeout(30000) { while (runtime.currentAccount()?.session?.account?.scope != originalScope) delay(100) }
            account = requireNotNull(runtime.currentAccount())
            val paused = read(account)
            assertEquals(TaskState.PAUSED, paused.state)
            assertEquals("account_session_stopped", paused.failureCode)
            delay(2500)
            assertEquals(paused.checkpoint, read(account).checkpoint)
            report.put("switchPausedBytes", paused.progress?.completedBytes); save()
            assertTrue(account.taskCenter.resume(task.ref) is Outcome.Success)
            withTimeout(60000) { while ((read(account).progress?.completedBytes ?: 0) <= (paused.progress?.completedBytes ?: 0)) delay(100) }
            report.put("explicitResumeAdvanced", true); save()
            click("A"); click("Sign out of this account")
            withTimeout(60000) { while (runtime.currentAccount() != null) delay(100) }
            shot("active-transfer-logged-out.png")
            loginA()
            account = requireNotNull(runtime.currentAccount())
            assertEquals(originalScope, account.session.account.scope)
            val afterLogout = read(account)
            assertEquals(TaskState.PAUSED, afterLogout.state)
            delay(2500)
            assertEquals(afterLogout.checkpoint, read(account).checkpoint)
            report.put("logoutPausedBytes", afterLogout.progress?.completedBytes)
            report.put("passwordNotRestored", true)
            assertTrue(account.taskCenter.resume(task.ref) is Outcome.Success)
            withTimeout(60000) { while ((read(account).progress?.completedBytes ?: 0) <= (afterLogout.progress?.completedBytes ?: 0)) delay(100) }
            assertTrue(account.taskCenter.cancel(task.ref) is Outcome.Success)
            withTimeout(30000) { while (read(account).state != TaskState.CANCELLED) delay(100) }
            val cancelled = read(account); delay(2500)
            assertEquals(cancelled.checkpoint, read(account).checkpoint)
            report.put("cancelled", true).put("passed", true); save()
        }
    }
}
