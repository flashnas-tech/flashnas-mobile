package com.hea.cli.mobile

import android.content.ContentValues
import android.graphics.Bitmap
import android.os.Environment
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.common.logging.AndroidDiagnosticLogs
import com.hea.cli.mobile.fs.AndroidMediaBackupDirectory
import com.hea.cli.mobile.fs.AndroidPhotoLibrary
import com.hea.cli.mobile.fs.SourceDirectorySpelling
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class BackupDirectorySpellingTest {
    @Test fun mediaScanAndAliasResolutionUseActualSourceDirectory() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        // Install without AGP's broad -g grants; grant only media permissions before
        // starting instrumentation. Changing special access in this process kills it.
        assertEquals(android.content.pm.PackageManager.PERMISSION_GRANTED,
            context.checkSelfPermission("android.permission.READ_MEDIA_IMAGES"))
        assertFalse(Environment.isExternalStorageManager())
        val resolver = context.contentResolver
        val tag = "flashnas-case-${UUID.randomUUID()}"
        val relative = "Pictures/$tag/WeiXin/"
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "probe.jpg")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, relative)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        try {
            val bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
            try { resolver.openOutputStream(uri)!!.use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 80, it)) } }
            finally { bitmap.recycle() }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            val bucket = resolver.query(uri, arrayOf(MediaStore.Images.ImageColumns.BUCKET_ID), null, null, null)!!.use {
                assertTrue(it.moveToFirst()); it.getString(0)
            }
            val directories = AndroidMediaBackupDirectory(context)
            val expected = listOf("Pictures", tag, "WeiXin")
            for (alias in listOf(relative, "pictures/$tag/weixin/", "pictureS/$tag/WEIXIN/")) {
                repeat(2) { assertEquals(expected, directories.resolve("external_primary", alias)) }
            }
            assertNull(directories.resolve("missing_volume", relative))
            val library = AndroidPhotoLibrary(context, AndroidDiagnosticLogs(context))
            val items = library.read { listMedia("external_primary:$bucket", 1, 10) }
            assertEquals(1, items.size)
            assertEquals(expected, items.single().backupDirectory)
            assertEquals("probe.jpg", items.single().name)
        } finally {
            resolver.delete(uri, null, null)
            val parent = Environment.getExternalStorageDirectory().resolve("Pictures/$tag")
            assertTrue(parent.resolve("WeiXin").delete())
            assertTrue(parent.delete())
        }
    }

    @Test fun actualCaseSensitiveDirectoriesRemainSeparate() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = context.cacheDir.resolve("case-sensitive-${UUID.randomUUID()}").apply { mkdir() }
        try {
            assertTrue(root.resolve("Notes").mkdir())
            assertTrue(root.resolve("notes").mkdir())
            val resolver = SourceDirectorySpelling()
            assertEquals(listOf("Notes"), resolver.resolve(root, "external_primary", "Notes"))
            assertEquals(listOf("notes"), resolver.resolve(root, "external_primary", "notes"))
            try {
                resolver.resolve(root, "external_primary", "NOTES")
                fail("A missing path must not be guessed from a case-insensitive comparison")
            } catch (_: IOException) { }
        } finally { assertTrue(root.deleteRecursively()) }
    }
}
