package com.hea.cli

import com.hea.cli.common.content.LocalContentRef
import com.hea.cli.mobile.media.MotionPhotoCapability
import com.hea.cli.mobile.media.MotionPhotoImportLayout
import com.hea.cli.mobile.media.MotionPhotoPlatform
import com.hea.cli.mobile.media.MotionPhotoOutput
import com.hea.cli.mobile.media.MotionPhotoOutputPolicy
import com.hea.cli.mobile.media.MotionPhotoNativeInput
import com.hea.cli.mobile.media.MotionPhotoPart
import com.hea.cli.mobile.media.MotionPhotoPartRef
import com.hea.cli.mobile.media.MotionPhotoSource
import com.hea.cli.mobile.media.MotionPhotoSourceLayout
import com.hea.cli.mobile.media.MotionPhotoDetectionEvidence
import com.hea.cli.mobile.media.MotionPhotoCandidate
import com.hea.cli.mobile.media.NativeMotionPhotoRef
import com.hea.cli.mobile.media.resolveMotionPhotoPairs
import com.hea.cli.mobile.media.choose
import com.hea.cli.mobile.task.MotionPhotoUpload
import com.hea.cli.mobile.task.TaskPayload
import com.hea.cli.protocol.common.RemotePath
import com.hea.cli.protocol.filecenter.MotionPhotoImageFormat
import com.hea.cli.protocol.filecenter.MotionPhotoMetadata
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class MotionPhotoContractsTest {
    private val metadata = MotionPhotoMetadata(
        imageFormat = MotionPhotoImageFormat.JPEG,
        imageMimeType = "image/jpeg",
        videoMimeType = "video/quicktime",
        imageSizeBytes = 100,
        videoSizeBytes = 200,
        mergedSizeBytes = 320,
    )

    @Test
    fun motionPhotoSourceRequiresDistinctImageAndVideoParts() {
        val image = LocalContentRef("image")
        val video = LocalContentRef("video")
        val source = MotionPhotoSource(
            MotionPhotoPartRef(MotionPhotoPart.PRIMARY_IMAGE, image, "image/jpeg"),
            MotionPhotoPartRef(MotionPhotoPart.MOTION_VIDEO, video, "video/quicktime"),
            MotionPhotoSourceLayout.IOS_PHOTOS_PAIR,
            MotionPhotoDetectionEvidence.IOS_SYSTEM_LIVE_PHOTO_FLAG,
        )
        assertEquals(image, source.image.content)
        assertFailsWith<IllegalArgumentException> {
            MotionPhotoSource(
                MotionPhotoPartRef(MotionPhotoPart.PRIMARY_IMAGE, image, "image/jpeg"),
                MotionPhotoPartRef(MotionPhotoPart.MOTION_VIDEO, image, "video/quicktime"),
                MotionPhotoSourceLayout.IOS_PHOTOS_PAIR,
                MotionPhotoDetectionEvidence.IOS_SYSTEM_LIVE_PHOTO_FLAG,
            )
        }
        assertFailsWith<IllegalArgumentException> {
            MotionPhotoSource(
                image = source.image,
                sourceLayout = MotionPhotoSourceLayout.IOS_PHOTOS_PAIR,
                detectionEvidence = MotionPhotoDetectionEvidence.IOS_SYSTEM_LIVE_PHOTO_FLAG,
            )
        }
    }

    @Test
    fun outputPolicyPrefersNativeAndFallsBackToMergedFile() {
        assertEquals(
            MotionPhotoOutput.IOS_LIVE_PHOTO_PAIR,
            MotionPhotoOutputPolicy().choose(
                MotionPhotoCapability(
                    platform = MotionPhotoPlatform.IOS,
                    importLayout = MotionPhotoImportLayout.IOS_LIVE_PHOTO_PAIR,
                    canWriteNative = true,
                ),
            ),
        )
        assertEquals(
            MotionPhotoOutput.MERGED_FILE,
            MotionPhotoOutputPolicy().choose(
                MotionPhotoCapability(
                    platform = MotionPhotoPlatform.ANDROID,
                    importLayout = MotionPhotoImportLayout.MERGED_FILE_ONLY,
                ),
            ),
        )
        assertFailsWith<IllegalArgumentException> {
            MotionPhotoOutputPolicy(allowMergedFallback = false).choose(
                MotionPhotoCapability(
                    platform = MotionPhotoPlatform.ANDROID,
                    importLayout = MotionPhotoImportLayout.MERGED_FILE_ONLY,
                ),
            )
        }
    }

    @Test
    fun taskCarriesRawPairAndOptionalMergedArtifactWithoutChangingRemotePayloadShape() {
        val image = LocalContentRef("image")
        val upload = TaskPayload.Upload(
            source = image,
            destination = RemotePath("/photos"),
            fileName = "trip_MP.jpg",
            motionPhoto = MotionPhotoUpload(
                source = MotionPhotoSource(
                    image = MotionPhotoPartRef(MotionPhotoPart.PRIMARY_IMAGE, image, "image/jpeg"),
                    video = MotionPhotoPartRef(
                        MotionPhotoPart.MOTION_VIDEO,
                        LocalContentRef("video"),
                        "video/quicktime",
                    ),
                    sourceLayout = MotionPhotoSourceLayout.IOS_PHOTOS_PAIR,
                    detectionEvidence = MotionPhotoDetectionEvidence.IOS_SYSTEM_LIVE_PHOTO_FLAG,
                ),
                mergedArtifact = LocalContentRef("merged"),
                metadata = metadata,
            ),
        )
        assertEquals("merged", (upload.motionPhoto?.mergedArtifact)?.id)
        assertEquals("trip_MP.jpg", upload.fileName)
    }

    @Test
    fun androidPairingUsesTimeWindowDurationAndSingleUseVideo() {
        val image = MotionPhotoCandidate(
            id = "image-1",
            matchingKey = "camera/IMG_001",
            part = MotionPhotoPartRef(MotionPhotoPart.PRIMARY_IMAGE, LocalContentRef("image-1"), "image/jpeg"),
            capturedAtEpochSeconds = 100,
        )
        val video = MotionPhotoCandidate(
            id = "video-1",
            matchingKey = "camera/IMG_001",
            part = MotionPhotoPartRef(MotionPhotoPart.MOTION_VIDEO, LocalContentRef("video-1"), "video/mp4"),
            capturedAtEpochSeconds = 101,
            durationSeconds = 3,
        )
        val tooLong = MotionPhotoCandidate(
            id = "video-2",
            matchingKey = "camera/IMG_002",
            part = MotionPhotoPartRef(MotionPhotoPart.MOTION_VIDEO, LocalContentRef("video-2"), "video/mp4"),
            capturedAtEpochSeconds = 100,
            durationSeconds = 9,
        )
        val result = resolveMotionPhotoPairs(listOf(image, video, tooLong))
        assertEquals(1, result.pairs.size)
        assertEquals(setOf("video-2"), result.unmatched.map { it.id }.toSet())
        assertEquals(
            MotionPhotoSourceLayout.ANDROID_SEPARATE_MEDIASTORE_PAIR,
            result.pairs.single().sourceLayout,
        )
        assertEquals(
            MotionPhotoDetectionEvidence.ANDROID_COMPANION_HEURISTIC,
            result.pairs.single().detectionEvidence,
        )
        val associatedByProvider = MotionPhotoSource(
            image = image.part,
            video = video.part,
            sourceLayout = MotionPhotoSourceLayout.ANDROID_SEPARATE_MEDIASTORE_PAIR,
            detectionEvidence = MotionPhotoDetectionEvidence.ANDROID_PROVIDER_ASSOCIATION,
        )
        assertEquals(MotionPhotoDetectionEvidence.ANDROID_PROVIDER_ASSOCIATION, associatedByProvider.detectionEvidence)
    }

    @Test
    fun embeddedAndroidSourceHasNoSeparateVideoPart() {
        val source = MotionPhotoSource(
            image = MotionPhotoPartRef(
                MotionPhotoPart.PRIMARY_IMAGE,
                LocalContentRef("embedded-motion-photo"),
                "image/jpeg",
            ),
            sourceLayout = MotionPhotoSourceLayout.ANDROID_EMBEDDED_FILE,
            detectionEvidence = MotionPhotoDetectionEvidence.ANDROID_EMBEDDED_METADATA,
        )
        assertEquals(null, source.video)
        val upload = MotionPhotoUpload(source = source)
        assertEquals(null, upload.source.video)
        assertFailsWith<IllegalArgumentException> {
            MotionPhotoSource(
                image = source.image,
                video = MotionPhotoPartRef(
                    MotionPhotoPart.MOTION_VIDEO,
                    LocalContentRef("companion"),
                    "video/mp4",
                ),
                sourceLayout = MotionPhotoSourceLayout.ANDROID_EMBEDDED_FILE,
                detectionEvidence = MotionPhotoDetectionEvidence.ANDROID_EMBEDDED_METADATA,
            )
        }
    }

    @Test
    fun androidImportLayoutIsReportedByThePlatformAdapter() {
        val embedded = MotionPhotoOutputPolicy().choose(
            MotionPhotoCapability(
                platform = MotionPhotoPlatform.ANDROID,
                importLayout = MotionPhotoImportLayout.ANDROID_EMBEDDED_FILE,
                canWriteNative = true,
            ),
        )
        val separate = MotionPhotoOutputPolicy().choose(
            MotionPhotoCapability(
                platform = MotionPhotoPlatform.ANDROID,
                importLayout = MotionPhotoImportLayout.ANDROID_SEPARATE_MEDIASTORE_PAIR,
                canWriteNative = true,
            ),
        )
        assertEquals(MotionPhotoOutput.ANDROID_EMBEDDED_FILE, embedded)
        assertEquals(MotionPhotoOutput.ANDROID_SEPARATE_MEDIASTORE_PAIR, separate)
        assertEquals(
            MotionPhotoOutput.MERGED_FILE,
            MotionPhotoOutputPolicy().choose(
                MotionPhotoCapability(
                    platform = MotionPhotoPlatform.ANDROID,
                    importLayout = MotionPhotoImportLayout.ANDROID_SEPARATE_MEDIASTORE_PAIR,
                ),
            ),
        )
    }

    @Test
    fun nativeLibraryReferencesFollowPlatformAssetLayout() {
        val livePhoto = NativeMotionPhotoRef(
            layout = MotionPhotoOutput.IOS_LIVE_PHOTO_PAIR,
            primary = LocalContentRef("photos-asset"),
        )
        assertEquals(null, livePhoto.companion)
        assertFailsWith<IllegalArgumentException> {
            NativeMotionPhotoRef(
                layout = MotionPhotoOutput.ANDROID_SEPARATE_MEDIASTORE_PAIR,
                primary = LocalContentRef("image"),
            )
        }
        assertFailsWith<IllegalArgumentException> {
            NativeMotionPhotoRef(
                layout = MotionPhotoOutput.MERGED_FILE,
                primary = LocalContentRef("account-work-file"),
            )
        }
        val embeddedInput = MotionPhotoNativeInput.Embedded(LocalContentRef("merged"))
        assertEquals("merged", embeddedInput.merged.id)
    }
}
