package com.hea.cli.mobile.ui

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.client.AndroidServerClient
import com.hea.cli.common.content.LocalContentRef
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** A test-only barrier after a real durable checkpoint makes narrow phases reproducible.
 * Production executor, HTTP, Room, OS scheduler and actual source media remain in use.
 */
@RunWith(AndroidJUnit4::class)
class BackupPhaseBoundaryIntegrationTest {
    @Test fun pauseResumeAndCancelAtExactPreparationAndAssociationBoundaries(): Unit = runBlocking {
        require(InstrumentationRegistry.getArguments().getString("acceptancePhaseBoundaries") == "1")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val runtime = (context.applicationContext as AndroidClientApplication).client
        val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val previousFactory = runtime.taskExecutor
        val report = JSONObject().put("passed", false).put("testCheckpointBarrier", true)
        val results = JSONArray(); report.put("cases", results)
        val output = File(context.getExternalFilesDir(null), "backup-phase-boundaries.json")
        try {
            val account = withTimeout(60000) { while(runtime.currentAccount() == null) delay(100); requireNotNull(runtime.currentAccount()) }
            val scope = account.session.account.scope
            // Previous control cases deliberately persist backup pause. Resume via
            // production controls before expecting these new backup tasks to run.
            account.tasks.changes().first().filter { it.request.idempotencyKey.startsWith("phase-") &&
                it.state !in setOf(TaskState.SUCCEEDED, TaskState.CANCELLED) }.forEach {
                assertTrue(account.taskCenter.cancel(it.ref) is Outcome.Success)
            }
            val work = androidx.work.WorkManager.getInstance(context)
            val workName = AndroidTaskScheduler.scopeTag(scope) + "-backup-MANUAL"
            val previousIds = work.getWorkInfosForUniqueWork(workName).get().map { it.id }.toSet()
            assertTrue(runtime.controlBackup(scope, "resume") is Outcome.Success)
            withTimeout(90000) {
                while (true) {
                    val started = work.getWorkInfosForUniqueWork(workName).get().filter { it.id !in previousIds }
                    if (started.isNotEmpty() && started.all { it.state.isFinished }) {
                        assertTrue(started.all { it.state == androidx.work.WorkInfo.State.SUCCEEDED })
                        break
                    }
                    delay(100)
                }
            }
            report.put("backupAdmissionResumed", true)
            val albumName = InstrumentationRegistry.getArguments().getString("acceptanceSourceAlbum") ?: "Planning-Test"
            val sourceAlbum = account.localMedia.listAlbums().single { it.name == albumName }
            val media = account.localMedia.listMedia(sourceAlbum.id, 1, 250).filter { it.sizeBytes != null }.minBy { it.sizeBytes!! }
            val destination = com.hea.cli.mobile.client.SpacePaths.personalRoot(scope.userId)+"/Documents/Phase-Recovery-"+System.currentTimeMillis()
            AndroidServerClient(runtime).mkdir(destination)
            report.put("destination", destination).put("sourceBytes",media.sizeBytes)
            for (boundary in listOf("reading", "extracting", "source-album", "associated")) {
                for (action in listOf("pause", "cancel")) {
                    val reached = CompletableDeferred<TaskCheckpoint>()
                    val armed = AtomicBoolean(true)
                    val key = "phase-$boundary-$action-${System.nanoTime()}"
                    runtime.taskExecutor = { resources ->
                        val actual = requireNotNull(resources.taskExecutor())
                        object : TaskExecutor {
                            override suspend fun execute(record: TaskRecord, checkpoint: suspend (TaskCheckpoint, TransferProgress) -> Unit): TaskExecutionResult =
                                actual.execute(record) { cp, progress ->
                                    checkpoint(cp, progress)
                                    val matches = when(boundary) {
                                        "reading" -> cp.phase == TaskPhase.READING
                                        "extracting" -> cp.phase == TaskPhase.EXTRACTING
                                        "source-album" -> cp.phase == TaskPhase.SYNCING && cp.transferId == null
                                        else -> cp.phase == TaskPhase.SYNCING && cp.transferId != null && cp.completedBytes == media.sizeBytes
                                    }
                                    if(record.request.idempotencyKey == key && matches && armed.compareAndSet(true, false)) {
                                        reached.complete(cp); awaitCancellation()
                                    }
                                }
                        }
                    }
                    val name = "$key.${media.name.substringAfterLast('.')}"
                    val task = (account.taskCenter.enqueue(TaskRequest(scope,
                        TaskPayload.Backup(BackupKind.PHOTO_BACKUP, key, LocalContentRef(requireNotNull(media.sourceRef)),
                            requireNotNull(media.sourceRevision), RemotePath(destination), name,
                            sourceTime = media.uploadTime, sourceFileTimes = media.sourceFileTimes), key,
                        limits = TransferLimits(allowMeteredNetwork = true)), true) as Outcome.Success).value
                    suspend fun read() = requireNotNull((account.tasks.get(task.ref) as Outcome.Success).value)
                    val boundaryCp = withTimeout(180000) { reached.await() }
                    val controlled = if(action == "pause") account.taskCenter.pause(task.ref) else account.taskCenter.cancel(task.ref)
                    assertTrue(controlled is Outcome.Success)
                    val expected = if(action == "pause") TaskState.PAUSED else TaskState.CANCELLED
                    withTimeout(30000) { while(read().state != expected) delay(50) }
                    val stable = read().checkpoint; delay(1500); assertEquals(stable, read().checkpoint)
                    val result = JSONObject().put("boundary", boundary).put("action", action).put("taskId",task.ref.id)
                        .put("checkpointStable",true).put("uploadId",boundaryCp.transferId).put("bytes",boundaryCp.completedBytes)
                    if(action == "pause") {
                        assertTrue(account.taskCenter.resume(task.ref) is Outcome.Success)
                        withTimeout(180000) { while(read().state !in setOf(TaskState.SUCCEEDED,TaskState.FAILED)) delay(100) }
                        assertEquals(TaskState.SUCCEEDED,read().state)
                        if(boundaryCp.transferId != null) assertEquals(boundaryCp.transferId,read().checkpoint?.transferId)
                        assertNotNull((account.backupCatalog.find(key,LocalContentRef(requireNotNull(media.sourceRef))) as Outcome.Success).value)
                        result.put("resumeSucceeded",true).put("finalUploadId",read().checkpoint?.transferId)
                    } else {
                        delay(1500); assertEquals(TaskState.CANCELLED,read().state)
                        result.put("noLateRevival",true)
                    }
                    result.put("passed",true); results.put(result); output.writeText(report.toString(2))
                }
            }
            report.put("passed",true)
        } finally {
            runtime.taskExecutor = previousFactory
            output.writeText(report.toString(2))
            instrumentation.runOnMainSync { activity.finish() }
        }
    }
}
