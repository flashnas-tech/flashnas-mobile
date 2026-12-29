package com.hea.cli.mobile

import android.graphics.Bitmap
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.fs.ContentRef
import com.hea.cli.mobile.media.AndroidUploadMetadata
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.test.*

@RunWith(AndroidJUnit4::class)
class UploadMetadataTest {
    private val backupScope = AccountScope(ServerIdentity("upload-metadata-test"), "fixture")

    @Test fun exifWithoutTimezoneKeepsOriginalMtimeFallbackAndDoesNotUploadEvidence() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val file = File.createTempFile("metadata-exif-", ".jpg", context.cacheDir)
        try {
            val bitmap = Bitmap.createBitmap(31, 47, Bitmap.Config.ARGB_8888)
            file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
            bitmap.recycle()
            android.media.ExifInterface(file.path).apply {
                setAttribute("DateTimeOriginal", "2020:01:01 08:00:00")
                saveAttributes()
            }
            val originalMtime = 1_600_000_000_000L
            assertTrue(file.setLastModified(originalMtime))
            val before = file.readBytes()
            val snapshot = AndroidUploadMetadata(context, backupScope = backupScope).read(ContentRef(Uri.fromFile(file).toString()), file.name, 1_800_000_000_000)
            assertEquals(originalMtime, snapshot.metadata.getLong("modifiedAt"))
            assertFalse(snapshot.metadata.has("createdAt"))
            val media = snapshot.metadata.getJSONObject("fileMetadata").getJSONObject("media")
            assertEquals(originalMtime, media.getLong("capturedAt"))
            assertEquals("2020:01:01 08:00:00", media.getJSONObject("exif").getString("originalDatetimeText"))
            assertEquals("source:modifiedAt", snapshot.captureTimeEvidence["source"])
            assertFalse(media.getJSONObject("tags").has("time:timezoneSource"))
            assertFalse(snapshot.metadata.toString().contains("captureTimeEvidence"))
            assertEquals(originalMtime, file.lastModified())
            assertContentEquals(before, file.readBytes())
        } finally { file.delete() }
    }

    @Test fun pngWithoutExifUsesSourceMtimeAndPixelBounds() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val file = File.createTempFile("metadata-test-", ".png", context.cacheDir)
        try {
            val bitmap = Bitmap.createBitmap(31, 47, Bitmap.Config.ARGB_8888)
            file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            bitmap.recycle()
            val sourceTime = 1_577_836_800_000L
            assertTrue(file.setLastModified(sourceTime))
            val result = AndroidUploadMetadata(context, backupScope = backupScope).read(ContentRef(Uri.fromFile(file).toString()), file.name, 1_800_000_000_000)
            assertEquals(sourceTime, result.metadata.getLong("modifiedAt"))
            val media = result.metadata.getJSONObject("fileMetadata").getJSONObject("media")
            assertEquals(sourceTime, media.getLong("capturedAt"))
            val dimensions = media.getJSONObject("image").getJSONObject("dimensions")
            assertEquals(31, dimensions.getInt("width"))
            assertEquals(47, dimensions.getInt("height"))
            assertEquals(sourceTime, file.lastModified())
        } finally { file.delete() }
    }
}
