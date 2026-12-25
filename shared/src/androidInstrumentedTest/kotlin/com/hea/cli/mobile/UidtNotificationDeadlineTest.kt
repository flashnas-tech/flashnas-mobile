package com.hea.cli.mobile

import android.app.Activity
import android.app.ActivityManager
import android.app.NotificationManager
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Intent
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.common.scope.*
import com.hea.cli.mobile.task.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Separate APK: real JobService deadline, with no access to the user's account/database. */
class UidtDeadlineActivity : Activity()
class UidtDeadlineService : AndroidUidtTransferService() {
    override suspend fun runQueue(scope: AccountScope) {
        entered = true
        try { delay(holdMs) } finally { exited = true }
    }
    companion object {
        @Volatile var holdMs = 0L
        @Volatile var entered = false
        @Volatile var exited = false
    }
}

@RunWith(AndroidJUnit4::class)
class UidtNotificationDeadlineTest {
    @Test fun slowPreparationAndEmptyWindowMeetSystemDeadline(): Unit = runBlocking {
        assumeTrue(Build.VERSION.SDK_INT >= 34)
        val ins = InstrumentationRegistry.getInstrumentation()
        val context = ins.targetContext
        val scheduler = context.getSystemService(JobScheduler::class.java)
        val manager = context.getSystemService(NotificationManager::class.java)
        ins.uiAutomation.executeShellCommand("pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS").close()
        val activity = ins.startActivitySync(Intent(context, UidtDeadlineActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val scope = AccountScope(ServerIdentity("notification-deadline-fixture"), "test")
        val ref = TaskRef(scope, "queue-window")
        val id = AndroidTaskNotifications.NOTICE_ID
        val jobId = AndroidTaskScheduler.uidtJobId(ref)
        val startedAt = System.currentTimeMillis()
        suspend fun awaitCondition(check: () -> Boolean) = withTimeout(WAIT_MS) {
            while (!check()) delay(POLL_MS)
        }
        fun schedule(hold: Long) {
            UidtDeadlineService.holdMs = hold
            UidtDeadlineService.entered = false
            UidtDeadlineService.exited = false
            val job = JobInfo.Builder(jobId, ComponentName(context, UidtDeadlineService::class.java))
                .setUserInitiated(true)
                .setRequiredNetwork(NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED).build())
                .setExtras(AndroidTaskScheduler.uidtExtras(ref)).build()
            assertEquals(JobScheduler.RESULT_SUCCESS, scheduler.schedule(job))
        }
        try {
            val sync = Intent(context, SyncNoticeFixture::class.java)
                .putExtra("device", scope.server.deviceId).putExtra("user", scope.userId)
            context.startForegroundService(sync)
            awaitCondition { SyncNoticeFixture.running && manager.activeNotifications.any { it.id == id } }
            schedule(SLOW_PREPARATION_MS)
            awaitCondition { UidtDeadlineService.entered }
            // The initial notification must already be attached while queue preparation is suspended.
            withTimeout(NOTICE_MS) { while (manager.activeNotifications.none { it.id == id }) delay(POLL_MS) }
            assertEquals(1, manager.activeNotifications.count { it.notification.channelId == AndroidTaskNotifications.CHANNEL })
            context.stopService(sync)
            awaitCondition { !SyncNoticeFixture.running }
            awaitCondition { manager.activeNotifications.singleOrNull()?.notification?.extras?.getCharSequence(
                android.app.Notification.EXTRA_TITLE)?.toString() == context.getString(com.hea.cli.mobile.shared.R.string.hea_transfer_channel) }
            delay(BEYOND_SYSTEM_DEADLINE_MS)
            assertFalse("Preparation remains deliberately delayed", UidtDeadlineService.exited)
            assertEquals(1, manager.activeNotifications.count { it.id == id })
            awaitCondition { UidtDeadlineService.exited }
            awaitCondition { manager.activeNotifications.none { it.id == id } }
            schedule(0) // No task/state callback: bootstrap card must still be cleaned up.
            awaitCondition { UidtDeadlineService.exited }
            awaitCondition { manager.activeNotifications.none { it.id == id } }
            val activityManager = context.getSystemService(ActivityManager::class.java)
            assertTrue(activityManager.processesInErrorState.orEmpty().none {
                it.uid == android.os.Process.myUid() && it.condition == ActivityManager.ProcessErrorStateInfo.NOT_RESPONDING
            })
            assertTrue(activityManager.getHistoricalProcessExitReasons(context.packageName, 0, 0).none {
                it.timestamp >= startedAt && it.reason == android.app.ApplicationExitInfo.REASON_ANR
            })
        } finally {
            context.stopService(Intent(context, SyncNoticeFixture::class.java))
            scheduler.cancel(jobId)
            ins.runOnMainSync { activity.finish() }
        }
    }
    companion object {
        private const val SLOW_PREPARATION_MS = 15_000L
        private const val BEYOND_SYSTEM_DEADLINE_MS = 11_000L
        private const val WAIT_MS = 25_000L
        private const val NOTICE_MS = 2_000L
        private const val POLL_MS = 50L
    }
}
