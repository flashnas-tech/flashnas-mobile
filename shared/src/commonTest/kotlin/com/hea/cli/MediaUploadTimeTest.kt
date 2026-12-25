package com.hea.cli

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.fs.ContentRef
import com.hea.cli.mobile.backup.*
import com.hea.cli.mobile.media.selectMediaUploadTime
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import com.hea.cli.protocol.filecenter.FileTime
import com.hea.cli.protocol.filecenter.FileTimeOrigin
import kotlinx.coroutines.test.runTest
import kotlin.test.*

/** Date/units and backup-boundary contracts, not real-device acceptance. */
class MediaUploadTimeTest {
    @Test fun cameraTimeWinsOverRecentImportAndModification() {
        val captured = 1_577_836_800_123L
        assertEquals(FileTime(captured, FileTimeOrigin.CAPTURED),
            selectMediaUploadTime(captured, 1_700_000_000, 1_700_000_001, useTakenAt = true))
    }

    @Test fun wechatWithoutCapturePreservesOldFileTimeAfterRecentImport() {
        val expected = FileTime(1_577_836_800_000, FileTimeOrigin.FILE_MODIFIED)
        for (missing in listOf(null, 0L, -1L)) {
            assertEquals(expected, selectMediaUploadTime(missing, 1_700_000_001, 1_577_836_800, useTakenAt = true))
        }
    }

    @Test fun invalidLibraryTimesFallBackToOriginalModificationOrStayUnknown() {
        assertEquals(FileTime(1_577_836_800_000, FileTimeOrigin.FILE_MODIFIED),
            selectMediaUploadTime(null, 0, 1_577_836_800, useTakenAt = true))
        assertNull(selectMediaUploadTime(0, Long.MAX_VALUE, -1, useTakenAt = true))
        // Flutter plugin may provide only DATE_ADDED as its creation-time source.
        assertEquals(FileTime(1_700_000_000_000, FileTimeOrigin.MEDIA_ADDED),
            selectMediaUploadTime(1_577_836_800_000, 1_700_000_000, null, useTakenAt = false))
    }

    @Test fun backupPlanCarriesOriginalTimeIntoUploadAfterStaging() = runTest {
        val scope = AccountScope(ServerIdentity("server"), "user")
        val originalTime = FileTime(1_577_836_800_000, FileTimeOrigin.MEDIA_ADDED)
        val item = BackupItem(ContentRef("content://media/42"), "revision", "wechat.jpg", 12,
            sourceTime = originalTime)
        val probe = object : BackupRemoteProbe {
            override val scope = scope
            override suspend fun probe(policy: BackupPolicy, item: BackupItem) = Outcome.Success(RemoteBackupProbe(false, false))
        }
        val policy = BackupPolicy(scope, "photos", BackupKind.PHOTO_BACKUP, true, emptyList(), RemotePath("/backup"))
        val plan = assertIs<Outcome.Success<BackupPlan>>(DefaultBackupPlanner(scope).plan(policy, listOf(item), probe)).value
        val payload = assertIs<TaskPayload.Backup>(plan.tasks.single().payload)
        assertEquals(originalTime, payload.sourceTime)
        // A merged/staged file can have a new filesystem mtime; task time stays original.
        val request = payload.copy(source = ContentRef("hea-private:staged-file")).toUploadRequest(sizeBytes = 12)
        assertEquals(originalTime, request.sourceTime)
        assertEquals("revision", request.sourceRevision)
    }

    @Test fun backupSkipsOnlyAfterRemoteCompleteTargetSizeMatchesFlutterRule() = runTest {
        val scope = AccountScope(ServerIdentity("server"), "user")
        val item = BackupItem(ContentRef("content://media/42"), "revision", "wechat.jpg", 12)
        val policy = BackupPolicy(scope, "photos", BackupKind.PHOTO_BACKUP, true, emptyList(), RemotePath("/backup"))
        val probe = object : BackupRemoteProbe {
            override val scope = scope
            override suspend fun probe(policy: BackupPolicy, item: BackupItem) =
                Outcome.Success(RemoteBackupProbe(exists = true, complete = true, remoteSizeBytes = 12))
        }
        val plan = assertIs<Outcome.Success<BackupPlan>>(DefaultBackupPlanner(scope).plan(policy, listOf(item), probe)).value
        assertEquals(1, plan.skipped)
        assertTrue(plan.tasks.isEmpty())
    }
}
