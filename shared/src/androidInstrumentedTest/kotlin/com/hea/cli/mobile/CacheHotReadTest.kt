package com.hea.cli.mobile

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.common.scope.*
import com.hea.cli.common.storage.*
import com.hea.cli.fs.*
import com.hea.cli.mobile.storage.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import kotlin.test.*

@RunWith(AndroidJUnit4::class)
class CacheHotReadTest {
    @Test fun changedMetadataInvalidatesRetainedBytesAndCancelledStreamsLeaveNoPartialFile() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val storage = AndroidPlatformStorage(context)
        val scope = AccountScope(ServerIdentity("cache-version-${UUID.randomUUID()}"), "fixture")
        val locations = assertIs<Outcome.Success<AccountStorage>>(storage.locate(scope)).value
        val db = AccountDatabase.open(context, locations)
        val caches = AndroidCacheManager(storage)
        val content = AndroidContentAccess(context, locations, {}, caches::protect)
        val local = AndroidFsLocalStore(locations, db, content, caches, {})
        val path = AccessPath("/known.jpg")
        val started = CompletableDeferred<Unit>()
        var closed = 0
        var complete = true
        var authorized = true
        val remote = object : FsRemoteSource {
            override val scope = scope
            override suspend fun directory(path: AccessPath, options: FsListOptions): FsResult<FsRead<FsDirectory>> = error("unused")
            override suspend fun stat(path: AccessPath): FsResult<FsRead<FsNode>> = error("unused")
            override suspend fun delete(paths: List<AccessPath>, permanent: Boolean): FsResult<FsMutationReceipt> = error("unused")
            override suspend fun restore(paths: List<AccessPath>, overwrite: Boolean): FsResult<FsMutationReceipt> = error("unused")
            override suspend fun read(path: AccessPath, variant: FsContentVariant): FsResult<FsRead<RemoteContent>> {
                val source = object : BinarySource {
                    override val sizeBytes = 4L
                    override suspend fun open(offset: Long): BinaryReader = object : BinaryReader {
                        var emitted = false
                        override suspend fun read(maxBytes: Int): ByteArray? {
                            if (emitted) return null
                            emitted = true
                            if (path.value == "/cancel") { started.complete(Unit); awaitCancellation() }
                            return if (complete) byteArrayOf(1, 2, 3, 4) else byteArrayOf(1, 2)
                        }
                        override suspend fun close() { closed++ }
                    }
                }
                return FsResult.Success(FsRead(RemoteContent(source, 4), FsSource.REMOTE, 0, false))
            }
        }
        val fs = DefaultFileSystem(scope, local, remote, object : FsNetworkState { override suspend fun isOnline() = true }, nativeContent = local.nativeContent(remote) {
            if (!authorized) throw com.hea.cli.common.session.AuthorizationRequired(com.hea.cli.common.session.AuthorizationState.LOGIN_REQUIRED)
        })
        try {
            val original = FsNode("same-id", null, "known", path, FsNodeKind.FILE, 4, revision = "v1")
            local.saveStat(FsRead(original, FsSource.REMOTE, 1, false))
            val old = assertIs<FsResult.Success<FsResource>>(fs.resource(path)).value
            fs.releaseResource(old)
            local.saveStat(FsRead(original.copy(revision = "v2"), FsSource.REMOTE, 2, false))
            assertNull(local.retainedContent(path, FsContentVariant.ORIGINAL))
            assertTrue(content.privateFile(old.ref)!!.exists()) // Retention policy has not deleted the file.
            val updated = assertIs<FsResult.Success<FsResource>>(fs.resource(path)).value
            assertNotEquals(old.ref, updated.ref)
            assertFalse(content.privateFile(old.ref)!!.exists()) // Replaced only after complete publication.
            fs.releaseResource(updated)
            local.invalidate(FsInvalidation(setOf(path), emptySet()))
            assertNull(local.retainedContent(path, FsContentVariant.ORIGINAL))
            val before = File(locations.offline.value).listFiles()!!.map { it.name }.toSet()
            val cancelled = launch { fs.resource(AccessPath("/cancel")) }
            started.await(); cancelled.cancelAndJoin()
            assertEquals(before, File(locations.offline.value).listFiles()!!.map { it.name }.toSet())
            complete = false
            assertIs<FsResult.Failure>(fs.resource(AccessPath("/incomplete")))
            assertNull(local.content(AccessPath("/incomplete"), FsContentVariant.ORIGINAL))
            assertEquals(before, File(locations.offline.value).listFiles()!!.map { it.name }.toSet())
            complete = true; authorized = false
            val rejected = assertIs<FsResult.Failure>(fs.resource(AccessPath("/revoked")))
            assertEquals(FsError.RemoteFailure("unauthenticated"), rejected.error)
            assertNull(local.content(AccessPath("/revoked"), FsContentVariant.ORIGINAL))
            assertEquals(before, File(locations.offline.value).listFiles()!!.map { it.name }.toSet())
            assertEquals(5, closed)
        } finally { db.close(); File(locations.root.value).deleteRecursively(); File(locations.cache.value).deleteRecursively() }
    }

    @Test fun actualDiskHitCompletesWhileFourColdReadersAreHeldAndLeasesProtectRemoval() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val storage = AndroidPlatformStorage(context)
        val scope = AccountScope(ServerIdentity("cache-hot-${UUID.randomUUID()}"), "fixture")
        val locations = assertIs<Outcome.Success<AccountStorage>>(storage.locate(scope)).value
        val db = AccountDatabase.open(context, locations)
        val caches = AndroidCacheManager(storage)
        val content = AndroidContentAccess(context, locations, {}, caches::protect)
        val local = AndroidFsLocalStore(locations, db, content, caches, {})
        val release = CompletableDeferred<Unit>()
        val started = kotlinx.coroutines.channels.Channel<Unit>(4)
        val hot = AccessPath("/hot.jpg")
        val hotBytes = byteArrayOf(1, 2, 3, 4)
        var reads = 0
        val remote = object : FsRemoteSource {
            override val scope = scope
            override suspend fun directory(path: AccessPath, options: FsListOptions): FsResult<FsRead<FsDirectory>> = error("unexpected_directory")
            override suspend fun stat(path: AccessPath): FsResult<FsRead<FsNode>> = error("unexpected_stat")
            override suspend fun delete(paths: List<AccessPath>, permanent: Boolean): FsResult<FsMutationReceipt> = error("unexpected_delete")
            override suspend fun restore(paths: List<AccessPath>, overwrite: Boolean): FsResult<FsMutationReceipt> = error("unexpected_restore")
            override suspend fun read(path: AccessPath, variant: FsContentVariant): FsResult<FsRead<RemoteContent>> {
                reads++
                val source = object : BinarySource {
                    override val sizeBytes = 4L
                    override suspend fun open(offset: Long): BinaryReader = object : BinaryReader {
                        private var emitted = false
                        override suspend fun read(maxBytes: Int): ByteArray? {
                            if (emitted) return null
                            emitted = true
                            if (path != hot) { started.send(Unit); release.await() }
                            return hotBytes
                        }
                        override suspend fun close() {}
                    }
                }
                return FsResult.Success(FsRead(RemoteContent(source, 4), FsSource.REMOTE, 0, false))
            }
        }
        val native = AndroidFsNativeContent(local, remote, content, caches, {})
        val fs = DefaultFileSystem(scope, local, remote, object : FsNetworkState { override suspend fun isOnline() = true }, nativeContent = native)
        try {
            val seeded = assertIs<FsResult.Success<FsResource>>(fs.resource(hot)).value
            fs.releaseResource(seeded)
            coroutineScope {
                val cold = (0..3).map { async { fs.resource(AccessPath("/cold-$it.jpg")) } }
                withTimeout(5_000) { repeat(4) { started.receive() } }
                val timings = mutableListOf<Long>()
                repeat(20) {
                    val start = System.nanoTime()
                    val saved = withTimeout(1_000) { assertIs<FsResult.Success<FsResource>>(fs.resource(hot)).value }
                    timings += (System.nanoTime() - start) / 1_000_000
                    assertEquals(FsSource.LOCAL, saved.source)
                    assertContentEquals(hotBytes, content.privateFile(saved.ref)!!.readBytes())
                    fs.releaseResource(saved)
                }
                assertEquals(5, reads) // One seed plus four cold requests; hot hits never re-fetch.
                assertTrue(cold.none { it.isCompleted })
                val lease = assertIs<FsResult.Success<FsResource>>(fs.resource(hot)).value
                val file = content.privateFile(lease.ref)!!
                assertIs<FsResult.Success<Unit>>(fs.removeOffline(hot))
                assertTrue(file.exists())
                fs.releaseResource(lease)
                assertFalse(file.exists())
                release.complete(Unit)
                // Removal changes the publication generation: old cold results must not republish.
                cold.forEach { assertIs<FsResult.Failure>(it.await()) }
                assertTrue(File(locations.offline.value).listFiles().orEmpty().isEmpty())
                val sorted = timings.sorted()
                println("CACHE_HOT_DISK lookup_p50_ms=${sorted[9]} lookup_p95_ms=${sorted[18]} lookup_max_ms=${sorted.last()} samples=${sorted.size}; not_draw_latency")
            }
        } finally {
            release.complete(Unit); db.close()
            // Only this test's UUID scope is removed; never touch existing accounts or logs.
            File(locations.root.value).deleteRecursively(); File(locations.cache.value).deleteRecursively()
        }
    }
}
