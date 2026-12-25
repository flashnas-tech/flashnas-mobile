package com.hea.cli.mobile.ui

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.common.scope.*
import com.hea.cli.common.storage.*
import com.hea.cli.fs.*
import com.hea.cli.mobile.storage.*
import com.hea.cli.mobile.task.*
import androidx.room.withTransaction
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class GalleryCacheCleanupIntegrationTest {
    @Test fun browseOfflineClearAndRefetchAcrossUpgrade() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName == "tech.flashnas.test.gallerycachetest") { "Global cleanup needs an isolated app installation" }
        val scope = AccountScope(ServerIdentity("gallery-fixture"), "owner")
        val storage = AndroidPlatformStorage(context)
        val locations = (storage.locate(scope) as Outcome.Success).value
        val db = AccountDatabase.open(context, locations)
        val caches = AndroidCacheManager(storage)
        val access = AndroidContentAccess(context, locations, protect = caches::protect)
        val local = AndroidFsLocalStore(locations, db, access, caches, {})
        val bytes = ByteArray(4096) { it.toByte() }
        var requests = 0
        val remote = object : FsRemoteSource {
            override val scope = scope
            override suspend fun directory(path: AccessPath, options: FsListOptions): Nothing = error("unexpected")
            override suspend fun stat(path: AccessPath): Nothing = error("unexpected")
            override suspend fun delete(paths: List<AccessPath>, permanent: Boolean): Nothing = error("unexpected")
            override suspend fun restore(paths: List<AccessPath>, overwrite: Boolean): Nothing = error("unexpected")
            override suspend fun read(path: AccessPath, variant: FsContentVariant): FsResult<FsRead<RemoteContent>> {
                requests++
                val source = object : BinarySource {
                    override val sizeBytes = bytes.size.toLong()
                    override suspend fun open(offset: Long) = object : BinaryReader {
                        var position = offset.toInt()
                        override suspend fun read(maxBytes: Int): ByteArray? {
                            if (position == bytes.size) return null
                            val end = minOf(bytes.size, position + maxBytes)
                            return bytes.copyOfRange(position, end).also { position = end }
                        }
                        override suspend fun close() = Unit
                    }
                }
                return FsResult.Success(FsRead(RemoteContent(source, source.sizeBytes, "image/jpeg"), FsSource.REMOTE, 1, false))
            }
        }
        val fs = DefaultFileSystem(scope, local, remote, object : FsNetworkState {
            override suspend fun isOnline() = true
        }, nativeContent = local.nativeContent(remote))
        val photo = AccessPath("/photo.jpg")
        val saved = AccessPath("/saved.jpg")
        val thumb = FsContentVariant.THUMBNAIL
        val preview = FsContentVariant.PREVIEW
        suspend fun browse(path: AccessPath, variant: FsContentVariant): File {
            val resource = (fs.resource(path, variant) as FsResult.Success).value
            return requireNotNull(access.privateFile(resource.ref)).also { fs.releaseResource(resource) }
        }
        suspend fun legacy(path: String, variant: FsContentVariant): File {
            val file = File(locations.offline.value, "${UUID.randomUUID()}.blob").apply { writeBytes(bytes) }
            val key = java.security.MessageDigest.getInstance("SHA-256").digest((path + "\u0000" + variant.name).toByteArray()).joinToString("") { "%02x".format(it) }
            val json = JSONObject().put("path", path).put("size", bytes.size).put("offline", true).put("ref", access.reference(file).id)
            db.records().put(StoredRecord("content", key, json.toString(), 1))
            return file
        }
        try {
            val ordinary = FsContentVariant.entries.map { browse(photo, it) }
            assertTrue(fs.read(photo, preview, ReadPolicy.LOCAL_ONLY) is FsResult.Success)
            assertTrue(fs.pinOffline(saved, setOf(preview)) is FsResult.Success)
            val held = (fs.resource(AccessPath("/open.jpg"), thumb) as FsResult.Success).value
            val legacyCount = 1000
            val old = db.withTransaction {
                (0 until legacyCount).map { legacy("/old-$it.jpg", preview) }
            }
            val taskFile = legacy("/transfer.jpg", preview)
            assertTrue(AndroidTaskStore(scope, db, {}).insert(TaskRequest(scope,
                TaskPayload.Upload(access.reference(taskFile), RemotePath("/upload"), "transfer.jpg"),
                "gallery-transfer")) is Outcome.Success)
            val original = legacy("/kept.jpg", FsContentVariant.ORIGINAL)
            val sibling = legacy("/kept.jpg", thumb)
            val usage = (AndroidAppStorageUsage(context, caches).read() as Outcome.Success).value
            val review = caches.prepareCleanup()
            assertEquals(usage.reclaimableBytes, review.bytes)
            assertEquals(3 + legacyCount, review.files)
            assertEquals((3L + legacyCount) * bytes.size, review.bytes)
            val removed = caches.executeCleanup(review.id)
            assertEquals(review.bytes, removed.removedBytes)
            assertTrue(ordinary.none(File::exists))
            assertTrue(old.none(File::exists))
            assertArrayEquals(bytes, taskFile.readBytes())
            assertTrue(original.isFile && sibling.isFile)
            assertTrue(access.privateFile(held.ref)!!.isFile)
            fs.releaseResource(held)
            assertTrue(fs.read(saved, preview, ReadPolicy.LOCAL_ONLY) is FsResult.Success)
            val calls = requests
            assertTrue(fs.resource(photo, preview, ReadPolicy.LOCAL_ONLY) is FsResult.Failure)
            assertTrue(fs.resource(AccessPath("/old-0.jpg"), preview, ReadPolicy.LOCAL_ONLY) is FsResult.Failure)
            assertEquals(calls, requests)
            assertArrayEquals(bytes, browse(photo, preview).readBytes())
            assertEquals(calls + 1, requests)
        } finally {
            db.close()
            File(locations.root.value).deleteRecursively()
            File(locations.cache.value).deleteRecursively()
        }
    }
}
