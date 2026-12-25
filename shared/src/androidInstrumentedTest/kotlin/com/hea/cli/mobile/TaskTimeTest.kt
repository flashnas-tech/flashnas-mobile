package com.hea.cli.mobile

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.fs.ContentRef
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.RemotePath
import com.hea.cli.protocol.filecenter.FileTime
import com.hea.cli.protocol.filecenter.FileTimeOrigin
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.*

/** Isolated persistence contract; no user media is scanned or changed. */
@RunWith(AndroidJUnit4::class)
class TaskTimeTest {
    @Test fun uploadAndBackupTimesSurviveProcessPersistence() {
        val scope = AccountScope(ServerIdentity("test-server"), "test-user")
        val time = FileTime(1_577_836_800_000, FileTimeOrigin.MEDIA_ADDED)
        val payloads = listOf(
            TaskPayload.Upload(ContentRef("content://test/42"), RemotePath("/backup"), "photo.jpg", sourceTime = time),
            TaskPayload.Backup(BackupKind.PHOTO_BACKUP, "policy", ContentRef("content://test/42"), "r1",
                RemotePath("/backup"), "photo.jpg", sourceTime = time),
        )
        for (payload in payloads) {
            val record = TaskRecord(TaskRef(scope, "job"), TaskRequest(scope, payload, "dedup"), TaskState.QUEUED, 0)
            val encoded = TaskJson.encode(record)
            assertEquals(payload, TaskJson.decode(encoded, scope).request.payload)
            val withoutTime = JSONObject(encoded).also { it.getJSONObject("payload").remove("sourceTime") }.toString()
            when (val restored = TaskJson.decode(withoutTime, scope).request.payload) {
                is TaskPayload.Upload -> assertNull(restored.sourceTime)
                is TaskPayload.Backup -> assertNull(restored.sourceTime)
                else -> fail("unexpected payload")
            }
        }
    }
    @Test fun backupProfileAndOriginalTargetSurviveRestart() {
        val scope = AccountScope(ServerIdentity("server"), "user")
        val profile = com.hea.cli.mobile.backup.BackupProfile("Phone", "work")
        val payload = TaskPayload.Backup(BackupKind.PHOTO_BACKUP, profile.policyId, ContentRef("content://test/1"), "r1",
            RemotePath("/spaces/sp_user/files/Work"), "photo.jpg", profile = profile)
        val record = TaskRecord(TaskRef(scope,"job"), TaskRequest(scope,payload,"dedup"), TaskState.PAUSED, 1,
            checkpoint = TaskCheckpoint(4096, "upload-id"))
        val restored = TaskJson.decode(TaskJson.encode(record),scope)
        assertEquals(payload,restored.request.payload)
        assertEquals(record.checkpoint,restored.checkpoint)
        val old = JSONObject(TaskJson.encode(record)).also { it.getJSONObject("payload").remove("profile") }
        assertNull((TaskJson.decode(old.toString(),scope).request.payload as TaskPayload.Backup).profile)
    }
    @Test fun firstChunkMetadataAndAlbumSurviveRestartWithoutReparsingStaging() {
        val scope = AccountScope(ServerIdentity("server-a"), "user-a")
        val metadata = kotlinx.serialization.json.Json.parseToJsonElement("""{"modifiedAt":1600000000000,"fileMetadata":{"observedAt":1800000000000,"media":{"capturedAt":1500000000000,"tags":{"exif:Model":"Camera"}}}}""") as kotlinx.serialization.json.JsonObject
        val evidence = mapOf("source" to "exif:DateTimeOriginal", "exif:DateTimeOriginal" to "2017:07:14 10:40:00")
        val payload = TaskPayload.Upload(ContentRef("hea-private:staged"), RemotePath("/spaces/user-a/files/旅行"), "IMG.jpg",
            albumId = "source-album", sourceMetadata = metadata, captureTimeEvidence = evidence)
        val record = TaskRecord(TaskRef(scope, "job-a"), TaskRequest(scope, payload, "dedup-a"), TaskState.PAUSED, 1,
            checkpoint = TaskCheckpoint(4096, "upload-a", sourceRevision = "hash:9000", sourceMetadata = metadata, albumId = "source-album", metadataObservedAt = 1800000000000, captureTimeEvidence = evidence))
        val restored = TaskJson.decode(TaskJson.encode(record), scope)
        assertEquals(record.checkpoint, restored.checkpoint)
        assertEquals(payload, restored.request.payload)
        assertEquals(metadata, restored.checkpoint?.sourceMetadata)
        assertFalse(restored.checkpoint!!.sourceMetadata.toString().contains("captureTimeEvidence"))
        val oldRecord = JSONObject(TaskJson.encode(record)).apply {
            getJSONObject("payload").remove("captureTimeEvidence")
            getJSONObject("checkpoint").remove("captureTimeEvidence")
        }
        val oldRestored = TaskJson.decode(oldRecord.toString(), scope)
        assertTrue(oldRestored.checkpoint!!.captureTimeEvidence.isEmpty())
        assertTrue((oldRestored.request.payload as TaskPayload.Upload).captureTimeEvidence.isEmpty())
        assertFailsWith<IllegalArgumentException> { TaskJson.decode(TaskJson.encode(record), scope.copy(userId = "user-b")) }
    }

}
