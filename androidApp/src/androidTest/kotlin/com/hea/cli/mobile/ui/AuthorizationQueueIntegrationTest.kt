package com.hea.cli.mobile.ui

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import com.hea.cli.common.content.LocalContentRef
import com.hea.cli.common.scope.*
import com.hea.cli.common.session.*
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.client.valueOrThrow
import com.hea.cli.mobile.storage.AccountDatabase
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Real WorkManager -> account queue -> KMP claim/cleanup; executor barrier controls only IO. */
@RunWith(AndroidJUnit4::class)
class AuthorizationQueueIntegrationTest {
    @Test fun rejectionDrainsActualOsQueueWithoutRetryOrNewClaims(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val runtime = (context.applicationContext as AndroidClientApplication).client
        check(runtime.currentAccount() == null && runtime.registry.selected().valueOrThrow() == null)
        val id = UUID.randomUUID().toString()
        val scope = AccountScope(ServerIdentity("auth-queue-$id"), "fixture")
        val locations = runtime.storage.locate(scope).valueOrThrow()
        val scheduler = AndroidTaskScheduler(context)
        val active = ConcurrentHashMap.newKeySet<String>()
        val entries = AtomicInteger()
        val allRunning = CompletableDeferred<Unit>()
        val previousFactory = runtime.taskExecutor
        val report = JSONObject().put("passed", false).put("fixtureId", id)
        var stage = "prepare"
        val database = AccountDatabase.open(context, locations)
        val store = AndroidTaskStore(scope, database, {})
        try {
            runtime.taskExecutor = { object : TaskExecutor {
                override suspend fun execute(record: TaskRecord, checkpoint: suspend (TaskCheckpoint, TransferProgress) -> Unit): TaskExecutionResult {
                    check(active.add(record.ref.id)) { "duplicate execution" }
                    entries.incrementAndGet()
                    try {
                        checkpoint(TaskCheckpoint(456, "transfer-${record.ref.id}"), TransferProgress(456, 1000))
                        if (active.size == PARALLEL_TASKS) allRunning.complete(Unit)
                        awaitCancellation()
                    } finally { active.remove(record.ref.id) }
                }
            } }
            val rows = (0..PARALLEL_TASKS).map { n ->
                val row = store.insert(TaskRequest(scope,
                    TaskPayload.Upload(LocalContentRef("fixture"), RemotePath("/spaces/sp_fixture/files"), "file-$n"),
                    "file-$n", limits = TransferLimits(maxConcurrentJobs = PARALLEL_TASKS, allowMeteredNetwork = true))).valueOrThrow()
                if (n == PARALLEL_TASKS) store.update(row.copy(state = TaskState.PAUSED, revision = row.revision + 1), row.revision).valueOrThrow()
                row
            }
            val ref = runtime.saveCredential(scope, "queue-only-fixture").valueOrThrow()
            runtime.activate(SavedSession(AccountRecord(scope, UserIdentity(scope.userId, "fixture")), ref,
                System.currentTimeMillis() + 60_000)).valueOrThrow()
            stage = "wait_os_queue"
            withTimeout(15_000) { allRunning.await() }
            assertEquals(PARALLEL_TASKS, entries.get())
            stage = "reject"
            val started = System.nanoTime()
            assertTrue(runtime.authorization.reject(runtime.authorization.states.value.getValue(scope)))
            withTimeout(10_000) {
                while (runtime.currentAccount() != null) delay(10)
            }
            report.put("stopMillis", (System.nanoTime() - started) / 1_000_000)
            stage = "assert_durable_stop"
            assertTrue(active.isEmpty())
            assertNull(runtime.sessions.load(scope).valueOrThrow()!!.credential)
            rows.take(PARALLEL_TASKS).forEach { original ->
                val row = store.get(original.ref).valueOrThrow()!!
                assertEquals(TaskState.WAITING_AUTHENTICATION, row.state)
                assertEquals(0, row.attempts)
                assertEquals(456L, row.checkpoint!!.completedBytes)
                assertEquals("transfer-${row.ref.id}", row.checkpoint!!.transferId)
                assertTrue(runtime.openTaskEnvironment(row.ref) is Outcome.Failure)
            }
            assertEquals(TaskState.PAUSED, store.get(rows.last().ref).valueOrThrow()!!.state)
            stage = "explicit_os_wakeup_after_rejection"
            scheduler.wake(scope).valueOrThrow()
            withTimeout(10_000) {
                while (withContext(Dispatchers.IO) { WorkManager.getInstance(context)
                    .getWorkInfosByTag(AndroidTaskScheduler.scopeTag(scope)).get().any { !it.state.isFinished } }) delay(20)
            }
            assertEquals(PARALLEL_TASKS, entries.get())
            report.put("executions", entries.get()).put("checkpointBytes", 456).put("retryAttempts", 0)
                .put("pausedPreserved", true).put("wakeupBlocked", true).put("passed", true)
        } finally {
            report.put("lastStage", stage).put("activeExecutors", active.size)
            File(context.getExternalFilesDir(null), "auth-queue-$id.json").writeText(report.toString(2))
            runtime.taskExecutor = previousFactory
            withTimeoutOrNull(5_000) {
                scheduler.cancelAccount(scope)
                runtime.currentAccount()?.takeIf { it.session.account.scope == scope }?.let { runtime.close(it.session) }
                runtime.credentials.remove(scope); runtime.sessions.remove(scope); runtime.registry.removeAccount(scope)
            }
            database.close()
            // Keep diagnostics, fixture DB and JSON on failure for inspection.
            if (report.getBoolean("passed")) {
                File(locations.root.value).deleteRecursively(); File(locations.cache.value).deleteRecursively()
            }
        }
    }
    private companion object { const val PARALLEL_TASKS = 3 }
}
