package com.hea.cli.mobile.ui

import android.content.Intent
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.common.session.SessionMode
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject
import java.io.File

/** Host force-stops between prepare and cold; no app data or saved credentials are injected. */
@RunWith(AndroidJUnit4::class)
class ConsentColdRestoreIntegrationTest {
    @Test fun persistedWithdrawalRestoresOnlyLocalContent(): Unit = runBlocking {
        val phase = requireNotNull(InstrumentationRegistry.getArguments().getString("acceptanceConsentCold"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val runtime = (context.applicationContext as AndroidClientApplication).client
        val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        lateinit var model: AppModel
        instrumentation.runOnMainSync { model = ViewModelProvider(activity)[AppModel::class.java] }
        val report = JSONObject().put("phase", phase).put("passed", false)
        try {
            withTimeout(60000) { while (runtime.currentAccount() == null || model.state.value.busy) delay(100) }
            if (phase == "prepare") {
                assertTrue(model.state.value.consentAccepted)
                instrumentation.runOnMainSync { model.revokeConsent() }
                withTimeout(60000) { while (model.state.value.consentAccepted || model.state.value.busy) delay(100) }
            }
            assertFalse(runtime.businessNetworkAllowed())
            assertFalse(model.state.value.consentAccepted)
            val account = requireNotNull(runtime.currentAccount())
            assertEquals(SessionMode.OFFLINE, account.session.mode)
            assertEquals("accepta", account.session.account.user.userName)
            assertEquals(account.session.account.scope, (runtime.registry.selected() as Outcome.Success).value)
            assertTrue("Previously cached file list remains available", model.state.value.files.isNotEmpty())
            report.put("cachedFiles", model.state.value.files.size).put("offline", true)
            if (phase == "cold") {
                instrumentation.runOnMainSync { model.acceptConsent {} }
                withTimeout(60000) { while (model.state.value.consentSaving || !model.state.value.consentAccepted) delay(100) }
                assertEquals(SessionMode.ONLINE, runtime.currentAccount()?.session?.mode)
                report.put("explicitConsentRestoredOnline", true)
            }
            report.put("passed", true)
        } finally {
            File(context.getExternalFilesDir(null), "consent-cold-$phase.json").writeText(report.toString(2))
            instrumentation.runOnMainSync { activity.finish() }
        }
    }
}
