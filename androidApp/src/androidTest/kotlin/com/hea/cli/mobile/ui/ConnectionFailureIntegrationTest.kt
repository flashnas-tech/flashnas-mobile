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
import java.io.FileInputStream

/** Closed port -> editable error -> cancellation -> valid address, using native forms. */
@RunWith(AndroidJUnit4::class)
class ConnectionFailureIntegrationTest {
    @Test fun wrongPortCanBeDismissedAndCorrectedWithoutLosingCurrentAccount(): Unit = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val runtime = (context.applicationContext as AndroidClientApplication).client
        val credentials = instrumentation.uiAutomation.executeShellCommand("cat /data/local/tmp/acceptance-login.json").use {
            JSONObject(FileInputStream(it.fileDescriptor).bufferedReader().readText())
        }
        val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        lateinit var model: AppModel
        instrumentation.runOnMainSync { model = ViewModelProvider(activity)[AppModel::class.java] }
        suspend fun ready() {
            withTimeout(60000) { while (model.state.value.busy || model.state.value.account == null) delay(100) }
            device.waitForIdle(); instrumentation.uiAutomation.clearCache()
        }
        fun clickText(text: String) {
            device.waitForIdle(); instrumentation.uiAutomation.clearCache()
            requireNotNull(device.wait(Until.findObject(By.text(text)), 20000)).click()
            android.os.SystemClock.sleep(400)
        }
        fun click(id: Int) = clickText(activity.getString(id))
        fun fields() = device.findObjects(By.clazz("android.widget.EditText"))
        fun hideKeyboard() {
            instrumentation.runOnMainSync {
                (activity.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                    .hideSoftInputFromWindow(activity.window.decorView.windowToken, 0)
            }
            android.os.SystemClock.sleep(400)
        }
        val report = JSONObject().put("passed", false)
        try {
            ready()
            val original = requireNotNull(runtime.currentAccount()).session.account.scope
            val originalGeneration = requireNotNull(runtime.currentAccount()).session.generation
            clickText("A"); click(R.string.mobile_add_computer); click(R.string.mobile_direct_address)
            assertEquals(4, fields().size)
            fields()[0].text = "10.0.2.2"; fields()[1].text = "1"
            fields()[2].text = credentials.getString("userA"); fields()[3].text = credentials.getString("passwordA")
            hideKeyboard()
            click(R.string.mobile_login_connect)
            withTimeout(45000) { while (model.state.value.busy || model.state.value.error == null) delay(100) }
            assertEquals(original, runtime.currentAccount()?.session?.account?.scope)
            report.put("closedPortError", model.state.value.error)
            device.takeScreenshot(File(context.getExternalFilesDir(null), "connection-wrong-port.png"))
            click(R.string.mobile_close)
            assertEquals("10.0.2.2", fields()[0].text)
            assertEquals("1", fields()[1].text)
            assertEquals(credentials.getString("userA"), fields()[2].text)
            fields()[1].text = "39090"
            delay(600) // Changing the endpoint deliberately invalidates the in-memory password.
            assertTrue("Login password must be cleared", model.loginPassword.isEmpty())
            fields()[3].text = credentials.getString("passwordA")
            hideKeyboard()
            click(R.string.mobile_login_connect); ready()
            assertEquals(original, runtime.currentAccount()?.session?.account?.scope)
            assertNull(model.state.value.error)
            assertNotEquals(originalGeneration, runtime.currentAccount()?.session?.generation)
            report.put("sameAccountNewSession", true)
            assertTrue(device.wait(Until.hasObject(By.text(activity.getString(R.string.mobile_personal_space))), 15000))
            report.put("correctedAddressConnected", true)
            clickText("A"); click(R.string.mobile_add_computer); click(R.string.mobile_direct_address)
            fields()[0].text = "10.0.2.2"; fields()[1].text = "39119"
            delay(600)
            fields()[2].text = credentials.getString("userA"); fields()[3].text = credentials.getString("passwordA")
            hideKeyboard(); click(R.string.mobile_login_connect)
            withTimeout(5000) { while (!model.state.value.busy) delay(20) }
            requireNotNull(device.wait(Until.findObject(By.desc(activity.getString(R.string.mobile_back))), 5000)).click()
            assertTrue(device.wait(Until.hasObject(By.text(activity.getString(R.string.mobile_direct_address))), 5000))
            withTimeout(10000) { while (model.state.value.busy) delay(100) }
            delay(2000)
            assertEquals(original, runtime.currentAccount()?.session?.account?.scope)
            assertNull(model.state.value.connectionSetup)
            assertTrue("Login password must be cleared", model.loginPassword.isEmpty())
            report.put("cancelledProbeKeepsAccount", true).put("passed", true)
        } finally {
            if (!report.getBoolean("passed")) device.takeScreenshot(File(context.getExternalFilesDir(null), "connection-test-failed.png"))
            File(context.getExternalFilesDir(null), "connection-failure-ui.json").writeText(report.toString(2))
            instrumentation.runOnMainSync { activity.finish() }
        }
    }
}
