package com.hea.cli.mobile.ui

import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.mobile.app.AndroidClientApplication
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

/** Changes the emulator's real battery/network state; never runs alongside other device tests. */
@RunWith(AndroidJUnit4::class)
class TransferConditionsIntegrationTest {
    @Test fun chargingAndWifiGatesDoNotLeakToManualTransfers(): Unit = runBlocking {
        val path = requireNotNull(InstrumentationRegistry.getArguments().getString("acceptanceSmallDownload"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val runtime = (context.applicationContext as AndroidClientApplication).client
        fun shell(command: String) = instrumentation.uiAutomation.executeShellCommand(command).use {
            FileInputStream(it.fileDescriptor).bufferedReader().readText()
        }
        val report = JSONObject().put("passed", false)
        val output = File(context.getExternalFilesDir(null), "transfer-conditions.json")
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                val account = withTimeout(60000) { while (runtime.currentAccount() == null) delay(100); requireNotNull(runtime.currentAccount()) }
                if (InstrumentationRegistry.getArguments().getString("acceptanceNotificationDenied") == "1") {
                    assertFalse(account.notifications.state().permissionGranted)
                    report.put("notificationsDenied", true)
                }
                suspend fun enqueue(constraints: TaskConstraints) = (account.taskCenter.enqueue(TaskRequest(account.session.account.scope,
                    TaskPayload.Download(DownloadRequest(DownloadSource.File(RemotePath(path))), null, null),
                    "conditions-${System.nanoTime()}", constraints = constraints,
                    limits = TransferLimits(allowMeteredNetwork = true)), true) as Outcome.Success).value
                suspend fun read(ref: TaskRef) = requireNotNull((account.tasks.get(ref) as Outcome.Success).value)
                suspend fun success(ref: TaskRef) {
                    withTimeout(90000) { while (read(ref).state !in setOf(TaskState.SUCCEEDED, TaskState.FAILED)) delay(100) }
                    assertEquals(TaskState.SUCCEEDED, read(ref).state)
                }
                shell("dumpsys battery unplug")
                assertEquals(0, context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))!!.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1))
                val charging = enqueue(TaskConstraints(chargingOnly = true))
                delay(5000)
                val blocked = read(charging.ref)
                assertEquals(0L, blocked.progress?.completedBytes ?: 0)
                assertNotEquals(TaskState.SUCCEEDED, blocked.state)
                report.put("unpluggedState", blocked.state.name)
                val manual = enqueue(TaskConstraints())
                success(manual.ref)
                assertEquals(0L, read(charging.ref).progress?.completedBytes ?: 0)
                report.put("manualWhileUnplugged", true)
                shell("dumpsys battery set ac 1")
                assertTrue(account.taskCenter.resume(charging.ref) is Outcome.Success)
                success(charging.ref)
                report.put("chargingResume", true); output.writeText(report.toString(2))
                shell("svc data enable"); shell("svc wifi disable")
                withTimeout(30000) { while (runtime.networks.hasWifi()) delay(100) }
                val wifi = enqueue(TaskConstraints(network = NetworkRequirement.WIFI_ONLY))
                delay(5000)
                assertEquals(0L, read(wifi.ref).progress?.completedBytes ?: 0)
                assertNotEquals(TaskState.SUCCEEDED, read(wifi.ref).state)
                report.put("withoutWifiState", read(wifi.ref).state.name)
                shell("svc wifi enable")
                // Emulator radio enable does not always reselect its virtual AP.
                shell("cmd wifi connect-network AndroidWifi open")
                withTimeout(45000) { while (!runtime.networks.hasWifi()) delay(100) }
                assertTrue(account.taskCenter.resume(wifi.ref) is Outcome.Success)
                success(wifi.ref)
                report.put("wifiResume", true).put("passed", true)
            }
        } finally {
            shell("dumpsys battery reset"); shell("svc wifi enable")
            output.writeText(report.toString(2))
        }
    }
}
