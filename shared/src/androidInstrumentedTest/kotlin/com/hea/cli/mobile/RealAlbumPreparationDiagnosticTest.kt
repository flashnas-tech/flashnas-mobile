package com.hea.cli.mobile

import android.content.ContentUris
import android.os.SystemClock
import android.provider.MediaStore
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.fs.ContentRef
import com.hea.cli.mobile.media.AndroidMotionPhotoCodec
import com.hea.cli.mobile.media.AndroidUploadMetadata
import com.hea.cli.mobile.storage.AndroidContentAccess
import com.hea.cli.mobile.storage.AndroidPlatformStorage
import com.hea.cli.protocol.common.Outcome
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

/** Opt-in read-only diagnosis of user-named albums in the isolated test package.
 * No server calls, task creation, original modification or production-app upgrade. */
class RealAlbumPreparationDiagnosticTest {
    /** Explicit references exported from previously verified successful backup tasks. */
    @Test fun measureKnownRealMotionPhotos(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        org.junit.Assume.assumeTrue(args.getString("acceptanceRealMotion") == "diagnose")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val manifest = JSONObject(File(context.getExternalFilesDir(null), "real-motion-manifest.json").readText())
        val backupScope = AccountScope(ServerIdentity("motion-diagnostic"), "fixture")
        val locations = (AndroidPlatformStorage(context).locate(backupScope) as Outcome.Success).value
        val content = AndroidContentAccess(context, locations)
        val codec = AndroidMotionPhotoCodec(content) {}
        val report = JSONObject().put("passed", false).put("samples", JSONArray())
        val output = File(context.getExternalFilesDir(null), "real-motion-speed.json")
        try {
            val samples = manifest.getJSONArray("samples")
            assertEquals(3, samples.length())
            for (i in 0 until samples.length()) {
                val sample = samples.getJSONObject(i)
                val expected = sample.getJSONObject("expected")
                val source = ContentRef(sample.getString("source"))
                context.contentResolver.query(android.net.Uri.parse(source.id), arrayOf("date_modified", "_size"), null, null, null)!!.use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals("Source must match previously verified revision", sample.getString("revision"), "${cursor.getLong(0)}:${cursor.getLong(1)}")
                }
                val start = SystemClock.elapsedRealtimeNanos()
                val facts = AndroidUploadMetadata(context, codec, backupScope = backupScope).read(source, sample.getString("name"), System.currentTimeMillis())
                val elapsed = (SystemClock.elapsedRealtimeNanos() - start) / 1e6
                val media = facts.metadata.getJSONObject("fileMetadata").getJSONObject("media")
                assertTrue(media.getBoolean("isMotionPhoto"))
                val actual = media.getJSONObject("motionPhoto")
                assertEquals(expected.getLong("videoOffset"), actual.getLong("videoOffset"))
                assertEquals(expected.getLong("videoLength"), actual.getLong("videoLength"))
                report.getJSONArray("samples").put(JSONObject().put("sample", i + 1)
                    .put("fullMetadataFromProviderMs", elapsed).put("rangeMatchesPreviousVerifiedBackup", true))
            }
            report.put("passed", true)
        } finally { output.writeText(report.toString(2)) }
    }

    @Test fun measureRealImagePreparation(): Unit = runBlocking {
        val ins = InstrumentationRegistry.getInstrumentation()
        require(InstrumentationRegistry.getArguments().getString("acceptanceTwoAlbums") == "diagnose")
        val context = ins.targetContext
        val backupScope = AccountScope(ServerIdentity("preparation-diagnostic"), "fixture")
        val locations = (AndroidPlatformStorage(context).locate(backupScope) as Outcome.Success).value
        val content = AndroidContentAccess(context, locations)
        val codec = AndroidMotionPhotoCodec(content) {}
        val result = JSONObject().put("passed", false).put("mode", "read_only_component_measurement")
        val cases = JSONArray(); result.put("samples", cases)
        val output = File(context.getExternalFilesDir(null), "two-album-preparation.json")
        fun save() = output.writeText(result.toString(2))
        try {
            for (album in listOf("WeiXin")) {
                val uri = MediaStore.Images.Media.getContentUri("external_primary")
                context.contentResolver.query(uri, arrayOf("_id", "_display_name", "_size"),
                    "bucket_display_name=? AND is_pending=0 AND is_trashed=0 AND mime_type=?",
                    arrayOf(album, "image/jpeg"), "_id ASC")!!.use { cursor ->
                    var count = 0
                    while (count < SAMPLES_PER_ALBUM && cursor.moveToNext()) {
                        val source = ContentRef(ContentUris.withAppendedId(uri, cursor.getLong(0)).toString())
                        val row = JSONObject().put("album", album).put("sample", ++count).put("bytes", cursor.getLong(2))
                        cases.put(row); save()
                        var start = SystemClock.elapsedRealtimeNanos()
                        val metadata = AndroidUploadMetadata(context, backupScope = backupScope).read(source, cursor.getString(1), System.currentTimeMillis())
                        row.put("metadataWithoutMotionMs", (SystemClock.elapsedRealtimeNanos()-start)/1e6)
                        assertTrue(metadata.metadata.has("fileMetadata"))
                        start = SystemClock.elapsedRealtimeNanos()
                        val staged = content.stage(source)
                        row.put("copyAndSyncMs", (SystemClock.elapsedRealtimeNanos()-start)/1e6)
                        val file = requireNotNull(content.privateFile(staged))
                        try {
                            start = SystemClock.elapsedRealtimeNanos()
                            val detected = codec.inspect(staged)
                            row.put("motionInspectPrivateFileMs", (SystemClock.elapsedRealtimeNanos()-start)/1e6)
                            assertTrue(detected is Outcome.Success)
                            row.put("motionDetected", (detected as Outcome.Success).value != null)
                            if (InstrumentationRegistry.getArguments().getString("acceptanceFullPreparation") == "1") {
                                start = SystemClock.elapsedRealtimeNanos()
                                val full = AndroidUploadMetadata(context, codec, backupScope = backupScope).read(source, cursor.getString(1), System.currentTimeMillis())
                                row.put("fullMetadataFromProviderMs", (SystemClock.elapsedRealtimeNanos()-start)/1e6)
                                assertTrue(full.metadata.has("fileMetadata"))
                                assertEquals(detected.value != null,
                                    full.metadata.getJSONObject("fileMetadata").optJSONObject("media")?.optBoolean("isMotionPhoto", false) == true)
                            }
                            RandomAccessFile(file, "r").use { input ->
                                start = SystemClock.elapsedRealtimeNanos()
                                var sum = 0L
                                repeat(LENGTH_CALLS) { sum += input.length() }
                                row.put("lengthCalls", LENGTH_CALLS).put("lengthCallsMs", (SystemClock.elapsedRealtimeNanos()-start)/1e6)
                                assertEquals(file.length()*LENGTH_CALLS, sum)
                            }
                        } finally { file.delete() } // Only this test's private temporary copy.
                        save()
                    }
                    assertEquals(SAMPLES_PER_ALBUM, count)
                }
            }
            result.put("passed", true)
        } finally { save() }
    }
    companion object {
        private const val SAMPLES_PER_ALBUM = 2
        private const val LENGTH_CALLS = 262_144
    }
}
