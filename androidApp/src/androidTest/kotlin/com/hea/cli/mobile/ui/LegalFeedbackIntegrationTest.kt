package com.hea.cli.mobile.ui

import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.app.ConsentState
import com.hea.cli.mobile.client.BrandSupport
import com.hea.cli.mobile.client.valueOrThrow
import com.hea.cli.mobile.testhost.R
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Runs only in an explicitly designated secondary emulator user with separate app data. */
@RunWith(AndroidJUnit4::class)
class LegalFeedbackIntegrationTest {
    @Test fun localFeedbackDraftSurvivesConsentAndNoSubmissionIsReplayed() = runBlocking {
        val user = android.os.Process.myUid() / 100000
        val disposableUser = InstrumentationRegistry.getArguments().getString("disposableEmulatorUser")?.toIntOrNull()
        check(android.os.Build.HARDWARE in setOf("ranchu", "goldfish") && user > 0 && user == disposableUser) {
            "Run in the disposable secondary emulator user and pass its ID as disposableEmulatorUser"
        }
        val ins = InstrumentationRegistry.getInstrumentation()
        val app = ins.targetContext.applicationContext as AndroidClientApplication
        val runtime = app.client
        check(runtime.currentAccount() == null)
        val previous = runtime.appStore.load().valueOrThrow()
        val selection = runtime.registry.selected().valueOrThrow()
        val device = UiDevice.getInstance(ins)
        val priorIdle = Configurator.getInstance().waitForIdleTimeout
        Configurator.getInstance().waitForIdleTimeout = 500
        val draft = "Consent regression draft 20261127"
        fun text(id: Int) = app.getString(id)
        fun click(label: String) {
            var node = device.wait(Until.findObject(By.text(label)), 5000)
            repeat(6) {
                if(node == null) {
                    device.swipe(device.displayWidth / 2, device.displayHeight * 3 / 4,
                        device.displayWidth / 2, device.displayHeight / 3, 20)
                    node = device.wait(Until.findObject(By.text(label)), 1000)
                }
            }
            requireNotNull(node) { "Missing UI: $label" }.click()
        }
        try {
            runtime.registry.select(null).valueOrThrow()
            runtime.appStore.save(previous.copy(consent = ConsentState(), onboardingCompleted = false), previous.revision).valueOrThrow()
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var model: AppModel
                scenario.onActivity { model = ViewModelProvider(it)[AppModel::class.java] }
                withTimeout(20_000) { while(!model.state.value.legalReady || !model.startupIdentityLoaded) delay(20) }
                assertFalse(model.restoringAccount); assertNull(model.state.value.account)
                assertFalse(model.state.value.consentAccepted)
                assertFalse(device.hasObject(By.text(text(R.string.mobile_restoring_connection))))
                click(text(R.string.mobile_local_continue))
                click(text(R.string.mobile_mine))
                val language = app.resources.configuration.locales[0].toLanguageTag()
                click(BrandSupport.content(language)?.labels?.get("title") ?: text(R.string.mobile_feedback))
                val input = device.wait(Until.findObject(By.clazz("android.widget.EditText")), 5000)!!
                input.click()
                input.text = draft
                device.waitForIdle()
                // UiAutomator setText does not necessarily open the IME. Do not dismiss the sheet.
                if(device.hasObject(By.pkg("com.google.android.inputmethod.latin"))) device.pressBack()
                click(text(R.string.mobile_submit_feedback))
                assertTrue(device.wait(Until.hasObject(By.text(text(R.string.mobile_privacy_title))), 5000))
                assertFalse(model.state.value.consentAccepted)
                assertNull(model.state.value.error)
                device.takeScreenshot(java.io.File(app.getExternalFilesDir(null), "consent-feedback-prompt.png"))
                click(text(R.string.mobile_privacy))
                assertTrue(device.wait(Until.gone(By.text(text(R.string.mobile_agree_continue))), 5000))
                assertTrue(device.wait(Until.hasObject(By.desc(text(R.string.mobile_back))), 5000))
                assertTrue(device.wait(Until.hasObject(By.text(text(R.string.mobile_privacy))), 5000))
                device.waitForIdle()
                // Accessibility nodes can precede the dialog window's first drawn frame.
                delay(800)
                device.dumpWindowHierarchy(java.io.File(app.getExternalFilesDir(null), "consent-feedback-document.xml"))
                device.takeScreenshot(java.io.File(app.getExternalFilesDir(null), "consent-feedback-document.png"))
                device.pressBack()
                assertTrue(device.wait(Until.hasObject(By.text(text(R.string.mobile_agree_continue))), 5000))
                click(text(R.string.mobile_local_continue))
                assertTrue(device.wait(Until.hasObject(By.text(draft)), 5000))
                assertFalse(device.hasObject(By.text(text(R.string.mobile_feedback_failed))))
                device.takeScreenshot(java.io.File(app.getExternalFilesDir(null), "consent-feedback-return.png"))
                click(text(R.string.mobile_submit_feedback))
                click(text(R.string.mobile_agree_continue)) // synthetic test identity only
                withTimeout(10_000) { while(!model.state.value.consentAccepted || model.state.value.consentSaving) delay(20) }
                assertTrue(device.wait(Until.hasObject(By.text(draft)), 5000))
                assertFalse(model.consentRequested)
                assertFalse(device.hasObject(By.text(text(R.string.mobile_feedback_failed))))
                // Preparing an unsigned test controller is allowed; submitting would freeze a task.
                val ready = model.openFeedback().prepare()
                assertTrue(ready.pending.isEmpty()); assertNull(ready.draft)
                assertEquals("offline", ready.serverState)
            }
        } finally {
            Configurator.getInstance().waitForIdleTimeout = priorIdle
            val current = runtime.appStore.load().valueOrThrow()
            runtime.appStore.save(previous.copy(revision = current.revision), current.revision).valueOrThrow()
            runtime.registry.select(selection).valueOrThrow()
        }
    }
}
