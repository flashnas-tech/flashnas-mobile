package com.hea.cli
import com.hea.cli.common.logging.*
import com.hea.cli.common.scope.*
import com.hea.cli.common.content.LocalContentRef
import com.hea.cli.mobile.backup.*
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*
class BackupCoordinatorTest {
 @Test fun sharedCoordinatorSkipsConfirmedFilesAndPreservesScope()=runTest {
  val scope=AccountScope(ServerIdentity("nas"),"alice")
  val policy=PhotoBackupSettings(setOf("photos"),automatic=true).policy(scope,RemotePath("/spaces/sp_alice/files/backup")).copy(kind=BackupKind.FILE_BACKUP)
  val items=listOf(BackupItem(LocalContentRef("one"),"r1","one.jpg",4),BackupItem(LocalContentRef("two"),"r2","two.jpg",5))
  val queued=mutableListOf<TaskRequest>();val mappings=mutableListOf<BackupMapping>()
  val policies=object:BackupPolicyStore {
   override val scope=scope
   override suspend fun list()=Outcome.Success(listOf(policy))
   override suspend fun save(policy:BackupPolicy)=error("unused")
   override suspend fun remove(policyId:String)=error("unused")
  }
  val sources=object:BackupSourceReader {override suspend fun scan(source:BackupSource,page:PageRequest)=Outcome.Success(BackupScanPage(items,null))}
  val catalog=object:BackupCatalog {
 override suspend fun baseline(key:String)=Outcome.Success(false)
 override suspend fun completeBaseline(key:String)=Outcome.Success(Unit)
   override val scope=scope
   override suspend fun find(policyId:String,source:LocalContentRef)=Outcome.Success<BackupMapping?>(null)
   override suspend fun save(mapping:BackupMapping):Outcome<Unit> {mappings+=mapping;return Outcome.Success(Unit)}
   override suspend fun list(policyId:String,page:PageRequest)=error("unused")
  }
  val tasks=object:TaskCenter {
   override val scope=scope
   override suspend fun enqueue(request:TaskRequest,userInitiated:Boolean):Outcome<TaskRecord> {queued+=request;return Outcome.Success(TaskRecord(TaskRef(scope,"new"),request,TaskState.QUEUED,0))}
   override suspend fun list(page:PageRequest,states:Set<TaskState>)=error("unused")
   override suspend fun stopPhotoBackup(target:TaskState)=error("unused")
   override suspend fun pause(ref:TaskRef)=error("unused")
   override suspend fun resume(ref:TaskRef)=error("unused")
   override suspend fun retry(ref:TaskRef)=error("unused")
   override suspend fun cancel(ref:TaskRef)=error("unused")
   override suspend fun observe(onChange:suspend (TaskRecord)->Unit)=error("unused")
  }
  val probe=object:BackupRemoteProbe {
   override val scope=scope
   override suspend fun probe(policy:BackupPolicy,item:BackupItem)=Outcome.Success(if(item.source.id=="one") RemoteBackupProbe(true,true,"id-one",remoteSizeBytes=4) else RemoteBackupProbe(false,false))
  }
  val events=mutableListOf<LogEvent>()
  val logger=Logger("test",LogSink { events+=it })
  val coordinator=DefaultBackupCoordinator(scope,policies,sources,DefaultBackupPlanner(scope),tasks,catalog,logger,{}, {true},{Outcome.Success(Unit)},{1234})
  val result=assertIs<Outcome.Success<BackupRunSummary>>(coordinator.run(BackupTrigger.MANUAL,probe)).value
  assertEquals(1L,result.queued);assertEquals(1L,result.skipped)
  assertEquals("backup.scan.completed",events.last().event)
  assertEquals(1,events.map {it.fields["scanId"]}.toSet().size)
  val registered=events.single {it.event=="backup.scan.task_registered"}
  assertEquals("new",registered.fields["taskId"])
  assertEquals("1",events.single {it.event=="backup.scan.page_verified"}.fields["skipped"])
  assertFalse(events.toString().contains("one.jpg"))
  assertEquals(scope,queued.single().scope);assertEquals("two",(queued.single().payload as TaskPayload.Backup).source.id)
  assertEquals("id-one",mappings.single().remoteFileId);assertEquals(1234L,mappings.single().verifiedAtEpochMillis)
  queued.clear()
  val blocked=DefaultBackupCoordinator(scope,policies,sources,DefaultBackupPlanner(scope),tasks,catalog,logger,{}, {false},{Outcome.Success(Unit)},{1234})
  assertIs<Outcome.Failure>(blocked.run(BackupTrigger.APP_FOREGROUND,probe));assertTrue(queued.isEmpty())
  assertEquals("backup.scan.failed",events.last().event)
  assertEquals("conditions",events.last().fields["stage"])
 }
}
