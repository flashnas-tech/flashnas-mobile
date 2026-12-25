package com.hea.cli.mobile.ui

import android.content.Intent
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.testhost.R
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import com.hea.cli.protocol.filecenter.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject
import java.io.File

@RunWith(AndroidJUnit4::class)
class ConsentWithdrawalIntegrationTest {
    @Test fun withdrawalStopsOnlineWorkAndKeepsLocalPages(): Unit = runBlocking {
        val source = requireNotNull(InstrumentationRegistry.getArguments().getString("acceptanceConsentDownload"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val runtime = (context.applicationContext as AndroidClientApplication).client
        val device = UiDevice.getInstance(instrumentation)
        val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        lateinit var model: AppModel
        instrumentation.runOnMainSync { model = ViewModelProvider(activity)[AppModel::class.java] }
        suspend fun ready() { withTimeout(60000) { while (model.state.value.busy || model.state.value.account == null) delay(100) }; device.waitForIdle(); instrumentation.uiAutomation.clearCache() }
        fun click(id: Int) {
            device.waitForIdle(); instrumentation.uiAutomation.clearCache()
            requireNotNull(device.wait(Until.findObject(By.text(activity.getString(id))), 20000)).click()
            android.os.SystemClock.sleep(600)
        }
        val report = JSONObject().put("passed", false)
        val out = File(context.getExternalFilesDir(null), "consent-withdrawal.json")
        var ref: TaskRef? = null
        try {
            ready()
            val account = requireNotNull(runtime.currentAccount())
            val task = (account.taskCenter.enqueue(TaskRequest(account.session.account.scope,
                TaskPayload.Download(DownloadRequest(DownloadSource.File(RemotePath(source))), null, null),
                "consent-withdrawal-${System.nanoTime()}", limits = TransferLimits(maxBytesPerSecond = 262144, allowMeteredNetwork = true)), true) as Outcome.Success).value
            ref = task.ref
            suspend fun read() = requireNotNull((requireNotNull(runtime.currentAccount()).tasks.get(task.ref) as Outcome.Success).value)
            withTimeout(60000) { while ((read().progress?.completedBytes ?: 0) < 262144) delay(100) }
            report.put("taskId", task.ref.id)
            click(R.string.mobile_mine); ready(); click(R.string.mobile_settings); ready()
            click(R.string.mobile_network_consent); click(R.string.mobile_withdraw)
            withTimeout(60000) { while (model.state.value.consentAccepted || model.state.value.busy) delay(100) }
            assertEquals(com.hea.cli.common.session.SessionMode.OFFLINE, runtime.currentAccount()?.session?.mode)
            assertFalse(runtime.businessNetworkAllowed())
            val denied = runCatching { runtime.networks.requireAccess() }.exceptionOrNull()
            assertEquals("consent_required", denied?.message)
            val route = com.hea.cli.common.routing.VerifiedRoute(
                com.hea.cli.common.routing.Endpoint("consent-probe", account.session.account.scope.server,
                    ServiceEntry("http://10.0.2.2:39090", AccessKind.LOCAL_NETWORK)), runtime.networks.current().generation)
            val http = com.hea.cli.mobile.network.AndroidRouteHttp(runtime.networks)
            try { assertEquals("consent_required", runCatching { http.open(route) }.exceptionOrNull()?.message) }
            finally { http.close() }
            assertTrue(runtime.openTaskEnvironment(task.ref) is Outcome.Failure)
            assertEquals("consent_required", runCatching { withTimeout(3000) {
                runtime.discovery.discover("_recalquera._tcp").collect { error("Discovery must not start") }
            } }.exceptionOrNull()?.message)
            report.put("httpDiscoveryAndWorkerBlocked", true)
            val before = read(); delay(3000); val after = read()
            report.put("beforeBytes", before.progress?.completedBytes).put("afterBytes", after.progress?.completedBytes)
                .put("state", after.state.name).put("consentAccepted", model.state.value.consentAccepted)
            out.writeText(report.toString(2))
            assertEquals("Withdraw must stop an active network transfer", TaskState.PAUSED, after.state)
            assertEquals(before.checkpoint, after.checkpoint)
            device.pressBack(); ready(); click(R.string.mobile_offline_storage); ready()
            assertTrue(device.wait(Until.hasObject(By.text(activity.getString(R.string.mobile_cache_thumbnails))), 15000))
            device.takeScreenshot(File(context.getExternalFilesDir(null), "consent-local-storage.png"))
            report.put("localStorageReachable", true)
            instrumentation.runOnMainSync { model.acceptConsent {} }
            withTimeout(60000) { while (!model.state.value.consentAccepted || model.state.value.consentSaving) delay(100) }
            val retained = read(); delay(2000)
            assertEquals(TaskState.PAUSED, retained.state)
            assertEquals(retained.checkpoint, read().checkpoint)
            report.put("consentDoesNotResumeTask", true)
            assertTrue(requireNotNull(runtime.currentAccount()).taskCenter.resume(task.ref) is Outcome.Success)
            withTimeout(60000) { while ((read().progress?.completedBytes ?: 0) <= (retained.progress?.completedBytes ?: 0)) delay(100) }
            report.put("explicitResumeAdvanced", true).put("passed", true)
        } finally {
            ref?.let { runtime.currentAccount()?.taskCenter?.cancel(it) }
            if (!model.state.value.consentAccepted) {
                instrumentation.runOnMainSync { model.acceptConsent {} }
                withTimeout(30000) { while (!model.state.value.consentAccepted || model.state.value.consentSaving) delay(100) }
            }
            out.writeText(report.toString(2))
            instrumentation.runOnMainSync { activity.finish() }
        }
    }
}
