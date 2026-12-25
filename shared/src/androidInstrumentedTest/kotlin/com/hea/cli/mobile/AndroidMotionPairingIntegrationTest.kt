package com.hea.cli.mobile

import android.content.ContentValues
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.common.scope.*
import com.hea.cli.mobile.backup.*
import com.hea.cli.mobile.fs.AndroidPhotoLibrary
import com.hea.cli.common.logging.AndroidDiagnosticLogs
import com.hea.cli.mobile.media.*
import com.hea.cli.mobile.storage.*
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.FileInputStream
import java.util.UUID

/** Synthetic sources only on emulator; exercises the real MediaStore/backup adapters. */
class AndroidMotionPairingIntegrationTest {
    @Test fun automaticPairSurvivesPagingPersistenceAndSourceValidation() = runBlocking {
        require(Build.FINGERPRINT.contains("generic") || Build.MODEL.contains("sdk")) { "fixtures are emulator-only" }
        val ins = InstrumentationRegistry.getInstrumentation()
        val context = ins.targetContext
        val resolver = context.contentResolver
        val scope = AccountScope(ServerIdentity("motion-pair-${UUID.randomUUID()}"), "fixture")
        val locations = (AndroidPlatformStorage(context).locate(scope) as Outcome.Success).value
        val content = AndroidContentAccess(context, locations)
        val photos = AndroidPhotoLibrary(context, AndroidDiagnosticLogs(context))
        val codec = AndroidMotionPhotoCodec(content) {}
        val sources = AndroidMotionPhotoSources(photos, codec)
        val created = mutableListOf<Uri>()
        val directory = "Pictures/Pairing-${UUID.randomUUID()}/"
        val captured = System.currentTimeMillis() - 60_000
        fun add(name: String, video: Boolean, fixture: String): Uri {
            val collection = if (video) MediaStore.Video.Media.getContentUri("external_primary") else MediaStore.Images.Media.getContentUri("external_primary")
            val uri = requireNotNull(resolver.insert(collection, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, if(video) "video/mp4" else "image/jpeg")
                put(MediaStore.MediaColumns.RELATIVE_PATH, directory)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }))
            created += uri
            ins.uiAutomation.executeShellCommand("cat /data/local/tmp/$fixture").use { fd ->
                FileInputStream(fd.fileDescriptor).use { input -> resolver.openOutputStream(uri)!!.use { input.copyTo(it) } }
            }
            resolver.update(uri, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
                put(MediaStore.Images.ImageColumns.DATE_TAKEN, captured)
                if(video) put(MediaStore.Video.VideoColumns.DURATION, 3000)
            }, null, null)
            return uri
        }
        var db: AccountDatabase? = null
        try {
            val video = add("IMG_001_video.mp4", true, "pair-clip.mp4")
            val image = add("IMG_001.jpg", false, "pair-still.jpg")
            add("independent.jpg", false, "pair-still.jpg")
            add("standalone-video.mp4", true, "pair-clip.mp4")
            delay(1000) // Let provider metadata publication settle before capturing revisions.
            val selected = requireNotNull(photos.selectedMedia(image))
            val reader = AndroidBackupSourceReader(context, photos, AndroidDocumentGrants(context,
                AccountDatabase.open(context, locations).also { db = it }) {}, sources)
            val first = (reader.scan(BackupSource.MediaAlbum(selected.albumId), PageRequest(1,1)) as Outcome.Success).value
            assertTrue("video-first page is logically empty", first.items.isEmpty())
            assertEquals(PageRequest(2,1), first.nextPage)
            val second = (reader.scan(BackupSource.MediaAlbum(selected.albumId), first.nextPage!!) as Outcome.Success).value
            val item = second.items.single()
            assertEquals(directory.trimEnd('/').split('/'), item.relativeDirectory)
            val motion = requireNotNull(item.motionPhoto)
            assertEquals("IMG_001_MP.jpg", item.fileName)
            assertEquals(MotionPhotoDetectionEvidence.ANDROID_COMPANION_HEURISTIC, motion.source.detectionEvidence)
            assertEquals(photos.selectedMedia(video)!!.media.sourceRef, motion.source.video!!.content.id)
            val third = (reader.scan(BackupSource.MediaAlbum(selected.albumId), second.nextPage!!) as Outcome.Success).value
            assertEquals("independent.jpg", third.items.single().fileName)
            assertEquals(item.relativeDirectory, third.items.single().relativeDirectory)
            val fourth = (reader.scan(BackupSource.MediaAlbum(selected.albumId), third.nextPage!!) as Outcome.Success).value
            assertEquals("standalone-video.mp4", fourth.items.single().fileName)
            assertEquals(item.relativeDirectory, fourth.items.single().relativeDirectory)
            val end = (reader.scan(BackupSource.MediaAlbum(selected.albumId), fourth.nextPage!!) as Outcome.Success).value
            assertTrue(end.items.isEmpty()); assertNull(end.nextPage)
            assertEquals(motion.source, (sources.forImage(image) as Outcome.Success).value)
            assertNull((sources.forImage(video) as Outcome.Success).value)
            assertTrue(sources.validate(motion.source) is Outcome.Success)
            val prepared = (codec.prepareUpload(motion.source, item.fileName) as Outcome.Success).value
            assertTrue(requireNotNull(prepared.metadata.mergedSizeBytes) > motion.source.image.sizeBytes!! + motion.source.video!!.sizeBytes!!)
            assertEquals(prepared.metadata, (codec.inspect(prepared.merged) as Outcome.Success).value)
            val payload = TaskPayload.Backup(BackupKind.PHOTO_BACKUP,"test",item.source,item.revision,RemotePath("/photos"),item.fileName,motionPhoto=motion)
            val request = TaskRequest(scope,payload,"pair-test")
            val queued = (AndroidTaskStore(scope, db!!, {}) .insert(request) as Outcome.Success).value
            db!!.close(); db = AccountDatabase.open(context, locations)
            val reloaded = (AndroidTaskStore(scope, db!!, {}).get(queued.ref) as Outcome.Success).value!!
            assertEquals(payload, reloaded.request.payload)
            val catalog = AndroidBackupCatalog(scope, db!!) {}
            val mapping = BackupMapping(scope,"test",item.source,item.revision,"remote",RemotePath("/photos/IMG_001_MP.jpg"),1,prepared.metadata.mergedSizeBytes)
            assertTrue(catalog.save(mapping) is Outcome.Success)
            assertEquals(mapping, (catalog.find("test",item.source) as Outcome.Success).value)
            // DATE_TAKEN updates can be ignored/re-extracted by MediaProvider. Change the
            // owned fixture's bytes and verify the provider fact before testing stale-source rejection.
            resolver.update(video, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 1) }, null, null)
            resolver.openOutputStream(video, "wa")!!.use { it.write(ByteArray(128)) }
            resolver.update(video, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            val changed = requireNotNull(photos.selectedMedia(video)).media
            assertNotEquals(motion.source.video!!.sizeBytes, changed.sizeBytes)
            assertEquals(Outcome.Failure(ProtocolFailure.Conflict), sources.validate(motion.source))
        } finally {
            created.forEach { resolver.delete(it,null,null) }
            db?.close()
            File(locations.root.value).deleteRecursively(); File(locations.cache.value).deleteRecursively()
        }
    }
}
