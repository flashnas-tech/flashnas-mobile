package com.hea.cli

import com.hea.cli.common.scope.*
import com.hea.cli.common.logging.*
import com.hea.cli.fs.ContentRef
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlin.test.*

class TaskPhaseRecoveryTest {
    @Test fun deletedSourceSkipsWithoutUploadButExistingPublicationStillFinishes() = runTest {
        val missing = object : Io() {
            override suspend fun prepare(checkpoint: suspend (TaskCheckpoint, TransferProgress) -> Unit): UploadPreparation {
                prepares++; return UploadPreparation.Failed(TaskExecutionResult.SourceRemoved)
            }
        }
        assertEquals(TaskExecutionResult.SourceRemoved, missing.run(row))
        assertEquals(0, missing.sends); assertEquals(0, missing.mappings)
        assertEquals(TaskExecutionResult.Completed, missing.run(row.copy(checkpoint = frozen.copy(transferId = "session"))))
        assertEquals(1, missing.prepares); assertEquals(1, missing.mappings)
        val skipped = row.copy(state = TaskState.SUCCEEDED, failureCode = BACKUP_SOURCE_REMOVED)
        assertEquals(BackupProgress(0, 0, 0, 0, 0), BackupProgress.from(listOf(skipped)))
    }
    private val scope = AccountScope(ServerIdentity("device"), "user")
    private val row = TaskRecord(TaskRef(scope, "task"), TaskRequest(scope,
        TaskPayload.Backup(BackupKind.PHOTO_BACKUP, "policy", ContentRef("source"), "version", RemotePath("/spaces/sp_user/a"), "a.jpg"), "dedup"), TaskState.RUNNING, 1)
    private val receipt = UploadPublication("session", "item", "/spaces/sp_user/a/a(1).jpg", 20, "album", "added")
    private val frozen = TaskCheckpoint(0, sourceRevision = "version", sourceMetadata = buildJsonObject { }, albumId = "album")
    private open inner class Io : UploadSessionIo {
        val events = mutableListOf<LogEvent>()
        var prepares = 0; var queries = 0; var sends = 0; var mappings = 0
        var last: TaskCheckpoint? = null
        override suspend fun query(uploadId: String): UploadSessionStatus { queries++; return UploadSessionStatus.Published(receipt) }
        override suspend fun prepare(checkpoint: suspend (TaskCheckpoint, TransferProgress) -> Unit): UploadPreparation {
            prepares++; return UploadPreparation.Ready(frozen, 20)
        }
        override suspend fun verifyPrefix(status: UploadSessionStatus.Receiving) = true
        override suspend fun send(checkpoint: TaskCheckpoint, total: Long, count: Long, idempotencyKey: String,
            progress: suspend (TransferProgress) -> Unit): UploadSessionStatus { sends++; return UploadSessionStatus.Published(receipt) }
        override suspend fun recordPublication(receipt: UploadPublication) { mappings++ }
        suspend fun run(record: TaskRecord = row) = UploadSessionRunner(Logger("test", LogSink { events += it })).run(record, this) { cp, _ -> last = cp }
    }
    private fun recoveryRow() = row.copy(request=row.request.copy(payload=(row.request.payload as TaskPayload.Backup).copy(recoverExisting=true)))
    @Test fun exactFileFinishesWithoutSendingOrFabricatingAnUploadSession() = runTest {
        for (task in listOf(row, recoveryRow())) {
            val io = object : Io() {
                override suspend fun prepare(checkpoint: suspend (TaskCheckpoint, TransferProgress) -> Unit) =
                    UploadPreparation.Reused(frozen, "item", "/spaces/sp_user/a/a.jpg", 20)
                override suspend fun recordExisting(file: UploadPreparation.Reused) {
                    assertEquals("item", file.itemId)
                    assertEquals(20L, file.sizeBytes)
                    assertEquals(TaskPhase.SYNCING, last?.phase)
                    assertNull(last?.publication)
                    assertNull(last?.transferId)
                    assertEquals(0L, last?.completedBytes)
                    mappings++
                }
                override suspend fun recordPublication(receipt: UploadPublication) = error("No upload occurred")
            }
            assertEquals(TaskExecutionResult.Completed, io.run(task))
            assertEquals(1, io.mappings)
            assertEquals(0, io.sends)
            assertEquals(0, io.queries)
        }
    }
    @Test fun missingFileUploadsButFailedLookupDoesNot() = runTest {
        val missing = Io()
        assertEquals(TaskExecutionResult.Completed, missing.run(recoveryRow()))
        assertEquals(1, missing.sends)
        val unavailable = object : Io() {
            override suspend fun prepare(checkpoint: suspend (TaskCheckpoint, TransferProgress) -> Unit): UploadPreparation =
                error("NAS offline")
        }
        assertFailsWith<IllegalStateException> { unavailable.run(recoveryRow()) }
        assertEquals(0, unavailable.sends)
        assertEquals(0, unavailable.mappings)
    }
    @Test fun invalidReusedFileOrUndurableMappingCannotComplete() = runTest {
        val file = UploadPreparation.Reused(frozen, "item", "/spaces/sp_user/a/a.jpg", 20)
        for (invalid in listOf(file.copy(itemId = ""), file.copy(path = receipt.path), file.copy(sizeBytes = -1),
            file.copy(checkpoint = frozen.copy(albumId = null)), file.copy(checkpoint = frozen.copy(transferId = "other")))) {
            val io = object : Io() {
                override suspend fun prepare(checkpoint: suspend (TaskCheckpoint, TransferProgress) -> Unit) = invalid
            }
            assertIs<TaskExecutionResult.Failed>(io.run())
            assertEquals(0, io.sends)
            assertEquals(0, io.mappings)
        }
        val unavailable = object : Io() {
            override suspend fun prepare(checkpoint: suspend (TaskCheckpoint, TransferProgress) -> Unit) = file
            override suspend fun recordExisting(file: UploadPreparation.Reused) = error("mapping failed")
        }
        assertFailsWith<IllegalStateException> { unavailable.run() }
        assertEquals(0, unavailable.sends)
        assertNull(unavailable.last?.publication)
    }
    @Test fun replacementCannotAcceptAnAutoRenamedReceipt() = runTest {
        val io = object : Io() {
            override suspend fun prepare(checkpoint: suspend (TaskCheckpoint, TransferProgress) -> Unit) =
                UploadPreparation.Ready(frozen.copy(remoteRevision = "r1"), 20)
        }
        assertEquals(TaskExecutionResult.Failed("backup_target_changed", false), io.run())
        assertEquals(1, io.sends)
        assertEquals(0, io.mappings)
    }
    @Test fun restartAfterPublicationDoesNotOpenSourceOrQueryNetwork() = runTest {
        val io = Io()
        assertEquals(TaskExecutionResult.Completed, io.run(row.copy(checkpoint = frozen.copy(completedBytes=20, transferId="session", publication=receipt))))
        assertEquals(0,io.prepares); assertEquals(0,io.queries); assertEquals(0,io.sends); assertEquals(1,io.mappings)
        assertEquals("transfer.upload.completed", io.events.last().event)
        assertTrue(io.events.any { it.event == "transfer.upload.mapping_saved" })
        assertEquals(setOf("task"), io.events.map { it.fields["taskId"] }.toSet())
        assertFalse(io.events.toString().contains(receipt.path))
    }
    @Test fun lostFinalResponseQueriesSessionBeforeSourceAccess() = runTest {
        val io=Io()
        assertEquals(TaskExecutionResult.Completed,io.run(row.copy(checkpoint=frozen.copy(transferId="session",completedBytes=10))))
        assertEquals(1,io.queries);assertEquals(0,io.prepares);assertEquals(0,io.sends);assertEquals(receipt,io.last?.publication)
    }
    @Test fun mappingFailureLeavesReceiptAndNextAttemptOnlyRepairsMapping() = runTest {
        val io=object:Io() { override suspend fun recordPublication(receipt:UploadPublication) { error("db write failed") } }
        assertFailsWith<IllegalStateException> { io.run() }
        assertEquals("transfer.upload.failed", io.events.last().event)
        assertEquals("mapping", io.events.last().fields["stage"])
        assertFalse(io.events.any { it.event == "transfer.upload.completed" })
        val restarted=Io()
        assertEquals(TaskExecutionResult.Completed,restarted.run(row.copy(checkpoint=io.last)))
        assertEquals(0,restarted.prepares);assertEquals(0,restarted.sends);assertEquals(1,restarted.mappings)
    }
    @Test fun pendingAlbumCannotSucceedOrRetransmitAndLaterCanFinish() = runTest {
        val io=object:Io() { override suspend fun query(uploadId:String)=UploadSessionStatus.Published(receipt.copy(albumState="pending")) }
        assertIs<TaskExecutionResult.Failed>(io.run(row.copy(checkpoint=frozen.copy(transferId="session"))))
        assertEquals(0,io.prepares);assertEquals(0,io.sends);assertEquals(0,io.mappings)
        assertEquals("album_association_unconfirmed", io.events.last().fields["code"])
        assertEquals("association", io.events.last().fields["stage"])
        val restarted=Io()
        assertEquals(TaskExecutionResult.Completed,restarted.run(row.copy(checkpoint=io.last)))
        assertEquals(1,restarted.queries);assertEquals(0,restarted.prepares)
    }
    @Test fun preparationRetrySendsOnlyZeroBytesWithoutSource() = runTest {
        val io=object:Io() {
            override suspend fun query(uploadId:String)=UploadSessionStatus.Published(receipt.copy(preparationComplete=false))
            override suspend fun send(checkpoint:TaskCheckpoint,total:Long,count:Long,idempotencyKey:String,progress:suspend(TransferProgress)->Unit):UploadSessionStatus {
                sends++;assertEquals(0,count);assertEquals(20,checkpoint.completedBytes);return UploadSessionStatus.Published(receipt)
            }
        }
        assertEquals(TaskExecutionResult.Completed,io.run(row.copy(checkpoint=frozen.copy(transferId="session"))))
        assertEquals(0,io.prepares);assertEquals(1,io.sends)
    }
    @Test fun lostChunkReplyUsesServerOffsetAndSameIdempotencyIdentity() = runTest {
        val io=object:Io() {
            override suspend fun query(uploadId:String)=UploadSessionStatus.Receiving("session",15,20)
            override suspend fun send(checkpoint:TaskCheckpoint,total:Long,count:Long,idempotencyKey:String,progress:suspend(TransferProgress)->Unit):UploadSessionStatus {
                sends++; assertEquals(15,checkpoint.completedBytes);assertEquals(5,count);assertEquals("mobile-task",idempotencyKey)
                progress(TransferProgress(20,20));assertEquals(15,last?.completedBytes)
                return UploadSessionStatus.Published(receipt)
            }
        }
        assertEquals(TaskExecutionResult.Completed,io.run(row.copy(checkpoint=frozen.copy(transferId="session",completedBytes=10))))
        assertEquals(1,io.sends)
    }
    @Test fun firstReplyLostReplaysFrozenRequestWithSameKey() = runTest {
        var first:TaskCheckpoint?=null;var key:String?=null
        val io=object:Io() {
            override suspend fun send(checkpoint:TaskCheckpoint,total:Long,count:Long,idempotencyKey:String,progress:suspend(TransferProgress)->Unit):UploadSessionStatus {
                first=checkpoint;key=idempotencyKey;error("lost response")
            }
        }
        assertFailsWith<IllegalStateException> { io.run() }
        val retry=object:Io() {
            override suspend fun prepare(checkpoint:suspend(TaskCheckpoint,TransferProgress)->Unit)=UploadPreparation.Ready(requireNotNull(io.last),20)
            override suspend fun send(checkpoint:TaskCheckpoint,total:Long,count:Long,idempotencyKey:String,progress:suspend(TransferProgress)->Unit):UploadSessionStatus {
                assertEquals(first,checkpoint);assertEquals(key,idempotencyKey);return UploadSessionStatus.Published(receipt)
            }
        }
        assertEquals(TaskExecutionResult.Completed,retry.run(row.copy(checkpoint=io.last)))
    }
    @Test fun lostFirstChunkAdoptsEmptySessionBeforeResuming() = runTest {
        val io = object: Io() {
            override suspend fun send(checkpoint:TaskCheckpoint,total:Long,count:Long,idempotencyKey:String,progress:suspend(TransferProgress)->Unit):UploadSessionStatus {
                sends++
                assertEquals("mobile-task", idempotencyKey)
                return if(sends == 1) {
                    assertNull(checkpoint.transferId)
                    // Create exists, but the first chunk timed out and rolled back to zero.
                    UploadSessionStatus.Receiving("session", 0, 20)
                } else {
                    assertEquals(2, sends)
                    assertEquals("session", checkpoint.transferId)
                    assertEquals("session", last?.transferId) // durable before any continuation bytes
                    assertEquals(0, checkpoint.completedBytes)
                    UploadSessionStatus.Published(receipt)
                }
            }
        }
        assertEquals(TaskExecutionResult.Completed, io.run())
        assertEquals(2, io.sends); assertEquals(1, io.mappings)
    }
    @Test fun adoptedSessionStillRejectsAStalledContinuation() = runTest {
        val io = object: Io() {
            override suspend fun send(checkpoint:TaskCheckpoint,total:Long,count:Long,idempotencyKey:String,progress:suspend(TransferProgress)->Unit):UploadSessionStatus {
                sends++; assertTrue(sends <= 2, "No unbounded zero-progress loop")
                return UploadSessionStatus.Receiving("session", 0, 20)
            }
        }
        assertEquals(TaskExecutionResult.Failed("upload_no_progress", true), io.run())
        assertEquals(2, io.sends); assertEquals("session", io.last?.transferId)
    }
    @Test fun changedSourceOrDifferentSessionCannotAppend() = runTest {
        val io=object:Io() {
            override suspend fun query(uploadId:String)=UploadSessionStatus.Receiving("other-session",10,20)
        }
        // Preparation must preserve the original session as real adapters do.
        val bound=object:Io() {
            override suspend fun query(uploadId:String)=io.query(uploadId)
            override suspend fun prepare(checkpoint:suspend(TaskCheckpoint,TransferProgress)->Unit)=UploadPreparation.Ready(frozen.copy(transferId="session"),20)
        }
        assertIs<TaskExecutionResult.Failed>(bound.run(row.copy(checkpoint=frozen.copy(transferId="session"))))
        assertEquals(0,bound.sends)
    }
    @Test fun changedPrefixRejectsAppendAndFinalizingDoesNotOpenSource() = runTest {
        val changed=object:Io() {
            override suspend fun query(uploadId:String)=UploadSessionStatus.Receiving("session",10,20,10,"prefix")
            override suspend fun verifyPrefix(status:UploadSessionStatus.Receiving)=false
        }
        assertEquals(TaskExecutionResult.Failed("upload_source_changed",false),changed.run(row.copy(checkpoint=frozen.copy(transferId="session"))))
        assertEquals(0,changed.sends)
        val finalizing=object:Io() { override suspend fun query(uploadId:String)=UploadSessionStatus.Deferred("upload_finalizing") }
        assertEquals(TaskExecutionResult.Failed("upload_finalizing",true),finalizing.run(row.copy(checkpoint=frozen.copy(transferId="session"))))
        assertEquals(0,finalizing.prepares);assertEquals(0,finalizing.sends)
    }
    @Test fun downloadCompleteAndCommitPrecedeZipRestart() {
        val cp=TaskCheckpoint(20,"destination",phase=TaskPhase.SYNCING)
        assertEquals(DownloadRecoveryAction.COMPLETE,downloadRecoveryAction(true,true,20,cp))
        assertEquals(DownloadRecoveryAction.COMMIT,downloadRecoveryAction(true,false,20,cp))
        assertEquals(DownloadRecoveryAction.RESTART,downloadRecoveryAction(true,false,10,cp))
        assertEquals(DownloadRecoveryAction.RESUME,downloadRecoveryAction(false,false,10,cp.copy(phase=TaskPhase.TRANSFERRING)))
    }
}
