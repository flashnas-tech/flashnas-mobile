package com.hea.cli.mobile.ui

import android.content.Intent
import android.app.job.JobScheduler
import android.app.ActivityManager
import android.app.NotificationManager
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.client.AndroidServerClient
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONObject
import org.json.JSONArray
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.Assert.*
import java.io.File
import java.io.FileInputStream

/** Preserves all real phone state. No fixture import, reset, direct DB write or new account. */
@RunWith(AndroidJUnit4::class)
class RealQueueUpgradeIntegrationTest {
    @Test fun retainedQueuePauseResumeAndTransfer(): Unit = runBlocking {
        val ins=InstrumentationRegistry.getInstrumentation()
        val args=InstrumentationRegistry.getArguments()
        require(args.getString("acceptanceRetainedQueue")=="real")
        val host=requireNotNull(args.getString("acceptanceHost"))
        val device=requireNotNull(args.getString("acceptanceDeviceId"))
        val context=ins.targetContext
        val runtime=(context.applicationContext as AndroidClientApplication).client
        fun shellJson(path:String)=ins.uiAutomation.executeShellCommand("cat $path").use { JSONObject(FileInputStream(it.fileDescriptor).bufferedReader().readText()) }
        val old=shellJson("/data/local/tmp/queue-upgrade-baseline.json").getJSONObject("tasks")
        val report=JSONObject().put("passed",false).put("preserveHistoricalData",true).put("samples",JSONArray())
        val output=File(context.getExternalFilesDir(null),"real-queue-upgrade.json")
        fun save() { output.writeText(report.toString(2)) }
        val activity=ins.startActivitySync(Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val testStartedAt=System.currentTimeMillis()
        val observation=CoroutineScope(SupervisorJob()+Dispatchers.Default)
        try {
            report.put("stage","connect");save()
            // Only refresh the current transport address after checking stable server identity.
            // Do not race the product's automatic restore with a second login/session replacement.
            val model=withContext(Dispatchers.Main) { ViewModelProvider(activity)[AppModel::class.java] }
            withTimeout(90_000) {
                while (!withContext(Dispatchers.Main) { model.state.value.legalReady && !model.restoringAccount && !model.state.value.busy }) delay(50)
            }
            if (runtime.currentAccount()==null) {
                val credentials=shellJson("/data/local/tmp/acceptance-login.json")
                assertFalse(AndroidServerClient(runtime).login("http://$host:39090",credentials.getString("userA"),credentials.getString("passwordA"),expectedDeviceId=device))
            }
            val account=requireNotNull(runtime.currentAccount())
            val scope=account.session.account.scope
            assertEquals(device,scope.server.deviceId)
            val baseline=account.tasks.changes().first()
            fun preserve(rows:List<TaskRecord>) {
                val byId=rows.associateBy { it.ref.id }
                old.keys().forEach { id ->
                    val retained=byId[id];assertNotNull("Historical task missing: $id",retained)
                    val previous=old.getJSONObject(id)
                    if(previous.getString("state")=="SUCCEEDED") {
                        assertEquals(TaskState.SUCCEEDED,retained!!.state)
                        assertEquals(previous.getInt("attempts"),retained.attempts)
                        assertEquals(previous.getLong("done"),retained.checkpoint?.completedBytes ?: 0)
                    }
                }
            }
            preserve(baseline)
            report.put("historicalTasks",old.length()).put("initialStates",JSONObject(baseline.groupingBy { it.state.name }.eachCount()))
            val snapshots=account.tasks.changes().stateIn(observation,SharingStarted.Eagerly,baseline)
            report.put("stage","pause");save()
            val pauseAt=android.os.SystemClock.elapsedRealtime()
            val pauseResult=runtime.controlBackup(scope,"pause")
            report.put("pauseResult",pauseResult.toString());save()
            assertTrue("Pause result: $pauseResult",pauseResult is Outcome.Success)
            report.put("pauseMs",android.os.SystemClock.elapsedRealtime()-pauseAt)
            val paused=account.tasks.changes().first()
            assertTrue(paused.filter { it.isPhotoBackupTask() }.none { it.state in setOf(TaskState.RUNNING,TaskState.QUEUED,TaskState.RETRY_SCHEDULED,TaskState.WAITING_NETWORK) })
            val pausedCount=paused.size
            delay(2000)
            assertEquals("Paused scan must not register more tasks",pausedCount,account.tasks.changes().first().size)
            report.put("pausedStates",JSONObject(paused.groupingBy { it.state.name }.eachCount()))
            report.put("stage","resume");save()
            val resumeAt=android.os.SystemClock.elapsedRealtime()
            val resumeResult=runtime.controlBackup(scope,"resume")
            report.put("resumeResult",resumeResult.toString());save()
            assertTrue("Resume result: $resumeResult",resumeResult is Outcome.Success)
            report.put("resumeMs",android.os.SystemClock.elapsedRealtime()-resumeAt)
            val before=paused.sumOf { it.checkpoint?.completedBytes ?: 0L }
            val beforeDone=paused.count { it.state==TaskState.SUCCEEDED }
            var peak=0;var routed=0;var notificationSamples=0
            val start=android.os.SystemClock.elapsedRealtime()
            report.put("stage","transfer");save()
            while(android.os.SystemClock.elapsedRealtime()-start<OBSERVE_MS) {
                val rows=snapshots.value
                val running=rows.filter { it.state==TaskState.RUNNING }
                peak=maxOf(peak,running.size)
                val entries=running.mapNotNull { account.taskRoutes.route(it.ref)?.endpoint?.entry }
                assertTrue(entries.all { android.net.Uri.parse(it.address).host==host })
                routed+=entries.size
                val notices=context.getSystemService(NotificationManager::class.java).activeNotifications
                    .count { it.notification.channelId==AndroidTaskNotifications.CHANNEL }
                assertTrue("Only one account work notification",notices<=1)
                if(notices==1) notificationSamples++
                assertTrue(context.getSystemService(ActivityManager::class.java).processesInErrorState.orEmpty().none {
                    it.uid==android.os.Process.myUid() && it.condition==ActivityManager.ProcessErrorStateInfo.NOT_RESPONDING
                })
                report.getJSONArray("samples").put(JSONObject().put("elapsedMs",android.os.SystemClock.elapsedRealtime()-start)
                    .put("states",JSONObject(rows.groupingBy { it.state.name }.eachCount()))
                    .put("confirmedBytes",rows.sumOf { it.checkpoint?.completedBytes ?: 0L })
                    .put("routed",entries.size).put("notificationCount",notices)
                    .put("uidtJobs",context.getSystemService(JobScheduler::class.java).allPendingJobs.count { it.service.className==AndroidUidtTransferService::class.java.name }))
                save();delay(SAMPLE_MS)
            }
            val after=account.tasks.changes().first();preserve(after)
            val delta=after.sumOf { it.checkpoint?.completedBytes ?: 0L }-before
            val elapsed=android.os.SystemClock.elapsedRealtime()-start
            report.put("confirmedBytesDelta",delta).put("elapsedMs",elapsed).put("bytesPerSecond",delta*1000.0/elapsed)
                .put("newSucceeded",after.count { it.state==TaskState.SUCCEEDED }-beforeDone).put("peakRunning",peak)
                .put("finalStates",JSONObject(after.groupingBy { it.state.name }.eachCount())).put("routeSamples",routed)
            val failures=after.filter { it.state==TaskState.FAILED }
            report.put("failureCodes",JSONObject(failures.groupingBy { it.failureCode ?: "unknown" }.eachCount()));save()
            assertTrue("Real queue must transfer confirmed bytes",delta>0)
            assertTrue("Real queue must complete files",after.count { it.state==TaskState.SUCCEEDED }>beforeDone)
            assertTrue("Actual LAN route samples required",routed>0)
            assertTrue("No new terminal failures",failures.size<=baseline.count { it.state==TaskState.FAILED })
            assertTrue("Actual notification samples required",notificationSamples>0)
            if(android.os.Build.VERSION.SDK_INT>=30) assertTrue(context.getSystemService(ActivityManager::class.java)
                .getHistoricalProcessExitReasons(context.packageName,0,0).none {
                    it.timestamp>=testStartedAt && it.reason==android.app.ApplicationExitInfo.REASON_ANR
                })
            report.put("notificationSamples",notificationSamples).put("newAnr",false)
            report.put("stage","complete").put("passed",true)
        } catch(error:Throwable) { report.put("failureType",error.javaClass.simpleName);throw error }
        finally { save();observation.cancel();ins.runOnMainSync { activity.finish() } }
    }
    companion object { private const val OBSERVE_MS=90_000L;private const val SAMPLE_MS=2_000L }
}
