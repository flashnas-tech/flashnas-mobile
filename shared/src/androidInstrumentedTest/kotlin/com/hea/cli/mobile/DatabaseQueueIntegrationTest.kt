package com.hea.cli.mobile

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.room.withTransaction
import com.hea.cli.common.scope.*
import com.hea.cli.fs.ContentRef
import com.hea.cli.mobile.storage.*
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

/** Real Room transactions and production common runner. No phone/NAS data or network needed. */
@RunWith(AndroidJUnit4::class)
class DatabaseQueueIntegrationTest {
    @Test fun publicationCheckpointSurvivesDatabaseReopen(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = AccountScope(ServerIdentity("phase-fixture-${UUID.randomUUID()}"), "fixture")
        val locations = (AndroidPlatformStorage(context).locate(scope) as Outcome.Success).value
        val db = AccountDatabase.open(context, locations)
        val store = AndroidTaskStore(scope, db, {})
        val inserted = (store.insert(TaskRequest(scope, TaskPayload.Upload(ContentRef("source"), RemotePath("/spaces/sp_fixture/a"), "a.jpg"), "phase")) as Outcome.Success).value
        val receipt = UploadPublication("session", "actual-item", "/spaces/sp_fixture/a/a(1).jpg", 42, "album", "added")
        val saved = inserted.copy(revision=inserted.revision+1, checkpoint=TaskCheckpoint(42, "session", albumId="album", phase=TaskPhase.SYNCING, publication=receipt))
        assertIs<Outcome.Success<Unit>>(store.update(saved, inserted.revision))
        db.close()
        val reopened = AccountDatabase.open(context, locations)
        try {
            val read = (AndroidTaskStore(scope, reopened, {}).get(saved.ref) as Outcome.Success).value
            assertEquals(saved.checkpoint, read?.checkpoint)
            val encoded = TaskJson.encode(requireNotNull(read))
            assertFalse(encoded.contains("baseUrl")); assertFalse(encoded.contains("endpointId"))
            // Old rows without a receipt remain readable; no destructive migration.
            val old = JSONObject(encoded).also { it.getJSONObject("checkpoint").remove("publication") }
            assertNull(TaskJson.decode(old.toString(), scope).checkpoint?.publication)
        } finally { reopened.close() }
    }

    @Test fun dueQueryClaimPauseRecoveryAndThousandRowDrain(): Unit = runBlocking {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val scope=AccountScope(ServerIdentity("queue-fixture-${UUID.randomUUID()}"),"fixture")
        val locations=(AndroidPlatformStorage(context).locate(scope) as Outcome.Success).value
        val db=AccountDatabase.open(context,locations)
        val second=AccountDatabase.open(context,locations)
        val store=AndroidTaskStore(scope,db,{})
        val peer=AndroidTaskStore(scope,second,{})
        val report=JSONObject().put("passed",false)
        val output=File(context.getExternalFilesDir(null),"database-queue-result.json")
        try {
            store.get(TaskRef(scope,"process-init"))
            db.withTransaction {
                repeat(1012) { i ->
                    val row=TaskRecord(TaskRef(scope,"row-$i"),TaskRequest(scope,
                        TaskPayload.Backup(BackupKind.PHOTO_BACKUP,"policy",ContentRef("local:$i"),"r1",RemotePath("/backup"),"$i.jpg"),"key-$i",
                        limits=TransferLimits(maxConcurrentJobs=4)),TaskState.QUEUED,0)
                    db.tasks().insert(StoredTask(row.ref.id,row.request.idempotencyKey,row.state.name,0,TaskJson.encode(row)))
                }
            }
            val first=(store.ready(System.currentTimeMillis(),1) as Outcome.Success).value.single()
            val claims=coroutineScope { listOf(async(Dispatchers.IO) { store.claim(first,System.currentTimeMillis()) },async(Dispatchers.IO) { peer.claim(first,System.currentTimeMillis()) }).awaitAll() }
            assertEquals(1,claims.count { it is Outcome.Success })
            val claimed=(claims.first { it is Outcome.Success } as Outcome.Success).value
            store.update(claimed.copy(state=TaskState.QUEUED,revision=claimed.revision+1,attempts=0),claimed.revision)
            // Persisted future deadline must not occupy the bounded due-candidate page.
            val next=(store.get(first.ref) as Outcome.Success).value!!
            val future=System.currentTimeMillis()+60_000
            store.update(next.copy(state=TaskState.RETRY_SCHEDULED,nextAttemptAtEpochMillis=future,revision=next.revision+1),next.revision)
            assertFalse((store.ready(System.currentTimeMillis(),TASK_QUEUE_CANDIDATE_LIMIT) as Outcome.Success).value.any { it.ref==first.ref })
            assertIs<Outcome.Success<Unit>>(store.resumePhotoBackupQueue())
            val pauseStart=android.os.SystemClock.elapsedRealtime()
            assertEquals(1012,(store.stopPhotoBackup(TaskState.PAUSED) as Outcome.Success).value.size)
            assertTrue((store.ready(System.currentTimeMillis(),TASK_QUEUE_CANDIDATE_LIMIT) as Outcome.Success).value.isEmpty())
            val pausedMs=android.os.SystemClock.elapsedRealtime()-pauseStart
            val resumeStart=android.os.SystemClock.elapsedRealtime()
            assertIs<Outcome.Success<Unit>>(store.resumePhotoBackupQueue())
            val resumedMs=android.os.SystemClock.elapsedRealtime()-resumeStart
            report.put("bulkPauseMs",pausedMs).put("bulkResumeMs",resumedMs)
            val active=AtomicInteger();val peak=AtomicInteger();val seen=java.util.concurrent.ConcurrentHashMap<String,Int>()
            val host=object:TaskQueueHost {
                override suspend fun open(record:TaskRecord)=Outcome.Success(object:TaskRunEnvironment {
                    override val store=store
                    override val executor=object:TaskExecutor {
                        override suspend fun execute(record:TaskRecord,checkpoint:suspend(TaskCheckpoint,TransferProgress)->Unit):TaskExecutionResult {
                            val count=active.incrementAndGet();peak.updateAndGet { maxOf(it,count) };seen.merge(record.ref.id,1,Int::plus)
                            try { delay(5);checkpoint(TaskCheckpoint(1024,transferId="stable-session"),TransferProgress(1024,1024));return TaskExecutionResult.Completed }
                            finally { active.decrementAndGet() }
                        }
                    }
                    override suspend fun conditionsMet(record:TaskRecord)=true
                    override val conditionChanges=emptyFlow<Unit>()
                    override suspend fun changed(record:TaskRecord,progressOnly:Boolean)=Unit
                    override suspend fun close()=Unit
                })
            }
            val started=android.os.SystemClock.elapsedRealtime()
            assertIs<Outcome.Success<Unit>>(withTimeout(180_000) { TaskQueueRunner(store,host,System::currentTimeMillis).drain() })
            val elapsed=android.os.SystemClock.elapsedRealtime()-started
            assertEquals(1012,seen.size);assertTrue(seen.values.all { it==1 });assertEquals(4,peak.get())
            assertEquals(1012L,db.tasks().count(listOf("SUCCEEDED"),false));assertNull((store.nextReadyAt() as Outcome.Success).value)
            // A retry of bulk continue cannot revive successful rows.
            store.resumePhotoBackupQueue();assertNull((store.nextReadyAt() as Outcome.Success).value)
            report.put("passed",true).put("completed",seen.size).put("peak",peak.get()).put("elapsedMs",elapsed)
        } finally {
            output.writeText(report.toString(2));second.close();db.close()
            File(locations.root.value).deleteRecursively();File(locations.cache.value).deleteRecursively()
        }
    }
}
