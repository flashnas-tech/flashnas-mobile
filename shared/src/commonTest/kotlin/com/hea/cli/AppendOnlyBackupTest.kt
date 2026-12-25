package com.hea.cli

import com.hea.cli.common.scope.*
import com.hea.cli.common.content.LocalContentRef
import com.hea.cli.common.logging.*
import com.hea.cli.mobile.backup.*
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class AppendOnlyBackupTest {
    private val scope=AccountScope(ServerIdentity("nas"),"alice")
    private val policy=PhotoBackupSettings(setOf("camera"),automatic=true).policy(scope,RemotePath("/spaces/sp_alice/files/backup"))
    private fun item(id:Int)=BackupItem(LocalContentRef("photo:$id"),"v1","$id.jpg",8)
    private class Catalog(override val scope:AccountScope):BackupCatalog {
        val rows=mutableMapOf<Pair<String,LocalContentRef>,BackupMapping>();val baselines=mutableSetOf<String>()
        override suspend fun find(policyId:String,source:LocalContentRef)=Outcome.Success(rows[policyId to source])
        override suspend fun save(mapping:BackupMapping):Outcome<Unit> {rows[mapping.policyId to mapping.source]=mapping;return Outcome.Success(Unit)}
        override suspend fun list(policyId:String,page:PageRequest)=error("no full catalog reads")
        override suspend fun baseline(key:String)=Outcome.Success(key in baselines)
        override suspend fun completeBaseline(key:String):Outcome<Unit>{baselines+=key;return Outcome.Success(Unit)}
    }
    private class Tasks(override val scope:AccountScope):TaskCenter {
        val rows=mutableMapOf<String,TaskRecord>()
        override suspend fun enqueue(request:TaskRequest,userInitiated:Boolean)=Outcome.Success(rows.getOrPut(request.idempotencyKey) {
            TaskRecord(TaskRef(scope,"task-${rows.size}"),request,TaskState.QUEUED,0)
        })
        override suspend fun list(page:PageRequest,states:Set<TaskState>)=error("no task history scan")
        override suspend fun stopPhotoBackup(target:TaskState)=error("unused")
        override suspend fun pause(ref:TaskRef)=error("unused")
        override suspend fun resume(ref:TaskRef)=error("must not resume")
        override suspend fun retry(ref:TaskRef)=error("must not retry")
        override suspend fun cancel(ref:TaskRef)=error("must not cancel")
        override suspend fun observe(onChange:suspend(TaskRecord)->Unit)=error("unused")
    }
    @Test fun onlyRemovedCancelledHistoryWithNoSuccessfulMappingCanQueueAgain() = runTest {
        val catalog = Catalog(scope)
        val tasks = Tasks(scope)
        val planner = AppendOnlyBackup(catalog, tasks)
        val photos = (1..3).map(::item)
        suspend fun scan(recovering: Boolean) =
            assertIs<Outcome.Success<BackupRunSummary>>(planner.register(policy, photos, recovering)).value
        assertEquals(3L, scan(false).queued)
        for ((key, record) in tasks.rows.toMap()) tasks.rows[key] = record.copy(state = TaskState.CANCELLED)
        assertEquals(0L, scan(false).queued)
        assertEquals(0L, scan(true).queued)
        // Remove history for two sources. One already has a durable success mapping.
        catalog.save(BackupMapping(scope, policy.ledgerId(), photos[1].source, "v1", "saved", RemotePath("/saved"), 1))
        tasks.rows.keys.take(2).forEach { tasks.rows.remove(it) }
        assertEquals(1L, scan(false).queued)
        val created = tasks.rows.values.single { it.state == TaskState.QUEUED }
        assertEquals(photos.first().source, (created.request.payload as TaskPayload.Backup).source)
        assertEquals(1, tasks.rows.values.count { it.state == TaskState.CANCELLED })
    }

    @Test fun existingFailuresAreNotReportedAsNewlyQueued()=runTest {
        val tasks=Tasks(scope);val planner=AppendOnlyBackup(Catalog(scope),tasks)
        planner.register(policy,listOf(item(1)),false)
        val original=tasks.rows.values.single()
        for(state in listOf(TaskState.FAILED,TaskState.PAUSED,TaskState.CANCELLED)) {
            tasks.rows[original.request.idempotencyKey]=original.copy(state=state)
            val result=assertIs<Outcome.Success<BackupRunSummary>>(planner.register(policy,listOf(item(1)),false)).value
            assertEquals(0L,result.queued);assertEquals(1,tasks.rows.size)
            assertEquals(state,tasks.rows.values.single().state)
        }
    }
    @Test fun androidNewTasksPersistOnlyRelativeDirectoriesAndRetainVolumeSourceIdentity()=runTest {
        val tasks=Tasks(scope)
        val media=listOf("external_primary", "ABCD-1234").flatMap { volume ->
            listOf("DCIM/Camera/旅行 空格/", "").mapIndexed { index, directory ->
                BackupItem(LocalContentRef("content://media/$volume/images/media/${index + 1}"), "v1", "$index.jpg", 8,
                    relativeDirectory=androidBackupDirectory(volume,directory))
            }
        }
        assertIs<Outcome.Success<BackupRunSummary>>(AppendOnlyBackup(Catalog(scope),tasks).register(policy,media,false))
        assertEquals(4,tasks.rows.size)
        val payloads=tasks.rows.values.map { TaskRecordCodec.decode(TaskRecordCodec.encode(it),scope).request.payload as TaskPayload.Backup }
        assertEquals(media.map { it.source }.toSet(),payloads.map { it.source }.toSet())
        assertEquals(2,payloads.count { it.destination == policy.destination })
        assertEquals(2,payloads.count { it.destination.value == policy.destination.value + "/DCIM/Camera/旅行 空格" })
        assertTrue(payloads.all { it.backupRoot == policy.destination })
        assertTrue(payloads.none { "external_primary" in it.destination.value || "ABCD-1234" in it.destination.value })
    }
    @Test fun localSuccessIgnoresDeletesAndEditsAndFindsNewIdentity()=runTest {
        val catalog=Catalog(scope);val tasks=Tasks(scope);val planner=AppendOnlyBackup(catalog,tasks)
        repeat(100){ val i=item(it);catalog.save(BackupMapping(scope,policy.ledgerId(),i.source,i.revision,"nas-$it",RemotePath("/old/$it"),1)) }
        val remaining=(2 until 100).map { item(it).copy(revision="edited",sizeBytes=99) }+item(101)
        val result=assertIs<Outcome.Success<BackupRunSummary>>(planner.register(policy,remaining,false)).value
        assertEquals(98,result.skipped);assertEquals(1,tasks.rows.size);assertEquals(100,catalog.rows.size)
        val original=tasks.rows.values.single()
        tasks.rows[original.request.idempotencyKey]=original.copy(state=TaskState.PAUSED)
        planner.register(policy,remaining.map {it.copy(revision="v3")},true)
        assertEquals(1,tasks.rows.size);assertEquals(TaskState.PAUSED,tasks.rows.values.single().state)
        assertFalse((tasks.rows.values.single().request.payload as TaskPayload.Backup).recoverExisting)
    }
    @Test fun tenThousandSuccessfulPhotosRemainLocalAndOnlyNewIdentityQueues()=runTest {
        val catalog=Catalog(scope);val tasks=Tasks(scope);val planner=AppendOnlyBackup(catalog,tasks)
        repeat(13281) { val value=item(it);catalog.save(BackupMapping(scope,policy.ledgerId(),value.source,"v1","nas-$it",RemotePath("/saved/$it"),1)) }
        var skipped=0L
        (0 until 13281).chunked(100).forEach {page -> skipped+=assertIs<Outcome.Success<BackupRunSummary>>(planner.register(policy,page.map(::item),false)).value.skipped }
        assertEquals(13281,skipped);assertTrue(tasks.rows.isEmpty())
        planner.register(policy,listOf(item(14000)),false)
        assertEquals(1,tasks.rows.size)
    }
    @Test fun queueDrainWaitsForRunningUploadAndCannotSelfTriggerForever()=runTest {
        val drain=BackupQueueDrain();val tasks=Tasks(scope)
        AppendOnlyBackup(Catalog(scope),tasks).register(policy,listOf(item(1)),false)
        val row=tasks.rows.values.single()
        assertFalse(drain.update(emptyList()))
        assertFalse(drain.update(listOf(row)))
        assertFalse(drain.update(listOf(row.copy(state=TaskState.RUNNING))))
        assertTrue(drain.update(listOf(row.copy(state=TaskState.SUCCEEDED))))
        repeat(12) {assertFalse(drain.update(listOf(row.copy(state=TaskState.SUCCEEDED))))}
        assertFalse(drain.update(listOf(row.copy(state=TaskState.WAITING_NETWORK))))
        assertFalse(drain.update(listOf(row.copy(state=TaskState.RUNNING))))
        assertTrue(drain.update(listOf(row.copy(state=TaskState.FAILED))))
        assertFalse(drain.update(listOf(row.copy(state=TaskState.FAILED))))
    }
    @Test fun targetAndAccountAreIsolated()=runTest {
        val catalog=Catalog(scope);val tasks=Tasks(scope);val i=item(1)
        catalog.save(BackupMapping(scope,policy.ledgerId(),i.source,"v1","nas1",RemotePath("/old"),1))
        val other=policy.copy(destination=RemotePath("/different"))
        AppendOnlyBackup(catalog,tasks).register(other,listOf(i),true)
        assertEquals(1,tasks.rows.size)
        assertIs<Outcome.Failure>(AppendOnlyBackup(Catalog(AccountScope(ServerIdentity("other"),"alice")),tasks).register(policy,listOf(i),false))
    }
    @Test fun offlineDiscoveryFinishesBaselineOnlyAfterAllCandidatesAreDurable()=runTest {
        val catalog=Catalog(scope);val tasks=Tasks(scope);var failSecond=true;var fullVisibility=false
        val policies=object:BackupPolicyStore {
            override val scope=this@AppendOnlyBackupTest.scope
            override suspend fun list()=Outcome.Success(listOf(policy))
            override suspend fun save(policy:BackupPolicy)=error("unused")
            override suspend fun remove(policyId:String)=error("unused")
        }
        val source=object:BackupSourceReader {
            override fun hasCompleteVisibility()=fullVisibility
            override suspend fun scan(source:BackupSource,page:PageRequest):Outcome<BackupScanPage> {
            if(page.page==2 && failSecond) return Outcome.Failure(ProtocolFailure.Unavailable)
            return Outcome.Success(BackupScanPage(listOf(item(page.page)),if(page.page==1) PageRequest(2,100) else null))
        }}
        val remote=object:BackupRemoteProbe {
            override val scope=this@AppendOnlyBackupTest.scope
            override suspend fun probe(policy:BackupPolicy,item:BackupItem):Outcome<RemoteBackupProbe> = error("discovery must not call NAS")
        }
        val coordinator=DefaultBackupCoordinator(scope,policies,source,DefaultBackupPlanner(scope),tasks,catalog,Logger("test",LogSink {}),{}, {false},{error("no remote location in discovery")},{1})
        assertIs<Outcome.Failure>(coordinator.run(BackupTrigger.APP_FOREGROUND,remote));assertTrue(catalog.baselines.isEmpty())
        failSecond=false;assertIs<Outcome.Success<BackupRunSummary>>(coordinator.run(BackupTrigger.APP_FOREGROUND,remote))
        assertEquals(2,tasks.rows.size);assertEquals(0,catalog.baselines.size)
        fullVisibility=true
        assertIs<Outcome.Success<BackupRunSummary>>(coordinator.run(BackupTrigger.APP_FOREGROUND,remote))
        assertEquals(1,catalog.baselines.size)
        assertTrue(tasks.rows.values.all {(it.request.payload as TaskPayload.Backup).recoverExisting})
        AppendOnlyBackup(catalog,tasks).register(policy,listOf(item(3)),false)
        assertFalse((tasks.rows.values.last().request.payload as TaskPayload.Backup).recoverExisting)
        val encoded=TaskRecordCodec.encode(tasks.rows.values.first())
        assertTrue((TaskRecordCodec.decode(encoded,scope).request.payload as TaskPayload.Backup).recoverExisting)
    }
}
