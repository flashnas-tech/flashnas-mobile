package com.hea.cli.mobile.storage

import android.content.Context
import androidx.room.*
import com.hea.cli.common.storage.AccountStorage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Android persistence DTOs, deliberately separate from business/protocol models. */
@Entity(tableName = "records", primaryKeys = ["kind", "recordKey"])
data class StoredRecord(val kind: String, val recordKey: String, val json: String, val savedAt: Long)

@Entity(tableName = "tasks", indices = [Index(value = ["dedup"], unique = true)])
data class StoredTask(@PrimaryKey val id: String, val dedup: String, val state: String, val revision: Long, val json: String)


data class TaskVersion(val id: String, val revision: Long)
data class PhotoQueueState(val state: String, val reason: String?)

@Dao
interface RecordDao {
    @Query("SELECT * FROM records WHERE kind=:kind AND recordKey=:key")
    suspend fun get(kind: String, key: String): StoredRecord?
    @Query("SELECT * FROM records WHERE kind=:kind AND recordKey IN (:keys)")
    suspend fun getMany(kind:String,keys:List<String>):List<StoredRecord>
    @Query("SELECT json FROM records WHERE kind=:kind AND recordKey=:key")
    fun observeJson(kind: String, key: String): Flow<String?>
    @Upsert suspend fun put(value: StoredRecord)
    @Query("DELETE FROM records WHERE kind=:kind AND recordKey=:key") suspend fun delete(kind: String, key: String)
    @Query("SELECT * FROM records WHERE kind=:kind ORDER BY recordKey LIMIT :limit OFFSET :offset")
    suspend fun page(kind: String, limit: Int, offset: Long): List<StoredRecord>
    @Query("SELECT COUNT(*) FROM records WHERE kind=:kind") suspend fun count(kind: String): Long
}

@Dao
interface TaskDao {
    @Query("SELECT EXISTS(SELECT 1 FROM tasks WHERE state IN ('QUEUED','RETRY_SCHEDULED','WAITING_NETWORK','RUNNING') AND json_extract(json,'$.payload.type')='backup' AND json_extract(json,'$.payload.kind')='PHOTO_BACKUP')")
    fun observePendingPhotos(): Flow<Boolean>

    @Query("SELECT * FROM tasks WHERE state IN ('QUEUED','RETRY_SCHEDULED','WAITING_NETWORK') AND COALESCE(json_extract(json,'$.next'),0)<=:now ORDER BY COALESCE(json_extract(json,'$.next'),0), id LIMIT :limit")
    suspend fun ready(now: Long, limit: Int): List<StoredTask>
    @Query("SELECT MIN(COALESCE(json_extract(json,'$.next'),0)) FROM tasks WHERE state IN ('QUEUED','RETRY_SCHEDULED','WAITING_NETWORK')")
    suspend fun nextReadyAt(): Long?

    // Reconsider only delayed network waits. Neither retry deadlines nor user controls are reset.
    @Query("""UPDATE tasks SET revision=revision+1, json=json_set(json,'$.revision',revision+1,'$.next',NULL)
        WHERE state='WAITING_NETWORK' AND json_extract(json,'$.next') IS NOT NULL
        AND ((json_extract(json,'$.payload.type')='backup' AND json_extract(json,'$.payload.kind')='PHOTO_BACKUP')
             OR json_extract(json,'$.payload.type')='album')""")
    suspend fun recheckPhotoNetwork(): Int

    @Query("UPDATE tasks SET revision=revision+1, json=json_set(json,'$.limits.jobs',:maximum,'$.revision',revision+1) WHERE state NOT IN ('RUNNING','SUCCEEDED','CANCELLED') AND json_extract(json,'$.payload.policy')=:policyId AND json_extract(json,'$.limits.jobs')<>:maximum AND (json_extract(json,'$.payload.type')='backup' OR json_extract(json,'$.payload.type')='album')")
    suspend fun updatePendingBackupConcurrency(policyId: String, maximum: Int): Int
    @Query("SELECT id FROM tasks WHERE state IN (:states) AND ((json_extract(json,'$.payload.type')='backup' AND json_extract(json,'$.payload.kind')='PHOTO_BACKUP') OR json_extract(json,'$.payload.type')='album')")
    suspend fun photoBackupControlIds(states: List<String>): List<String>
    @Query("SELECT * FROM tasks WHERE state='QUEUED' AND ((json_extract(json,'$.payload.type')='backup' AND json_extract(json,'$.payload.kind')='PHOTO_BACKUP') OR json_extract(json,'$.payload.type')='album') LIMIT 1")
    suspend fun queuedPhotoBackupWakeup(): StoredTask?
    @Query("UPDATE tasks SET state=:target, revision=revision+1, json=json_set(json,'$.state',:target,'$.revision',revision+1,'$.next',NULL,'$.failure',NULL) WHERE state IN (:states) AND state<>:target AND ((json_extract(json,'$.payload.type')='backup' AND json_extract(json,'$.payload.kind')='PHOTO_BACKUP') OR json_extract(json,'$.payload.type')='album')")
    suspend fun stopPhotoBackup(states: List<String>, target: String): Int

    @Query("UPDATE tasks SET state='QUEUED', revision=revision+1, json=json_set(json,'$.state','QUEUED','$.revision',revision+1,'$.attempts',0,'$.next',NULL,'$.failure',NULL) WHERE state IN (:states) AND ((json_extract(json,'$.payload.type')='backup' AND json_extract(json,'$.payload.kind')='PHOTO_BACKUP') OR json_extract(json,'$.payload.type')='album')")
    suspend fun resumePhotoBackup(states: List<String>): Int

    // One account, all photo tags. Ignore byte checkpoints and other kinds of transfer.
    @Query("""SELECT DISTINCT state,
        CASE WHEN state IN ('RETRY_SCHEDULED','WAITING_NETWORK','FAILED') THEN json_extract(json,'$.failure') END AS reason
        FROM tasks WHERE json_extract(json,'$.payload.type')='backup'
        AND json_extract(json,'$.payload.kind')='PHOTO_BACKUP'
        AND COALESCE(json_extract(json,'$.failure'),'')<>'backup_source_removed'""")
    fun observePhotoQueue(): Flow<List<PhotoQueueState>>

    // Read only state strings for the aggregate; never decode every media metadata snapshot.
    @Query("SELECT state FROM tasks WHERE COALESCE(json_extract(json,'$.failure'),'')<>'backup_source_removed' AND (json_extract(json, '$.payload.type')='album' OR rowid IN (SELECT MAX(rowid) FROM tasks WHERE json_extract(json, '$.payload.type')='backup' AND json_extract(json, '$.payload.kind')='PHOTO_BACKUP' GROUP BY json_extract(json, '$.payload.policy'), json_extract(json, '$.payload.source'), json_extract(json, '$.payload.revision')))")
    suspend fun photoBackupStates(): List<String>
    @Query("SELECT state FROM tasks WHERE COALESCE(json_extract(json,'$.failure'),'')<>'backup_source_removed' AND rowid IN (SELECT MAX(rowid) FROM tasks WHERE json_extract(json, '$.payload.type')='backup' AND json_extract(json, '$.payload.kind')='PHOTO_BACKUP' GROUP BY json_extract(json, '$.payload.policy'), json_extract(json, '$.payload.source'), json_extract(json, '$.payload.revision'))")
    suspend fun photoTransferStates(): List<String>

    @Query("SELECT id FROM tasks WHERE (json_extract(json, '$.payload.type')='backup' AND json_extract(json, '$.payload.kind')='PHOTO_BACKUP') OR json_extract(json, '$.payload.type')='album'")
    suspend fun photoBackupIds(): List<String>
    @Query("SELECT * FROM tasks WHERE id=:id") suspend fun get(id: String): StoredTask?
    @Query("SELECT * FROM tasks WHERE dedup=:key") suspend fun deduplicated(key: String): StoredTask?
    @Query("SELECT * FROM tasks WHERE dedup >= :lower AND dedup < :upper ORDER BY dedup DESC LIMIT 1")
    suspend fun latestRecordingDownload(lower: String, upper: String): StoredTask?
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insert(value: StoredTask): Long
    @Query("UPDATE tasks SET state=:state, revision=:next, json=:json WHERE id=:id AND revision=:expected")
    suspend fun compareAndSet(id: String, expected: Long, next: Long, state: String, json: String): Int
    @Query("DELETE FROM tasks WHERE id IN (:ids) AND state IN ('FAILED','SUCCEEDED','CANCELLED')")
    suspend fun removeTaskHistory(ids: List<String>): Int

    @Query("DELETE FROM tasks WHERE id=:id") suspend fun delete(id: String)
    @Query("SELECT id, revision FROM tasks ORDER BY rowid") suspend fun versions(): List<TaskVersion>
    @Query("SELECT * FROM tasks WHERE id IN (:ids)") suspend fun byIds(ids: List<String>): List<StoredTask>
    // Synchronous DAOs keep a read-only snapshot on its owning SQLite thread.
    @Query("SELECT id, revision FROM tasks ORDER BY rowid") fun snapshotVersions(): List<TaskVersion>
    @Query("SELECT * FROM tasks WHERE id IN (:ids)") fun snapshotRows(ids: List<String>): List<StoredTask>
    // Presentation never consumes media metadata or capture provenance. Strip before
    // crossing the SQLite/Java boundary, not after decoding hundreds of MB of JSON.
    @Query("SELECT id,dedup,state,revision,json_remove(json,'$.checkpoint.sourceMetadata','$.checkpoint.captureTimeEvidence','$.payload.sourceMetadata','$.payload.captureTimeEvidence') AS json FROM tasks WHERE id IN (:ids)")
    fun snapshotPresentationRows(ids: List<String>): List<StoredTask>
    @Query("SELECT id FROM tasks WHERE state='RUNNING' ORDER BY rowid") suspend fun runningIds(): List<String>
    @Query("SELECT * FROM tasks WHERE id=:id") fun observeOne(id: String): Flow<StoredTask?>
    @Query("SELECT state FROM tasks WHERE id=:id") fun observeState(id: String): Flow<String?>
    @Query("SELECT * FROM tasks WHERE (:allStates OR state IN (:states)) ORDER BY id LIMIT :limit OFFSET :offset")
    suspend fun page(states: List<String>, allStates: Boolean, limit: Int, offset: Long): List<StoredTask>
    @Query("SELECT COUNT(*) FROM tasks WHERE (:allStates OR state IN (:states))")
    suspend fun count(states: List<String>, allStates: Boolean): Long
}

@Database(entities = [StoredRecord::class, StoredTask::class], version = 1, exportSchema = false)
abstract class AccountDatabase : RoomDatabase() {
    abstract fun records(): RecordDao
    abstract fun tasks(): TaskDao
    companion object {
        fun open(context: Context, locations: AccountStorage): AccountDatabase =
            Room.databaseBuilder(context.applicationContext, AccountDatabase::class.java, locations.database.value)
                .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING).enableMultiInstanceInvalidation()
                .addCallback(object : Callback() {
                    override fun onOpen(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        db.execSQL("CREATE INDEX IF NOT EXISTS task_queue_due ON tasks(state, COALESCE(json_extract(json,'$.next'),0), id)")
                    }
                }).build()
    }
}

/** Atomic WAL read snapshot without Room.withTransaction's IMMEDIATE writer reservation.
 * The block cannot suspend: SupportSQLiteDatabase transactions belong to the current thread.
 * Use the existing AndroidX API, including its platform compatibility implementation.
 */
internal suspend fun <T> AccountDatabase.readOnlySnapshot(block: () -> T): T = withContext(Dispatchers.IO) {
    val connection = openHelper.readableDatabase
    connection.beginTransactionReadOnly()
    try { block().also { connection.setTransactionSuccessful() } }
    finally { connection.endTransaction() }
}
