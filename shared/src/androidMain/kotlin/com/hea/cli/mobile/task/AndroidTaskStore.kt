package com.hea.cli.mobile.task

import androidx.room.withTransaction
import com.hea.cli.common.logging.Logger
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.mobile.storage.AccountDatabase
import com.hea.cli.mobile.storage.StoredTask
import com.hea.cli.mobile.storage.androidIo
import com.hea.cli.mobile.storage.retrySqliteBusy
import com.hea.cli.mobile.storage.readOnlySnapshot
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.UUID

class AndroidTaskStore(override val scope: AccountScope, private val database: AccountDatabase,
    private val checkOpen: () -> Unit, private val logger: Logger? = null) : ObservableTaskStore {
    @Volatile private var recovered = false
    private suspend fun recoverPreviousProcess() {
        if (recovered) return
        databaseRetry("recover_process") {
            // Every per-file environment opens a store. A matching process marker is a read,
            // not a reason to acquire a writer transaction for every file/notification lookup.
            if (database.records().get("task-runtime", "process")?.json == PROCESS_INSTANCE) return@databaseRetry
            database.withTransaction {
                val marker = database.records().get("task-runtime", "process")
                if (marker?.json == PROCESS_INSTANCE) return@withTransaction
                val dao = database.tasks()
                for (batch in dao.runningIds().chunked(TASK_CONTENT_BATCH_SIZE)) for (row in dao.byIds(batch)) {
                    val current = TaskJson.decode(row.json, scope)
                    val next = current.copy(state = TaskState.QUEUED, revision = current.revision + 1,
                        attempts = (current.attempts - 1).coerceAtLeast(0), nextAttemptAtEpochMillis = null)
                    dao.compareAndSet(row.id, row.revision, next.revision, next.state.name, TaskJson.encode(next))
                }
                database.records().put(com.hea.cli.mobile.storage.StoredRecord("task-runtime", "process", PROCESS_INSTANCE, System.currentTimeMillis()))
            }
        }
        recovered = true // Only after a successful commit/read; failed recovery is never cached.
    }
    private suspend fun <T> databaseRetry(operation: String, block: suspend () -> T): T = retrySqliteBusy(
        onFailure = { error, retries, retry -> logger?.warn("task.storage_operation_failed", mapOf(
            "operation" to operation, "type" to error.javaClass.simpleName,
            "retries" to retries.toString(), "retrying" to retry.toString())) }, operation = block)
    override suspend fun ready(nowEpochMillis: Long, limit: Int): Outcome<List<TaskRecord>> = androidIo {
        checkOpen(); require(limit > 0); recoverPreviousProcess()
        database.tasks().ready(nowEpochMillis, limit).map { TaskJson.decode(it.json, scope) }
    }
    override suspend fun nextReadyAt(): Outcome<Long?> = androidIo {
        checkOpen(); recoverPreviousProcess(); database.tasks().nextReadyAt()
    }
    override suspend fun resumePhotoBackupQueue(): Outcome<Unit> = androidIo {
        checkOpen(); recoverPreviousProcess()
        database.tasks().resumePhotoBackup(PHOTO_BACKUP_RESUME_STATES.map { it.name })
        Unit
    }
    override suspend fun list(page: PageRequest, states: Set<TaskState>): Outcome<Page<TaskRecord>> = androidIo {
        checkOpen()
        // Filtering is persisted and deterministic; UI does not cap the source collection.
        val names = states.map { it.name }
        database.withTransaction {
            val dao = database.tasks()
            val records = dao.page(names, states.isEmpty(), page.perPage, (page.page.toLong() - 1) * page.perPage)
            Page(records.map { TaskJson.decode(it.json, scope) }, page.page, page.perPage, dao.count(names, states.isEmpty()))
        }
    }
    override suspend fun get(ref: TaskRef): Outcome<TaskRecord?> = androidIo {
        checkOpen(); require(ref.scope == scope)
        recoverPreviousProcess()
        database.tasks().get(ref.id)?.let { TaskJson.decode(it.json, scope) }
    }
    suspend fun recordingDownload(id: String): RecordingAttempt = recordingAttempt(id) { lower, upper ->
        checkOpen()
        database.tasks().latestRecordingDownload(lower, upper)?.let { TaskJson.decode(it.json, scope) }
    }

    override suspend fun insert(request: TaskRequest): Outcome<TaskRecord> = androidIo {
        checkOpen(); require(request.scope == scope)
        recoverPreviousProcess()
        retrySqliteBusy(onFailure = { error, retries, retry ->
            logger?.warn("task.insert_failed", mapOf("type" to error.javaClass.simpleName,
                "retries" to retries.toString(), "retrying" to retry.toString()))
        }) { database.withTransaction {
            val dao = database.tasks()
            dao.deduplicated(request.idempotencyKey)?.let { return@withTransaction TaskJson.decode(it.json, scope) }
            val record = TaskRecord(TaskRef(scope, UUID.randomUUID().toString()), request, TaskState.QUEUED, 0)
            dao.insert(StoredTask(record.ref.id, request.idempotencyKey, record.state.name, 0, TaskJson.encode(record)))
            TaskJson.decode(requireNotNull(dao.deduplicated(request.idempotencyKey)).json, scope)
        } }
    }
    override suspend fun update(record: TaskRecord, expectedRevision: Long): Outcome<Unit> {
        val result = androidIo {
            checkOpen(); require(record.ref.scope == scope && record.revision == expectedRevision + 1)
            val json = TaskJson.encode(record)
            retrySqliteBusy(onFailure = { error, retries, retry ->
                // No SQL, message or record content: these can contain private media metadata.
                logger?.warn("task.storage_write_failed", mapOf("taskId" to record.ref.id,
                    "expectedRevision" to expectedRevision.toString(), "type" to error.javaClass.simpleName,
                    "retries" to retries.toString(), "retrying" to retry.toString()))
            }) {
                checkOpen()
                database.tasks().compareAndSet(record.ref.id, expectedRevision, record.revision, record.state.name, json)
            }
        }
        return when (result) {
            is Outcome.Failure -> result
            is Outcome.Success -> if (result.value == 1) Outcome.Success(Unit) else Outcome.Failure(ProtocolFailure.Conflict)
        }
    }
    suspend fun updatePendingBackupConcurrency(policyId: String, maximum: Int): Outcome<Unit> = androidIo {
        checkOpen(); require(maximum > 0)
        database.tasks().updatePendingBackupConcurrency(policyId, maximum)
        Unit
    }
    override suspend fun resumePhotoBackup(): Outcome<List<TaskRecord>> = androidIo {
        checkOpen()
        recoverPreviousProcess()
        database.withTransaction {
            val dao = database.tasks()
            val states = PHOTO_BACKUP_RESUME_STATES.map { it.name }
            val ids = dao.photoBackupControlIds(states)
            dao.resumePhotoBackup(states)
            // A previous wakeup may have been lost to process death/OS backoff.
            // Already-QUEUED tasks still need one account wakeup, without decoding the whole queue.
            if (ids.isEmpty()) listOfNotNull(dao.queuedPhotoBackupWakeup()?.let { TaskJson.decode(it.json, scope) })
            else ids.chunked(TASK_CONTENT_BATCH_SIZE).flatMap { batch -> dao.byIds(batch).map { TaskJson.decode(it.json, scope) } }
        }
    }
    override suspend fun stopPhotoBackup(target: TaskState): Outcome<List<TaskRef>> = androidIo {
        checkOpen()
        val states = photoBackupStopStates(target).map { it.name }
        database.withTransaction {
            val dao = database.tasks()
            val refs = dao.photoBackupControlIds(states).map { TaskRef(scope, it) }
            // One atomic update/invalidation, including JSON and revision; old workers lose their CAS.
            dao.stopPhotoBackup(states, target.name)
            refs
        }
    }
    override suspend fun remove(ref: TaskRef): Outcome<Unit> = androidIo { checkOpen(); require(ref.scope == scope); database.tasks().delete(ref.id) }
    suspend fun removeTaskHistory(refs: List<TaskRef>): Outcome<Unit> = androidIo {
        checkOpen()
        require(refs.all { it.scope == scope })
        database.withTransaction {
            refs.map { it.id }.distinct().chunked(TASK_CONTENT_BATCH_SIZE).forEach {
                database.tasks().removeTaskHistory(it)
            }
        }
    }
    suspend fun backupProgress(): BackupProgress = databaseRetry("notification_counts") {
        checkOpen()
        BackupProgress.fromStates(database.tasks().photoTransferStates().map(TaskState::valueOf))
    }
    /** Queue-drain checkpoints need one scalar, never all historical photo metadata. */
    fun observePendingPhotos(): Flow<Boolean> = database.tasks().observePendingPhotos()
        .distinctUntilChanged().map { checkOpen(); it }

    /** Display-only records; commands must reload the full persisted record by TaskRef. */
    fun presentationChanges(): Flow<List<TaskRecord>> = observeChanges(presentation = true)
    override fun changes(): Flow<List<TaskRecord>> = observeChanges(presentation = false)
    private fun observeChanges(presentation: Boolean): Flow<List<TaskRecord>> = flow {
        // Keep only decoded records per collector. Invalidation reads lightweight
        // versions, not every historical media snapshot on every checkpoint.
        var decoded = emptyMap<String, TaskRecord>()
        database.invalidationTracker.createFlow("tasks").conflate().collect {
            checkOpen()
            val observerContext = currentCoroutineContext()
            // Versions and content must belong to one committed snapshot. Decode
            // outside the transaction; no UI work holds the database writer.
            val (versions, changed) = databaseRetry("observe_snapshot") { database.readOnlySnapshot {
                val dao = database.tasks()
                val versions = dao.snapshotVersions()
                val ids = versions.filter { decoded[it.id]?.revision != it.revision }.map { it.id }
                versions to ids.chunked(TASK_CONTENT_BATCH_SIZE).flatMap {
                    observerContext.ensureActive(); checkOpen()
                    if (presentation) dao.snapshotPresentationRows(it) else dao.snapshotRows(it)
                }
            } }
            val updates = changed.associate { it.id to TaskJson.decode(it.json, scope) }
            val next = HashMap<String, TaskRecord>(versions.size)
            val records = versions.map { version ->
                requireNotNull(updates[version.id] ?: decoded[version.id]).also { next[version.id] = it }
            }
            decoded = next
            emit(records)
        }
    }.flowOn(Dispatchers.Default)
    private companion object {
        val PROCESS_INSTANCE = UUID.randomUUID().toString()
        // Bound both SQLite bind count and batches of potentially large metadata.
        const val TASK_CONTENT_BATCH_SIZE = 16
    }
    override fun observe(ref: TaskRef): Flow<TaskRecord?> {
        require(ref.scope == scope)
        return database.tasks().observeOne(ref.id).distinctUntilChanged { old, new ->
            old?.revision == new?.revision
        }.map { checkOpen(); it?.let { row -> TaskJson.decode(row.json, scope) } }
    }
    override fun observeState(ref: TaskRef): Flow<TaskState?> {
        require(ref.scope == scope)
        return database.tasks().observeState(ref.id).distinctUntilChanged().map {
            checkOpen(); it?.let(TaskState::valueOf)
        }
    }
}
