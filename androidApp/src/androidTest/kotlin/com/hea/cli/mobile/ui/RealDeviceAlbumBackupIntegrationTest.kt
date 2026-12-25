package com.hea.cli.mobile.ui

import android.content.Intent
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.fs.*
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.backup.*
import com.hea.cli.mobile.interaction.MediaAccessState
import com.hea.cli.mobile.media.*
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Opt-in, read-only phone inventory. Uses production backup; never imports or deletes media. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
@RunWith(AndroidJUnit4::class)
class RealDeviceAlbumBackupIntegrationTest {
    /** Inspect already completed real MediaStore backups without restarting the scan or changing policy. */
    @Test fun retainedRealMotionPhotosPreview(): Unit = runBlocking {
        val ins = InstrumentationRegistry.getInstrumentation()
        require(InstrumentationRegistry.getArguments().getString("acceptanceRealAlbums") == "retained")
        val context = ins.targetContext
        val runtime = (context.applicationContext as AndroidClientApplication).client
        val report = JSONObject().put("passed", false).put("importedMedia", 0).put("cases", JSONArray())
        val output = File(context.getExternalFilesDir(null), "retained-real-motion.json")
        fun save() { output.writeText(report.toString(2)) }
        val activity = ins.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val model = withContext(Dispatchers.Main) { ViewModelProvider(activity)[AppModel::class.java] }
        try {
            withTimeout(90_000) {
                while (!withContext(Dispatchers.Main) { model.state.value.account != null && !model.restoringAccount && !model.state.value.busy }) delay(100)
            }
            val account = requireNotNull(runtime.currentAccount())
            val before = account.tasks.changes().first()
            val motions = before.filter { task ->
                val source = (task.request.payload as? TaskPayload.Backup)?.source?.id
                task.state == TaskState.SUCCEEDED && source?.startsWith("content://media/") == true &&
                    task.checkpoint?.sourceMetadata?.let {
                        JSONObject(it.toString()).optJSONObject("fileMetadata")?.optJSONObject("media")?.optJSONObject("motionPhoto") != null
                    } == true
            }
            report.put("recognizedSuccessfulRealMotions", motions.size)
                .put("initialStates", JSONObject(before.groupingBy { it.state.name }.eachCount())); save()
            assertTrue("Previously uploaded real phone Motion Photos required", motions.isNotEmpty())
            for (task in motions.sortedByDescending { it.checkpoint?.remotePath }.take(MOTION_SAMPLE_LIMIT)) {
                val cp = requireNotNull(task.checkpoint)
                val metadata = JSONObject(requireNotNull(cp.sourceMetadata).toString()).getJSONObject("fileMetadata")
                assertEquals("client", metadata.getString("parseSource"))
                val motion = metadata.getJSONObject("media").getJSONObject("motionPhoto")
                assertTrue(motion.getLong("videoOffset") > 0 && motion.getLong("videoLength") > 0)
                val node = (account.fileSystem().stat(AccessPath(requireNotNull(cp.remotePath)), ReadPolicy.ONLINE_ONLY) as FsResult.Success).value.value
                assertTrue("Server must retain client motion flag", node.motionPhoto)
                val row = JSONObject().put("taskId", task.ref.id).put("itemId", node.id)
                    .put("checkpointMotion", motion).put("checkpointParseSource", "client").put("sourceIsPhoneMediaStore", true)
                report.getJSONArray("cases").put(row); save()
                ins.runOnMainSync { model.preview(node, PreviewOrigin.SEARCH) }
                withTimeout(30_000) { while (model.state.value.player == null) { check(model.state.value.error == null); delay(100) } }
                val player = requireNotNull(model.state.value.player)
                var frames = 0
                withTimeout(30_000) {
                    while (frames < 2) {
                        check(player.state.value.phase != PlaybackPhase.FAILED) { "motion_playback:${player.state.value.failureCode}" }
                        ins.runOnMainSync {
                            val counters = player.nativePlayer().videoDecoderCounters
                            counters?.ensureUpdated(); frames = counters?.renderedOutputBufferCount ?: 0
                        }
                        delay(100)
                    }
                }
                row.put("renderedFrames", frames).put("status", "PASS"); save()
                ins.runOnMainSync { model.closePreview() }
                delay(300)
            }
            val after = account.tasks.changes().first().associateBy { it.ref.id }
            before.filter { it.state == TaskState.SUCCEEDED }.forEach {
                val retained = requireNotNull(after[it.ref.id])
                assertEquals(TaskState.SUCCEEDED, retained.state); assertEquals(it.attempts, retained.attempts)
                assertEquals(it.checkpoint?.completedBytes, retained.checkpoint?.completedBytes)
            }
            report.put("historicalSucceededPreserved", true).put("passed", true)
        } catch (error: Throwable) { report.put("failureType", error.javaClass.simpleName); throw error }
        finally { save(); ins.runOnMainSync { model.closePreview(); activity.finish() } }
    }
    /** Monitor retained data; optional explicit resume uses the production control, never resets data. */
    @Test fun monitorRetainedBackupToCompletion(): Unit = runBlocking {
        val ins = InstrumentationRegistry.getInstrumentation()
        require(InstrumentationRegistry.getArguments().getString("acceptanceRealAlbums") == "monitor")
        val context = ins.targetContext
        val runtime = (context.applicationContext as AndroidClientApplication).client
        val report = JSONObject().put("passed", false).put("stage", "restore").put("pid", android.os.Process.myPid())
        val output = File(context.getExternalFilesDir(null), "retained-backup-monitor.json")
        val samples = File(context.getExternalFilesDir(null), "retained-backup-samples-${System.currentTimeMillis()}.jsonl")
        val started = android.os.SystemClock.elapsedRealtime()
        fun save() { report.put("elapsedMs", android.os.SystemClock.elapsedRealtime()-started).put("atUtcMs", System.currentTimeMillis()); output.writeText(report.toString(2)) }
        val activity = ins.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val model = withContext(Dispatchers.Main) { ViewModelProvider(activity)[AppModel::class.java] }
        save()
        try {
            withTimeout(90_000) { while (!withContext(Dispatchers.Main) {
                model.state.value.account != null && !model.restoringAccount && !model.state.value.busy && model.state.value.tasks.isNotEmpty()
            }) delay(100) }
            val account = requireNotNull(runtime.currentAccount())
            val scope = account.session.account.scope
            assertEquals(MediaAccessState.FULL, account.localMedia.accessState())
            val albums = account.localMedia.listAlbums()
            val policy = (account.backupPolicies.list() as Outcome.Success).value.single { it.id == "phone-photos" }
            val selected = policy.sources.filterIsInstance<BackupSource.MediaAlbum>().map { it.albumId }.toSet()
            assertTrue("All current nonempty phone albums must be selected", albums.filter { it.imageCount+it.videoCount>0 }.all { it.id in selected })
            val expected = mutableSetOf<Pair<String,String>>()
            var sourceBytes = 0L
            report.put("stage", "inventory"); save()
            for (album in albums) {
                var page = 1; var count = 0
                while (true) {
                    val media = account.localMedia.listMedia(album.id, page++, INVENTORY_PAGE)
                    media.forEach { expected.add(requireNotNull(it.sourceRef) to requireNotNull(it.sourceRevision)); sourceBytes += it.sizeBytes ?: 0L }
                    count += media.size
                    if (media.size < INVENTORY_PAGE) break
                }
                assertEquals(album.imageCount+album.videoCount, count)
            }
            val baseline = account.tasks.changes().first().filter { it.state == TaskState.SUCCEEDED }
                .associate { it.ref.id to (it.attempts to it.checkpoint?.completedBytes) }
            if (InstrumentationRegistry.getArguments().getString("acceptanceResumeScan") == "1") {
                assertTrue(runtime.controlBackup(scope,"resume") is Outcome.Success)
                report.put("explicitResumeRequested",true)
            }
            report.put("expectedUniqueMedia", expected.size).put("sourceBytes", sourceBytes).put("albums", albums.size).put("stage", "monitoring"); save()
            withTimeout(MONITOR_TIMEOUT_MS) {
                while (true) {
                    val rows = model.state.value.tasks.filter { it.isPhotoBackupTask() }
                    val media = rows.filter { it.request.payload is TaskPayload.Backup }
                    val complete = media.filter { it.state == TaskState.SUCCEEDED }.map {
                        val payload = it.request.payload as TaskPayload.Backup; payload.source.id to payload.sourceRevision
                    }.toSet()
                    val missing = expected - complete
                    val scanning = scope in runtime.backupPlanning.value.values
                    val unfinished = rows.count { it.state != TaskState.SUCCEEDED }
                    val failures = rows.filter { it.state in setOf(TaskState.FAILED, TaskState.ORPHANED, TaskState.RECONCILIATION_REQUIRED) }
                    report.put("states", JSONObject(rows.groupingBy { it.state.name }.eachCount()))
                        .put("confirmedBytes", rows.sumOf { it.checkpoint?.completedBytes ?: 0L })
                        .put("scanRunning", scanning).put("remainingExpectedMedia", missing.size)
                        .put("failureCodes", JSONObject(failures.groupingBy { it.failureCode ?: "unknown" }.eachCount()))
                    save(); samples.appendText(report.toString()+"\n")
                    assertTrue("Terminal backup failures require diagnosis", failures.isEmpty())
                    if (!scanning && unfinished == 0) {
                        assertTrue("Queue ended with missing current MediaStore source versions: ${missing.size}", missing.isEmpty())
                        break
                    }
                    delay(MONITOR_SAMPLE_MS)
                }
            }
            val final = account.tasks.changes().first()
            val byId = final.associateBy { it.ref.id }
            baseline.forEach { (id, old) ->
                val current = requireNotNull(byId[id]); assertEquals(TaskState.SUCCEEDED,current.state)
                assertEquals(old.first,current.attempts); assertEquals(old.second,current.checkpoint?.completedBytes)
            }
            val mappings = mutableSetOf<Pair<String,String>>()
            val remoteIds = mutableSetOf<String>()
            var page = 1
            while (true) {
                val values = (account.backupCatalog.list(policy.id, PageRequest(page++, INVENTORY_PAGE)) as Outcome.Success).value.items
                values.forEach { mappings.add(it.source.id to it.sourceRevision); remoteIds.add(requireNotNull(it.remoteFileId)) }
                if (values.size < INVENTORY_PAGE) break
            }
            assertTrue("Completed real media must have persisted mappings", mappings.containsAll(expected))
            report.put("mappedCurrentMedia", expected.count { it in mappings }).put("remoteItemIds", JSONArray(remoteIds.toList()))
                .put("historicalSucceededPreserved", true).put("passed", true).put("stage", "complete")
        } catch (error: Throwable) { report.put("failureType",error.javaClass.simpleName); throw error }
        finally { save() }
    }
    companion object {
        private const val MOTION_SAMPLE_LIMIT = 5
        private const val INVENTORY_PAGE = 200
        private const val MONITOR_SAMPLE_MS = 10_000L
        private const val MONITOR_TIMEOUT_MS = 2 * 60 * 60_000L
    }

    @Test fun allExistingAlbumsAndMotionPreview(): Unit = runBlocking {
        val ins = InstrumentationRegistry.getInstrumentation()
        require(InstrumentationRegistry.getArguments().getString("acceptanceRealAlbums") == "all")
        val context = ins.targetContext
        val runtime = (context.applicationContext as AndroidClientApplication).client
        val report = JSONObject().put("passed", false).put("importedMedia", 0)
        val output = File(context.getExternalFilesDir(null), "real-device-backup.json")
        val start = android.os.SystemClock.elapsedRealtime()
        fun save() { report.put("elapsedMs", android.os.SystemClock.elapsedRealtime() - start); output.writeText(report.toString(2)) }
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        var activity: MainActivity? = null
        withTimeout(60000) {
            while (activity == null || runtime.currentAccount() == null) {
                ins.runOnMainSync { activity = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).filterIsInstance<MainActivity>().firstOrNull() }
                delay(100)
            }
        }
        val owner = requireNotNull(activity)
        lateinit var model: AppModel
        ins.runOnMainSync { model = ViewModelProvider(owner)[AppModel::class.java] }
        val observation = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val account = requireNotNull(runtime.currentAccount())
            val baseline = account.tasks.changes().first().filter { it.isPhotoBackupTask() }
            val previouslyCompleted = baseline.filter { it.state == TaskState.SUCCEEDED && it.request.payload is TaskPayload.Backup }
            report.put("initialTasks", baseline.size).put("initialSucceededMedia", previouslyCompleted.size)
            assertEquals("All albums require full photo/video access", MediaAccessState.FULL, account.localMedia.accessState())
            val albums = account.localMedia.listAlbums()
            assertTrue("Real phone must contain media", albums.isNotEmpty())
            val inventory = JSONArray()
            var total = 0L
            var bytes = 0L
            for (album in albums) {
                var page = 1
                var count = 0
                while (true) {
                    val media = account.localMedia.listMedia(album.id, page++, 200)
                    count += media.size
                    bytes += media.sumOf { it.sizeBytes ?: 0 }
                    if (media.size < 200) break
                }
                assertEquals("Inventory count must agree with album", album.imageCount + album.videoCount, count)
                inventory.put(JSONObject().put("id", album.id).put("images", album.imageCount).put("videos", album.videoCount).put("count", count))
                total += count
            }
            report.put("albums", inventory).put("mediaCount", total).put("sourceBytes", bytes).put("stage", "backup"); save()
            val initialized = (runtime.initializeBackupRoot() as Outcome.Success).value
            val root = initialized.root ?: (runtime.confirmBackupRoot(initialized.suggestedRoot) as Outcome.Success).value
            val scope = account.session.account.scope
            assertTrue(runtime.saveBackupPolicy(PhotoBackupSettings(albums.map { it.id }.toSet(), wifiOnly = false)
                .policy(scope, account.backupRootPath(root))) is Outcome.Success)
            val snapshots = account.tasks.changes().stateIn(observation, SharingStarted.Eagerly, emptyList())
            val scan = async { runtime.runBackup(scope, BackupTrigger.MANUAL) }
            withTimeout(2 * 60 * 60 * 1000L) {
                while (true) {
                    val rows = snapshots.value.filter { it.isPhotoBackupTask() }
                    report.put("states", JSONObject(rows.groupingBy { it.state.name }.eachCount()))
                        .put("completedBytes", rows.sumOf { it.progress?.completedBytes ?: 0L })
                        .put("peakRunning", maxOf(report.optInt("peakRunning"), rows.count { it.state == TaskState.RUNNING }))
                        .put("scanFinished", scan.isCompleted)
                    save()
                    val mediaCount = rows.count { it.request.payload is TaskPayload.Backup }.toLong()
                    if (scan.isCompleted && mediaCount >= total && rows.all { it.state in setOf(TaskState.SUCCEEDED, TaskState.FAILED, TaskState.CANCELLED) }) break
                    if (scan.isCompleted) {
                        val result = scan.await()
                        if (result is Outcome.Failure) report.put("scanFailure", result.reason.javaClass.simpleName)
                        check(result is Outcome.Success) { "backup_scan_failed:${(result as? Outcome.Failure)?.reason?.javaClass?.simpleName}" }
                        // A resumed scan skips completed mappings whose task rows still exist.
                        // They must not be counted twice toward completion.
                    }
                    delay(2000)
                }
            }
            val scanResult = scan.await()
            assertTrue(scanResult is Outcome.Success)
            scanResult as Outcome.Success
            report.put("queued", scanResult.value.queued).put("skipped", scanResult.value.skipped)
            val rows = snapshots.value.filter { it.isPhotoBackupTask() }
            val failures = rows.filter { it.state != TaskState.SUCCEEDED }
            report.put("failures", JSONArray(failures.map { JSONObject().put("taskId", it.ref.id).put("state", it.state.name).put("code", it.failureCode) }))
            val motions = rows.filter {
                it.state == TaskState.SUCCEEDED && it.checkpoint?.sourceMetadata?.let { metadata ->
                    JSONObject(metadata.toString()).optJSONObject("fileMetadata")?.optJSONObject("media")?.optJSONObject("motionPhoto") != null
                } == true
            }
            val motionRows = JSONArray(); report.put("motionPhotos", motionRows).put("motionCount", motions.size).put("stage", "preview"); save()
            for (task in motions.sortedByDescending { it.checkpoint?.remotePath }.take(5)) {
                val cp = requireNotNull(task.checkpoint)
                val row = JSONObject().put("taskId", task.ref.id).put("remotePath", cp.remotePath)
                    .put("metadata", JSONObject(requireNotNull(cp.sourceMetadata).toString()).getJSONObject("fileMetadata").getJSONObject("media").getJSONObject("motionPhoto"))
                motionRows.put(row); save()
                val node = (account.fileSystem().stat(AccessPath(requireNotNull(cp.remotePath)), ReadPolicy.ONLINE_ONLY) as FsResult.Success).value.value
                assertTrue("Server must retain client motion flag", node.motionPhoto)
                ins.runOnMainSync { model.preview(node, PreviewOrigin.SEARCH) }
                withTimeout(30000) { while (model.state.value.player == null) delay(100) }
                val player = requireNotNull(model.state.value.player)
                var frames = 0
                withTimeout(30000) {
                    while (frames < 2) {
                        check(player.state.value.phase != PlaybackPhase.FAILED) { "motion_playback:${player.state.value.failureCode}" }
                        ins.runOnMainSync { val counters = player.nativePlayer().videoDecoderCounters
                            counters?.ensureUpdated(); frames = counters?.renderedOutputBufferCount ?: 0 }
                        delay(100)
                    }
                }
                row.put("renderedFrames", frames); save()
                ins.runOnMainSync { model.closePreview() }
                delay(300)
            }
            assertTrue("User captured Motion Photos must be recognized", motions.isNotEmpty())
            assertTrue("All existing media must finish: failures=${failures.size}", failures.isEmpty())
            val mediaRows = rows.filter { it.request.payload is TaskPayload.Backup }
            assertEquals(total, mediaRows.size.toLong())
            assertEquals("No duplicate source version after recovery", mediaRows.size,
                mediaRows.map { val payload = it.request.payload as TaskPayload.Backup
                    Triple(payload.policyId, payload.source, payload.sourceRevision) }.toSet().size)
            for (previous in previouslyCompleted) {
                val current = requireNotNull(mediaRows.find { it.ref == previous.ref })
                assertEquals(TaskState.SUCCEEDED, current.state)
                assertEquals("Completed media must not execute again", previous.attempts, current.attempts)
                assertEquals(previous.checkpoint?.remotePath, current.checkpoint?.remotePath)
            }
            report.put("preservedSuccessfulMedia", previouslyCompleted.size).put("uniqueMediaTasks", mediaRows.size)
            report.put("passed", true).put("stage", "complete")
        } catch (error: Throwable) {
            report.put("failureType", error.javaClass.simpleName)
            throw error
        } finally { save(); observation.cancel() }
    }
}
