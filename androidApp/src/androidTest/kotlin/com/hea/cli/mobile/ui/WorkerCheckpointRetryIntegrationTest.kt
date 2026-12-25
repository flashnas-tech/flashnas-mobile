package com.hea.cli.mobile.ui

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.*
import com.hea.cli.common.content.LocalContentRef
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger

/** Real Room and WorkManager retry after an injected stale checkpoint. No file/network transfer. */
@RunWith(AndroidJUnit4::class)
class WorkerCheckpointRetryIntegrationTest {
    @Test fun checkpointConflictSchedulesAnotherWindowAndRespectsAttemptLimit(): Unit = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val runtime = (context.applicationContext as AndroidClientApplication).client
        val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val prior = runtime.taskExecutor
        val rows = mutableListOf<TaskRecord>()
        val report = JSONObject().put("passed", false)
        try {
            val account = withTimeout(60000) {
                while (runtime.currentAccount() == null) delay(100)
                requireNotNull(runtime.currentAccount())
            }
            val key = "checkpoint-retry-${System.currentTimeMillis()}"
            val entered = AtomicInteger()
            runtime.taskExecutor = { resources ->
                val real = resources.taskExecutor()
                object : TaskExecutor {
                    override suspend fun execute(record: TaskRecord, checkpoint: suspend (TaskCheckpoint, TransferProgress) -> Unit): TaskExecutionResult {
                        if (!record.request.idempotencyKey.startsWith(key)) return requireNotNull(real).execute(record, checkpoint)
                        entered.incrementAndGet()
                        if (record.attempts == 1) {
                            val fresh = requireNotNull((resources.tasks.get(record.ref) as Outcome.Success).value)
                            assertTrue(resources.tasks.update(fresh.copy(revision = fresh.revision + 1), fresh.revision) is Outcome.Success)
                        }
                        checkpoint(TaskCheckpoint(1), TransferProgress(1, 1))
                        return TaskExecutionResult.Completed
                    }
                }
            }
            val work = WorkManager.getInstance(context)
            for (limit in listOf(2, 1)) {
                val row = (account.tasks.insert(TaskRequest(account.session.account.scope,
                    TaskPayload.Upload(LocalContentRef("checkpoint-fixture"), RemotePath("/"), "fixture.bin"),
                    "$key-$limit", retry = RetryPolicy(maxAttempts = limit),
                    limits = TransferLimits(allowMeteredNetwork = true))) as Outcome.Success).value
                rows += row
                val request = OneTimeWorkRequestBuilder<AndroidTransferWorker>()
                    .setInputData(AndroidTaskScheduler.data(row.ref, false))
                    .setBackoffCriteria(BackoffPolicy.LINEAR, Duration.ofSeconds(10)).build()
                work.enqueueUniqueWork(AndroidTaskScheduler.taskName(row.ref), ExistingWorkPolicy.KEEP, request).result.get()
                withTimeout(60000) {
                    while (work.getWorkInfoById(request.id).get()?.state?.isFinished != true) delay(100)
                }
                val final = requireNotNull((account.tasks.get(row.ref) as Outcome.Success).value)
                assertEquals(if (limit == 2) TaskState.SUCCEEDED else TaskState.FAILED, final.state)
                assertEquals(limit, final.attempts)
                report.put("limit$limit", final.state.name)
            }
            assertEquals(3, entered.get())
            report.put("executionWindows", entered.get()).put("passed", true)
        } finally {
            runtime.currentAccount()?.let { account -> rows.forEach { account.taskCenter.cancel(it.ref); account.notifications.remove(it.ref) } }
            runtime.taskExecutor = prior
            File(context.getExternalFilesDir(null), "worker-checkpoint-retry.json").writeText(report.toString(2))
            instrumentation.runOnMainSync { activity.finish() }
        }
    }
}
