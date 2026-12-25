package com.hea.cli

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.scope.AccountRecord
import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.mobile.backup.AlbumBackupItem
import com.hea.cli.mobile.backup.AlbumSyncOperation
import com.hea.cli.mobile.backup.BackupConditions
import com.hea.cli.mobile.task.NetworkRequirement
import com.hea.cli.common.content.MediaPreviewCacheKey
import com.hea.cli.common.content.MediaVariant
import com.hea.cli.fs.FsNodeKind
import com.hea.cli.fs.toFsNode
import com.hea.cli.protocol.filecenter.UploadProbe
import com.hea.cli.protocol.filecenter.FileEntry
import com.hea.cli.protocol.filecenter.FileKind
import com.hea.cli.protocol.filecenter.ArchiveFormat
import com.hea.cli.protocol.filecenter.ArchiveOptions
import com.hea.cli.protocol.filecenter.DownloadRequest
import com.hea.cli.protocol.filecenter.DownloadSource
import com.hea.cli.protocol.common.Outcome
import com.hea.cli.protocol.common.Page
import com.hea.cli.protocol.common.PageRequest
import com.hea.cli.protocol.common.ProtocolFailure
import com.hea.cli.protocol.common.RemotePath
import com.hea.cli.protocol.common.TransferLimits
import com.hea.cli.protocol.usercenter.RegisteredUser
import com.hea.cli.protocol.usercenter.CreatedUser
import com.hea.cli.protocol.usercenter.UserRole
import com.hea.cli.protocol.common.UserIdentity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class ProtocolContractsTest {
    @Test
    fun paginationAndIdentityRejectInvalidValues() {
        assertFailsWith<IllegalArgumentException> { PageRequest(0, 30) }
        assertFailsWith<IllegalArgumentException> { PageRequest(1, 0) }
        assertFailsWith<IllegalArgumentException> { UserIdentity("", "dev") }
        assertFailsWith<IllegalArgumentException> { RemotePath("") }
    }

    @Test
    fun fileContractKeepsBusinessResultSeparateFromTransport() {
        val file = FileEntry("report.pdf", RemotePath("/fc/files/dev/report.pdf"), FileKind.FILE)
        val result: Outcome<Page<FileEntry>> = Outcome.Success(Page(listOf(file), 1, 30))
        assertEquals("report.pdf", assertIs<Outcome.Success<Page<FileEntry>>>(result).value.items.single().name)

        val failure: Outcome<Page<FileEntry>> = Outcome.Failure(ProtocolFailure.Unavailable)
        assertIs<ProtocolFailure.Unavailable>(assertIs<Outcome.Failure>(failure).reason)
    }

    @Test
    fun fileCenterMetadataProjectionPreservesStableIdsAndMediaAccessPaths() {
        val entry = FileEntry(
            name = "motion.jpg",
            path = RemotePath("/fc/files/dev/motion.jpg"),
            kind = FileKind.FILE,
            sizeBytes = 4096,
            mimeType = "image/jpeg",
            createdAt = "2026-10-02T09:00:00Z",
            modifiedAt = "2026-10-01T12:00:00Z",
            takenAt = "2022-04-05T08:30:00Z",
            motionPhoto = true,
            thumbnailPath = RemotePath("/fc/files/dev/.thumb/motion.jpg"),
            id = "file-42",
            parentId = "folder-7",
        )

        val node = entry.toFsNode()

        assertEquals("file-42", node.id)
        assertEquals("folder-7", node.parentId)
        assertEquals(entry.path.value, node.path.value)
        assertEquals(FsNodeKind.FILE, node.kind)
        assertEquals("2026-10-02T09:00:00Z", node.createdAt)
        assertEquals("2022-04-05T08:30:00Z", node.takenAt)
        assertEquals(entry.thumbnailPath?.value, node.thumbnailPath?.value)
        assertEquals(true, node.motionPhoto)
    }

    @Test
    fun directoryDownloadRequiresZipArchiveAndSingleFileDoesNot() {
        val directory = DownloadRequest(
            source = DownloadSource.Directory(RemotePath("/photos")),
            archive = ArchiveOptions(format = ArchiveFormat.ZIP),
        )
        assertIs<DownloadSource.Directory>(directory.source)
        assertEquals(ArchiveFormat.ZIP, directory.archive?.format)

        assertFailsWith<IllegalArgumentException> {
            DownloadRequest(source = DownloadSource.Directory(RemotePath("/photos")))
        }
        assertFailsWith<IllegalArgumentException> {
            DownloadRequest(
                source = DownloadSource.File(RemotePath("/photos/a.jpg")),
                archive = ArchiveOptions(),
            )
        }
        assertFailsWith<IllegalArgumentException> {
            ArchiveOptions(fileName = "nested/archive.zip")
        }
    }

    @Test
    fun transferLimitsRejectUnsafeValues() {
        assertEquals(1, TransferLimits().maxConcurrentJobs)
        assertFailsWith<IllegalArgumentException> { TransferLimits(maxBytesPerSecond = 0) }
        assertFailsWith<IllegalArgumentException> { TransferLimits(maxConcurrentJobs = 0) }
    }

    @Test
    fun backupConditionsSupportAnyNetworkAndValidateBattery() {
        val conditions = BackupConditions(network = NetworkRequirement.ANY, minimumBatteryPercent = 20)
        assertEquals(NetworkRequirement.ANY, conditions.network)
        assertFailsWith<IllegalArgumentException> { BackupConditions(minimumBatteryPercent = 101) }
    }

    @Test
    fun uploadProbeKeepsResumeOffsetBoundedByRemoteSize() {
        val probe = UploadProbe(
            exists = true,
            remoteSizeBytes = 128,
            resumableOffset = 64,
        )
        assertEquals(64, probe.resumableOffset)
        assertFailsWith<IllegalArgumentException> {
            UploadProbe(exists = true, remoteSizeBytes = 10, resumableOffset = 11)
        }
    }

    @Test
    fun albumOperationsCarryRevisionAndMembershipChanges() {
        val item = AlbumBackupItem("album-1", "Trips", revision = "r2", mediaIds = listOf("m1", "m2"))
        val operation = AlbumSyncOperation.Create(item)
        assertEquals("r2", (operation as AlbumSyncOperation.Create).item.revision)
        assertEquals(listOf("m1", "m2"), operation.item.mediaIds)
    }

    @Test
    fun previewCacheKeyIncludesAccountAndVariant() {
        val scope = AccountScope(ServerIdentity("device-a"), "user-a")
        val thumbnail = MediaPreviewCacheKey(scope, "media-1", MediaVariant.THUMBNAIL, "r1")
        val full = thumbnail.copy(variant = MediaVariant.FULL)
        assertEquals(scope, thumbnail.scope)
        assertEquals(MediaVariant.FULL, full.variant)
        assertEquals("r1", full.sourceRevision)
    }

    @Test
    fun accountScopeIncludesBothUserFieldsAndDevice() {
        val context = AccountRecord(AccountScope(ServerIdentity("device-id"), "random-user-id"), UserIdentity("random-user-id", "dev"))
        assertEquals("random-user-id", context.user.userId)
        assertEquals("dev", context.user.userName)
        assertEquals("device-id", context.scope.server.deviceId)

        assertEquals("new-user-id", RegisteredUser("new-user-id").userId)
        assertEquals(context.user, CreatedUser(context.user, UserRole.MEMBER).identity)
    }
}
