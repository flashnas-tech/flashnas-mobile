package com.hea.cli.mobile.ui

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.backup.BackupTrigger
import com.hea.cli.protocol.common.Outcome
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import com.hea.cli.common.logging.Logger
import com.hea.cli.mobile.task.TaskState
import com.hea.cli.mobile.task.isPhotoBackupTask
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject
import java.io.File

/** Full live remote verification, not a mocked planner or a success notification. */
@RunWith(AndroidJUnit4::class)
class RepeatBackupIntegrationTest {
    @Test fun allSeededMediaAreVerifiedAndSkipped() = runBlocking {
        val expected = requireNotNull(InstrumentationRegistry.getArguments().getString("acceptanceBackup")).toLong()
        require(expected > 0)
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val runtime=(context.applicationContext as AndroidClientApplication).client
        // Restore through the real client without launching the file-browser UI.
        // Its concurrent root stat/readdir is not a per-media backup probe.
        run {
            assertTrue(com.hea.cli.mobile.client.AndroidServerClient(runtime).restore())
            val account=withTimeout(60000) {while(runtime.currentAccount()==null)delay(100);requireNotNull(runtime.currentAccount())}
            val output=File(context.getExternalFilesDir(null),"repeat-backup-report.json")
            val report=JSONObject().put("passed",false)
            if (InstrumentationRegistry.getArguments().getString("acceptanceResumeBackup") == "1") {
                assertTrue(runtime.controlBackup(account.session.account.scope, "resume") is Outcome.Success)
                val name = com.hea.cli.mobile.task.AndroidTaskScheduler.scopeTag(account.session.account.scope) + "-backup-MANUAL"
                val work = androidx.work.WorkManager.getInstance(context)
                withTimeout(120000) {
                    while (work.getWorkInfosForUniqueWork(name).get().none { it.state == androidx.work.WorkInfo.State.SUCCEEDED }) delay(100)
                }
                report.put("preflightResumeCompleted",true)
            }
            output.writeText(report.toString(2))
            val before = account.tasks.changes().first().filter { it.isPhotoBackupTask() }
            assertEquals(expected.toInt(), before.size)
            assertTrue("Repeat requires a completed backup", before.all { it.state == TaskState.SUCCEEDED })
            val marker = java.util.UUID.randomUUID().toString()
            val logger = Logger("acceptance.repeat", runtime.logs)
            logger.info("acceptance.repeat.begin", mapOf("marker" to marker))
            val start=android.os.SystemClock.elapsedRealtime()
            val result=withTimeout(20*60*1000L) {runtime.runBackup(account.session.account.scope,BackupTrigger.MANUAL)}
            report.put("elapsedMs",android.os.SystemClock.elapsedRealtime()-start)
            logger.info("acceptance.repeat.end", mapOf("marker" to marker))
            val logRoot = File(context.noBackupFilesDir, "mobile-client/app/diagnostics/logs")
            val events = logRoot.listFiles().orEmpty().filter { it.name.startsWith("runtime.") }
                .sortedByDescending { it.name.removePrefix("runtime.").substringBefore('.').toIntOrNull() ?: 0 }
                .flatMap { file -> file.readLines().filter { it.isNotBlank() }.map { JSONObject(it) } }
            fun markerIndex(event: String) = events.indexOfFirst {
                it.optString("event") == event && it.optJSONObject("fields")?.optString("marker") == marker
            }
            val begin = markerIndex("acceptance.repeat.begin")
            val end = markerIndex("acceptance.repeat.end")
            assertTrue("Incomplete diagnostic window must not count as zero requests", begin >= 0 && end > begin)
            val window = events.subList(begin + 1, end)
            val rpc = window.filter { it.optString("event") == "mobile.wire.rpc_started" }
                .groupingBy { it.getJSONObject("fields").getString("method") }.eachCount()
            val uploadAttempts = window.count { it.optString("event") in setOf("task.upload_started", "mobile.wire.upload_started") }
            val locationProbes = window.count { it.optString("event") == "backup.location_probe" }
            val mediaStatAttempts = (rpc["storage.stat"] ?: 0) - locationProbes
            val after = account.tasks.changes().first().filter { it.isPhotoBackupTask() }
            val tasksUnchanged = before.associateBy { it.ref.id } == after.associateBy { it.ref.id }
            report.put("rpcAttempts", JSONObject(rpc)).put("uploadAttempts", uploadAttempts)
                .put("localLedgerOnly", (rpc["gallery.verifyBackup"] ?: 0) == 0 && (rpc["gallery.media"] ?: 0) == 0 && (rpc["storage.recoverBackup"] ?: 0) == 0)
                .put("backupLocationStatAttempts", locationProbes).put("mediaStatAttempts", mediaStatAttempts)
                .put("taskSnapshotsUnchanged", tasksUnchanged).put("diagnosticWindowComplete", true)
            if(result is Outcome.Success) {
                report.put("policies",result.value.policies).put("queued",result.value.queued).put("skipped",result.value.skipped)
                report.put("expectedSkipped", expected)
                report.put("passed",result.value.queued==0L && result.value.skipped==expected &&
                    report.getBoolean("localLedgerOnly") && locationProbes == 0 && mediaStatAttempts == 0 && uploadAttempts == 0 && tasksUnchanged)
            } else report.put("resultType","failure")
            output.writeText(report.toString(2))
            assertTrue(report.toString(),report.getBoolean("passed"))
        }
    }
}
