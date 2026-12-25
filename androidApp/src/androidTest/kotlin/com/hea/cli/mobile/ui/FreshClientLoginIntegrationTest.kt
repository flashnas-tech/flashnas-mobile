package com.hea.cli.mobile.ui

import android.content.Intent
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.hea.cli.mobile.testhost.R
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream

/** New client installation signs into the existing acceptance server through native UI. */
@RunWith(AndroidJUnit4::class)
class FreshClientLoginIntegrationTest {
    @Test fun explicitConsentAndExistingAccountLogin(): Unit = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val credentials = instrumentation.uiAutomation.executeShellCommand("cat /data/local/tmp/acceptance-login.json").use {
            JSONObject(FileInputStream(it.fileDescriptor).bufferedReader().readText())
        }
        val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        lateinit var model: AppModel
        instrumentation.runOnMainSync { model = ViewModelProvider(activity)[AppModel::class.java] }
        fun click(id: Int) {
            device.waitForIdle(); instrumentation.uiAutomation.clearCache()
            requireNotNull(device.wait(Until.findObject(By.text(activity.getString(id))), 20000)).click()
            android.os.SystemClock.sleep(400)
        }
        try {
            withTimeout(30000) { while (!model.state.value.legalReady) delay(100) }
            // Local-only mode prompts at the first network action, not at connection navigation.
            if (device.wait(Until.hasObject(By.text(activity.getString(R.string.mobile_agree_continue))), 2000)) click(R.string.mobile_agree_continue)
            if (device.hasObject(By.text(activity.getString(R.string.mobile_connect)))) click(R.string.mobile_connect)
            click(R.string.mobile_direct_address)
            device.waitForIdle(); instrumentation.uiAutomation.clearCache()
            assertTrue(device.wait(Until.hasObject(By.clazz("android.widget.EditText")), 15000))
            val fields = device.findObjects(By.clazz("android.widget.EditText"))
            assertEquals(4, fields.size)
            fields[0].text = InstrumentationRegistry.getArguments().getString("acceptanceHost") ?: "10.0.2.2"
            fields[1].text = "39090"
            delay(500)
            fields[2].text = credentials.getString("userA"); fields[3].text = credentials.getString("passwordA")
            instrumentation.runOnMainSync {
                (activity.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                    .hideSoftInputFromWindow(activity.window.decorView.windowToken, 0)
            }
            click(R.string.mobile_login_connect)
            if (!model.state.value.consentAccepted) click(R.string.mobile_agree_continue)
            withTimeout(60000) { while(model.state.value.busy || model.state.value.account == null) delay(100) }
            assertNull(model.state.value.error)
            assertTrue(device.wait(Until.hasObject(By.text(activity.getString(R.string.mobile_personal_space))), 15000))
            assertTrue(model.loginPassword.isEmpty())
            File(context.getExternalFilesDir(null), "fresh-client-login.json").writeText(JSONObject()
                .put("passed", true).put("freshClientState", true).put("existingServerAccount", true).toString(2))
        } finally { instrumentation.runOnMainSync { activity.finish() } }
    }
}
