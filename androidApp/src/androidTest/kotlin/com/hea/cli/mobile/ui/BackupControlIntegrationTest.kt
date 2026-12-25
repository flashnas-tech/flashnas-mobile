package com.hea.cli.mobile.ui

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import com.hea.cli.protocol.filecenter.DownloadRequest
import com.hea.cli.protocol.filecenter.DownloadSource
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import org.json.JSONObject

/** Explicit opt-in regression against this run's existing 1012-media backup.
 * Preserves checkpoints; ends paused so the operator can inspect the state.
 */
@RunWith(AndroidJUnit4::class)
class BackupControlIntegrationTest {
    @Test fun realQueuePauseResumeAndInFlightCancellation() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        require(InstrumentationRegistry.getArguments().getString("acceptanceBackup") == "1012")
        val runtime = (instrumentation.targetContext.applicationContext as AndroidClientApplication).client
        ActivityScenario.launch(MainActivity::class.java).use {
            val restoreStart = android.os.SystemClock.elapsedRealtime()
            val account = withTimeout(60000) {
                while (runtime.currentAccount() == null) delay(100)
                requireNotNull(runtime.currentAccount())
            }
            val scope = account.session.account.scope
            suspend fun rows(): List<TaskRecord> = account.tasks.changes().first()
            // A real paused manual download makes backup-only control isolation non-vacuous.
            val manualPath = com.hea.cli.mobile.client.SpacePaths.personalRoot(scope.userId) +
                "/Documents/Transfer-Resume/transfer-random-8m.bin"
            val sentinel = (account.tasks.insert(TaskRequest(scope, TaskPayload.Download(
                DownloadRequest(DownloadSource.File(RemotePath(manualPath))), null, null),
                "backup-control-manual-${System.nanoTime()}")) as Outcome.Success).value
            assertTrue(account.taskCenter.pause(sentinel.ref) is Outcome.Success)
            val original = rows()
            assertTrue(original.count { it.isPhotoBackupTask() } >= 1012)
            val manual = original.filterNot { it.isPhotoBackupTask() }.associateBy { it.ref.id }
            assertTrue(manual.isNotEmpty())
            val report = JSONObject()
            report.put("manualTaskCount", manual.size).put("concurrencyObservation", "singleRoomSnapshot")
            report.put("accountRestoreMs", android.os.SystemClock.elapsedRealtime() - restoreStart)
            val output = File(instrumentation.targetContext.getExternalFilesDir(null), "backup-control-report.json")
            fun save() = output.writeText(report.toString(2))
            report.put("passed", false)
            save()
            suspend fun control(command: String): Long {
                val start = android.os.SystemClock.elapsedRealtime()
                report.put("currentCommand", command)
                save()
                assertTrue(withTimeout(60000) { runtime.controlBackup(scope, command) } is Outcome.Success)
                return android.os.SystemClock.elapsedRealtime() - start
            }
            report.put("initialPauseMs", control("pause"))
            save()
            assertTrue(rows().filter { it.isPhotoBackupTask() }.none { it.state in setOf(TaskState.RUNNING, TaskState.QUEUED) })
            report.put("resumeMs", control("resume"))
            save()
            val active = withTimeout(60000) {
                var found: TaskRecord? = null
                while (found == null) {
                    found = rows().firstOrNull { it.isPhotoBackupTask() && it.state == TaskState.RUNNING && (it.progress?.completedBytes ?: 0) > 0 }
                    if (found == null) delay(100)
                }
                found
            }
            report.put("activeBeforePause", active.ref.id)
            report.put("activePauseMs", control("pause"))
            save()
            val paused = rows()
            assertTrue(paused.filter { it.isPhotoBackupTask() }.none { it.state in setOf(TaskState.RUNNING, TaskState.QUEUED) })
            delay(3000)
            val after = rows()
            val checkpoints = paused.associate { it.ref.id to it.checkpoint }
            after.forEach { assertEquals(checkpoints[it.ref.id], it.checkpoint) }
            manual.forEach { (id, row) -> assertEquals(row, after.first { it.ref.id == id }) }
            report.put("taskStates", JSONObject(after.groupingBy { it.state.name }.eachCount()))
            report.put("stablePausedCheckpoints", true)
            report.put("passed", true)
            save()
        }
    }
}
