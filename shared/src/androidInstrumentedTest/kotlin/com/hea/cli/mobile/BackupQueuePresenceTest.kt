package com.hea.cli.mobile

import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.common.scope.*
import com.hea.cli.fs.ContentRef
import com.hea.cli.mobile.backup.BackupQueueDrain
import com.hea.cli.mobile.storage.*
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.Executor
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.*

@RunWith(AndroidJUnit4::class)
class BackupQueuePresenceTest {
    @Test fun largeHistoryNeverLeavesSqliteAndTransitionsStillTriggerOnce() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = AccountScope(ServerIdentity("presence-${UUID.randomUUID()}"), "fixture")
        val locations = (AndroidPlatformStorage(context).locate(scope) as Outcome.Success).value
        val queries = CopyOnWriteArrayList<String>()
        val db = Room.databaseBuilder(context, AccountDatabase::class.java, locations.database.value)
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .setQueryCallback(object : RoomDatabase.QueryCallback {
                override fun onQuery(sqlQuery: String, bindArgs: List<Any?>) { queries += sqlQuery }
            }, Executor { it.run() }).build()
        val store = AndroidTaskStore(scope, db, checkOpen = {})
        val events = Channel<Boolean>(Channel.UNLIMITED)
        var observer: Job? = null
        try {
            val request = TaskRequest(scope, TaskPayload.Backup(BackupKind.PHOTO_BACKUP,
                "policy", ContentRef("fixture"), "v1", RemotePath("/backup"), "fixture.jpg"), "seed")
            val metadata = kotlinx.serialization.json.buildJsonObject { put("blob", kotlinx.serialization.json.JsonPrimitive("x".repeat(32768))) }
            val template = TaskRecord(TaskRef(scope,"seed"), request, TaskState.SUCCEEDED, 0,
                checkpoint = TaskCheckpoint(123, sourceMetadata=metadata, albumId="album-fixture", phase=TaskPhase.SYNCING))
            // Full persisted history exceeds the heap; presentation must strip metadata
            // inside SQLite while get(ref) continues to return the exact replay snapshot.
            withContext(Dispatchers.IO) {
                val sql = db.openHelper.writableDatabase
                sql.beginTransaction()
                try {
                    val json = TaskJson.encode(template)
                    repeat(12000) { sql.execSQL("INSERT INTO tasks(id,dedup,state,revision,json) VALUES(?,?,'SUCCEEDED',0,json_set(?,'$.id',?,'$.dedup',?))", arrayOf("h$it", "h$it", json, "h$it", "h$it")) }
                    sql.setTransactionSuccessful()
                } finally { sql.endTransaction() }
            }
            queries.clear()
            observer = launch { store.observePendingPhotos().collect { events.send(it) } }
            val drain = BackupQueueDrain()
            suspend fun next(expected: Boolean, checkpoint: Boolean) {
                val value = withTimeout(15000) { events.receive() }
                assertEquals(expected, value); assertEquals(checkpoint, drain.update(value))
            }
            next(false, false)
            assertTrue(queries.any { it.startsWith("SELECT EXISTS") })
            assertFalse(queries.any { it.startsWith("SELECT * FROM tasks") || it.startsWith("SELECT id, revision") })
            val display = withTimeout(30000) { store.presentationChanges().first() }
            assertEquals(12000, display.size)
            assertTrue(display.all { it.checkpoint?.sourceMetadata == null && it.checkpoint?.albumId == "album-fixture" && it.checkpoint?.phase == TaskPhase.SYNCING })
            val full = (store.get(TaskRef(scope,"h0")) as Outcome.Success).value!!
            assertEquals(metadata, full.checkpoint?.sourceMetadata, "UI projection must not mutate execution data")
            var task = (store.insert(TaskRequest(scope, TaskPayload.Backup(BackupKind.PHOTO_BACKUP,
                "policy", ContentRef("fixture"), "v1", RemotePath("/backup"), "fixture.jpg"), "active")) as Outcome.Success).value
            next(true, false)
            for (state in listOf(TaskState.RUNNING, TaskState.RETRY_SCHEDULED, TaskState.WAITING_NETWORK)) {
                val old = task; task = task.copy(state = state, revision = task.revision + 1)
                assertIs<Outcome.Success<Unit>>(store.update(task, old.revision))
            }
            val paused = task.copy(state = TaskState.PAUSED, revision = task.revision + 1)
            assertIs<Outcome.Success<Unit>>(store.update(paused, task.revision)); task = paused
            next(false, true)
            assertNull(withTimeoutOrNull(200) { events.receive() })
            val resumed = task.copy(state = TaskState.QUEUED, revision = task.revision + 1)
            assertIs<Outcome.Success<Unit>>(store.update(resumed, task.revision))
            next(true, false)
            assertIs<Outcome.Success<Unit>>(store.remove(task.ref)); next(false, true)
        } finally {
            observer?.cancelAndJoin(); db.close()
            File(locations.root.value).deleteRecursively(); File(locations.cache.value).deleteRecursively()
        }
    }
}
