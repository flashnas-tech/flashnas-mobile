package com.hea.cli.mobile.ui

import android.content.Intent
import android.app.job.JobScheduler
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.client.AndroidServerClient
import com.hea.cli.common.content.LocalContentRef
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.Assert.*
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Real product runtime, Room, JobScheduler and WM; transfer IO uses barriers to test ownership. */
@RunWith(AndroidJUnit4::class)
class DatabaseQueueWindowIntegrationTest {
    @Test fun realUploadAndDownloadResumeOnlyUnfinishedCommit(): Unit = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        require(InstrumentationRegistry.getArguments().getString("acceptanceEmulator") == "1")
        val context = instrumentation.targetContext
        val runtime = (context.applicationContext as AndroidClientApplication).client
        val activity = instrumentation.startActivitySync(Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val previous = runtime.taskExecutor
        val refs = mutableListOf<TaskRef>()
        val report = JSONObject().put("passed", false).put("realHttp",true)
        try {
            val credentials = instrumentation.uiAutomation.executeShellCommand("cat /data/local/tmp/acceptance-login.json").use {
                JSONObject(FileInputStream(it.fileDescriptor).bufferedReader().readText())
            }
            AndroidServerClient(runtime).login("http://10.0.2.2:39090",credentials.getString("userA"),credentials.getString("passwordA"))
            val account = requireNotNull(runtime.currentAccount())
            val scope = account.session.account.scope
            val key = "queue-phase-${System.currentTimeMillis()}"
            val source = File(account.content.locations.root.value, "work/$key.bin")
            source.parentFile?.mkdirs()
            source.outputStream().use { output -> val block=ByteArray(64*1024) { (it%251).toByte() };repeat(144) { output.write(block) } }
            val uploadFailures = AtomicInteger();val downloadFailures = AtomicInteger()
            val chunkFailures = AtomicInteger();val chunkRecoveries = AtomicInteger()
            val uploadRecoveries = AtomicInteger();val downloadRecoveries = AtomicInteger()
            runtime.taskExecutor = { resources ->
                val actual = requireNotNull(resources.taskExecutor())
                object:TaskExecutor {
                    override suspend fun execute(record:TaskRecord, checkpoint:suspend(TaskCheckpoint,TransferProgress)->Unit):TaskExecutionResult {
                        if (!record.request.idempotencyKey.startsWith(key)) return actual.execute(record,checkpoint)
                        val persisted = record.checkpoint
                        if (persisted?.transferId != null && persisted.publication == null && record.request.payload is TaskPayload.Upload) {
                            chunkRecoveries.incrementAndGet();assertEquals(TASK_UPLOAD_CHUNK_BYTES,persisted.completedBytes)
                        }
                        if (record.checkpoint?.publication != null) { uploadRecoveries.incrementAndGet();assertFalse(source.exists()) }
                        if (record.request.payload is TaskPayload.Download && record.checkpoint?.phase == TaskPhase.SYNCING) downloadRecoveries.incrementAndGet()
                        return actual.execute(record) { cp, progress ->
                            checkpoint(cp,progress)
                            if (record.request.payload is TaskPayload.Upload && cp.publication == null && cp.transferId != null && cp.completedBytes == TASK_UPLOAD_CHUNK_BYTES && chunkFailures.compareAndSet(0,1))
                                throw java.io.IOException("fixture_after_confirmed_chunk")
                            if (record.request.payload is TaskPayload.Upload && cp.publication != null && uploadFailures.compareAndSet(0,1)) {
                                assertTrue(source.delete()) // Own generated fixture only; proves recovery does not need source.
                                throw java.io.IOException("fixture_after_upload_receipt")
                            }
                            if (record.request.payload is TaskPayload.Download && cp.phase == TaskPhase.SYNCING && downloadFailures.compareAndSet(0,1))
                                throw java.io.IOException("fixture_before_local_publish")
                        }
                    }
                }
            }
            suspend fun awaitSuccess(ref:TaskRef):TaskRecord = withTimeout(60000) {
                while (true) {
                    val row=requireNotNull((account.tasks.get(ref) as Outcome.Success).value)
                    check(row.state != TaskState.FAILED) { "Task failed: ${row.failureCode}" }
                    if(row.state == TaskState.SUCCEEDED) return@withTimeout row
                    delay(50)
                }
                @Suppress("UNREACHABLE_CODE") error("unreachable")
            }
            val started=android.os.SystemClock.elapsedRealtime()
            val upload=(account.taskCenter.enqueue(TaskRequest(scope,TaskPayload.Upload(account.content.reference(source),
                RemotePath("/spaces/sp_${scope.userId}/files/$key"),"source.bin"),"$key-upload"),true) as Outcome.Success).value
            refs+=upload.ref
            val uploaded=awaitSuccess(upload.ref)
            val receipt=requireNotNull(uploaded.checkpoint?.publication)
            val download=(account.taskCenter.enqueue(TaskRequest(scope,TaskPayload.Download(
                com.hea.cli.protocol.filecenter.DownloadRequest(com.hea.cli.protocol.filecenter.DownloadSource.File(RemotePath(receipt.path))),
                receipt.itemId,null),"$key-download"),true) as Outcome.Success).value
            refs+=download.ref
            val downloaded=awaitSuccess(download.ref)
            assertEquals(1,uploadFailures.get());assertEquals(1,downloadFailures.get())
            assertEquals(1,uploadRecoveries.get());assertEquals(1,downloadRecoveries.get())
            assertEquals(9L*1024*1024,downloaded.checkpoint?.completedBytes)
            assertEquals(1,chunkFailures.get());assertEquals(1,chunkRecoveries.get())
            val local=(account.downloads.resume(requireNotNull(downloaded.checkpoint?.transferId)) as Outcome.Success).value
            assertTrue(local.committed);assertEquals(9L*1024*1024,local.completedBytes)
            assertEquals(TaskPhase.SYNCING,downloaded.checkpoint?.phase)
            report.put("passed",true).put("uploadRecoveries",uploadRecoveries.get()).put("downloadRecoveries",downloadRecoveries.get())
                .put("chunkRecoveries",chunkRecoveries.get()).put("resumedOffset",TASK_UPLOAD_CHUNK_BYTES).put("bytesEach",9*1024*1024).put("elapsedMs",android.os.SystemClock.elapsedRealtime()-started)
        } finally {
            refs.forEach { runtime.currentAccount()?.taskCenter?.cancel(it) }
            runtime.taskExecutor=previous
            File(context.getExternalFilesDir(null),"queue-phase-recovery-result.json").writeText(report.toString(2))
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    @Test fun realLocalUploadsUseCurrentRouterAndPublishFiles(): Unit = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        require(InstrumentationRegistry.getArguments().getString("acceptanceEmulator") == "1")
        val context = instrumentation.targetContext
        val runtime = (context.applicationContext as AndroidClientApplication).client
        val activity = instrumentation.startActivitySync(Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val report = JSONObject().put("passed",false).put("syntheticTransferIo",false)
        val refs = mutableListOf<TaskRef>()
        try {
            val credentials = instrumentation.uiAutomation.executeShellCommand("cat /data/local/tmp/acceptance-login.json").use {
                JSONObject(FileInputStream(it.fileDescriptor).bufferedReader().readText())
            }
            AndroidServerClient(runtime).login("http://10.0.2.2:39090",credentials.getString("userA"),credentials.getString("passwordA"))
            val account = requireNotNull(runtime.currentAccount())
            val key = "queue-real-${System.currentTimeMillis()}"
            val source = File(account.content.locations.root.value,"work/$key.bin")
            source.parentFile.mkdirs()
            // Bounded fixture, local emulator only; neither real phone media nor hotspot is used.
            source.outputStream().use { output -> val block = ByteArray(64 * 1024) { (it % 251).toByte() }; repeat(16) { output.write(block) } }
            val destination = RemotePath("/spaces/sp_${account.session.account.scope.userId}/files/$key")
            val start = android.os.SystemClock.elapsedRealtime()
            repeat(16) { index ->
                val row = (account.taskCenter.enqueue(TaskRequest(account.session.account.scope,
                    TaskPayload.Upload(account.content.reference(source),destination,"sample-$index.bin"),"$key-$index",
                    limits=TransferLimits(maxConcurrentJobs=4,allowMeteredNetwork=true)),userInitiated=index==0) as Outcome.Success).value
                refs += row.ref
            }
            withTimeout(120000) {
                while (true) {
                    val rows = refs.map { requireNotNull((account.tasks.get(it) as Outcome.Success).value) }
                    check(rows.none { it.state == TaskState.FAILED }) { "Upload failure: " + rows.firstOrNull { it.state==TaskState.FAILED }?.failureCode }
                    if(rows.all { it.state == TaskState.SUCCEEDED }) break
                    delay(100)
                }
            }
            val done = refs.map { requireNotNull((account.tasks.get(it) as Outcome.Success).value) }
            assertEquals(16L*1024*1024,done.sumOf { it.checkpoint?.completedBytes ?: 0 })
            // Sample final published paths through the real server filesystem API.
            for (row in done.filterIndexed { index,_ -> index in setOf(0,7,15) }) {
                val node = account.fileSystem().stat(com.hea.cli.fs.AccessPath(requireNotNull(row.checkpoint?.remotePath)),com.hea.cli.fs.ReadPolicy.ONLINE_ONLY)
                assertTrue("Published file must be queryable",node is com.hea.cli.fs.FsResult.Success)
            }
            report.put("passed",true).put("files",done.size).put("confirmedBytes",done.sumOf { it.checkpoint?.completedBytes ?: 0 })
                .put("elapsedMs",android.os.SystemClock.elapsedRealtime()-start).put("destination",destination.value)
        } finally {
            refs.forEach { runtime.currentAccount()?.taskCenter?.cancel(it) }
            File(context.getExternalFilesDir(null),"queue-real-upload-result.json").writeText(report.toString(2))
            instrumentation.runOnMainSync { activity.finish() }
        }
    }
    @Test fun queueWakePauseResumeAndRefillUseBoundedOsWindows(): Unit = runBlocking {
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        val args=InstrumentationRegistry.getArguments()
        require(args.getString("acceptanceEmulator")=="1")
        val context=instrumentation.targetContext
        val runtime=(context.applicationContext as AndroidClientApplication).client
        val activity=instrumentation.startActivitySync(Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val report=JSONObject().put("passed",false).put("syntheticTransferIo",true)
        val refs=mutableListOf<TaskRef>()
        val previous=runtime.taskExecutor
        val prefix="queue-window-${System.nanoTime()}-"
        try {
            if (!runtime.businessNetworkAllowed()) error("Accept network consent in emulator before test")
            val credentials=instrumentation.uiAutomation.executeShellCommand("cat /data/local/tmp/acceptance-login.json").use {
                JSONObject(FileInputStream(it.fileDescriptor).bufferedReader().readText())
            }
            val login=AndroidServerClient(runtime).login("http://10.0.2.2:39090",credentials.getString("userA"),credentials.getString("passwordA"))
            assertFalse("Existing account must not require a password change",login)
            val account=requireNotNull(runtime.currentAccount())
            val active=AtomicInteger();val peak=AtomicInteger();val visits=ConcurrentHashMap<String,Int>()
            val barrier=CompletableDeferred<Unit>()
            runtime.taskExecutor={ resources ->
                val real=resources.taskExecutor()
                object:TaskExecutor {
                    override suspend fun execute(record:TaskRecord,checkpoint:suspend(TaskCheckpoint,TransferProgress)->Unit):TaskExecutionResult {
                        if(!record.request.idempotencyKey.startsWith(prefix)) return requireNotNull(real).execute(record,checkpoint)
                        val count=active.incrementAndGet();peak.updateAndGet { maxOf(it,count) };visits.merge(record.ref.id,1,Int::plus)
                        try {
                            checkpoint(TaskCheckpoint(1,transferId="fixture-session"),TransferProgress(1,2))
                            barrier.await();delay(10)
                            checkpoint(TaskCheckpoint(2,transferId="fixture-session"),TransferProgress(2,2))
                            return TaskExecutionResult.Completed
                        } finally { active.decrementAndGet() }
                    }
                }
            }
            // Let login's empty background recovery window finish before testing the UIDT entry.
            val scheduler=AndroidTaskScheduler(context)
            report.put("stage","login-window")
            scheduler.wake(account.session.account.scope,false)
            withTimeout(30000) {
                while (true) {
                    val work = WorkManager.getInstance(context).getWorkInfosByTag(AndroidTaskScheduler.queueTag(account.session.account.scope)).get()
                    if (work.isNotEmpty() && work.all { it.state.isFinished }) break
                    delay(50)
                }
            }
            // Register without a platform work per file, then wake through the product scheduler.
            repeat(128) { i ->
                val row=(account.tasks.insert(TaskRequest(account.session.account.scope,
                    TaskPayload.Upload(LocalContentRef("queue-fixture:$i"),RemotePath("/"),"fixture.bin"),prefix+i,
                    limits=TransferLimits(maxConcurrentJobs=4,allowMeteredNetwork=true))) as Outcome.Success).value
                refs+=row.ref
            }
            val useUidt = args.getString("acceptanceWindow") != "workmanager"
            assertTrue(scheduler.wake(account.session.account.scope,useUidt) is Outcome.Success)
            report.put("stage","four-active")
            withTimeout(30000) { while(active.get()<4) delay(50) }
            val first=refs.first { visits.containsKey(it.id) }
            val start=android.os.SystemClock.elapsedRealtime()
            assertTrue(account.taskCenter.pause(first) is Outcome.Success)
            withTimeout(15000) { while((account.tasks.get(first) as Outcome.Success).value?.state!=TaskState.PAUSED) delay(20) }
            assertTrue(account.taskCenter.resume(first) is Outcome.Success)
            report.put("pauseResumeMs",android.os.SystemClock.elapsedRealtime()-start)
            val osJobs=context.getSystemService(JobScheduler::class.java).allPendingJobs.filter { it.service.className==AndroidUidtTransferService::class.java.name }
            assertEquals("UIDT ownership must match the selected OS entry",if(useUidt) 1 else 0,osJobs.size)
            if (useUidt) assertFalse("Local NAS must not require public Internet validation",requireNotNull(osJobs.single().requiredNetwork)
                .hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED))
            val windows=WorkManager.getInstance(context).getWorkInfosByTag(AndroidTaskScheduler.queueTag(account.session.account.scope)).get().filter { !it.state.isFinished }
            assertTrue("At most one active and one pending WM window",windows.size<=2)
            report.put("uidtJobs",osJobs.size).put("wmWindows",windows.size)
            if (args.getString("acceptanceSystemStop") == "1") {
                require(useUidt)
                instrumentation.uiAutomation.executeShellCommand("cmd jobscheduler stop -s ${android.app.job.JobParameters.STOP_REASON_USER} ${context.packageName} ${osJobs.single().id}").use {
                    FileInputStream(it.fileDescriptor).readBytes()
                }
                report.put("stage","system-paused")
                withTimeout(30000) {
                    while (active.get() != 0 || refs.any { (account.tasks.get(it) as Outcome.Success).value?.state != TaskState.PAUSED }) delay(100)
                }
                val before = visits.values.sum()
                barrier.complete(Unit)
                delay(2000)
                assertEquals("System user stop cannot restart uploads",before,visits.values.sum())
                assertTrue(refs.all { (account.tasks.get(it) as Outcome.Success).value?.state == TaskState.PAUSED })
                report.put("passed",true).put("systemStopPaused",refs.size).put("restartedAfterStop",false)
                return@runBlocking
            }
            barrier.complete(Unit)
            withTimeout(90000) { while(refs.any { (account.tasks.get(it) as Outcome.Success).value?.state!=TaskState.SUCCEEDED }) delay(100) }
            assertEquals(4,peak.get());assertEquals(128,visits.size)
            assertTrue("Only explicitly resumed task may have two attempts",visits.all { it.value==1 || (it.key==first.id && it.value==2) })
            report.put("passed",true).put("completed",128).put("peak",peak.get())
        } finally {
            refs.forEach { runtime.currentAccount()?.taskCenter?.cancel(it) }
            runtime.taskExecutor=previous
            File(context.getExternalFilesDir(null),"queue-window-result.json").writeText(report.toString(2))
            instrumentation.runOnMainSync { activity.finish() }
        }
    }
}
