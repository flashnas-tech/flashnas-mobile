package com.hea.cli.mobile

import android.content.ContentValues
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.common.logging.AndroidDiagnosticLogs
import com.hea.cli.mobile.fs.AndroidPhotoLibrary
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.Assert.*
import java.util.UUID

/** Real isolated MediaStore metadata; no user photos, NAS, or image decoding. */
@RunWith(AndroidJUnit4::class)
class BackupMediaCursorTest {
    @Test fun deletingPreviousPageDoesNotSkipAndNewIdentityIsDiscovered() = runBlocking {
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        val context=instrumentation.targetContext
        for(permission in listOf("android.permission.READ_MEDIA_IMAGES","android.permission.READ_MEDIA_VIDEO")) {
            instrumentation.uiAutomation.executeShellCommand("pm grant ${context.packageName} $permission").close()
        }
        val resolver=context.contentResolver
        val directory="Pictures/backup-cursor-${UUID.randomUUID()}/"
        fun add(name:String)=requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME,name);put(MediaStore.MediaColumns.MIME_TYPE,"image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH,directory);put(MediaStore.MediaColumns.IS_PENDING,0)
        }))
        val created=mutableListOf<android.net.Uri>()
        val removed=mutableSetOf<android.net.Uri>()
        try {
            repeat(4){created+=add("$it.jpg")}
            val bucket=resolver.query(created[0],arrayOf(MediaStore.Images.ImageColumns.BUCKET_ID),null,null,null)!!.use {it.moveToFirst();it.getString(0)}
            val album="external_primary:$bucket"
            val photos=AndroidPhotoLibrary(context,AndroidDiagnosticLogs(context))
            val first=photos.read {listMedia(album,1,2,afterId=-1)}
            assertEquals(2,first.size)
            val cursor=android.net.Uri.parse(first.last().sourceRef).lastPathSegment!!.toLong()
            val sourceUri=android.net.Uri.parse(first.first().sourceRef)
            assertFalse(photos.read { confirmedRemoved(sourceUri) })
            resolver.delete(created[0],null,null);removed+=created[0]
            assertTrue(photos.read { confirmedRemoved(sourceUri) })
            assertFalse(photos.read { confirmedRemoved(android.net.Uri.parse("content://media/unmounted-volume/images/media/123")) })
            assertFalse(photos.read { confirmedRemoved(android.net.Uri.parse("content://unknown/provider/123")) })
            resolver.delete(created[1],null,null);removed+=created[1]
            val next=photos.read {listMedia(album,2,2,afterId=cursor)}
            assertEquals(created.drop(2).map {it.lastPathSegment}.toSet(),next.map {android.net.Uri.parse(it.sourceRef).lastPathSegment}.toSet())
            created+=add("new.jpg")
            val final=photos.read {listMedia(album,3,2,afterId=android.net.Uri.parse(next.last().sourceRef).lastPathSegment!!.toLong())}
            assertEquals(listOf("new.jpg"),final.map {it.name})
        } finally { created.filterNot {it in removed}.forEach {resolver.delete(it,null,null)} }
    }
}
