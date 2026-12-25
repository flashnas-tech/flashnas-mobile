package com.hea.cli.mobile.ui

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.backup.*
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.SharingStarted
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject
import java.io.File

/** Opt-in fixture uses production planning/transfers; never inserts synthetic task rows. */
@RunWith(AndroidJUnit4::class)
class BackupFixtureIntegrationTest {
    @Test fun seedOrFinishRealBackup(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        require(args.getString("acceptanceBackup") == "1012")
        val phase = requireNotNull(args.getString("acceptanceFixturePhase"))
        require(phase in setOf("seed", "finish"))
        val concurrency = args.getString("acceptanceConcurrency")?.toInt() ?: 1
        require(concurrency in setOf(1, 4, 16))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val runtime = (context.applicationContext as AndroidClientApplication).client
        val report = JSONObject().put("phase", phase).put("passed", false).put("requestedConcurrency", concurrency)
            .put("concurrencyObservation", "singleRoomSnapshot")
        val output = File(context.getExternalFilesDir(null), "backup-fixture-$phase.json")
        val start = android.os.SystemClock.elapsedRealtime()
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                val account = withTimeout(60000) {
                    while (runtime.currentAccount() == null) delay(100)
                    requireNotNull(runtime.currentAccount())
                }
                val scope = account.session.account.scope
                if (phase == "seed") {
                    assertTrue((account.backupPolicies.list() as Outcome.Success).value.isEmpty())
                    val names = setOf("Camera-Test", "Travel-Test", "Family-Test", "Archive-Test", "Videos-Test")
                    val albums = account.localMedia.listAlbums().filter { it.name in names }
                    assertEquals(names, albums.map { it.name }.toSet())
                    val initialized = (runtime.initializeBackupRoot() as Outcome.Success).value
                    val root = initialized.root ?: (runtime.confirmBackupRoot(initialized.suggestedRoot) as Outcome.Success).value
                    val defaultPolicy = PhotoBackupSettings(albums.map { it.id }.toSet(), wifiOnly = false)
                        .policy(scope, account.backupRootPath(root))
                    val policy = defaultPolicy.copy(transferLimits = defaultPolicy.transferLimits.copy(maxConcurrentJobs = concurrency))
                    assertTrue(runtime.saveBackupPolicy(policy) is Outcome.Success)
                    val result = withTimeout(10*60*1000L) { runtime.runBackup(scope, BackupTrigger.MANUAL) }
                    assertTrue(result is Outcome.Success)
                    result as Outcome.Success
                    report.put("queued", result.value.queued).put("skipped", result.value.skipped)
                    assertEquals(1012L, result.value.queued)
                    assertTrue(runtime.controlBackup(scope, "pause") is Outcome.Success)
                } else {
                    if (args.getString("acceptanceRetryFailed") == "1") {
                        val failures = account.tasks.changes().first().filter { it.isPhotoBackupTask() && it.state == TaskState.FAILED }
                        report.put("explicitlyRetriedFailures", failures.size)
                        failures.forEach { assertTrue(account.taskCenter.retry(it.ref) is Outcome.Success) }
                    }
                    assertTrue(runtime.controlBackup(scope, "resume") is Outcome.Success)
                    // Keep one collector so AndroidTaskStore can reuse unchanged decoded rows.
                    // Re-subscribing every 2s decodes all frozen media metadata again.
                    val observationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                    val snapshots = account.tasks.changes().stateIn(observationScope, SharingStarted.Eagerly, emptyList())
                    try {
                    withTimeout(45*60*1000L) {
                        while (true) {
                            // One Room snapshot: paginated reads span time and can overcount
                            // RUNNING while one task ends and another starts between pages.
                            val rows = snapshots.value
                            val backup = rows.filter { it.isPhotoBackupTask() }
                            report.put("peakRunning", maxOf(report.optInt("peakRunning"), backup.count { it.state == TaskState.RUNNING }))
                            report.put("completedBytes", backup.sumOf { it.progress?.completedBytes ?: 0L })
                            report.put("states", JSONObject(backup.groupingBy { it.state.name }.eachCount()))
                            report.put("elapsedMs", android.os.SystemClock.elapsedRealtime()-start)
                            output.writeText(report.toString(2))
                            assertFalse("Backup failed: $report", backup.any { it.state == TaskState.FAILED })
                            if (backup.size == 1012 && backup.all { it.state == TaskState.SUCCEEDED }) break
                            delay(2000)
                        }
                    }
                    } finally { observationScope.cancel() }
                }
                report.put("passed", true)
            }
        } finally {
            report.put("elapsedMs", android.os.SystemClock.elapsedRealtime()-start)
            output.writeText(report.toString(2))
        }
    }
}
