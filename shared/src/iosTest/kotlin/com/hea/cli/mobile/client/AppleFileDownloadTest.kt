@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package com.hea.cli.mobile.client

import com.hea.cli.common.scope.*
import com.hea.cli.fs.*
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import com.hea.cli.protocol.filecenter.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import platform.Foundation.*
import kotlin.test.*

class AppleFileDownloadTest {
    private val scope = AccountScope(ServerIdentity("download-recovery"), "user")
    private val bytes = ByteArray(3 * 1024 * 1024 + 17) { (it % 251).toByte() }
    private fun record(checkpoint: TaskCheckpoint? = null): TaskRecord {
        val request = TaskRequest(scope, TaskPayload.Download(DownloadRequest(DownloadSource.File(RemotePath("/spaces/sp_user/files/test.bin"))),null,null), "test")
        return TaskRecord(TaskRef(scope,"3cc7c879-4cb2-4556-9adf-35dd65c68463"),request,TaskState.RUNNING,1,checkpoint=checkpoint)
    }
    private fun content(revision: String = "v1", opened: (Long) -> Unit = {}): RemoteContent = RemoteContent(object : BinarySource {
        override val sizeBytes = bytes.size.toLong()
        override suspend fun open(offset: Long): BinaryReader {
            opened(offset)
            return object : BinaryReader {
                var position = offset.toInt()
                override suspend fun read(maxBytes: Int): ByteArray? {
                    if (position == bytes.size) return null
                    val end = minOf(bytes.size,position+maxBytes)
                    return bytes.copyOfRange(position,end).also { position=end }
                }
                override suspend fun close() {}
            }
        }
    }, bytes.size.toLong(),revision=revision)
    private fun target() = NSTemporaryDirectory()+"download-checkpoint-${uuid()}/test.bin"

    @Test fun confirmedOffsetSurvivesCancellationAndUnconfirmedTailIsTrimmed() = runTest {
        val file=target();var saved:TaskCheckpoint?=null
        assertFailsWith<CancellationException> {
            AppleFileDownload {content()}.run(record(),file) {next,_ ->
                saved=next
                if(next.completedBytes==1024L*1024) throw CancellationException("test interruption")
            }
        }
        val offset=assertNotNull(saved).completedBytes
        val output=NSFileHandle.fileHandleForWritingAtPath("$file.part")!!
        AppleIO.seek(output,offset);AppleIO.write(output,byteArrayOf(9,9,9));AppleIO.close(output)
        var reopened=-1L
        AppleFileDownload {content(opened={reopened=it})}.run(record(saved),file) {next,_->saved=next}
        assertEquals(offset,reopened)
        assertEquals(TaskPhase.SYNCING,saved?.phase)
        assertContentEquals(bytes,NSData.dataWithContentsOfFile(file)!!.bytesArray())
    }
    @Test fun changedRevisionAndTruncatedTargetNeverAppend() = runTest {
        val file=target();var saved:TaskCheckpoint?=null
        assertFailsWith<CancellationException> {
            AppleFileDownload {content()}.run(record(),file) {next,_ ->saved=next;if(next.completedBytes>0)throw CancellationException()}
        }
        assertEquals("source_changed",assertFailsWith<ClientException> {
            AppleFileDownload {content("v2")}.run(record(saved),file) {_,_->error("must not commit")}
        }.code)
        AppleIO.close(AppleIO.openWrite("$file.part"))
        assertEquals("download_target_changed",assertFailsWith<ClientException> {
            AppleFileDownload {content()}.run(record(saved),file) {_,_->error("must not commit")}
        }.code)
    }
    @Test fun syncingRecoveryCommitsOnceWithoutOpeningNetwork() = runTest {
        val file=target();var saved:TaskCheckpoint?=null
        assertFailsWith<CancellationException> {
            AppleFileDownload {content()}.run(record(),file) {next,_ ->saved=next;if(next.phase==TaskPhase.SYNCING)throw CancellationException()}
        }
        val replay=AppleFileDownload {error("no network after synced")}
        replay.run(record(saved),file) {_,_->error("already checkpointed")}
        replay.run(record(saved),file) {_,_->error("already published")}
        assertContentEquals(bytes,NSData.dataWithContentsOfFile(file)!!.bytesArray())
    }
}
