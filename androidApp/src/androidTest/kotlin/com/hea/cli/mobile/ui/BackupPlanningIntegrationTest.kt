package com.hea.cli.mobile.ui

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.backup.*
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject
import java.io.File

/** Fresh-client 250-source fixture; real transfers establish mappings before planning pause/resume. */
@RunWith(AndroidJUnit4::class)
class BackupPlanningIntegrationTest {
    @Test fun pauseRemoteVerificationThenExplicitlyResumeBackgroundPlanning(): Unit = runBlocking {
        val expected = requireNotNull(InstrumentationRegistry.getArguments().getString("acceptanceBackup")).toInt()
        require(expected in setOf(250, 1012))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val runtime = (context.applicationContext as AndroidClientApplication).client
        val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val report = JSONObject().put("passed", false)
        val output = File(context.getExternalFilesDir(null), "backup-planning-final.json")
        val originalProbe = runtime.backupRemoteProbe
        try {
            val account = withTimeout(60000) { while (runtime.currentAccount() == null) delay(100); requireNotNull(runtime.currentAccount()) }
            val scope = account.session.account.scope
            suspend fun rows(): List<TaskRecord> = account.tasks.changes().first()
            report.put("expectedBackupTasks", expected).put("realProbeBarrier", true)
            if ((account.backupPolicies.list() as Outcome.Success).value.isEmpty()) {
                require(expected == 250) { "1012 fixture must be completed by BackupFixture first" }
                val albums = account.localMedia.listAlbums()
                val source = albums.single { it.name == "Planning-Test" }
                assertEquals(250, source.imageCount)
                val initialized = (runtime.initializeBackupRoot() as Outcome.Success).value
                val root = initialized.root ?: (runtime.confirmBackupRoot(initialized.suggestedRoot) as Outcome.Success).value
                val policy = PhotoBackupSettings(setOf(source.id), wifiOnly = false).policy(scope, account.backupRootPath(root))
                assertTrue(runtime.saveBackupPolicy(policy) is Outcome.Success)
                val first = withTimeout(10*60*1000L) { runtime.runBackup(scope, BackupTrigger.MANUAL) }
                assertTrue(first is Outcome.Success && first.value.queued == 250L)
            }
            withTimeout(30*60*1000L) {
                while (true) {
                    val current = rows().filter { it.isPhotoBackupTask() }
                    assertFalse("Fixture transfers must not fail", current.any { it.state == TaskState.FAILED })
                    if (current.size == expected && current.all { it.state == TaskState.SUCCEEDED }) break
                    delay(1000)
                }
            }
            val before = rows()
            assertEquals(expected, before.count { it.isPhotoBackupTask() && it.state == TaskState.SUCCEEDED })
            report.put("fixtureUploadsCompleted", expected); output.writeText(report.toString(2))
            val ids = before.map { it.ref.id }.toSet()
            val reached = CompletableDeferred<Unit>()
            runtime.backupRemoteProbe = { resources ->
                val actual = originalProbe?.invoke(resources) ?: requireNotNull(resources.backupRemoteProbe())
                object : BackupRemoteProbe {
                    override val scope = actual.scope
                    override suspend fun probe(policy: BackupPolicy, item: BackupItem): Outcome<RemoteBackupProbe> {
                        val result = actual.probe(policy, item)
                        assertTrue(result is Outcome.Success)
                        reached.complete(Unit)
                        awaitCancellation()
                    }
                }
            }
            val planning = async { runtime.runBackup(scope, BackupTrigger.MANUAL) }
            withTimeout(60000) { reached.await() }
            assertTrue("Real probe must be held at the cancellation boundary", planning.isActive)
            val startPause = android.os.SystemClock.elapsedRealtime()
            assertTrue(withTimeout(60000) { runtime.controlBackup(scope, "pause") } is Outcome.Success)
            assertTrue(planning.isCancelled)
            assertTrue(runCatching { planning.await() }.exceptionOrNull() is CancellationException)
            report.put("planningPauseMs", android.os.SystemClock.elapsedRealtime()-startPause)
            assertEquals(ids, rows().map { it.ref.id }.toSet())
            val held = runtime.runBackup(scope, BackupTrigger.SYSTEM_BACKGROUND)
            assertTrue(held is Outcome.Failure && held.reason == ProtocolFailure.Cancelled)
            report.put("heldBackgroundRejected", true); output.writeText(report.toString(2))
            runtime.backupRemoteProbe = originalProbe
            val work = WorkManager.getInstance(context)
            val name = AndroidTaskScheduler.scopeTag(scope)+"-backup-MANUAL"
            val oldWorkerIds = withContext(Dispatchers.IO) { work.getWorkInfosForUniqueWork(name).get().map { it.id }.toSet() }
            val resumed = android.os.SystemClock.elapsedRealtime()
            assertTrue(withTimeout(60000) { runtime.controlBackup(scope, "resume") } is Outcome.Success)
            val row = withTimeout(30000) {
                while (true) {
                    val infos = withContext(Dispatchers.IO) { work.getWorkInfosForUniqueWork(name).get() }
                    infos.firstOrNull { it.id !in oldWorkerIds }?.let { return@withTimeout it }
                    delay(200)
                }
                error("unreachable")
            }
            val id = row.id
            val terminal = withTimeout(20*60*1000L) {
                while (true) {
                    val info = withContext(Dispatchers.IO) { work.getWorkInfoById(id).get() }
                    if (info != null && info.state.isFinished) return@withTimeout info.state
                    delay(1000)
                }
                error("unreachable")
            }
            report.put("resumePlanningMs", android.os.SystemClock.elapsedRealtime()-resumed).put("workerState", terminal.name)
            assertEquals(androidx.work.WorkInfo.State.SUCCEEDED, terminal)
            val after = rows()
            assertEquals(ids, after.map { it.ref.id }.toSet())
            assertEquals(expected, after.count { it.isPhotoBackupTask() && it.state == TaskState.SUCCEEDED })
            report.put("noNewTasks", true).put("completedBackups", expected).put("passed", true)
        } finally {
            runtime.backupRemoteProbe = originalProbe
            output.writeText(report.toString(2))
            instrumentation.runOnMainSync { activity.finish() }
        }
    }
}
