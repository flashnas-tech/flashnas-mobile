package com.hea.cli

import com.hea.cli.common.scope.*
import com.hea.cli.fs.*
import com.hea.cli.mobile.client.*
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.filecenter.*
import com.hea.cli.protocol.common.RemotePath
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class AlbumDownloadsTest {
    @Test fun albumArchiveIsOnePersistedTask() {
        val payload = albumArchiveDownload("album", "A/B")
        assertEquals("A_B.zip", payload.request.archive?.fileName)
        assertEquals("/albums/album/archive", albumArchivePath(payload.request.source as DownloadSource.Album))
        assertNull(payload.photos)
        val scope = AccountScope(ServerIdentity("server"), "user")
        val record = TaskRecord(TaskRef(scope,"task"), TaskRequest(scope,payload,"key"), TaskState.QUEUED, revision=0)
        assertEquals(payload, TaskRecordCodec.decode(TaskRecordCodec.encode(record), scope).request.payload)
    }
    @Test fun photoDestinationSurvivesTaskPersistence() {
        val scope=AccountScope(ServerIdentity("server"),"u")
        val payload=TaskPayload.Download(DownloadRequest(DownloadSource.File(RemotePath("/spaces/sp_u/files/a.jpg"))),"a",null,
            photos=PhotoDownloadTarget("旅行","a.jpg","image/jpeg",motionPhoto=true))
        val record=TaskRecord(TaskRef(scope,"task"),TaskRequest(scope,payload,"key"),TaskState.QUEUED,revision=0)
        assertEquals(payload,TaskRecordCodec.decode(TaskRecordCodec.encode(record),scope).request.payload)
        assertEquals("A_B_C",photoAlbumDirectory("A/B\\C"))
    }

    @Test fun oneAlbumIsCompleteAfterMembershipIsConfirmed() = runTest {
        val scope = AccountScope(ServerIdentity("nas"), "user")
        val photo = FsNode("one", null, "one.jpg", AccessPath("/spaces/sp_user/files/one.jpg"),
            FsNodeKind.FILE, mimeType = "image/jpeg", revision = "r1")
        var manifest = ""
        val payload = assertNotNull(prepareAlbumImport(
            listOf("a" to "旅行"),
            page = { id, page ->
                assertEquals("a" to 1, id to page)
                ClientNodes(listOf(photo), false)
            },
            store = { _, block -> manifest = block },
        ))
        var record = TaskRecord(TaskRef(scope, "task"), TaskRequest(scope, payload, "batch"),
            TaskState.RUNNING, revision = 1)
        val library = mutableMapOf<String, MutableList<String>>()
        val result = runAlbumImport(record, read = { manifest }, checkpoint = { next, _ ->
            assertEquals(listOf("one.jpg"), library["旅行"]?.toList())
            record = record.copy(checkpoint = next)
        }) { child, _, _ ->
            val item = child.request.payload as TaskPayload.Download
            assertNull(item.request.archive)
            assertEquals("/spaces/sp_user/items/one", (item.request.source as DownloadSource.File).path.value)
            val target = assertNotNull(item.photos)
            assertNull(record.albumImportResult())
            library.getOrPut(target.albumName) { mutableListOf() }.add(target.fileName)
            TaskExecutionResult.Completed
        }
        assertEquals(TaskExecutionResult.Completed, result)
        assertEquals("1 / 1", record.albumProgress())
        assertEquals(AlbumImportResult.COMPLETE, record.copy(state = TaskState.SUCCEEDED).albumImportResult())
    }
}
