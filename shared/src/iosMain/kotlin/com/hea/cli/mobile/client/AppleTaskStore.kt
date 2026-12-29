@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hea.cli.mobile.client

import androidx.room.*
import androidx.sqlite.driver.NativeSQLiteDriver
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import platform.Foundation.*

@Entity(
    tableName = "tasks",
    indices = [Index(value = ["dedup"], unique = true), Index(value = ["state", "nextAt"])],
)
internal data class AppleTaskRow(
    @PrimaryKey val id: String,
    val dedup: String,
    val state: String,
    val revision: Long,
    val nextAt: Long?,
    val json: String,
)

internal data class AppleTaskPage(val rows: List<AppleTaskRow>, val count: Long)

@Dao
internal interface AppleTaskDao {
    @Query("SELECT * FROM tasks WHERE id=:id") suspend fun get(id: String): AppleTaskRow?

    @Query("SELECT * FROM tasks WHERE dedup=:key") suspend fun byDedup(key: String): AppleTaskRow?

    @Query("SELECT * FROM tasks WHERE dedup >= :start AND dedup < :end ORDER BY dedup DESC LIMIT 1")
    suspend fun latestRecording(start: String, end: String): AppleTaskRow?

    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insert(row: AppleTaskRow): Long

    @Transaction
    suspend fun insertOnce(row: AppleTaskRow): AppleTaskRow {
        insert(row)
        return requireNotNull(byDedup(row.dedup))
    }

    @Query(
        "UPDATE tasks SET state=:state, revision=:next, nextAt=:nextAt, json=:json WHERE id=:id AND revision=:expected AND dedup=:dedup"
    )
    suspend fun compareAndSet(
        id: String,
        dedup: String,
        expected: Long,
        next: Long,
        state: String,
        nextAt: Long?,
        json: String,
    ): Int

    @Query("DELETE FROM tasks WHERE id=:id") suspend fun remove(id: String)

    @Query("DELETE FROM tasks WHERE id IN (:ids) AND state IN ('SUCCEEDED','FAILED','CANCELLED') AND (:state = '' OR state=:state)")
    suspend fun removeHistoryBatch(ids: List<String>, state: String)

    @Transaction
    suspend fun removeHistory(ids: List<String>, state: String) {
        ids.distinct().chunked(400).forEach { removeHistoryBatch(it, state) }
    }

    @Query(
        "SELECT * FROM tasks WHERE (:allStates OR state IN (:states)) ORDER BY rowid DESC LIMIT :limit OFFSET :offset"
    )
    suspend fun page(
        states: List<String>,
        allStates: Boolean,
        limit: Int,
        offset: Long,
    ): List<AppleTaskRow>

    @Query("SELECT EXISTS(SELECT 1 FROM tasks WHERE state = 'FAILED' LIMIT 1)")
    suspend fun hasFailures(): Boolean

    @Query("SELECT COUNT(*) FROM tasks WHERE (:allStates OR state IN (:states))")
    suspend fun count(states: List<String>, allStates: Boolean): Long

    @Transaction
    suspend fun snapshot(states: List<String>, limit: Int, offset: Long): AppleTaskPage =
        AppleTaskPage(
            page(states, states.isEmpty(), limit, offset),
            count(states, states.isEmpty()),
        )

    @Query(
        "SELECT * FROM tasks WHERE state IN ('QUEUED','RETRY_SCHEDULED','WAITING_NETWORK') AND COALESCE(nextAt,0)<=:now ORDER BY COALESCE(nextAt,0),rowid LIMIT :limit"
    )
    suspend fun ready(now: Long, limit: Int): List<AppleTaskRow>

    @Query(
        "SELECT MIN(COALESCE(nextAt,0)) FROM tasks WHERE state IN ('QUEUED','RETRY_SCHEDULED','WAITING_NETWORK')"
    )
    suspend fun nextReadyAt(): Long?

    @Query("""UPDATE tasks SET revision=revision+1, nextAt=NULL,
        json=json_set(json,'$.revision',revision+1,'$.next',NULL)
        WHERE state='WAITING_NETWORK' AND nextAt IS NOT NULL
        AND ((json_extract(json,'$.payload.type')='backup' AND json_extract(json,'$.payload.kind')='PHOTO_BACKUP')
             OR json_extract(json,'$.payload.type')='album')""")
    suspend fun recheckPhotoNetwork(): Int

    @Query("SELECT state FROM tasks WHERE id=:id") fun observeState(id: String): Flow<String?>

    @Query("SELECT * FROM tasks WHERE id=:id") fun observeOne(id: String): Flow<AppleTaskRow?>

    @Query("SELECT * FROM tasks ORDER BY rowid DESC") fun observeAll(): Flow<List<AppleTaskRow>>
}

@Database(entities = [AppleTaskRow::class], version = 1, exportSchema = false)
@ConstructedBy(AppleTaskDatabaseConstructor::class)
internal abstract class AppleTaskDatabase : RoomDatabase() {
    abstract fun tasks(): AppleTaskDao
}

@Suppress("NO_ACTUAL_FOR_EXPECT")
internal expect object AppleTaskDatabaseConstructor : RoomDatabaseConstructor<AppleTaskDatabase> {
    override fun initialize(): AppleTaskDatabase
}

/**
 * One Room database per stable account, using Apple's system SQLite, not bundled SQLite. Storage
 * ownership is independent of the network session so cancelled executors can persist cleanup.
 * Callers close only after executors and their state observers have quiesced.
 */
internal class AppleTaskStore
private constructor(override val scope: AccountScope, durable: String) : ObservableTaskStore {
    companion object {
        suspend fun open(scope: AccountScope, durable: String): AppleTaskStore {
            var created: AppleTaskStore? = null
            try {
                withContext(Dispatchers.Default) { created = AppleTaskStore(scope, durable) }
                currentCoroutineContext().ensureActive()
                return requireNotNull(created)
            } catch (error: Throwable) {
                withContext(NonCancellable) { created?.close() }
                throw error
            }
        }
    }

    private class CorruptRecord : Exception()

    private val identity = AppleIO.json(listOf(scope.server.deviceId, scope.userId))
    private val root = "$durable/accounts/${sha256(identity.bytesArray())}"
    private var closed = false
    private val database: AppleTaskDatabase

    init {
        AppleIO.mkdir(root)
        val manifest = "$root/scope.json"
        val saved = NSData.dataWithContentsOfFile(manifest)
        require(saved == null || saved.bytesArray().contentEquals(identity.bytesArray())) {
            "scope_mismatch"
        }
        if (saved == null && !identity.writeToFile(manifest, true)) fail("storage_write_failed")
        if (!NSURL.fileURLWithPath(root).setResourceValue(true, NSURLIsExcludedFromBackupKey, null))
            fail("storage_write_failed")
        // New database, WAL and SHM inherit this protection; reapply it to existing files too.
        for (path in
            listOf(
                root,
                "$root/account.sqlite",
                "$root/account.sqlite-wal",
                "$root/account.sqlite-shm",
            )) {
            if (
                NSFileManager.defaultManager.fileExistsAtPath(path) &&
                    !NSFileManager.defaultManager.setAttributes(
                        mapOf(
                            NSFileProtectionKey to
                                NSFileProtectionCompleteUntilFirstUserAuthentication
                        ),
                        path,
                        null,
                    )
            )
                fail("storage_write_failed")
        }
        database =
            Room.databaseBuilder<AppleTaskDatabase>(name = "$root/account.sqlite")
                .setDriver(NativeSQLiteDriver())
                .setQueryCoroutineContext(Dispatchers.Default)
                .build()
    }

    private val dao
        get() = database.tasks()

    private fun checkOpen() {
        check(!closed) { "session_closed" }
    }

    private fun checkScope(ref: TaskRef) {
        checkOpen()
        require(ref.scope == scope)
    }

    private fun decode(row: AppleTaskRow): TaskRecord =
        try {
            TaskRecordCodec.decode(row.json, scope).also {
                require(
                    it.ref.id == row.id &&
                        it.revision == row.revision &&
                        it.state.name == row.state &&
                        it.request.idempotencyKey == row.dedup &&
                        it.nextAttemptAtEpochMillis == row.nextAt
                )
            }
        } catch (_: Exception) {
            throw CorruptRecord()
        }

    private suspend fun <T> attempt(block: suspend () -> T): Outcome<T> =
        try {
            checkOpen()
            Outcome.Success(block())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: CorruptRecord) {
            Outcome.Failure(ProtocolFailure.InvalidResponse("task_store_corrupt"))
        } catch (_: IllegalArgumentException) {
            Outcome.Failure(ProtocolFailure.InvalidInput)
        } catch (_: Exception) {
            Outcome.Failure(ProtocolFailure.Unavailable)
        }

    override suspend fun list(
        page: PageRequest,
        states: Set<TaskState>,
    ): Outcome<Page<TaskRecord>> = attempt {
        require(page.perPage <= 200)
        val snapshot =
            dao.snapshot(
                states.map { it.name },
                page.perPage,
                (page.page.toLong() - 1) * page.perPage,
            )
        Page(snapshot.rows.map(::decode), page.page, page.perPage, snapshot.count)
    }

    suspend fun recordingDownload(id: String): RecordingAttempt = recordingAttempt(id) { lower, upper ->
        checkOpen()
        dao.latestRecording(lower, upper)?.let(::decode)
    }

    override suspend fun get(ref: TaskRef): Outcome<TaskRecord?> = attempt {
        checkScope(ref)
        dao.get(ref.id)?.let(::decode)
    }

    override suspend fun insert(request: TaskRequest): Outcome<TaskRecord> = attempt {
        require(request.scope == scope)
        val record = TaskRecord(TaskRef(scope, uuid()), request, TaskState.QUEUED, 0)
        decode(
            dao.insertOnce(
                AppleTaskRow(
                    record.ref.id,
                    request.idempotencyKey,
                    record.state.name,
                    0,
                    null,
                    TaskRecordCodec.encode(record),
                )
            )
        )
    }

    override suspend fun update(record: TaskRecord, expectedRevision: Long): Outcome<Unit> {
        val result = attempt {
            checkScope(record.ref)
            require(record.revision == expectedRevision + 1)
            dao.compareAndSet(
                record.ref.id,
                record.request.idempotencyKey,
                expectedRevision,
                record.revision,
                record.state.name,
                record.nextAttemptAtEpochMillis,
                TaskRecordCodec.encode(record),
            )
        }
        return when (result) {
            is Outcome.Failure -> result
            is Outcome.Success ->
                if (result.value == 1) Outcome.Success(Unit)
                else Outcome.Failure(ProtocolFailure.Conflict)
        }
    }

    suspend fun removeHistory(ids: List<String>, state: String): Outcome<Unit> = attempt {
        checkOpen()
        dao.removeHistory(ids, state)
    }

    override suspend fun remove(ref: TaskRef): Outcome<Unit> = attempt {
        checkScope(ref)
        dao.remove(ref.id)
    }

    override suspend fun ready(nowEpochMillis: Long, limit: Int): Outcome<List<TaskRecord>> =
        attempt {
            require(limit in 1..TASK_QUEUE_CANDIDATE_LIMIT)
            dao.ready(nowEpochMillis, limit).map(::decode)
        }

    override suspend fun nextReadyAt(): Outcome<Long?> = attempt { dao.nextReadyAt() }

    suspend fun recheckPhotoNetwork(): Outcome<Int> = attempt { dao.recheckPhotoNetwork() }

    override fun changes(): Flow<List<TaskRecord>> =
        dao.observeAll().map {
            checkOpen()
            it.map(::decode)
        }

    override fun observe(ref: TaskRef): Flow<TaskRecord?> {
        checkScope(ref)
        return dao.observeOne(ref.id).map {
            checkOpen()
            it?.let(::decode)
        }
    }

    override fun observeState(ref: TaskRef): Flow<TaskState?> {
        checkScope(ref)
        return dao.observeState(ref.id)
            .map {
                checkOpen()
                it?.let(TaskState::valueOf)
            }
            .distinctUntilChanged()
    }

    internal suspend fun stagingReferences(): Set<String> {
        checkOpen()
        return buildSet {
            var offset = 0L
            while (true) {
                val rows = dao.page(emptyList(), true, 200, offset)
                if (rows.isEmpty()) break
                rows.forEach { row ->
                    decode(row) // Corruption is never interpreted as an absent reference.
                    addAll(com.hea.cli.common.storage.StagedContentCodec.references(row.json))
                }
                offset += rows.size
            }
        }
    }

    suspend fun hasFailures(): Boolean {
        checkOpen()
        return dao.hasFailures()
    }

    fun invalidations(): Flow<Unit> =
        database.invalidationTracker.createFlow("tasks").map {
            checkOpen()
            Unit
        }

    suspend fun close() =
        withContext(Dispatchers.Default) {
            if (!closed) {
                closed = true
                database.close()
            }
        }
}
