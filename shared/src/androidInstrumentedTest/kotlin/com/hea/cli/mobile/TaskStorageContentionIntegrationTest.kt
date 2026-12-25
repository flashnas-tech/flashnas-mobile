package com.hea.cli.mobile

import android.database.sqlite.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.common.content.LocalContentRef
import com.hea.cli.common.logging.*
import com.hea.cli.common.scope.*
import com.hea.cli.mobile.storage.*
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Real disk/WAL contention, independent of the user's database and network. */
@RunWith(AndroidJUnit4::class)
class TaskStorageContentionIntegrationTest {
    @Test fun warmProcessLookupDoesNotReserveWriter(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = AccountScope(ServerIdentity("warm-read-${UUID.randomUUID()}"), "fixture")
        val locations = (AndroidPlatformStorage(context).locate(scope) as Outcome.Success).value
        val db = AccountDatabase.open(context, locations)
        val store = AndroidTaskStore(scope, db, checkOpen = {})
        val release = CountDownLatch(1); val held = CompletableDeferred<Unit>()
        var blocker: Job? = null
        try {
            val initial = (store.insert(TaskRequest(scope, TaskPayload.Upload(LocalContentRef("fixture"),
                RemotePath("/"), "fixture.bin"), "warm-read")) as Outcome.Success).value
            blocker = launch(Dispatchers.IO) {
                SQLiteDatabase.openDatabase(locations.database.value, null, SQLiteDatabase.OPEN_READWRITE).use { sql ->
                    sql.beginTransactionNonExclusive()
                    try { held.complete(Unit); check(release.await(15, TimeUnit.SECONDS)); sql.setTransactionSuccessful() }
                    finally { sql.endTransaction() }
                }
            }
            held.await()
            val fresh = AndroidTaskStore(scope, db, checkOpen = {})
            val result = try { withTimeoutOrNull(3_000) { fresh.get(initial.ref) } } finally { release.countDown() }
            assertTrue("Known process marker lookup must remain a WAL reader", result is Outcome.Success)
            assertEquals(initial, (result as Outcome.Success).value)
        } finally { release.countDown(); blocker?.join(); db.close() }
    }
    @Test fun checkpointSurvivesReleasedWriterLock() = exerciseContendedWrite("recover")
    @Test fun lateCheckpointCannotOverwritePause() = exerciseContendedWrite("pause")
    @Test fun cancellationStopsRetryWithoutWrite() = exerciseContendedWrite("cancel")

    private fun exerciseContendedWrite(mode: String): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = AccountScope(ServerIdentity("task-lock-${UUID.randomUUID()}"), "fixture")
        val locations = (AndroidPlatformStorage(context).locate(scope) as Outcome.Success).value
        val db = AccountDatabase.open(context, locations)
        val failed = CompletableDeferred<LogEvent>()
        val store = AndroidTaskStore(scope, db, checkOpen = {}, logger = Logger("fixture", LogSink {
            if (it.event == "task.storage_write_failed") failed.complete(it)
        }))
        val release = CountDownLatch(1)
        val held = CompletableDeferred<Unit>()
        val report = JSONObject().put("passed", false)
        var blocker: Job? = null
        try {
            val initial = (store.insert(TaskRequest(scope, TaskPayload.Upload(LocalContentRef("fixture"),
                RemotePath("/"), "fixture.bin"), "checkpoint")) as Outcome.Success).value
            blocker = launch(Dispatchers.IO) {
                SQLiteDatabase.openDatabase(locations.database.value, null, SQLiteDatabase.OPEN_READWRITE).use { sql ->
                    sql.beginTransactionNonExclusive()
                    try {
                        if (mode == "pause") sql.execSQL(
                            "UPDATE tasks SET state='PAUSED', revision=revision+1, json=json_set(json,'$.state','PAUSED','$.revision',revision+1) WHERE id=?",
                            arrayOf(initial.ref.id))
                        held.complete(Unit)
                        check(release.await(LOCK_SAFETY_SECONDS, TimeUnit.SECONDS))
                        sql.setTransactionSuccessful()
                    } finally { sql.endTransaction() }
                }
            }
            held.await()
            val next = initial.copy(revision = initial.revision + 1, checkpoint = TaskCheckpoint(64))
            val started = android.os.SystemClock.elapsedRealtime()
            val write = async(Dispatchers.IO) { store.update(next, initial.revision) }
            try {
                val event = withTimeout(DIAGNOSTIC_TIMEOUT_MS) { failed.await() }
                report.put("exceptionType", event.fields["type"])
                    .put("firstFailureMs", android.os.SystemClock.elapsedRealtime() - started)
                assertEquals(setOf("taskId", "expectedRevision", "type", "retries", "retrying"), event.fields.keys)
                assertNull(event.cause)
                assertEquals("SQLiteDatabaseLockedException", event.fields["type"])
                assertEquals("true", event.fields["retrying"])
                if (mode == "cancel") {
                    write.cancelAndJoin()
                    assertTrue(write.isCancelled)
                    release.countDown()
                } else {
                    release.countDown()
                    val result = withTimeout(DIAGNOSTIC_TIMEOUT_MS) { write.await() }
                    report.put("result", result.toString())
                    if (mode == "pause") assertEquals(Outcome.Failure(ProtocolFailure.Conflict), result)
                    else assertTrue("checkpoint must survive a transient writer lock: $result", result is Outcome.Success)
                }
                blocker.join()
                val actual = (store.get(initial.ref) as Outcome.Success).value!!
                if (mode == "recover") {
                    assertEquals(next.revision, actual.revision)
                    assertEquals(64L, actual.checkpoint?.completedBytes)
                } else {
                    assertEquals(if (mode == "pause") TaskState.PAUSED else initial.state, actual.state)
                    assertEquals(if (mode == "pause") next.revision else initial.revision, actual.revision)
                    assertNull(actual.checkpoint)
                }
                report.put("elapsedMs", android.os.SystemClock.elapsedRealtime() - started).put("passed", true)
            } finally { release.countDown(); write.cancelAndJoin() }
        } finally {
            release.countDown(); blocker?.join(); db.close()
            File(context.getExternalFilesDir(null), "task-storage-$mode.json").writeText(report.toString(2))
        }
    }
    @Test fun constraintFailureIsNotRetriedOrLoggedWithContent(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = AccountScope(ServerIdentity("task-constraint-${UUID.randomUUID()}"), "fixture")
        val locations = (AndroidPlatformStorage(context).locate(scope) as Outcome.Success).value
        val db = AccountDatabase.open(context, locations)
        val events = java.util.Collections.synchronizedList(mutableListOf<LogEvent>())
        val store = AndroidTaskStore(scope, db, checkOpen = {}, logger = Logger("fixture", LogSink { events.add(it) }))
        val report = JSONObject().put("passed", false)
        try {
            val initial = (store.insert(TaskRequest(scope, TaskPayload.Upload(LocalContentRef("fixture"),
                RemotePath("/"), "fixture.bin"), "constraint")) as Outcome.Success).value
            withContext(Dispatchers.IO) {
                db.openHelper.writableDatabase.execSQL("CREATE TRIGGER reject_checkpoint BEFORE UPDATE ON tasks BEGIN SELECT RAISE(ABORT, 'private-fixture-content'); END")
            }
            assertEquals(Outcome.Failure(ProtocolFailure.Unavailable),
                store.update(initial.copy(revision = initial.revision + 1), initial.revision))
            assertEquals(1, events.size)
            assertEquals("SQLiteConstraintException", events.single().fields["type"])
            assertEquals("false", events.single().fields["retrying"])
            assertNull(events.single().cause)
            assertFalse(events.toString().contains("private-fixture-content"))
            assertEquals(initial, (store.get(initial.ref) as Outcome.Success).value)
            report.put("diagnostics", events.size).put("rowUnchanged", true).put("passed", true)
        } finally {
            db.close()
            File(context.getExternalFilesDir(null), "task-storage-constraint.json").writeText(report.toString(2))
        }
    }

    @Test fun retryBoundAndErrorTaxonomy(): Unit = runBlocking {
        val exceptions = listOf(SQLiteDatabaseLockedException("private"), SQLiteTableLockedException("private"),
            SQLiteConstraintException("private"), SQLiteDiskIOException("private"),
            SQLiteDatabaseCorruptException("private"), SQLiteFullException("private"), SQLiteException("private"))
        val report = JSONObject().put("passed", false)
        for (failure in exceptions) {
            var attempts = 0
            val diagnostics = mutableListOf<Boolean>()
            try {
                retrySqliteBusy(onFailure = { error, _, retry ->
                    assertSame(failure, error); diagnostics.add(retry)
                }) { attempts++; throw failure }
                fail("failure swallowed")
            } catch (actual: SQLiteException) { assertSame(failure, actual) }
            val expected = if (failure is SQLiteDatabaseLockedException) SQLITE_BUSY_MAX_RETRIES + 1 else 1
            assertEquals(expected, attempts)
            assertEquals(expected, diagnostics.size)
            assertFalse(diagnostics.last())
            if (expected > 1) assertTrue(diagnostics.dropLast(1).all { it })
            report.put(failure.javaClass.simpleName, attempts)
        }
        report.put("passed", true)
        File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null),
            "task-storage-taxonomy.json").writeText(report.toString(2))
    }

    @Test fun independentConnectionsKeepSingleClaimAndAllCheckpoints(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = AccountScope(ServerIdentity("task-writers-${UUID.randomUUID()}"), "fixture")
        val locations = (AndroidPlatformStorage(context).locate(scope) as Outcome.Success).value
        val databases = (0 until WRITERS).map { AccountDatabase.open(context, locations) }
        val errors = java.util.Collections.synchronizedList(mutableListOf<LogEvent>())
        val stores = databases.map { AndroidTaskStore(scope, it, checkOpen = {}, logger = Logger("fixture", LogSink { errors.add(it) })) }
        val report = JSONObject().put("passed", false)
        var collector: Job? = null
        try {
            val request = TaskRequest(scope, TaskPayload.Upload(LocalContentRef("fixture"), RemotePath("/"), "fixture.bin"), "claim")
            val shared = (stores.first().insert(request) as Outcome.Success).value
            val gate = CompletableDeferred<Unit>()
            val claims = stores.map { store -> async(Dispatchers.IO) { gate.await(); store.claim(shared, System.currentTimeMillis()) } }
            gate.complete(Unit)
            val results = claims.awaitAll()
            assertEquals(1, results.count { it is Outcome.Success })
            assertTrue(results.filterIsInstance<Outcome.Failure>().all { it.reason == ProtocolFailure.Conflict })
            val records = stores.mapIndexed { index, store ->
                (store.insert(request.copy(idempotencyKey = "writer-$index")) as Outcome.Success).value
            }
            val observed = CompletableDeferred<Unit>()
            collector = launch(Dispatchers.Default) {
                stores.first().changes().collect { rows ->
                    if (records.all { expected -> rows.any { it.ref == expected.ref && it.revision == WRITES_PER_TASK.toLong() } })
                        observed.complete(Unit)
                }
            }
            val start = android.os.SystemClock.elapsedRealtime()
            val writeGate = CompletableDeferred<Unit>()
            val writers = stores.mapIndexed { index, store -> async(Dispatchers.IO) {
                writeGate.await()
                var current = records[index]
                repeat(WRITES_PER_TASK) { offset ->
                    val next = current.copy(revision = current.revision + 1, checkpoint = TaskCheckpoint(offset + 1L))
                    assertEquals(Outcome.Success(Unit), store.update(next, current.revision))
                    current = next
                }
                assertEquals(current, (store.get(current.ref) as Outcome.Success).value)
            } }
            writeGate.complete(Unit)
            withTimeout(CONCURRENCY_TIMEOUT_MS) { writers.awaitAll(); observed.await() }
            report.put("writers", WRITERS).put("writes", WRITERS * WRITES_PER_TASK).put("claimWinners", 1)
                .put("elapsedMs", android.os.SystemClock.elapsedRealtime() - start)
                .put("storageErrorEvents", errors.size).put("passed", true)
        } finally {
            collector?.cancelAndJoin(); databases.forEach { it.close() }
            File(context.getExternalFilesDir(null), "task-storage-concurrency.json").writeText(report.toString(2))
        }
    }
    private companion object {
        const val LOCK_SAFETY_SECONDS = 20L
        const val DIAGNOSTIC_TIMEOUT_MS = 15000L
        const val WRITERS = 16
        const val WRITES_PER_TASK = 40
        const val CONCURRENCY_TIMEOUT_MS = 60000L
    }
}
