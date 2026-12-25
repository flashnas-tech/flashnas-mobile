package com.hea.cli.mobile.ui

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.hea.cli.mobile.app.AndroidClientApplication
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream

/** Actual native login and account switching against the live acceptance Server. */
@RunWith(AndroidJUnit4::class)
class AccountIsolationIntegrationTest {
    @Test fun nearbyWrongPasswordSecondUserAndSavedAccountIsolation() = runBlocking {
        require(InstrumentationRegistry.getArguments().getString("acceptanceAccounts") == "1")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        val runtime = (instrumentation.targetContext.applicationContext as AndroidClientApplication).client
        val credentials = instrumentation.uiAutomation.executeShellCommand("cat /data/local/tmp/acceptance-login.json").use {
            JSONObject(FileInputStream(it.fileDescriptor).bufferedReader().readText())
        }
        fun screenshot(name: String) = device.takeScreenshot(File(instrumentation.targetContext.getExternalFilesDir(null), name))
        fun visible(text: String) {
            val found = device.wait(Until.hasObject(By.text(text)), 45000)
            if (!found) screenshot("account-failure.png")
            assertTrue(text, found)
        }
        fun click(text: String) {
            device.waitForIdle()
            requireNotNull(device.wait(Until.findObject(By.text(text)), 45000)).click()
        }
        fun ready() {
            visible("Personal space")
            assertTrue("Account page must finish loading before next action", device.wait(Until.hasObject(By.desc("Add")), 60000))
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            ready()
            val a = requireNotNull(runtime.currentAccount())
            val aScope = a.session.account.scope
            val aIds = a.tasks.changes().first().map { it.ref.id }.toSet()
            val minimumTasks = InstrumentationRegistry.getArguments().getString("acceptanceMinimumTasks")?.toInt() ?: 1014
            require(minimumTasks >= 250)
            assertTrue(aIds.size >= minimumTasks)
            click("A"); click("Add computer"); click("Find nearby computers")
            visible("fanping的MacBook Pro 14")
            screenshot("account-mdns-discovery.png")
            click("fanping的MacBook Pro 14")
            visible("Sign in and connect")
            var fields = device.findObjects(By.clazz("android.widget.EditText"))
            assertEquals(4, fields.size)
            fields[2].text = credentials.getString("userB")
            fields[3].text = "incorrect-test-password"
            click("Sign in and connect")
            visible("Sign-in information is invalid or expired. Check your credentials and sign in again.")
            assertEquals(aScope, runtime.currentAccount()?.session?.account?.scope)
            screenshot("account-invalid-password.png")
            click("Close")
            visible("Sign in and connect")
            fields = device.findObjects(By.clazz("android.widget.EditText"))
            fields[3].text = credentials.getString("passwordB")
            click("Sign in and connect")
            ready()
            val b = requireNotNull(runtime.currentAccount())
            assertNotEquals(aScope, b.session.account.scope)
            assertEquals(credentials.getString("userB"), b.session.account.user.userName)
            assertTrue("B must not inherit A's tasks", b.tasks.changes().first().isEmpty())
            assertFalse(device.hasObject(By.text("MobileBackup")))
            screenshot("account-b-root.png")
            println("acceptance: B login and empty-task isolation passed")
            click("A")
            visible("accepta"); visible("acceptb")
            screenshot("account-saved-users.png")
            click("accepta")
            screenshot("account-after-select-a.png")
            ready()
            withTimeout(30000) { while (runtime.currentAccount()?.session?.account?.scope != aScope) delay(100) }
            val restored = requireNotNull(runtime.currentAccount())
            assertEquals(aIds, restored.tasks.changes().first().map { it.ref.id }.toSet())
            println("acceptance: A restored with original task IDs")
            click("A"); click("acceptb"); ready()
            withTimeout(30000) { while (runtime.currentAccount()?.session?.account?.scope == aScope) delay(100) }
            assertTrue(requireNotNull(runtime.currentAccount()).tasks.changes().first().isEmpty())
            click("A"); click("accepta"); ready()
            withTimeout(30000) { while (runtime.currentAccount()?.session?.account?.scope != aScope) delay(100) }
            assertEquals(aIds, requireNotNull(runtime.currentAccount()).tasks.changes().first().map { it.ref.id }.toSet())
            File(instrumentation.targetContext.getExternalFilesDir(null), "account-isolation-report.json").writeText(
                JSONObject().put("passed", true).put("aTasksPreserved", aIds.size).put("bTaskCount", 0)
                    .put("minimumTasks", minimumTasks).put("mdns", true).put("wrongPasswordRejected", true).put("savedAccountSwitches", 3).toString(2))
        }
    }
}
