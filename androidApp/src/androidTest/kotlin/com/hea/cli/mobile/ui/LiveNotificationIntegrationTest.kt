package com.hea.cli.mobile.ui

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import com.hea.cli.protocol.filecenter.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject
import java.io.File

/** Real compact work notification, task-center controls, and lock screen privacy. */
@RunWith(AndroidJUnit4::class)
class LiveNotificationIntegrationTest {
    @Test fun compactNotificationAndTaskControlsAndSecureLockScreen(): Unit = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        val path = requireNotNull(args.getString("acceptanceSmallDownload"))
        val lockScreen = args.getString("acceptanceLockScreen") == "1"
        require(args.getString("acceptanceLockScreen") in setOf("0", "1"))
        val sourceName = path.substringAfterLast('/')
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val runtime = (context.applicationContext as AndroidClientApplication).client
        val manager = context.getSystemService(NotificationManager::class.java)
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        if (lockScreen) require(!keyguard.isDeviceSecure) { "Only this disposable emulator without an existing PIN is supported" }
        val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val report = JSONObject().put("passed", false)
        var pinSet = false
        var created: TaskRef? = null
        val silentSetting = device.executeShellCommand("settings get secure lock_screen_show_silent_notifications").trim()
        val privateSetting = device.executeShellCommand("settings get secure lock_screen_allow_private_notifications").trim()
        val showSetting = device.executeShellCommand("settings get secure lock_screen_show_notifications").trim()
        try {
            val account = withTimeout(60000) { while(runtime.currentAccount() == null) delay(100); requireNotNull(runtime.currentAccount()) }
            account.tasks.changes().first().filter { it.request.idempotencyKey.startsWith("live-notice-") && it.state !in setOf(TaskState.SUCCEEDED,TaskState.CANCELLED) }.forEach { account.taskCenter.cancel(it.ref) }
            val row = (account.taskCenter.enqueue(TaskRequest(account.session.account.scope,
                TaskPayload.Download(DownloadRequest(DownloadSource.File(RemotePath(path))), null, null),
                "live-notice-${System.nanoTime()}", limits = TransferLimits(maxBytesPerSecond = 32768, allowMeteredNetwork = true)), true) as Outcome.Success).value
            created = row.ref
            suspend fun read() = requireNotNull((account.tasks.get(row.ref) as Outcome.Success).value)
            suspend fun notification(): Notification = withTimeout(30000) {
                while(true) {
                    val n = manager.activeNotifications.filter { it.id == AndroidTaskNotifications.NOTICE_ID }.map { it.notification }.firstOrNull { n ->
                        n.extras.getCharSequence(Notification.EXTRA_TITLE)?.contains(context.getString(com.hea.cli.mobile.shared.R.string.hea_download)) == true
                    }
                    if(n != null) return@withTimeout n
                    delay(100)
                }
                error("unreachable")
            }
            withTimeout(60000) { while((read().progress?.completedBytes ?: 0) < 65536) delay(100) }
            val running = notification()
            assertEquals(Notification.VISIBILITY_PRIVATE, running.visibility)
            assertFalse(running.publicVersion.extras.toString().contains(sourceName))
            assertFalse(running.publicVersion.extras.toString().contains("accepta"))
            assertEquals(2, running.actions.size)
            assertFalse(running.extras.toString().contains(sourceName))
            assertTrue(account.taskCenter.pause(row.ref) is Outcome.Success)
            withTimeout(30000) { while(read().state != TaskState.PAUSED) delay(100) }
            val checkpoint = read().checkpoint
            delay(2500); assertEquals(checkpoint, read().checkpoint)
            report.put("taskCenterPauseStable", true)
            withTimeout(10000) { while(manager.activeNotifications.firstOrNull { it.id == AndroidTaskNotifications.NOTICE_ID }?.notification?.actions?.firstOrNull()?.title?.toString() != context.getString(com.hea.cli.mobile.shared.R.string.hea_resume)) delay(50) }
            report.put("pausedNoticeCanResume", true)
            assertTrue(account.taskCenter.resume(row.ref) is Outcome.Success)
            withTimeout(60000) { while((read().checkpoint?.completedBytes ?: 0) <= (checkpoint?.completedBytes ?: 0)) delay(100) }
            report.put("taskCenterResumeProgress", true)
            notification()
            if (lockScreen) {
            device.executeShellCommand("locksettings set-pin 2468"); pinSet = true
            device.executeShellCommand("settings put secure lock_screen_allow_private_notifications 0")
            device.executeShellCommand("settings put secure lock_screen_show_notifications 1")
            device.executeShellCommand("settings put secure lock_screen_show_silent_notifications 1")
            device.sleep(); delay(1200); device.wakeUp(); delay(1500)
            assertTrue(keyguard.isDeviceSecure)
            assertTrue(keyguard.isKeyguardLocked)
            // Complete one real credential unlock after setting a new PIN, then lock
            // again: Android suppresses all content before its first strong unlock.
            device.swipe(device.displayWidth/2, device.displayHeight*4/5, device.displayWidth/2, device.displayHeight/5, 20)
            requireNotNull(device.wait(Until.findObject(By.res("com.android.systemui", "pinEntry")), 10000))
            for (digit in listOf(2,4,6,8)) device.pressKeyCode(android.view.KeyEvent.KEYCODE_0 + digit)
            device.pressEnter()
            withTimeout(10000) { while(keyguard.isKeyguardLocked) delay(100) }
            device.sleep(); delay(1200); device.wakeUp(); delay(1500)
            assertTrue(keyguard.isKeyguardLocked)
            device.openNotification(); delay(1200)
            // API 36.1 fixture uses compact notification icons on the secure lock screen.
            // Expand the observed icon pill before checking its public content.
            device.click(device.displayWidth/6, (device.displayHeight*0.31).toInt()); delay(1200)
            instrumentation.uiAutomation.clearCache()
            assertTrue(keyguard.isKeyguardLocked)
            // The shade initially collapses each app to its header on this emulator.
            // Expand the first (RecalQuera) card, keeping the secure keyguard active.
            device.findObjects(By.res("android", "expand_button")).minByOrNull { it.visibleBounds.top }?.click()
            delay(800)
            instrumentation.uiAutomation.clearCache()
            assertTrue(keyguard.isKeyguardLocked)
            val publicVisible = device.wait(Until.hasObject(By.textContains(context.getString(com.hea.cli.mobile.shared.R.string.hea_download))), 10000)
            device.dumpWindowHierarchy(File(context.getExternalFilesDir(null), "notification-secure-lock.xml"))
            device.takeScreenshot(File(context.getExternalFilesDir(null), "notification-secure-lock-attempt.png"))
            assertTrue("Public notification must be visible while locked", publicVisible)
            assertFalse(device.hasObject(By.textContains(sourceName)))
            assertFalse(device.hasObject(By.textContains("accepta")))
            device.takeScreenshot(File(context.getExternalFilesDir(null), "notification-secure-lock.png"))
            report.put("secureLockScreenRedacted", true).put("publicNotificationVisibleWhileLocked",true)
            device.executeShellCommand("locksettings clear --old 2468"); pinSet = false
            device.sleep(); device.wakeUp(); delay(500)
            device.executeShellCommand("wm dismiss-keyguard"); device.pressHome(); delay(500)
            } else report.put("secureLockScreenSkipped", true)
            assertTrue(account.taskCenter.cancel(row.ref) is Outcome.Success)
            withTimeout(30000) { while(read().state != TaskState.CANCELLED) delay(100) }
            val cancelled = read().checkpoint; delay(2500)
            assertEquals(cancelled, read().checkpoint)
            withTimeout(10000) { while(manager.activeNotifications.any { it.id == AndroidTaskNotifications.NOTICE_ID }) delay(50) }
            report.put("taskCenterCancelStopsAndRemoves", true).put("passed", true)
        } finally {
            created?.let { ref -> runtime.currentAccount()?.taskCenter?.cancel(ref) }
            if (lockScreen) {
            if(pinSet) device.executeShellCommand("locksettings clear --old 2468")
            device.sleep(); device.wakeUp(); delay(500)
            device.executeShellCommand("wm dismiss-keyguard"); device.pressHome(); delay(500)
            device.executeShellCommand(if(privateSetting == "null") "settings delete secure lock_screen_allow_private_notifications" else "settings put secure lock_screen_allow_private_notifications $privateSetting")
            device.executeShellCommand(if(showSetting == "null") "settings delete secure lock_screen_show_notifications" else "settings put secure lock_screen_show_notifications $showSetting")
            device.executeShellCommand(if(silentSetting == "null") "settings delete secure lock_screen_show_silent_notifications" else "settings put secure lock_screen_show_silent_notifications $silentSetting")
            assertFalse(keyguard.isDeviceSecure)
            }
            File(context.getExternalFilesDir(null), "live-notification.json").writeText(report.toString(2))
            instrumentation.runOnMainSync { activity.finish() }
        }
    }
}
