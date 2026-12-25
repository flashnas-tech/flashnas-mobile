package com.hea.cli.mobile.ui

import android.app.NotificationManager
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.*
import com.hea.cli.common.content.LocalContentRef
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** Real OS execution windows and Room CAS; only file I/O is replaced by controlled barriers. */
@RunWith(AndroidJUnit4::class)
class NotificationOwnershipIntegrationTest {
    @Test fun foregroundAndUidtOwnersFinishWithoutRemovingOtherTransfers(): Unit = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val runtime = (context.applicationContext as AndroidClientApplication).client
        val manager = context.getSystemService(NotificationManager::class.java)
        val work = WorkManager.getInstance(context)
        val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val previous = runtime.taskExecutor
        val entered = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
        val release = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
        val rows = mutableListOf<TaskRecord>()
        val workIds = mutableMapOf<String, java.util.UUID>()
        val report = JSONObject().put("passed", false).put("syntheticFileIo", true)
        val events = JSONArray(); report.put("events", events)
        val prefix = "notice-owner-${System.currentTimeMillis()}-"
        try {
            val account = withTimeout(60000) {
                while (runtime.currentAccount() == null) delay(100)
                requireNotNull(runtime.currentAccount())
            }
            runtime.taskExecutor = { resources ->
                val real = resources.taskExecutor()
                object : TaskExecutor {
                    override suspend fun execute(record: TaskRecord, checkpoint: suspend (TaskCheckpoint, TransferProgress) -> Unit): TaskExecutionResult {
                        if (!record.request.idempotencyKey.startsWith(prefix)) return requireNotNull(real).execute(record, checkpoint)
                        checkpoint(TaskCheckpoint(1), TransferProgress(1, 2, 1))
                        entered.getValue(record.request.idempotencyKey).complete(Unit)
                        release.getValue(record.request.idempotencyKey).await()
                        return TaskExecutionResult.Completed
                    }
                }
            }
            suspend fun start(name: String, uidt: Boolean, foreground: Boolean = true): TaskRecord {
                val key = prefix + name
                entered[key] = CompletableDeferred(); release[key] = CompletableDeferred()
                val row = (account.tasks.insert(TaskRequest(account.session.account.scope,
                    TaskPayload.Upload(LocalContentRef("ownership-fixture"), RemotePath("/"), "$name.bin"), key,
                    limits = TransferLimits(maxConcurrentJobs = OWNER_CONCURRENCY, allowMeteredNetwork = true))) as Outcome.Success).value
                rows += row
                if (uidt) AndroidTaskScheduler(context).schedule(row, userInitiated = true)
                else {
                    val request = OneTimeWorkRequestBuilder<AndroidTransferWorker>()
                        .setInputData(AndroidTaskScheduler.data(row.ref, foreground)).build()
                    workIds[key] = request.id
                    work.enqueueUniqueWork(AndroidTaskScheduler.taskName(row.ref), ExistingWorkPolicy.KEEP, request).result.get()
                }
                withTimeout(30000) { entered.getValue(key).await() }
                return row
            }
            suspend fun assertOne(stage: String) {
                // Wait for system_server/WorkManager's asynchronous lifecycle, then sample stability.
                delay(1500)
                repeat(8) {
                    val notices = manager.activeNotifications.filter { it.notification.channelId == AndroidTaskNotifications.CHANNEL }
                    assertEquals("$stage sample $it", 1, notices.size)
                    assertEquals(AndroidTaskNotifications.NOTICE_ID, notices.single().id)
                    assertTrue("$stage still ongoing", notices.single().isOngoing)
                    assertNotEquals("$stage must not show a stale sign-in prompt",
                        context.getString(com.hea.cli.mobile.shared.R.string.hea_wait_auth),
                        notices.single().notification.extras.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString())
                    delay(100)
                }
                events.put(JSONObject().put("stage", stage).put("singleOngoing", true))
            }
            suspend fun finish(row: TaskRecord) {
                release.getValue(row.request.idempotencyKey).complete(Unit)
                withTimeout(30000) {
                    while ((account.tasks.get(row.ref) as Outcome.Success).value?.state != TaskState.SUCCEEDED) delay(50)
                    workIds[row.request.idempotencyKey]?.let { id ->
                        while (work.getWorkInfoById(id).get()?.state?.isFinished != true) delay(50)
                    }
                }
            }
            val first = start("wm-first", false)
            val second = start("wm-second", false)
            assertOne("two-foreground-workers")
            finish(first); assertOne("first-worker-finished")
            val uidt = start("uidt-first", true)
            assertOne("foreground-and-uidt")
            finish(second); assertOne("foreground-service-ended-uidt-remains")
            val uidtSecond = start("uidt-second", true)
            finish(uidt); assertOne("one-uidt-ended-other-remains")
            val background = start("background", false, foreground = false)
            finish(uidtSecond); assertOne("last-uidt-ended-background-remains")
            finish(background)
            val paused = start("uidt-pause", true)
            assertOne("uidt-before-pause")
            assertEquals(2, manager.activeNotifications.single { it.id == AndroidTaskNotifications.NOTICE_ID }
                .notification.actions.size)
            assertTrue(account.taskCenter.pause(paused.ref) is Outcome.Success)
            withTimeout(10000) {
                while ((account.tasks.get(paused.ref) as Outcome.Success).value?.state != TaskState.PAUSED) delay(50)
                while (manager.activeNotifications.firstOrNull { it.id == AndroidTaskNotifications.NOTICE_ID }?.notification?.actions?.firstOrNull()?.title?.toString() != context.getString(com.hea.cli.mobile.shared.R.string.hea_resume)) delay(50)
            }
            events.put(JSONObject().put("stage", "last-uidt-paused").put("resumeVisible", true))
            assertTrue(account.taskCenter.cancel(paused.ref) is Outcome.Success)
            withTimeout(10000) { while(manager.activeNotifications.any { it.id == AndroidTaskNotifications.NOTICE_ID }) delay(50) }
            report.put("passed", true)
        } finally {
            release.values.forEach { it.complete(Unit) }
            runtime.currentAccount()?.let { account ->
                rows.forEach { row ->
                    account.taskCenter.cancel(row.ref)
                    account.notifications.remove(row.ref)
                }
            }
            runtime.taskExecutor = previous
            File(context.getExternalFilesDir(null), "notification-ownership.json").writeText(report.toString(2))
            instrumentation.runOnMainSync { activity.finish() }
        }
    }
    companion object { private const val OWNER_CONCURRENCY = 4 }
}
