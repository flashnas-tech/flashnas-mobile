package com.hea.cli.mobile

import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.fs.ContentRef
import com.hea.cli.mobile.media.*
import com.hea.cli.mobile.task.TaskJson
import com.hea.cli.protocol.common.Outcome
import com.hea.cli.protocol.filecenter.MotionPhotoImageFormat
import com.hea.cli.protocol.filecenter.MotionPhotoMetadata
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MotionPhotoUploadMetadataTest {
    private val backupScope = AccountScope(ServerIdentity("upload-metadata-test"), "fixture")

    private val known = MotionPhotoMetadata(MotionPhotoImageFormat.HEIC, "image/heic", "video/mp4",
        imageSizeBytes = 100, videoSizeBytes = 200, mergedSizeBytes = 308, videoOffsetBytes = 108)

    @Test fun exactOffsetSurvivesTaskPersistenceAndUploadJson() {
        val restored = TaskJson.readMetadata(TaskJson.metadata(known))
        assertEquals(known, restored)
        val facts = JSONObject().put("observedAt", 1)
        facts.putMotionPhoto(restored)
        val motion = facts.getJSONObject("media").getJSONObject("motionPhoto")
        assertEquals(108L, motion.getLong("videoOffset")) // HEIC mpvd header is not image data.
        assertEquals(200L, motion.getLong("videoLength"))
        assertEquals("client", facts.getString("parseSource"))
        assertTrue(facts.getJSONObject("media").getBoolean("isMotionPhoto"))
    }

    @Test fun knownMergedFactsDoNotInvokeDetectorAgain() = runBlocking {
        val codec = object : MotionPhotoCodec {
            override suspend fun inspect(merged: ContentRef): Outcome<MotionPhotoMetadata?> = error("must reuse known metadata")
            override suspend fun prepareUpload(source: MotionPhotoSource, outputFileName: String): Outcome<MotionPhotoArtifact> = error("must not merge again")
            override suspend fun split(artifact: MotionPhotoArtifact): Outcome<MotionPhotoParts> = error("must not split")
        }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val snapshot = AndroidUploadMetadata(context, codec, backupScope = backupScope).read(ContentRef("file:///missing-known.heic"), "known.heic", 1, knownMotion = known)
        val facts = snapshot.metadata.getJSONObject("fileMetadata")
        assertEquals(108L, facts.getJSONObject("media").getJSONObject("motionPhoto").getLong("videoOffset"))
    }
}
