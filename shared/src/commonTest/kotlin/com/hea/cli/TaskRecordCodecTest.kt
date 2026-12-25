package com.hea.cli

import com.hea.cli.common.scope.*
import com.hea.cli.fs.ContentRef
import com.hea.cli.mobile.media.*
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import com.hea.cli.protocol.filecenter.*
import kotlin.test.*
import kotlinx.serialization.json.*

class TaskRecordCodecTest {
    private val scope = AccountScope(ServerIdentity("server-one"), "user-one")
    private val path = RemotePath("/spaces/sp_user/files/照片 🏠.jpg")
    private val source = ContentRef("image-ref")
    private val large = 9_007_199_254_740_993L
    private val motion =
        MotionPhotoUpload(
            MotionPhotoSource(
                MotionPhotoPartRef(
                    MotionPhotoPart.PRIMARY_IMAGE,
                    source,
                    "image/jpeg",
                    123,
                    "image-v1",
                ),
                MotionPhotoPartRef(
                    MotionPhotoPart.MOTION_VIDEO,
                    ContentRef("video-ref"),
                    "video/quicktime",
                    456,
                    "video-v2",
                ),
                MotionPhotoSourceLayout.IOS_PHOTOS_PAIR,
                MotionPhotoDetectionEvidence.IOS_SYSTEM_LIVE_PHOTO_FLAG,
            ),
            ContentRef("merged-ref"),
        )

    private fun record(payload: TaskPayload) =
        TaskRecord(
            TaskRef(scope, "task-one"),
            TaskRequest(scope, payload, "dedup-key"),
            TaskState.PAUSED,
            large,
            attempts = 2,
            progress = TransferProgress(large, large + 1, 123, 3, true),
            checkpoint =
                TaskCheckpoint(
                    large,
                    "transfer",
                    "source-rev",
                    "remote-rev",
                    ContentRef("work"),
                    path.value,
                    large,
                    buildJsonObject {
                        put("caption", "照片")
                        put("precise", large)
                    },
                    "album",
                    mapOf("capturedAt" to "EXIF"),
                    TaskPhase.SYNCING,
                    UploadPublication(
                        "upload",
                        "item",
                        path.value,
                        large,
                        "album",
                        "attached",
                        true,
                    ),
                ),
            nextAttemptAtEpochMillis = large,
            failureCode = "account_session_stopped",
        )

    @Test
    fun allPayloadsKeepPreciseValuesAndCheckpoint() {
        val payloads =
            listOf(
                TaskPayload.Upload(
                    source,
                    path,
                    "照片.jpg",
                    motionPhoto = motion,
                    sourceFileTimes = SourceFileTimes(large, large + 1),
                    sourceMetadata = buildJsonObject { put("precise", large) },
                    captureTimeEvidence = mapOf("x" to "exif"),
                    keepBothOnConflict = true,
                ),
                TaskPayload.Download(DownloadRequest(DownloadSource.File(path)), "file", "rev"),
                TaskPayload.Download(
                    DownloadRequest(
                        DownloadSource.Directory(path),
                        ArchiveOptions(fileName = "照片.zip"),
                    ),
                    null,
                    null,
                ),
                TaskPayload.Backup(
                    BackupKind.PHOTO_BACKUP,
                    "policy",
                    source,
                    "source-rev",
                    path,
                    "照片.jpg",
                    motionPhoto = motion,
                    resumableOffset = large,
                    sourceFileTimes = SourceFileTimes(large, large + 1),
                ),
                TaskPayload.AlbumMetadataBackup("policy", "album", "rev"),
                TaskPayload.RemoteDownload("remote-job"),
            )
        for (payload in payloads) {
            val expected = record(payload)
            assertEquals(expected, TaskRecordCodec.decode(TaskRecordCodec.encode(expected), scope))
        }
    }

    @Test
    fun indexedDownloadKeepsObjectReferenceAndDisplayNameAfterRestart() {
        val request = DownloadRequest(DownloadSource.File(RemotePath("/spaces/sp_user/items/original")))
        val expected = record(TaskPayload.Download(request, null, null, fileName = "家庭 笔记.txt"))
        assertEquals(expected, TaskRecordCodec.decode(TaskRecordCodec.encode(expected), scope))
        for (invalid in listOf("", "..", "nested/name", "../outside")) {
            kotlin.test.assertFailsWith<IllegalArgumentException> {
                TaskPayload.Download(request, null, null, fileName = invalid)
            }
        }
    }

    @Test
    fun nullableFieldsAndAllStatesRoundTrip() {
        for (state in TaskState.entries) {
            val expected =
                TaskRecord(
                    TaskRef(scope, "id"),
                    TaskRequest(scope, TaskPayload.RemoteDownload("job"), "key"),
                    state,
                    0,
                )
            assertEquals(expected, TaskRecordCodec.decode(TaskRecordCodec.encode(expected), scope))
        }
    }

    @Test
    fun rejectsOtherUserAndOtherServer() {
        val json = TaskRecordCodec.encode(record(TaskPayload.RemoteDownload("remote")))
        for (other in
            listOf(
                AccountScope(scope.server, "user-two"),
                AccountScope(ServerIdentity("server-two"), scope.userId),
            )) {
            assertFails { TaskRecordCodec.decode(json, other) }
        }
    }

    @Test
    fun rejectsUnknownSchemaAndOverflowingBattery() {
        val json =
            Json.parseToJsonElement(
                    TaskRecordCodec.encode(record(TaskPayload.RemoteDownload("remote")))
                )
                .jsonObject
        assertFails {
            TaskRecordCodec.decode(
                JsonObject(json + ("schema" to JsonPrimitive(2))).toString(),
                scope,
            )
        }
        val badConstraints =
            JsonObject(
                json.getValue("constraints").jsonObject +
                    ("battery" to JsonPrimitive(4_294_967_296L))
            )
        assertFails {
            TaskRecordCodec.decode(
                JsonObject(json + ("constraints" to badConstraints)).toString(),
                scope,
            )
        }
    }
}
