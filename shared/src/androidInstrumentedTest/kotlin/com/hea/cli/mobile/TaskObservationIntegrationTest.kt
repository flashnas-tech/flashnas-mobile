package com.hea.cli.mobile

import androidx.room.withTransaction
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.common.content.LocalContentRef
import com.hea.cli.common.scope.*
import com.hea.cli.mobile.storage.*
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.Collections
import java.util.concurrent.Executor

/** Isolated disk Room DB: history must remain visible without rereading its JSON per checkpoint. */
@RunWith(AndroidJUnit4::class)
class TaskObservationIntegrationTest {
    @Test fun readSnapshotDoesNotHoldWriterAndKeepsOneCommittedVersion(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = AccountScope(ServerIdentity("read-lock-${UUID.randomUUID()}"), "fixture")
        val locations = (AndroidPlatformStorage(context).locate(scope) as Outcome.Success).value
        val held = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val intercept = java.util.concurrent.atomic.AtomicBoolean(false)
        val readerDb = Room.databaseBuilder(context, AccountDatabase::class.java, locations.database.value)
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING).enableMultiInstanceInvalidation()
            .setQueryCallback(object : RoomDatabase.QueryCallback {
                override fun onQuery(sqlQuery: String, bindArgs: List<Any?>) {
                    if (sqlQuery.startsWith("SELECT * FROM tasks WHERE id IN") && intercept.compareAndSet(true, false)) {
                        held.countDown()
                        check(release.await(15, java.util.concurrent.TimeUnit.SECONDS))
                    }
                }
            }, Executor { it.run() }).build()
        val writerDb = AccountDatabase.open(context, locations)
        val reader = AndroidTaskStore(scope, readerDb, checkOpen = {})
        val writer = AndroidTaskStore(scope, writerDb, checkOpen = {})
        val report = JSONObject().put("passed", false)
        try {
            val initial = (writer.insert(TaskRequest(scope, TaskPayload.Upload(LocalContentRef("fixture"),
                RemotePath("/"), "fixture.bin"), "checkpoint")) as Outcome.Success).value
            reader.get(initial.ref) // Open/initialize before the deliberately held snapshot.
            intercept.set(true)
            val snapshot = async(Dispatchers.IO) { reader.changes().first() }
            assertTrue(withContext(Dispatchers.IO) { held.await(10, java.util.concurrent.TimeUnit.SECONDS) })
            val next = initial.copy(revision = 1, checkpoint = TaskCheckpoint(64))
            val started = android.os.SystemClock.elapsedRealtime()
            var write: Outcome<Unit>? = null
            try { write = withTimeoutOrNull(3_000) { writer.update(next, initial.revision) } }
            finally { release.countDown() }
            val seen = snapshot.await().single()
            report.put("writeFinishedWhileReadHeld", write is Outcome.Success)
                .put("writeMs", android.os.SystemClock.elapsedRealtime()-started).put("snapshotRevision", seen.revision)
            assertTrue("Read snapshot must not own SQLite's writer lock", write is Outcome.Success)
            assertEquals("Snapshot must not mix old revision and new JSON", initial.revision, seen.revision)
            assertNull(seen.checkpoint)
            val actual = (writer.get(initial.ref) as Outcome.Success).value!!
            assertEquals(1L, actual.revision); assertEquals(64L, actual.checkpoint?.completedBytes)
            report.put("passed", true)
        } finally {
            release.countDown(); readerDb.close(); writerDb.close()
            File(context.getExternalFilesDir(null), "task-read-lock.json").writeText(report.toString(2))
        }
    }
    @Test fun historyObservationCostAndConcurrentSnapshotConsistency(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = AccountScope(ServerIdentity("observation-${UUID.randomUUID()}"), "fixture")
        val locations = (AndroidPlatformStorage(context).locate(scope) as Outcome.Success).value
        val contentReads = Collections.synchronizedList(mutableListOf<List<String>>())
        val db = Room.databaseBuilder(context, AccountDatabase::class.java, locations.database.value)
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING).enableMultiInstanceInvalidation()
            .setQueryCallback(object : RoomDatabase.QueryCallback {
                override fun onQuery(sqlQuery: String, bindArgs: List<Any?>) {
                    if (sqlQuery.startsWith("SELECT * FROM tasks WHERE id IN"))
                        contentReads.add(bindArgs.map { it.toString() })
                }
            }, Executor { it.run() }).build()
        val store = AndroidTaskStore(scope, db, checkOpen = {})
        val report = JSONObject().put("passed", false)
        val collectorScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            assertTrue(withTimeout(15000) { store.changes().first() }.isEmpty())
            val base = (store.insert(TaskRequest(scope, TaskPayload.Upload(LocalContentRef("fixture"),
                RemotePath("/"), "test.bin"), "initial")) as Outcome.Success).value
            val metadata = buildJsonObject { put("fixture", "x".repeat(METADATA_BYTES)) }
            val row = base.copy(state = TaskState.SUCCEEDED, revision = 1, checkpoint = TaskCheckpoint(64, sourceMetadata = metadata))
            assertTrue(store.update(row, base.revision) is Outcome.Success)
            db.withTransaction {
                val sql = db.openHelper.writableDatabase
                repeat(HISTORY_COUNT - 1) { index ->
                    val id = "history-$index"
                    sql.execSQL("INSERT INTO tasks(id,dedup,state,revision,json) SELECT ?,? ,state,revision,json_set(json,'$.id',?,'$.dedup',?) FROM tasks WHERE id=?",
                        arrayOf(id,id,id,id,row.ref.id))
                }
            }
            var current = (store.insert(base.request.copy(idempotencyKey = "active")) as Outcome.Success).value
            val states = store.changes().stateIn(collectorScope, SharingStarted.Eagerly, emptyList())
            suspend fun observed(revision: Long) = withTimeout(15000) {
                while (states.value.firstOrNull { it.ref == current.ref }?.revision != revision) delay(1)
            }
            observed(0)
            assertEquals(HISTORY_COUNT + 1, contentReads.sumOf { it.size })
            assertTrue(contentReads.all { it.size <= 16 })
            contentReads.clear()
            val begin = android.os.SystemClock.elapsedRealtime()
            val latencies = mutableListOf<Long>()
            repeat(UPDATES) {
                val started = android.os.SystemClock.elapsedRealtime()
                val next = current.copy(revision = current.revision + 1, progress = TransferProgress(it.toLong(), UPDATES.toLong()))
                assertTrue(store.update(next, current.revision) is Outcome.Success)
                current = next; observed(current.revision)
                assertEquals(HISTORY_COUNT + 1, states.value.size)
                assertEquals(HISTORY_COUNT, states.value.count { it.state == TaskState.SUCCEEDED })
                latencies.add(android.os.SystemClock.elapsedRealtime() - started)
            }
            val readIds = synchronized(contentReads) { contentReads.flatMap { it } }
            assertEquals(UPDATES, readIds.size)
            assertTrue(readIds.all { it == current.ref.id })
            report.put("updates", UPDATES).put("historyCount", HISTORY_COUNT).put("metadataBytesPerHistory", METADATA_BYTES)
                .put("updateAndObserveMs", android.os.SystemClock.elapsedRealtime() - begin)
                .put("latenciesMs", org.json.JSONArray(latencies)).put("changedContentRowsRead", readIds.size)
                .put("unchangedHistoryRowsRead", 0)
            // A single emitted list must not mix the two halves of one committed transaction.
            val left = (store.insert(base.request.copy(idempotencyKey = "left")) as Outcome.Success).value
            val right = (store.insert(base.request.copy(idempotencyKey = "right")) as Outcome.Success).value
            val watched = CompletableDeferred<Unit>()
            val watcher = collectorScope.launch {
                try { store.changes().collect { snapshot ->
                    val a = snapshot.find { it.ref == left.ref }; val b = snapshot.find { it.ref == right.ref }
                    if (a != null && b != null) {
                        check(a.revision == b.revision) { "mixed transaction revisions" }
                        if (a.revision == ATOMIC_UPDATES.toLong()) watched.complete(Unit)
                    }
                } } catch (e: Throwable) { watched.completeExceptionally(e); throw e }
            }
            repeat(ATOMIC_UPDATES) { index -> db.withTransaction {
                for (item in listOf(left, right)) {
                    assertTrue(store.update(item.copy(revision = index + 1L), index.toLong()) is Outcome.Success)
                }
            } }
            withTimeout(15000) { watched.await() }
            // Another Room instance must invalidate this collector too.
            val second = AccountDatabase.open(context, locations)
            try {
                val other = AndroidTaskStore(scope, second, checkOpen = {})
                assertTrue(other.update(current.copy(revision = current.revision + 1), current.revision) is Outcome.Success)
                current = current.copy(revision = current.revision + 1)
                observed(current.revision)
            } finally { second.close() }
            assertTrue(store.remove(current.ref) is Outcome.Success)
            withTimeout(15000) { while(states.value.any { it.ref == current.ref }) delay(5) }
            watcher.cancelAndJoin()
            // Recovery must not load completed history just to find RUNNING rows.
            val running = (store.insert(base.request.copy(idempotencyKey = "recovery")) as Outcome.Success).value
            assertTrue(store.update(running.copy(state = TaskState.RUNNING, revision = 1), 0) is Outcome.Success)
            db.records().delete("task-runtime", "process")
            val recovered = AndroidTaskStore(scope, db, checkOpen = {}).get(running.ref) as Outcome.Success
            assertEquals(TaskState.QUEUED, recovered.value?.state)
            report.put("atomicSnapshot", true).put("deletionObserved", true).put("multiInstanceObserved", true)
                .put("recoveryWithHistory", true).put("passed", true)
        } finally {
            collectorScope.cancel(); collectorScope.coroutineContext[Job]?.join()
            db.close()
            File(context.getExternalFilesDir(null), "task-observation.json").writeText(report.toString(2))
        }
    }
    companion object {
        private const val HISTORY_COUNT = 1012
        private const val METADATA_BYTES = 16384
        private const val UPDATES = 40
        private const val ATOMIC_UPDATES = 20
    }
}
