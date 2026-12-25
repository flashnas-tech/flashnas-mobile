package com.hea.cli.mobile.ui

import android.app.Notification
import android.app.NotificationManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.task.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Observe existing real backup only; no source import, enqueue, reset, or account switch. */
@RunWith(AndroidJUnit4::class)
class RealBackupNotificationIntegrationTest {
    companion object { private const val WAKE_TASKS = 4 }
    @Test fun existingBackupAdvancesWithStableCompactNotice(): Unit = runBlocking {
        require(InstrumentationRegistry.getArguments().getString("acceptanceRealBackup") == "1")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val runtime = (context.applicationContext as AndroidClientApplication).client
        val manager = context.getSystemService(NotificationManager::class.java)
        val report = JSONObject().put("passed", false).put("samples", JSONArray())
        val observation = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                val account = withTimeout(60000) {
                    while (runtime.currentAccount() == null) delay(100)
                    requireNotNull(runtime.currentAccount())
                }
                val snapshots = account.tasks.changes().stateIn(observation, SharingStarted.Eagerly, emptyList())
                withTimeout(60000) { snapshots.first { rows -> rows.any { it.isPhotoBackupTask() } } }
                if (InstrumentationRegistry.getArguments().getString("acceptanceWakeExistingQueue") == "1") {
                    // Explicit test wakeup after APK replacement. Production get() recovers old process leases;
                    // dispatch schedules the same durable IDs, never inserts or resets successful tasks.
                    val old = snapshots.value.first { it.isPhotoBackupTask() }
                    assertTrue(account.tasks.get(old.ref) is com.hea.cli.protocol.common.Outcome.Success)
                    val scheduler = AndroidTaskScheduler(context)
                    val pending = (account.tasks.list(com.hea.cli.protocol.common.PageRequest(perPage = WAKE_TASKS), TASK_EXECUTABLE_STATES)
                        as com.hea.cli.protocol.common.Outcome.Success).value.items
                    assertTrue("Existing tasks required", pending.isNotEmpty())
                    pending.forEach { assertTrue(scheduler.schedule(it, userInitiated = true) is com.hea.cli.protocol.common.Outcome.Success) }
                    report.put("explicitUserInitiatedWake", pending.size)
                }
                val initialBytes = snapshots.value.sumOf { it.progress?.completedBytes ?: 0L }
                withTimeout(120000) { snapshots.first { rows -> rows.sumOf { it.progress?.completedBytes ?: 0L } > initialBytes } }
                // Allow startup/admission/OS handoff to settle before measuring actual stability.
                delay(10000)
                fun rows() = snapshots.value.filter { it.isPhotoBackupTask() }
                val before = rows()
                val completed = before.filter { it.state == TaskState.SUCCEEDED }.associateBy { it.ref.id }
                val started = android.os.SystemClock.elapsedRealtime()
                var version: Long? = null
                var lastChangeAt = 0L
                repeat(30) {
                    val active = manager.activeNotifications.filter { it.notification.channelId == AndroidTaskNotifications.CHANNEL }
                    assertEquals("single work card at sample $it", 1, active.size)
                    val notice = active.single().notification
                    assertTrue(active.single().isOngoing)
                    assertEquals(2, notice.actions.size)
                    assertNotNull(notice.extras.getCharSequence(Notification.EXTRA_BIG_TEXT))
                    val title = notice.extras.getCharSequence(Notification.EXTRA_TITLE).toString()
                    assertTrue(title.startsWith(context.getString(com.hea.cli.mobile.shared.R.string.hea_backup) + " · "))
                    val owner = account.session.account.user.userName
                    assertTrue(notice.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString().lines()
                        .any { it.endsWith(" · $owner") })
                    assertFalse(notice.publicVersion.extras.toString().contains(" · $owner"))
                    assertNotNull(notice.extras.getCharSequence(Notification.EXTRA_TEXT))
                    assertTrue(notice.publicVersion.actions.isNullOrEmpty())
                    val currentVersion = notice.extras.getLong("hea.transfer.displayRevision")
                    if (version != currentVersion) {
                        val now=android.os.SystemClock.elapsedRealtime()
                        if(lastChangeAt>0) assertTrue("Ordinary progress remains coalesced",now-lastChangeAt>=3500)
                        lastChangeAt=now;version=currentVersion
                    }
                    val current = rows()
                    report.getJSONArray("samples").put(JSONObject().put("elapsedMs", android.os.SystemClock.elapsedRealtime() - started)
                        .put("running", current.count { it.state == TaskState.RUNNING }).put("completed", current.count { it.state == TaskState.SUCCEEDED })
                        .put("bytes", current.sumOf { it.progress?.completedBytes ?: 0L }).put("notificationRevision", currentVersion))
                    delay(2000)
                }
                val after = rows()
                val bytes = after.sumOf { it.progress?.completedBytes ?: 0L } - before.sumOf { it.progress?.completedBytes ?: 0L }
                val done = after.count { it.state == TaskState.SUCCEEDED } - completed.size
                assertTrue("Real transfer bytes must advance", bytes > 0)
                assertTrue("Must include actual worker completion/handoff", done > 0)
                completed.forEach { (id, old) ->
                    val current = after.single { it.ref.id == id }
                    assertEquals(TaskState.SUCCEEDED, current.state); assertEquals(old.attempts, current.attempts)
                }
                report.put("elapsedMs", android.os.SystemClock.elapsedRealtime() - started).put("confirmedBytesDelta", bytes)
                    .put("completedFiles", done).put("stableRevision", version).put("passed", true)
            }
        } finally {
            observation.cancel()
            File(context.getExternalFilesDir(null), "real-backup-notification.json").writeText(report.toString(2))
        }
    }
}
