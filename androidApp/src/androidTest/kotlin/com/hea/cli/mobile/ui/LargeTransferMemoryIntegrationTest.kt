package com.hea.cli.mobile.ui

import android.net.Uri
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import com.hea.cli.protocol.filecenter.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.SharingStarted
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Explicit real-task load. Fixture and SHA reads are bounded; memory is observed externally. */
@RunWith(AndroidJUnit4::class)
class LargeTransferMemoryIntegrationTest {
    @Test fun boundedSourceUploadAndDownload(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val mib = requireNotNull(args.getString("acceptanceMiB")).toInt()
        val jobs = requireNotNull(args.getString("acceptanceConcurrency")).toInt()
        require(mib in setOf(64, 512, 2048) && jobs in setOf(1, 4, 16))
        require(mib.toLong()*jobs <= 4096) { "Fixture disk budget is 4 GiB per batch" }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val runtime = (context.applicationContext as AndroidClientApplication).client
        val report = JSONObject().put("mib", mib).put("requestedConcurrency", jobs).put("passed", false)
            .put("concurrencyObservation", "singleRoomSnapshot")
        val output = File(context.getExternalFilesDir(null), "large-transfer-$mib-$jobs.json")
        val timeline = JSONArray()
        report.put("timeline", timeline)
        fun save(stage: String) {
            val now=System.currentTimeMillis()
            timeline.put(JSONObject().put("stage",stage).put("atUtcMs",now))
            report.put("stage", stage).put("atUtcMs", now); output.writeText(report.toString(2))
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            val account = withTimeout(60000) { while(runtime.currentAccount()==null) delay(100); requireNotNull(runtime.currentAccount()) }
            val scope = account.session.account.scope
            assertTrue(runtime.controlBackup(scope, "pause") is Outcome.Success)
            val file = File(account.content.locations.uploadWork.value, "memory-fixture-$mib.bin")
            var stagedFile: File? = null
            val resumedRun = args.getString("acceptanceResumeRun")
            require(resumedRun == null || resumedRun.matches(Regex("memory-[0-9]+")))
            require(resumedRun == null || args.getString("acceptanceStage") != "1")
            val run = resumedRun ?: "memory-${System.currentTimeMillis()}"
            report.put("resumedRun", resumedRun ?: JSONObject.NULL)
            val remote = com.hea.cli.mobile.client.SpacePaths.personalRoot(scope.userId)+"/Memory-Transfers/$run"
            suspend fun awaitBatch(tasks: List<TaskRecord>, label: String) {
                val start = android.os.SystemClock.elapsedRealtime(); var peak = 0
                val states = JSONArray()
                val ids = tasks.map { it.ref.id }.toSet()
                val observationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val snapshots = account.tasks.changes().stateIn(observationScope, SharingStarted.Eagerly, emptyList())
                try {
                withTimeout(30*60*1000L) {
                    while (true) {
                        val rows = snapshots.value.filter { it.ref.id in ids }
                        if (rows.size != tasks.size) { delay(100); continue }
                        assertEquals(tasks.size, rows.size)
                        peak = maxOf(peak, rows.count { it.state == TaskState.RUNNING })
                        assertFalse("$label failed", rows.any { it.state == TaskState.FAILED })
                        states.put(JSONObject().put("atUtcMs",System.currentTimeMillis()).put("running",rows.count { it.state == TaskState.RUNNING })
                            .put("completedBytes",rows.sumOf { it.progress?.completedBytes ?: 0L }).put("succeeded",rows.count { it.state == TaskState.SUCCEEDED }))
                        report.put(label, JSONObject().put("elapsedMs",android.os.SystemClock.elapsedRealtime()-start)
                            .put("bytes",mib.toLong()*1048576*jobs).put("peakRunning",peak).put("samples",states)
                            .put("attempts",rows.sumOf { it.attempts }).put("taskIds", JSONArray(tasks.map { it.ref.id }))
                            .put("failureCodes",JSONArray(rows.mapNotNull { it.failureCode }.distinct())))
                        if(states.length()%5==0) output.writeText(report.toString(2))
                        if(rows.all { it.state == TaskState.SUCCEEDED }) break
                        delay(1000)
                    }
                }
                } finally { observationScope.cancel() }
                output.writeText(report.toString(2))
            }
            try {
                save("fixture")
                val digest = MessageDigest.getInstance("SHA-256")
                withContext(Dispatchers.IO) {
                    if (resumedRun == null) {
                        val block = ByteArray(65536) { ((it*31+17) % 251).toByte() }
                        file.outputStream().use { out -> repeat(mib*16) { out.write(block); digest.update(block) } }
                    } else {
                        assertEquals(mib.toLong()*1048576, file.length())
                        file.inputStream().use { input ->
                            val block = ByteArray(65536)
                            while (true) { val count = input.read(block); if (count < 0) break; digest.update(block, 0, count) }
                        }
                    }
                }
                val expected = digest.digest().joinToString("") { "%02x".format(it) }
                report.put("sha256",expected)
                val source = if (args.getString("acceptanceStage") == "1") {
                    save("staging")
                    val staged = account.content.stage(account.content.reference(file))
                    stagedFile = requireNotNull(account.content.privateFile(staged))
                    assertEquals(file.length(), stagedFile!!.length())
                    file.delete()
                    report.put("stagingVerifiedSize", stagedFile!!.length())
                    staged
                } else account.content.reference(file)
                save("baseline"); delay(10000)
                val limits = TransferLimits(maxConcurrentJobs=jobs, maxBytesPerJob=mib.toLong()*1048576, allowMeteredNetwork=true)
                save("upload")
                val uploads = if (resumedRun != null) {
                    val old = withTimeout(15000) { account.tasks.changes().first() }
                        .filter { it.request.idempotencyKey.startsWith("$run-upload-") }
                    assertEquals(jobs, old.size)
                    val completed = old.filter { it.state == TaskState.SUCCEEDED }.associate { it.ref to it.revision }
                    val pending = old.filter { it.state != TaskState.SUCCEEDED }
                    require(pending.isNotEmpty())
                    old.forEach { row ->
                        val payload = row.request.payload as TaskPayload.Upload
                        require(payload.source == source && payload.destination.value == remote)
                        require(row.state in setOf(TaskState.SUCCEEDED, TaskState.RETRY_SCHEDULED, TaskState.PAUSED, TaskState.FAILED))
                    }
                    report.put("previouslyCompleted", completed.size).put("explicitlyResumed", pending.size)
                        .put("resumeOffsets", JSONArray(pending.map { requireNotNull(it.checkpoint).completedBytes }))
                    pending.forEach { assertTrue(account.taskCenter.resume(it.ref) is Outcome.Success) }
                    awaitBatch(old,"upload")
                    completed.forEach { (ref, revision) -> assertEquals(revision, (account.tasks.get(ref) as Outcome.Success).value?.revision) }
                    report.put("completedTasksUnchanged", true)
                    old
                } else (0 until jobs).map { index ->
                    (account.taskCenter.enqueue(TaskRequest(scope, TaskPayload.Upload(source, RemotePath(remote), "part-$index.bin"),
                        "$run-upload-$index", limits=limits), true) as Outcome.Success).value
                }
                if (resumedRun == null) awaitBatch(uploads,"upload")
                save("between"); delay(10000)
                save("download")
                val downloads = (0 until jobs).map { index ->
                    (account.taskCenter.enqueue(TaskRequest(scope, TaskPayload.Download(DownloadRequest(DownloadSource.File(RemotePath("$remote/part-$index.bin"))),null,null),
                        "$run-download-$index", limits=limits), true) as Outcome.Success).value
                }
                awaitBatch(downloads,"download")
                save("verify")
                val sampleSeed = System.currentTimeMillis()
                val sampleIds = downloads.shuffled(kotlin.random.Random(sampleSeed)).take(3).map { it.ref.id }.toSet()
                report.put("hashSampleSeed", sampleSeed).put("hashSampleTaskIds", JSONArray(sampleIds.toList()))
                for (task in downloads) {
                    val row = requireNotNull((account.tasks.get(task.ref) as Outcome.Success).value)
                    val cp = requireNotNull(row.checkpoint)
                    assertEquals(mib.toLong()*1048576,cp.completedBytes)
                    val content = (account.downloads.commit(requireNotNull(cp.transferId),cp.completedBytes) as Outcome.Success).value
                    if (task.ref.id in sampleIds) {
                    val hash = MessageDigest.getInstance("SHA-256")
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(Uri.parse(content.id))!!.use { input ->
                            val buffer=ByteArray(65536)
                            while(true) { val n=input.read(buffer);if(n<0)break;hash.update(buffer,0,n) }
                        }
                    }
                    assertEquals(expected,hash.digest().joinToString("") { "%02x".format(it) })
                    }
                    // Only this test's outputs; all sizes and a recorded random hash sample checked.
                    context.contentResolver.delete(Uri.parse(content.id),null,null)
                }
                report.put("hashesVerified",sampleIds.size).put("remoteRoot",remote)
                save("recovery"); delay(15000)
                report.put("passed",true); save("completed")
            } finally {
                if (report.optBoolean("passed")) { file.delete(); stagedFile?.delete() }
                output.writeText(report.toString(2))
            }
        }
    }
}
