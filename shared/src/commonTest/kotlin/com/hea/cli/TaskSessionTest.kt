package com.hea.cli

import com.hea.cli.common.content.LocalContentRef
import com.hea.cli.common.scope.*
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class TaskSessionTest {
    private val scope = AccountScope(ServerIdentity("nas-a"), "user")
    private fun record(id: Int, state: TaskState) = TaskRecord(TaskRef(scope, "$id"),
        TaskRequest(scope, TaskPayload.Upload(LocalContentRef("photo-$id"), RemotePath("/photos"), "$id.jpg"), "$id"),
        state, revision = 2, checkpoint = TaskCheckpoint(128, transferId = "upload-$id"), nextAttemptAtEpochMillis = 1234)

    @Test fun compactEnqueueKeepsTasksSchedulingAndFailureEvidence() = runTest {
        val backing = Store(emptyList())
        var inserted = 0; var scheduled = 0; var allowed = true; var scheduleFailure = false
        val events = mutableListOf<com.hea.cli.common.logging.LogEvent>()
        val store = object : ObservableTaskStore by backing {
            override suspend fun insert(request: TaskRequest): Outcome<TaskRecord> {
                val row = record(inserted++, TaskState.QUEUED).copy(request = request)
                backing.records[row.ref.id] = row
                return Outcome.Success(row)
            }
        }
        val scheduler = object : TaskScheduler {
            override suspend fun schedule(record: TaskRecord, userInitiated: Boolean): Outcome<Unit> {
                scheduled++
                return if(scheduleFailure) Outcome.Failure(ProtocolFailure.Unavailable) else Outcome.Success(Unit)
            }
            override suspend fun cancel(ref: TaskRef) = Outcome.Success(Unit)
        }
        val center = DefaultTaskCenter(store, scheduler, notices(mutableListOf()),
            com.hea.cli.common.logging.Logger("test", com.hea.cli.common.logging.LogSink { events += it }), { allowed })
        repeat(1000) { assertIs<Outcome.Success<TaskRecord>>(center.enqueue(record(it,TaskState.QUEUED).request)) }
        assertEquals(1000, backing.records.size); assertEquals(1000, scheduled)
        assertEquals(1000, events.size); assertTrue(events.all { it.event == "task.enqueued" })
        assertEquals(1000, events.map { it.fields["taskId"] }.toSet().size)
        val photo = record(1000,TaskState.QUEUED).request.copy(idempotencyKey = "append:sample",
            payload = TaskPayload.Backup(BackupKind.PHOTO_BACKUP, "p", LocalContentRef("sample"), "1", RemotePath("/photos"), "sample.jpg"))
        assertIs<Outcome.Success<TaskRecord>>(center.enqueue(photo))
        assertEquals(1001, scheduled)
        assertEquals(1000, events.size)
        allowed = false
        assertIs<Outcome.Failure>(center.enqueue(record(1001,TaskState.QUEUED).request))
        assertEquals("task.enqueue.failed",events.last().event)
        assertEquals("unauthenticated",events.last().fields["code"])
        assertEquals(1001, inserted)
        allowed = true; scheduleFailure = true
        assertIs<Outcome.Failure>(center.enqueue(record(1002,TaskState.QUEUED).request))
        assertTrue(events.any { it.event == "task.schedule_failed" && it.fields["taskId"] == "1001" })
        assertFalse(events.any { it.event == "task.enqueue.completed" })
    }

    @Test fun logoutPausesEveryPageAndPreservesCheckpointsAndResults() = runTest {
        val active = listOf(TaskState.RUNNING, TaskState.QUEUED, TaskState.WAITING_NETWORK,
            TaskState.WAITING_PERMISSION, TaskState.WAITING_AUTHENTICATION, TaskState.RETRY_SCHEDULED)
        val original = (0 until 230).map { record(it, active[it % active.size]) } +
            listOf(record(230, TaskState.SUCCEEDED), record(231, TaskState.FAILED), record(232, TaskState.CANCELLED))
        val store = Store(original)
        val published = mutableListOf<TaskRecord>()
        assertIs<Outcome.Success<Unit>>(pauseSessionTasks(store, notices(published)))
        original.forEach { before ->
            val after = store.records.getValue(before.ref.id)
            assertEquals(before.checkpoint, after.checkpoint)
            assertEquals(before.request, after.request)
            if (before.state in active) {
                assertEquals(TaskState.PAUSED, after.state)
                assertNull(after.nextAttemptAtEpochMillis)
                assertEquals("account_session_stopped", after.failureCode)
            } else assertEquals(before, after)
        }
        assertEquals(230, published.size)
    }

    @Test fun inactiveSessionCannotEnqueueOrResumeFromNotification() = runTest {
        val paused = record(1, TaskState.PAUSED)
        val store = Store(listOf(paused))
        var allowed = false
        var scheduled = 0
        val scheduler = object : TaskScheduler {
            override suspend fun schedule(record: TaskRecord, userInitiated: Boolean): Outcome<Unit> { scheduled++; return Outcome.Success(Unit) }
            override suspend fun cancel(ref: TaskRef) = Outcome.Success(Unit)
        }
        val center = DefaultTaskCenter(store, scheduler, notices(mutableListOf()), canExecute = { allowed })
        assertIs<Outcome.Failure>(center.enqueue(record(2, TaskState.QUEUED).request))
        assertIs<Outcome.Failure>(center.resume(paused.ref))
        assertEquals(0, scheduled)
        assertEquals(1, store.records.size)
        allowed = true
        // Logging in alone has no effect; only this explicit resume schedules it.
        assertEquals(TaskState.PAUSED, store.records.getValue("1").state)
        assertIs<Outcome.Success<Unit>>(center.resume(paused.ref))
        assertEquals(1, scheduled)
        assertEquals(paused.checkpoint, store.records.getValue("1").checkpoint)
    }

    @Test fun automaticBackupCanDetectSessionStoppedMetadataWork() = runTest {
        val original = record(1, TaskState.WAITING_NETWORK)
        val task = original.copy(request = original.request.copy(payload = TaskPayload.AlbumMetadataBackup("policy", "album", "revision")))
        val store = Store(listOf(task))
        assertIs<Outcome.Success<Unit>>(pauseSessionTasks(store, notices(mutableListOf())))
        assertEquals(Outcome.Success(true), hasSessionPausedBackup(store))
        store.records["1"] = store.records.getValue("1").copy(state = TaskState.CANCELLED)
        assertEquals(Outcome.Success(false), hasSessionPausedBackup(store))
    }

    @Test fun backupControlsCoverEveryPageWithoutTouchingManualTransfers() = runTest {
        val original = (0 until 230).map { id ->
            val row = record(id, TaskState.RUNNING)
            row.copy(request = row.request.copy(payload = TaskPayload.Backup(BackupKind.PHOTO_BACKUP, "p", LocalContentRef("photo-$id"), "1", RemotePath("/photos"), "$id.jpg")))
        } + record(999, TaskState.RUNNING)
        val store = Store(original)
        val scheduler = object : TaskScheduler {
            override suspend fun schedule(record: TaskRecord, userInitiated: Boolean) = Outcome.Success(Unit)
            override suspend fun cancel(ref: TaskRef) = Outcome.Success(Unit)
        }
        val center = DefaultTaskCenter(store, scheduler, notices(mutableListOf()))
        assertIs<Outcome.Success<Unit>>(controlPhotoBackup(center, "pause"))
        assertEquals(230, store.records.values.count { it.state == TaskState.PAUSED })
        assertEquals(TaskState.RUNNING, store.records.getValue("999").state)
        assertIs<Outcome.Success<Unit>>(controlPhotoBackup(center, "resume"))
        assertEquals(230, store.records.values.count { it.state == TaskState.QUEUED })
        assertIs<Outcome.Success<Unit>>(controlPhotoBackup(center, "cancel"))
        assertEquals(230, store.records.values.count { it.state == TaskState.CANCELLED })
        original.forEach { assertEquals(it.checkpoint, store.records.getValue(it.ref.id).checkpoint) }
    }

    @Test fun bulkPausePersistsEveryIntentBeforeWaitingForScheduler() = runTest {
        fun backup(id: Int, state: TaskState): TaskRecord {
            val row = record(id, state)
            return row.copy(request = row.request.copy(payload = TaskPayload.Backup(
                BackupKind.PHOTO_BACKUP, "p", LocalContentRef("photo-$id"), "1", RemotePath("/photos"), "$id.jpg")))
        }
        val original = (0 until 1012).map { backup(it, TaskState.QUEUED) } + backup(2000, TaskState.RUNNING)
        val store = Store(original)
        val cancelled = mutableListOf<String>()
        val scheduler = object : TaskScheduler {
            override suspend fun schedule(record: TaskRecord, userInitiated: Boolean) = Outcome.Success(Unit)
            override suspend fun cancel(ref: TaskRef): Outcome<Unit> {
                assertTrue(store.records.values.all { it.state == TaskState.PAUSED }, "All intents must precede the first scheduler wait")
                cancelled += ref.id
                return Outcome.Success(Unit)
            }
        }
        val notices = object : TaskNotifications {
            override suspend fun publish(record: TaskRecord) {
                assertTrue(record.ref.id in cancelled, "Scheduler must stop before potentially slow notification")

            }
            override suspend fun remove(ref: TaskRef) = Unit
        }
        assertIs<Outcome.Success<Unit>>(controlPhotoBackup(DefaultTaskCenter(store, scheduler, notices), "pause"))
        assertEquals(original.size, cancelled.distinct().size)
        assertTrue(store.records.values.all { it.state == TaskState.PAUSED })
        original.forEach { assertEquals(it.checkpoint, store.records.getValue(it.ref.id).checkpoint) }
    }

    private fun notices(published: MutableList<TaskRecord>) = object : TaskNotifications {
        override suspend fun publish(record: TaskRecord) { published.add(record) }
        override suspend fun remove(ref: TaskRef) = Unit
    }
    private inner class Store(initial: List<TaskRecord>) : ObservableTaskStore {
        override val scope = this@TaskSessionTest.scope
        val records = initial.associateBy { it.ref.id }.toMutableMap()
        override suspend fun list(page: PageRequest, states: Set<TaskState>): Outcome<Page<TaskRecord>> {
            val filtered = records.values.filter { states.isEmpty() || it.state in states }
            return Outcome.Success(Page(filtered.drop((page.page - 1) * page.perPage).take(page.perPage), page.page, page.perPage))
        }
        override suspend fun get(ref: TaskRef) = Outcome.Success(records[ref.id])
        override suspend fun insert(request: TaskRequest): Outcome<TaskRecord> = error("unauthorized insertion")
        override suspend fun update(record: TaskRecord, expectedRevision: Long): Outcome<Unit> {
            if (records[record.ref.id]?.revision != expectedRevision) return Outcome.Failure(ProtocolFailure.Conflict)
            records[record.ref.id] = record
            return Outcome.Success(Unit)
        }
        override suspend fun remove(ref: TaskRef): Outcome<Unit> { records.remove(ref.id); return Outcome.Success(Unit) }
        override fun changes() = flowOf(records.values.toList())
    }
}
