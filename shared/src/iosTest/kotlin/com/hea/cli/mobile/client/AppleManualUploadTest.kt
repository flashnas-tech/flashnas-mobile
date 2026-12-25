@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package com.hea.cli.mobile.client

import com.hea.cli.common.scope.*
import com.hea.cli.fs.ContentRef
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import platform.Foundation.*
import kotlin.test.*

class AppleManualUploadTest {
    private val scope=AccountScope(ServerIdentity("upload"),"user")
    private val bytes=ByteArray(5*1024*1024){(it%251).toByte()}
    private fun record(saved:TaskCheckpoint?=null, keepBoth:Boolean?=true)=TaskRecord(TaskRef(scope,"task-one"),TaskRequest(scope,
        TaskPayload.Upload(ContentRef("source"),RemotePath("/spaces/sp_user/files"),"test.bin",keepBothOnConflict=keepBoth),"key"),TaskState.RUNNING,1,checkpoint=saved)
    private fun receiving(offset:Long)=fields("state" to "receiving","progress" to fields("uploadId" to "server-session","offsetBytes" to offset,"totalBytes" to bytes.size,
        "prefixBytes" to 65536,"prefixSha256" to sha256(bytes.copyOfRange(0,65536))))
    private fun completed(name:String="test.bin")=fields("state" to "completed","result" to fields("uploadId" to "server-session","file" to fields(
        "itemId" to "file-one","name" to name,"kind" to "file","location" to fields("spaceId" to "sp_user","path" to name),"times" to fields(),"size" to bytes.size)))
    @Test fun resumeUsesQueryConfirmedOffsetAndPublicationNeedsNoSource()=runTest {
        val file=NSTemporaryDirectory()+"upload-${uuid()}";bytes.data().writeToFile(file,true)
        var saved:TaskCheckpoint?=null;var sent=0L;var publications=0
        val first=AppleManualUpload(query={error("no session yet")},send={source,metadata,offset,count,key->
            assertEquals("autoRename", metadata.text("conflict"))
            assertEquals("mobile-task-one",key);assertEquals(0L,offset)
            val reader=source.open(offset);var actual=0L
            try {while(actual<count){actual+=(reader.read(minOf(65536L,count-actual).toInt()) ?: error("truncated")).size}}finally{reader.close()}
            sent=actual;receiving(sent)
        },published={publications++})
        assertFailsWith<CancellationException> {first.run(record(),file){next,_->saved=next;if(next.transferId!=null)throw CancellationException()}}
        assertEquals(TASK_UPLOAD_CHUNK_BYTES,saved?.completedBytes)
        val second=AppleManualUpload(query={assertEquals("server-session",it);receiving(sent)},send={_,metadata,offset,count,key->
            assertNull(key);assertEquals(sent,offset);assertEquals(bytes.size-sent,count);assertEquals("server-session",metadata.text("uploadId"));completed("test (1).bin")
        },published={publications++})
        assertEquals(TaskExecutionResult.Completed,second.run(record(saved),file){next,_->saved=next})
        assertEquals("/spaces/sp_user/files/test (1).bin",saved?.remotePath)
        assertEquals(1,publications)
        AppleIO.remove(file)
        assertEquals(TaskExecutionResult.Completed,AppleManualUpload(query={error("saved receipt")},send={_,_,_,_,_->error("no reupload")},published={publications++})
            .run(record(saved),file){next,_->saved=next})
        assertEquals(2,publications)
    }
    @Test fun failedFirstResponseReusesIdenticalIdempotencyKey()=runTest {
        val file=NSTemporaryDirectory()+"upload-${uuid()}";bytes.data().writeToFile(file,true)
        val keys=mutableListOf<String?>();var saved:TaskCheckpoint?=null
        val runner=AppleManualUpload(query={error("unknown session")},send={_,metadata,_,_,key->
            assertEquals("fail",metadata.text("conflict"));keys+=key;throw CancellationException()
        },published={error("not published")})
        repeat(2){assertFailsWith<CancellationException>{runner.run(record(saved, keepBoth=null),file){next,_->saved=next}}}
        assertEquals(listOf<String?>("mobile-task-one","mobile-task-one"),keys)
    }
    @Test fun albumUploadRequiresConfirmedMembershipAndKeepsTargetOnResume()=runTest {
        val file=NSTemporaryDirectory()+"album-upload-${uuid()}";bytes.data().writeToFile(file,true)
        val base=record()
        val request=base.request.copy(payload=(base.request.payload as TaskPayload.Upload).copy(albumId="album-one"))
        var saved:TaskCheckpoint?=null
        val runner=AppleManualUpload(query={error("first send")},send={_,metadata,_,_,_->
            assertEquals("album-one",metadata.obj("album").text("albumId"))
            completed()
        },published={error("missing membership must not publish")})
        val result=runner.run(base.copy(request=request),file){next,_->saved=next}
        assertEquals(TaskExecutionResult.Failed("album_association_unconfirmed",true),result)
        assertEquals("album-one",saved?.albumId)
        AppleIO.remove(file)
        var recorded=false
        val receipt=completed().toMutableMap()
        receipt["result"]=JsonObject(completed().obj("result") + ("album" to fields("albumId" to "album-one","state" to "added")))
        val resumed=AppleManualUpload(query={JsonObject(receipt)},send={_,_,_,_,_->error("no source or reupload")},published={recorded=true})
        assertEquals(TaskExecutionResult.Completed,resumed.run(base.copy(request=request,checkpoint=saved),file){next,_->saved=next})
        assertTrue(recorded)
    }

}
