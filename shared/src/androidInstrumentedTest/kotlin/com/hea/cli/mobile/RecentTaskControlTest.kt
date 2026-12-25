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
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject
import java.io.File
import java.util.UUID
import kotlin.test.*

@RunWith(AndroidJUnit4::class)
class RecentTaskControlTest {
    @Test fun historyRemovalRechecksPersistedStateForMixedSelection(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = AccountScope(ServerIdentity("history-${UUID.randomUUID()}"), "test")
        val location = (AndroidPlatformStorage(context).locate(scope) as Outcome.Success).value
        val db = AccountDatabase.open(context, location)
        try {
            val store = AndroidTaskStore(scope, db, checkOpen = {})
            val states = listOf(TaskState.FAILED, TaskState.CANCELLED, TaskState.SUCCEEDED, TaskState.RUNNING)
            val refs = states.map { state ->
                val payload = TaskPayload.Upload(ContentRef("content://fixture/${state.name}"), RemotePath("/files"), state.name)
                val record = (store.insert(TaskRequest(scope, payload, state.name)) as Outcome.Success).value
                assertIs<Outcome.Success<Unit>>(store.update(record.copy(state = state, revision = record.revision + 1), record.revision))
                record.ref
            }
            assertIs<Outcome.Success<Unit>>(store.removeTaskHistory(refs))
            refs.zip(states).forEach { (ref, state) ->
                assertEquals(state == TaskState.RUNNING, (store.get(ref) as Outcome.Success).value != null)
            }
        } finally {
            db.close()
        }
    }

    @Test fun atomicClaimsAndThousandTaskControls(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = AccountScope(ServerIdentity("recent-${UUID.randomUUID()}"), "test")
        val locations = (AndroidPlatformStorage(context).locate(scope) as Outcome.Success).value
        val db = AccountDatabase.open(context, locations)
        val store = AndroidTaskStore(scope, db, checkOpen = {})
        val report = JSONObject().put("passed",false)
        val output = File(context.getExternalFilesDir(null), "recent-task-control.json")
        try {
            val first = (store.insert(TaskRequest(scope,TaskPayload.Backup(BackupKind.PHOTO_BACKUP,"p",ContentRef("a"),"r1",RemotePath("/backup"),"a.jpg"),"first")) as Outcome.Success).value
            val gate = CompletableDeferred<Unit>()
            val claims = (0 until 16).map { async(Dispatchers.IO) { gate.await(); store.claim(first,System.currentTimeMillis()) } }
            gate.complete(Unit)
            val result=claims.awaitAll()
            assertEquals(1,result.count { it is Outcome.Success })
            val running=(store.get(first.ref) as Outcome.Success).value!!
            assertIs<Outcome.Failure>(store.claim(running,System.currentTimeMillis()))
            report.put("claimWinners",1).put("runningReclaimRejected",true)
            db.withTransaction {
                repeat(1011) { index ->
                    val record=first.copy(ref=TaskRef(scope,"row-$index"),request=first.request.copy(idempotencyKey="row-$index"),state=TaskState.PAUSED)
                    db.tasks().insert(StoredTask(record.ref.id,record.request.idempotencyKey,record.state.name,record.revision,TaskJson.encode(record)))
                }
            }
            var batchCalls=0
            val scheduler=object:TaskScheduler {
                override suspend fun schedule(record:TaskRecord,userInitiated:Boolean):Outcome<Unit> = error("per-task scheduling blocks control")
                override suspend fun scheduleBatch(records:List<TaskRecord>):Outcome<Unit> { batchCalls++;assertEquals(1012,records.size);return Outcome.Success(Unit) }
                override suspend fun cancel(ref:TaskRef)=Outcome.Success(Unit)
                override suspend fun cancelPhotoBackup(scope:AccountScope,refs:List<TaskRef>)=Outcome.Success(Unit)
            }
            val notifications=object:TaskNotifications {
                override suspend fun publish(record:TaskRecord) {}
                override suspend fun remove(ref:TaskRef) {}
            }
            val center=DefaultTaskCenter(store,scheduler,notifications)
            var start=android.os.SystemClock.elapsedRealtime()
            assertIs<Outcome.Success<Unit>>(center.stopPhotoBackup(TaskState.PAUSED))
            report.put("pauseMs",android.os.SystemClock.elapsedRealtime()-start)
            start=android.os.SystemClock.elapsedRealtime()
            assertIs<Outcome.Success<Unit>>(controlPhotoBackup(center,"resume"))
            report.put("resumeMs",android.os.SystemClock.elapsedRealtime()-start).put("batchWakeups",batchCalls)
            assertEquals(1,batchCalls)
            assertEquals(1012L,db.tasks().count(listOf(TaskState.QUEUED.name), false))
            assertIs<Outcome.Failure>(store.update(running.copy(revision=running.revision+1),running.revision))
            assertIs<Outcome.Success<Unit>>(center.stopPhotoBackup(TaskState.CANCELLED))
            assertEquals(0,(store.resumePhotoBackup() as Outcome.Success).value.size)
            report.put("cancelledNotResumed",true).put("passed",true)
        } finally {
            output.writeText(report.toString(2));db.close()
        }
    }
}
