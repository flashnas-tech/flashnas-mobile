package com.hea.cli

import com.hea.cli.common.content.LocalContentRef
import com.hea.cli.common.scope.*
import com.hea.cli.mobile.backup.*
import com.hea.cli.mobile.media.*
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class MotionPhotoPairingFlowTest {
    private val scope = AccountScope(ServerIdentity("server"), "owner")
    private fun image(id: String = "image", key: String = "dir/stem", time: Long? = 100) = MotionPhotoCandidate(
        id, key, MotionPhotoPartRef(MotionPhotoPart.PRIMARY_IMAGE, LocalContentRef(id), "image/jpeg", 100, "image-r1"), time)
    private fun video(id: String = "video", key: String = "dir/stem", time: Long? = 101, duration: Int? = 3) = MotionPhotoCandidate(
        id, key, MotionPhotoPartRef(MotionPhotoPart.MOTION_VIDEO, LocalContentRef(id), "video/mp4", 200, "video-r1"), time, duration)
    private fun pair() = resolveMotionPhotoPairs(listOf(image(), video())).pairs.single()
    private fun item() = BackupItem(LocalContentRef("image"), "image-r1", "trip.jpg", 100)
    private fun paired() = collapseMotionPhotoBackupItems(listOf(item()), listOf(pair())).single()

    @Test fun ambiguousCandidatesRemainIndependentInEitherOrder() {
        for (records in listOf(listOf(image(), image("duplicate"), video()), listOf(image(), video(), video("duplicate")))) {
            for (input in listOf(records, records.reversed())) {
                val result = resolveMotionPhotoPairs(input)
                assertTrue(result.pairs.isEmpty())
                assertEquals(3, result.unmatched.size)
            }
        }
    }
    @Test fun missingFactsDifferentDirectoryAndLongVideosNeverConsumeAnotherResource() {
        for (records in listOf(listOf(image(time = null), video()), listOf(image(), video(time = null)),
            listOf(image(), video(duration = null)), listOf(image(), video(duration = 0)),
            listOf(image(), video(duration = 9)), listOf(image(), video(time = 103)), listOf(image(), video(key = "other/stem")))) {
            assertTrue(resolveMotionPhotoPairs(records).pairs.isEmpty())
            assertEquals(2, resolveMotionPhotoPairs(records).unmatched.size)
        }
    }
    @Test fun normalizationMatchesFlutterSuffixesButKeepsDirectoryAndSequenceIdentity() {
        val expected = motionPhotoMatchingKey("primary", "DCIM/Camera/", "IMG_001.jpg")
        for (name in listOf("IMG_001.MOV", "img_001_video.mp4", "img_001_MP.jpg", "IMG_001 (2).mp4"))
            assertEquals(expected, motionPhotoMatchingKey("primary", "DCIM/Camera", name))
        assertNotEquals(expected, motionPhotoMatchingKey("primary", "Pictures/Camera", "IMG_001.jpg"))
        assertNotEquals(expected, motionPhotoMatchingKey("primary", "DCIM/Camera", "IMG_002.jpg"))
        assertNull(motionPhotoMatchingKey("primary", null, "IMG_001.jpg"))
    }
    @Test fun crossPageCompanionCanCollapseToEmptyWithoutLosingCursor() {
        val videoPage = listOf(BackupItem(LocalContentRef("video"), "r", "trip.mp4", 200))
        val first = BackupScanPage(collapseMotionPhotoBackupItems(videoPage, listOf(pair())), PageRequest(2, 1))
        assertTrue(first.items.isEmpty())
        assertEquals(PageRequest(2, 1), first.nextPage)
        val second = paired()
        assertEquals("trip_MP.jpg", second.fileName)
        assertNull(second.sizeBytes)
        assertEquals(LocalContentRef("video"), second.motionPhoto?.source?.video?.content)
        assertEquals("trip_MP.jpg", motionPhotoFileName("trip_MP.jpg"))
        assertEquals("trip_MP.jpg", motionPhotoFileName("trip.JPEG"))
        assertEquals("trip_MP.heic", motionPhotoFileName("trip.HEIF"))
    }
    @Test fun changingOnlyVideoChangesDurableIdentity() {
        val before = pair()
        val after = before.copy(video = requireNotNull(before.video).copy(sourceRevision = "video-r2"))
        assertNotEquals(before.compositeRevision(), after.compositeRevision())
    }
    @Test fun providerPairingFactsInvalidateIdentityEvenWhenFileBytesAreUnchanged() {
        val original = motionPhotoCandidateRevision("same-file", "directory/name", 100, 3)
        assertEquals(original, motionPhotoCandidateRevision("same-file", "directory/name", 100, 3))
        assertNotEquals(original, motionPhotoCandidateRevision("same-file", "directory/name", 101, 3))
        assertNotEquals(original, motionPhotoCandidateRevision("same-file", "other/name", 100, 3))
        assertNotEquals(original, motionPhotoCandidateRevision("same-file", "directory/name", 100, 4))
    }
    @Test fun pairSkipRequiresCurrentBothSourceIdentityAndPublishedRemoteSize() {
        val item = paired()
        val mapping = BackupMapping(scope, "photos", item.source, item.revision, "remote", RemotePath("/backup/trip_MP.jpg"), 1, 380)
        val remote = RemoteBackupProbe(true, true, "remote", remoteSizeBytes = 380, mapping = mapping)
        assertTrue(remote.matches(item))
        assertFalse(remote.copy(mapping = null).matches(item))
        assertFalse(remote.copy(remoteFileId = "another").matches(item))
        assertFalse(remote.copy(remoteSizeBytes = 100).matches(item))
        assertFalse(remote.copy(exists = false).matches(item))
        assertFalse(remote.matches(item.copy(revision = "changed-video")))
        assertFalse(remote.copy(mapping = mapping.copy(publishedSizeBytes = null)).matches(item))
        assertTrue(RemoteBackupProbe(true, true, remoteSizeBytes = 100).matches(item()))
    }
    @Test fun plannerEnqueuesOneTaskCarryingBothSourcesAndDoesNotUseImageSizeToSkip() = runTest {
        val item = paired()
        val policy = BackupPolicy(scope, "photos", BackupKind.PHOTO_BACKUP, true, listOf(BackupSource.MediaAlbum("album")), RemotePath("/backup"))
        val probe = object : BackupRemoteProbe {
            override val scope = this@MotionPhotoPairingFlowTest.scope
            override suspend fun probe(policy: BackupPolicy, item: BackupItem) = Outcome.Success(RemoteBackupProbe(true, true, remoteSizeBytes = 100))
        }
        val plan = (DefaultBackupPlanner(scope).plan(policy, listOf(item), probe) as Outcome.Success).value
        assertEquals(0, plan.skipped)
        val task = plan.tasks.single().payload as TaskPayload.Backup
        assertEquals(item.motionPhoto, task.motionPhoto)
        assertEquals(item.revision, task.sourceRevision)
        assertEquals("trip_MP.jpg", task.fileName)
    }
}
