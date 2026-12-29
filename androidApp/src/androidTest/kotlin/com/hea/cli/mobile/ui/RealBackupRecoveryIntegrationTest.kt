package com.hea.cli.mobile.ui

import android.app.job.JobScheduler
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.Assert.*
import java.io.File

/** Existing real queue diagnostics. No database edits, media imports or task insertion. */
@RunWith(AndroidJUnit4::class)
class RealBackupRecoveryIntegrationTest {
    @Test fun diagnoseAndResumeExistingTasks(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        require(args.getString("acceptanceRecovery") == "real")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val runtime = (context.applicationContext as AndroidClientApplication).client
        val report = JSONObject().put("passed", false).put("steps", JSONArray())
        val file = File(context.getExternalFilesDir(null), "real-backup-recovery.json")
        fun save() { file.writeText(report.toString(2)) }
        suspend fun step(name: String, block: suspend () -> Any?) {
            val start = android.os.SystemClock.elapsedRealtime()
            val value = try { withTimeout(15000) { block() } } catch(e: Exception) { e.javaClass.simpleName }
            report.getJSONArray("steps").put(JSONObject().put("name", name).put("result", value).put("elapsedMs", android.os.SystemClock.elapsedRealtime()-start));save()
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                val account = withTimeout(60000) { while(runtime.currentAccount()==null) delay(100); requireNotNull(runtime.currentAccount()) }
                report.put("uidtPermission", context.checkSelfPermission("android.permission.RUN_USER_INITIATED_JOBS") == android.content.pm.PackageManager.PERMISSION_GRANTED)
                assertTrue("UIDT permission must be packaged", report.getBoolean("uidtPermission"))
                step("networkConsent") { runtime.businessNetworkAllowed() }
                val baseline = account.tasks.changes().first()
                report.put("baselineStates", JSONObject(baseline.groupingBy { it.state.name }.eachCount()));save()
                val completed = baseline.filter { it.state == TaskState.SUCCEEDED }.associateBy { it.ref.id }
                val rows = baseline.filter { it.isPhotoBackupTask() && it.state in TASK_EXECUTABLE_STATES }.take(4)
                assertTrue(rows.isNotEmpty())
                for (row in rows) {
                    step("state") { (account.tasks.get(row.ref) as? Outcome.Success)?.value?.let { JSONObject().put("id",it.ref.id).put("state",it.state.name).put("attempts",it.attempts).put("nextAttempt",it.nextAttemptAtEpochMillis) } }
                    step("limit") { when(val r=runtime.taskConcurrencyLimit(row.ref)) { is Outcome.Success -> r.value; is Outcome.Failure -> r.reason.toString() } }
                    step("environment") { when(val r=runtime.openTaskEnvironment(row.ref)) {
                        is Outcome.Success -> { r.value.close(); "opened" }; is Outcome.Failure -> r.reason.toString()
                    } }
                    step("workBefore") { JSONArray(WorkManager.getInstance(context).getWorkInfosForUniqueWork(AndroidTaskScheduler.taskName(row.ref)).get().map { JSONObject().put("state",it.state.name).put("runAttempt",it.runAttemptCount).put("next",it.nextScheduleTimeMillis) }) }
                    step("resume") { account.taskCenter.resume(row.ref).let { if(it is Outcome.Success) "scheduled" else (it as Outcome.Failure).reason.toString() } }
                }
                val samples=JSONArray();report.put("samples",samples)
                repeat(30) {
                    val now=account.tasks.changes().first()
                    samples.put(JSONObject().put("time",System.currentTimeMillis()).put("states",JSONObject(now.groupingBy { it.state.name }.eachCount()))
                        .put("completedBytes",now.sumOf { it.progress?.completedBytes ?: 0L })
                        .put("osJobs",context.getSystemService(JobScheduler::class.java).allPendingJobs.count { it.service.className==AndroidUidtTransferService::class.java.name }))
                    save();delay(2000)
                }
                val after=account.tasks.changes().first()
                completed.forEach { (id,old) -> val row=after.single { it.ref.id==id };assertEquals(TaskState.SUCCEEDED,row.state);assertEquals(old.attempts,row.attempts) }
                val observed = rows.map { old -> after.single { it.ref == old.ref } }
                val reused = observed.filter { it.state == TaskState.SUCCEEDED && !it.sourceRemoved() &&
                    it.checkpoint?.transferId == null && it.checkpoint?.remotePath != null }
                val advanced = observed.count { current ->
                    val prior = rows.single { it.ref == current.ref }
                    (current.progress?.completedBytes ?: 0L) > (prior.progress?.completedBytes ?: 0L) ||
                        current.state == TaskState.SUCCEEDED && current.checkpoint?.publication != null
                }
                report.put("verifiedExisting", reused.size).put("transfersAdvanced", advanced)
                save()
                assertTrue("Observed tasks must verify an existing file or advance a transfer", reused.isNotEmpty() || advanced > 0)
                report.put("passed",true)
            }
        } finally { save() }
    }
}
