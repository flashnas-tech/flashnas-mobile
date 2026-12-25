package com.hea.cli.mobile

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.Configuration
import androidx.work.WorkManager
import com.hea.cli.common.scope.*
import com.hea.cli.common.session.*
import com.hea.cli.common.content.LocalContentRef
import com.hea.cli.common.storage.AccountStorage
import com.hea.cli.mobile.app.AndroidClientRuntime
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import kotlin.test.*

@RunWith(AndroidJUnit4::class)
class AccountAuthorizationRuntimeTest {
    @Test fun rejectedGrantPersistsWaitAndReauthenticationKeepsCheckpointAndManualPause() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        try { WorkManager.getInstance(context) } catch (_: IllegalStateException) { WorkManager.initialize(context, Configuration.Builder().build()) }
        val runtime = AndroidClientRuntime(context)
        val before = assertIs<Outcome.Success<AccountScope?>>(runtime.registry.selected()).value
        val scope = AccountScope(ServerIdentity("auth-runtime-${UUID.randomUUID()}"), "fixture")
        val account = AccountRecord(scope, UserIdentity(scope.userId, "fixture"))
        val locations = assertIs<Outcome.Success<AccountStorage>>(runtime.storage.locate(scope)).value
        val marker = File(locations.offline.value, "preserved").apply { writeText("fixture") }
        try {
            val credential = assertIs<Outcome.Success<CredentialRef>>(runtime.saveCredential(scope, "opaque-fixture")).value
            val saved = SavedSession(account, credential, System.currentTimeMillis() + 60_000)
            assertIs<Outcome.Success<AccountSession>>(runtime.activate(saved))
            val resources = runtime.currentAccount()!!
            suspend fun task(name: String, state: TaskState): TaskRecord {
                val request = TaskRequest(scope, TaskPayload.Upload(LocalContentRef("fixture"), RemotePath("/spaces/sp_fixture/files"), name), name)
                val record = assertIs<Outcome.Success<TaskRecord>>(resources.tasks.insert(request)).value
                val changed = record.copy(state = state, revision = record.revision + 1, checkpoint = TaskCheckpoint(123, "upload-fixture"), attempts = 2)
                assertIs<Outcome.Success<Unit>>(resources.tasks.update(changed, record.revision)); return changed
            }
            val waiting = task("waiting", TaskState.WAITING_NETWORK)
            val paused = task("paused", TaskState.PAUSED)
            val runningRecord = task("running", TaskState.QUEUED)
            val entered = CompletableDeferred<Unit>()
            val stopped = CompletableDeferred<Unit>()
            runtime.taskExecutor = { object : TaskExecutor {
                override suspend fun execute(record: TaskRecord, checkpoint: suspend (TaskCheckpoint, TransferProgress) -> Unit): TaskExecutionResult {
                    checkpoint(TaskCheckpoint(456, "upload-running"), TransferProgress(456, 1000))
                    entered.complete(Unit)
                    try { awaitCancellation() } finally { stopped.complete(Unit) }
                }
            } }
            val running = launch {
                TaskAttemptRunner(object : TaskQueueHost {
                    override suspend fun open(record: TaskRecord): Outcome<TaskRunEnvironment> {
                        val platform = when (val result = runtime.openTaskEnvironment(record.ref)) {
                            is Outcome.Failure -> return result
                            is Outcome.Success -> result.value
                        }
                        return Outcome.Success(object : TaskRunEnvironment {
                            override val store = platform.store
                            override val executor = platform.executor
                            override val conditionChanges = kotlinx.coroutines.flow.emptyFlow<Unit>()
                            override suspend fun conditionsMet(record: TaskRecord) = true
                            override suspend fun changed(record: TaskRecord, progressOnly: Boolean) {}
                            override suspend fun close() { platform.close() }
                        })
                    }
                }, System::currentTimeMillis).run(runningRecord)
            }
            withTimeout(5_000) { entered.await() }
            val old = runtime.authorization.states.value.getValue(scope)
            val started = System.nanoTime()
            coroutineScope { List(16) { async { runtime.authorization.reject(old) } }.awaitAll().let { assertEquals(1, it.count { value -> value }) } }
            withTimeout(10_000) { runtime.authenticationRequired.first { it?.scope == scope } }
            assertNull(runtime.currentAccount())
            withTimeout(2_000) { running.join(); stopped.await() }
            assertTrue(running.isCancelled)
            val stopMillis = (System.nanoTime()-started)/1_000_000
            assertIs<Outcome.Failure>(runtime.openTaskEnvironment(runningRecord.ref))
            val persisted = assertIs<Outcome.Success<SavedSession?>>(runtime.sessions.load(scope)).value!!
            assertNull(persisted.credential)
            assertNull(persisted.expiresAtEpochMillis)
            assertIs<Outcome.Failure>(runtime.activate(persisted)) // Includes process-restore's persisted guard.
            assertEquals(scope, assertIs<Outcome.Success<AccountScope?>>(runtime.registry.selected()).value)
            assertTrue(marker.exists())
            val db = com.hea.cli.mobile.storage.AccountDatabase.open(context, locations)
            try {
                val store = com.hea.cli.mobile.task.AndroidTaskStore(scope, db, {})
                val rows = assertIs<Outcome.Success<com.hea.cli.protocol.common.Page<TaskRecord>>>(store.list(PageRequest(perPage = 10), emptySet())).value.items
                assertEquals(TaskState.WAITING_AUTHENTICATION, rows.first { it.ref == waiting.ref }.state)
                assertEquals(TaskState.PAUSED, rows.first { it.ref == paused.ref }.state)
                assertTrue(rows.filter { it.ref != runningRecord.ref }.all { it.checkpoint?.completedBytes == 123L && it.checkpoint?.transferId == "upload-fixture" })
                val interrupted = rows.first { it.ref == runningRecord.ref }
                assertEquals(TaskState.WAITING_AUTHENTICATION, interrupted.state)
                assertEquals(456L, interrupted.checkpoint?.completedBytes)
                assertEquals("upload-running", interrupted.checkpoint?.transferId)
                assertEquals(2, interrupted.attempts)
            } finally { db.close() }
            val fresh = assertIs<Outcome.Success<CredentialRef>>(runtime.saveCredential(scope, "new-opaque-fixture")).value
            assertIs<Outcome.Success<AccountSession>>(runtime.activate(saved.copy(credential = fresh)))
            assertFalse(runtime.authorization.reject(old))
            val resumed = runtime.currentAccount()!!
            val rows = assertIs<Outcome.Success<com.hea.cli.protocol.common.Page<TaskRecord>>>(resumed.tasks.list(PageRequest(perPage = 10), emptySet())).value.items
            assertEquals(TaskState.QUEUED, rows.first { it.ref == waiting.ref }.state)
            assertEquals(TaskState.PAUSED, rows.first { it.ref == paused.ref }.state)
            assertTrue(marker.exists())
            println("AUTH_GATE_RUNTIME rejection_to_persisted_stop_ms=$stopMillis; rejection_calls=16; state_transition=1")
        } finally {
            runtime.currentAccount()?.let { runtime.close(it.session) }
            AndroidTaskScheduler(context).cancelAccount(scope)
            runtime.credentials.remove(scope); runtime.sessions.remove(scope)
            runtime.registry.removeAccount(scope); runtime.registry.select(before)
            File(locations.root.value).deleteRecursively(); File(locations.cache.value).deleteRecursively()
        }
    }
}
