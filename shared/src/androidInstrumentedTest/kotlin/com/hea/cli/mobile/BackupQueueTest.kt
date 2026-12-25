package com.hea.cli.mobile

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.common.scope.*
import com.hea.cli.fs.ContentRef
import com.hea.cli.mobile.storage.*
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import androidx.room.withTransaction
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import kotlin.test.*

@RunWith(AndroidJUnit4::class)
class BackupQueueTest {
    @Test fun stateObservationIgnoresProgressAndStillStopsOnPauseAndRemoval() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = AccountScope(ServerIdentity("state-observer-${UUID.randomUUID()}"), "user")
        val locations = (AndroidPlatformStorage(context).locate(scope) as Outcome.Success).value
        val db = AccountDatabase.open(context, locations)
        val store = AndroidTaskStore(scope, db, checkOpen = {})
        var observer: Job? = null
        try {
            var task = (store.insert(TaskRequest(scope, TaskPayload.Backup(BackupKind.PHOTO_BACKUP,
                "policy", ContentRef("source"), "r1", RemotePath("/backup"), "photo.jpg"), "state-test")) as Outcome.Success).value
            task = task.copy(state = TaskState.RUNNING, revision = task.revision + 1)
            assertIs<Outcome.Success<Unit>>(store.update(task, task.revision - 1))
            val states = Channel<TaskState?>(Channel.UNLIMITED)
            observer = launch { store.observeState(task.ref).collect { states.send(it) } }
            assertEquals(TaskState.RUNNING, withTimeout(15000) { states.receive() })
            repeat(16) { index ->
                task = task.copy(revision = task.revision + 1, progress = TransferProgress(index.toLong(), 100))
                assertIs<Outcome.Success<Unit>>(store.update(task, task.revision - 1))
            }
            task = task.copy(state = TaskState.PAUSED, revision = task.revision + 1)
            assertIs<Outcome.Success<Unit>>(store.update(task, task.revision - 1))
            assertEquals(TaskState.PAUSED, withTimeout(15000) { states.receive() })
            assertIs<Outcome.Success<Unit>>(store.remove(task.ref))
            assertNull(withTimeout(15000) { states.receive() })
        } finally {
            observer?.cancelAndJoin();db.close()
            File(locations.root.value).deleteRecursively();File(locations.cache.value).deleteRecursively()
        }
    }
    @Test fun thousandTaskObservationKeepsChangesRemovalsAndIndependentCollectors() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = AccountScope(ServerIdentity("backup-observer-${UUID.randomUUID()}"), "user")
        val locations = (AndroidPlatformStorage(context).locate(scope) as Outcome.Success).value
        val db = AccountDatabase.open(context, locations)
        val store = AndroidTaskStore(scope, db, checkOpen = {})
        var observer: Job? = null
        try {
            db.withTransaction {
                repeat(1012) { index ->
                    val id = "media-$index"
                    val row = TaskRecord(TaskRef(scope, id), TaskRequest(scope,
                        TaskPayload.Backup(BackupKind.PHOTO_BACKUP, "policy", ContentRef(id), "r1", RemotePath("/backup"), "$id.jpg"), id), TaskState.QUEUED, 0)
                    db.tasks().insert(StoredTask(id, id, row.state.name, 0, TaskJson.encode(row)))
                }
            }
            val emissions = Channel<List<TaskRecord>>(Channel.UNLIMITED)
            observer = launch { store.changes().collect { emissions.send(it) } }
            suspend fun matching(predicate: (List<TaskRecord>) -> Boolean): List<TaskRecord> = withTimeout(15000) {
                var rows = emissions.receive()
                while (!predicate(rows)) rows = emissions.receive()
                rows
            }
            val initial = matching { it.size == 1012 }
            val changed = initial.first().copy(state = TaskState.RUNNING, revision = 1,
                progress = TransferProgress(4096, 8192, 1024))
            assertIs<Outcome.Success<Unit>>(store.update(changed, 0))
            val progress = matching { it.first().revision == 1L }
            assertEquals(changed, progress.first())
            assertSame(initial[1], progress[1])
            assertIs<Outcome.Success<Unit>>(store.remove(initial[1].ref))
            val removed = matching { it.size == 1011 }
            assertFalse(removed.any { it.ref == initial[1].ref })
            // A later observer must see current storage, without another
            // collector's cache or an omitted unchanged row.
            assertEquals(removed, withTimeout(15000) { store.changes().first() })
        } finally {
            observer?.cancelAndJoin()
            db.close()
            File(locations.root.value).deleteRecursively()
            File(locations.cache.value).deleteRecursively()
        }
    }
    @Test fun aggregateUsesLatestRepairAndExcludesOrdinaryTransfers() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = AccountScope(ServerIdentity("backup-summary-${UUID.randomUUID()}"), "user")
        val locations = (AndroidPlatformStorage(context).locate(scope) as Outcome.Success).value
        val db = AccountDatabase.open(context, locations)
        try {
            suspend fun insert(id: String, source: String, state: TaskState, upload: Boolean = false) {
                val payload = if(upload) TaskPayload.Upload(ContentRef(source), RemotePath("/backup"), "a.jpg") else
                    TaskPayload.Backup(BackupKind.PHOTO_BACKUP, "policy", ContentRef(source), "r1", RemotePath("/backup"), "a.jpg")
                val record = TaskRecord(TaskRef(scope, id), TaskRequest(scope, payload, id), state, 0)
                db.tasks().insert(StoredTask(id, id, state.name, 0, TaskJson.encode(record)))
            }
            insert("old", "a", TaskState.SUCCEEDED)
            insert("repair", "a", TaskState.RUNNING)
            insert("b", "b", TaskState.SUCCEEDED)
            insert("upload", "c", TaskState.SUCCEEDED, true)
            val removed = TaskRecord(TaskRef(scope, "removed"), TaskRequest(scope,
                TaskPayload.Backup(BackupKind.PHOTO_BACKUP, "policy", ContentRef("deleted"), "r1", RemotePath("/backup"), "deleted.jpg"), "removed"),
                TaskState.SUCCEEDED, 0, failureCode = BACKUP_SOURCE_REMOVED)
            db.tasks().insert(StoredTask("removed", "removed", removed.state.name, 0, TaskJson.encode(removed)))
            assertEquals(BackupProgress(2,1,0,1,0), BackupProgress.fromStates(db.tasks().photoTransferStates().map(TaskState::valueOf)))
            db.tasks().delete("removed")
            val states = db.tasks().photoBackupStates().map(TaskState::valueOf)
            assertEquals(BackupProgress(2,1,0,1,0), BackupProgress.fromStates(states))
            assertEquals(setOf("old","repair","b"), db.tasks().photoBackupIds().toSet())
        } finally { db.close(); File(locations.root.value).deleteRecursively(); File(locations.cache.value).deleteRecursively() }
    }
    @Test fun bulkStopIsAtomicPreservesCheckpointsAndRejectsStaleWorkers() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = AccountScope(ServerIdentity("backup-stop-${UUID.randomUUID()}"), "user")
        val locations = (AndroidPlatformStorage(context).locate(scope) as Outcome.Success).value
        val db = AccountDatabase.open(context, locations)
        val store = AndroidTaskStore(scope, db, checkOpen = {})
        try {
            // Establish this process before injecting current-process RUNNING fixtures.
            // Otherwise the first get() legitimately recovers them as an old process's work.
            assertNull((store.get(TaskRef(scope, "initialize-process")) as Outcome.Success).value)
            val original = (0 until 1012).map { index ->
                val id = "media-$index"
                TaskRecord(TaskRef(scope, id), TaskRequest(scope,
                    TaskPayload.Backup(BackupKind.PHOTO_BACKUP, "policy", ContentRef(id), "r1", RemotePath("/backup"), "$id.jpg"), id),
                    if (index == 0) TaskState.RUNNING else TaskState.QUEUED, 7,
                    checkpoint = TaskCheckpoint(128, transferId = "upload-$index"), nextAttemptAtEpochMillis = 1234)
            }
            val manual = original.first().copy(ref = TaskRef(scope, "manual"), request = TaskRequest(scope,
                TaskPayload.Upload(ContentRef("manual"), RemotePath("/backup"), "manual.jpg"), "manual"))
            db.withTransaction {
                (original + manual).forEach { row -> db.tasks().insert(StoredTask(row.ref.id, row.request.idempotencyKey, row.state.name, row.revision, TaskJson.encode(row))) }
            }
            assertEquals(original.size, (store.stopPhotoBackup(TaskState.PAUSED) as Outcome.Success).value.size)
            original.forEach { before ->
                val after = (store.get(before.ref) as Outcome.Success).value!!
                assertEquals(before.copy(state = TaskState.PAUSED, revision = 8, nextAttemptAtEpochMillis = null), after)
            }
            assertEquals(manual, (store.get(manual.ref) as Outcome.Success).value)
            assertEquals(Outcome.Failure(ProtocolFailure.Conflict), store.update(original.first().copy(revision = 8), 7))
            // A retry of the same command must not invalidate checkpoints again.
            store.stopPhotoBackup(TaskState.PAUSED)
            assertEquals(8L, (store.get(original.first().ref) as Outcome.Success).value!!.revision)
        } finally { db.close(); File(locations.root.value).deleteRecursively(); File(locations.cache.value).deleteRecursively() }
    }
}
