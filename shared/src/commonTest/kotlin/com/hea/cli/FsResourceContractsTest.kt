package com.hea.cli

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.fs.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class FsResourceContractsTest {
    @Test fun savedDirectoryIsVisibleBeforeNetworkAndDoesNotBlockSavedImages() = runTest {
        val f = Fixture()
        f.directories[f.path to 1] = f.directory(f.path, 1)
        f.contents[f.path to FsContentVariant.ORIGINAL] = f.read(ContentRef("saved"))
        f.directoryWait = CompletableDeferred()
        val updates = mutableListOf<FsDirectoryUpdate>()
        val job = launch(start = CoroutineStart.UNDISPATCHED) { f.fs.directoryUpdates(f.path).collect { updates += it } }
        assertEquals(FsSource.LOCAL, updates.single().snapshot?.source)
        assertTrue(updates.single().refreshing)
        val resource = assertIs<FsResult.Success<FsResource>>(f.fs.resource(f.path)).value
        assertEquals(ContentRef("saved"), resource.ref)
        f.directoryFailure = FsError.RemoteFailure("unauthenticated")
        f.directoryWait!!.complete(Unit)
        job.join()
        assertEquals("unauthenticated", assertIs<FsError.RemoteFailure>(updates.last().error).reason)
        assertEquals(f.path, updates.last().snapshot?.value?.path)
        assertTrue(updates.last().snapshot!!.stale)
    }

    @Test fun everyVisitedDepthAndPageRemainsAvailableOfflineAndMissIsNotEmptyDirectory() = runTest {
        val f = Fixture()
        val child = AccessPath("/parent/child/grandchild")
        f.fs.directoryUpdates(f.path).toList()
        f.fs.directoryUpdates(child).toList()
        f.fs.directoryUpdates(child, FsListOptions(page = 2)).toList()
        f.online = false
        for ((path, page) in listOf(f.path to 1, child to 1, child to 2)) {
            val update = f.fs.directoryUpdates(path, FsListOptions(page = page)).toList().last()
            assertEquals(page, update.snapshot?.value?.page)
            assertEquals(path, update.snapshot?.value?.path)
        }
        val missing = f.fs.directoryUpdates(child, FsListOptions(page = 3)).toList().last()
        assertNull(missing.snapshot)
        assertEquals(FsError.OfflineNotCached, missing.error)
    }

    @Test fun directoryPersistenceFailureStillDisplaysRemoteResultWithoutDestroyingOldSnapshot() = runTest {
        val f = Fixture()
        val saved = f.directory(f.path, 1)
        f.directories[f.path to 1] = saved
        f.saveFails = true
        val update = f.fs.directoryUpdates(f.path).toList().last()
        assertEquals(FsSource.REMOTE, update.snapshot?.source)
        assertNotNull(update.cacheError)
        assertSame(saved, f.directories[f.path to 1])
    }

    @Test fun nativeAcquisitionIsRetainedAndReusedWithoutByteBridgeOrSecondFetch() = runTest {
        val f = Fixture()
        val first = assertIs<FsResult.Success<FsResource>>(f.fs.resource(f.path)).value
        assertTrue(first.offlineAvailable)
        f.fs.releaseResource(first)
        f.online = false
        val second = assertIs<FsResult.Success<FsResource>>(f.fs.resource(f.path)).value
        assertEquals(first.ref, second.ref)
        assertEquals(FsSource.LOCAL, second.source)
        assertEquals(1, f.fetches)
        assertTrue(f.transient.isEmpty())
        // Thumbnail and original are independent offline representations.
        assertEquals(FsError.OfflineNotCached,
            assertIs<FsResult.Failure>(f.fs.resource(f.path, FsContentVariant.THUMBNAIL)).error)
    }

    @Test fun thumbnailUsesSourceVersionAndNotItsEncodedByteLength() = runTest {
        val f = Fixture()
        val node = FsNode("image", null, "a.jpg", f.path, FsNodeKind.FILE, 10_000L, modifiedAt = "7")
        val first = assertIs<FsResult.Success<FsResource>>(f.fs.thumbnail(node)).value
        assertEquals(FsSource.REMOTE, first.source)
        assertEquals(1, f.fetches)
        assertEquals(node, f.thumbnailSource)
        assertEquals(first.ref, assertIs<FsResult.Success<FsResource>>(f.create().thumbnail(node)).value.ref)
        val updated = node.copy(modifiedAt = "8")
        assertIs<FsResult.Failure>(f.fs.thumbnail(updated, ReadPolicy.LOCAL_ONLY))
        assertEquals(1, f.fetches)
        assertNotEquals(first.ref, assertIs<FsResult.Success<FsResource>>(f.fs.thumbnail(updated)).value.ref)
        assertEquals(2, f.fetches)
        assertEquals(updated, f.thumbnailSource)
    }

    @Test fun failedRefreshPreservesOldContentAndUnsavedNewContentHasAnExplicitLifetime() = runTest {
        val f = Fixture()
        val old = assertIs<FsResult.Success<FsResource>>(f.fs.resource(f.path)).value
        f.fetchFails = true
        assertIs<FsResult.Failure>(f.fs.resource(f.path, policy = ReadPolicy.ONLINE_ONLY))
        f.fetchFails = false; f.saveFails = true
        val temporary = assertIs<FsResult.Success<FsResource>>(f.fs.resource(f.path, policy = ReadPolicy.ONLINE_ONLY)).value
        assertFalse(temporary.offlineAvailable)
        assertTrue(temporary.ref in f.transient)
        assertEquals(old.ref, assertIs<FsResult.Success<FsResource>>(f.fs.resource(f.path)).value.ref)
        f.fs.releaseResource(temporary)
        assertFalse(temporary.ref in f.transient)
    }

    @Test fun removalDuringAcquisitionPreventsLatePublicationAndReleasesTransient() = runTest {
        val f = Fixture()
        f.fetchWait = CompletableDeferred()
        val pending = async(start = CoroutineStart.UNDISPATCHED) { f.fs.resource(f.path) }
        f.fs.removeOffline(f.path)
        f.fetchWait!!.complete(Unit)
        assertIs<FsResult.Failure>(pending.await())
        assertTrue(f.transient.isEmpty())
        assertTrue(f.contents.isEmpty())
    }

    @Test fun concurrentViewsOfTheSameRepresentationShareTheRetainedAcquisition() = runTest {
        val f = Fixture()
        f.fetchWait = CompletableDeferred()
        val first = async(start = CoroutineStart.UNDISPATCHED) { f.fs.resource(f.path) }
        val second = async(start = CoroutineStart.UNDISPATCHED) { f.fs.resource(f.path) }
        assertEquals(1, f.fetches)
        f.fetchWait!!.complete(Unit)
        val a = assertIs<FsResult.Success<FsResource>>(first.await()).value
        val b = assertIs<FsResult.Success<FsResource>>(second.await()).value
        assertEquals(a.ref, b.ref)
        assertEquals(1, f.fetches)
    }

    @Test fun nativeProviderCannotBeBoundToAnotherAccount() {
        val f = Fixture()
        val other = object : FsNativeContentAccess by f.native {
            override val scope = AccountScope(f.scope.server, "other-user")
        }
        assertFailsWith<IllegalArgumentException> { f.create(other) }
    }

    @Test fun previewJoinsInflightAndReusesPublishedVersionAcrossReopenAndExport() = runTest {
        val f = Fixture()
        val stamp = PreviewVersion("report.pdf", 100, "1734202733000")
        f.fetchWait = CompletableDeferred()
        val first = async(start = CoroutineStart.UNDISPATCHED) { f.fs.previewOriginal(f.path, stamp) }
        val second = async(start = CoroutineStart.UNDISPATCHED) { f.fs.previewOriginal(f.path, stamp) }
        assertEquals(1, f.fetches)
        f.fetchWait!!.complete(Unit)
        val a = assertIs<FsResult.Success<FsResource>>(first.await()).value
        val b = assertIs<FsResult.Success<FsResource>>(second.await()).value
        assertEquals(a.ref, b.ref)
        f.fs.releaseResource(a)
        f.fs.releaseResource(b)
        val reopened = f.create()
        assertEquals(a.ref, assertIs<FsResult.Success<FsResource>>(reopened.previewOriginal(f.path, stamp)).value.ref)
        assertEquals(1, f.fetches)
        assertIs<FsResult.Success<*>>(reopened.previewOriginal(AccessPath("/other/report.pdf"), stamp))
        assertEquals(2, f.fetches)
        assertIs<FsResult.Success<*>>(reopened.previewOriginal(f.path, stamp.copy(modified = "1734202733001")))
        assertEquals(3, f.fetches)
        assertIs<FsResult.Success<*>>(reopened.previewOriginal(f.path, stamp.copy(name = "renamed.pdf")))
        assertEquals(4, f.fetches)
    }

    @Test fun forcedRefreshAndTruncationDoNotReplaceTheLastGoodPreview() = runTest {
        val f = Fixture()
        val version = PreviewVersion("same.mp3", 100, "1")
        val original = assertIs<FsResult.Success<FsResource>>(f.fs.previewOriginal(f.path, version)).value
        f.fetchFails = true
        assertIs<FsResult.Failure>(f.fs.previewOriginal(f.path, version, ReadPolicy.ONLINE_ONLY))
        f.fetchFails = false
        assertIs<FsResult.Failure>(f.fs.previewOriginal(f.path, version.copy(bytes = 120)))
        assertTrue(f.transient.isEmpty())
        assertEquals(original.ref, assertIs<FsResult.Success<FsResource>>(
            f.fs.previewOriginal(f.path, version, ReadPolicy.LOCAL_ONLY)).value.ref)
        assertIs<FsResult.Failure>(f.fs.previewOriginal(f.path, version.copy(modified = "2"), ReadPolicy.LOCAL_ONLY))
        val replacement = assertIs<FsResult.Success<FsResource>>(f.fs.previewOriginal(
            f.path, version, ReadPolicy.ONLINE_ONLY)).value
        assertNotEquals(original.ref, replacement.ref)
        assertEquals(4, f.fetches)
    }

    @Test fun previewCleanupGroupsVariantsAndRejectsForeignOrReplacedFiles() = runTest {
        val f = Fixture()
        val stamp = PreviewVersion("photo.jpg", 100, "1")
        assertIs<FsResult.Success<*>>(f.fs.previewOriginal(f.path, stamp))
        assertIs<FsResult.Success<*>>(f.fs.resource(f.path, FsContentVariant.PREVIEW))
        val item = PreviewFiles.entries(f.local).single()
        assertEquals(200, item.bytes)
        val otherUser = AccountScope(f.scope.server, "another-user")
        val otherNas = AccountScope(ServerIdentity("another-device"), "verified-user")
        for (other in listOf(otherUser, otherNas)) {
            val foreign = item.parts.map { it.copy(scope = other) }
            assertTrue(PreviewFiles.group(f.scope, foreign).isEmpty())
            assertFailsWith<IllegalArgumentException> { PreviewFiles.remove(f.local, item.copy(parts = foreign)) }
        }
        assertIs<FsResult.Success<*>>(f.fs.previewOriginal(f.path, stamp, ReadPolicy.ONLINE_ONLY))
        assertEquals(100, PreviewFiles.remove(f.local, item))
        val newer = PreviewFiles.entries(f.local).single()
        assertEquals(100, newer.bytes)
        assertEquals(100, PreviewFiles.remove(f.local, newer))
        assertEquals(0, PreviewFiles.remove(f.local, newer))
        assertTrue(PreviewFiles.entries(f.local).isEmpty())
        assertTrue(PreviewFiles.automatic("x.DOCX", ""))
        assertTrue(PreviewFiles.automatic("x", "application/pdf; charset=binary"))
        assertTrue(PreviewFiles.automatic("x.ogg", ""))
        assertFalse(PreviewFiles.automatic("movie.mp4", "video/mp4"))
    }

    private class Fixture {
        val scope = AccountScope(ServerIdentity("verified-device"), "verified-user")
        val path = AccessPath("/parent")
        var online = true
        var fetches = 0
        var saveFails = false
        var fetchFails = false
        var directoryFailure: FsError? = null
        var directoryWait: CompletableDeferred<Unit>? = null
        var fetchWait: CompletableDeferred<Unit>? = null
        val contents = mutableMapOf<Pair<AccessPath, FsContentVariant>, FsRead<ContentRef>>()
        val directories = mutableMapOf<Pair<AccessPath, Int>, FsRead<FsDirectory>>()
        val transient = mutableSetOf<ContentRef>()
        fun <T> read(value: T) = FsRead(value, FsSource.LOCAL, 12L, false)
        fun directory(path: AccessPath, page: Int) = read(FsDirectory(path, emptyList(), page, hasMore = true))
        var thumbnailSource: FsNode? = null
        val versions = mutableMapOf<AccessPath, PreviewVersion>()
        val local: FsLocalStore = object : FsLocalStore, PreviewCacheIndex {
            override suspend fun originalVersion(path: AccessPath) = versions[path]
            override suspend fun retainedThumbnail(node: FsNode, localOnly: Boolean) =
                if (thumbnailSource == node) retainedContent(node.path, FsContentVariant.THUMBNAIL) else null
            override suspend fun previewParts(path: AccessPath?) = contents.mapNotNull { (identity, row) ->
                if (path != null && identity.first != path) null
                else PreviewPart(scope, identity.first, identity.second, row.value, 100, 12)
            }
            override suspend fun removePreviewPart(part: PreviewPart): Boolean {
                val key = part.path to part.variant
                if (contents[key]?.value != part.ref) return false
                contents.remove(key)
                return true
            }
            override val scope = this@Fixture.scope
            override suspend fun directory(path: AccessPath, options: FsListOptions) = directories[path to options.page]
            override suspend fun stat(path: AccessPath): FsRead<FsNode>? = null
            override suspend fun content(path: AccessPath, variant: FsContentVariant) = contents[path to variant]
            override suspend fun saveDirectory(value: FsRead<FsDirectory>, options: FsListOptions): FsResult<Unit> {
                if (saveFails) return FsResult.Failure(FsError.LocalContentMissing)
                directories[value.value.path to options.page] = value
                return FsResult.Success(Unit)
            }
            override suspend fun saveStat(value: FsRead<FsNode>) = FsResult.Success(Unit)
            override suspend fun saveContent(path: AccessPath, variant: FsContentVariant, value: RemoteContent, offline: Boolean): FsResult<FsRead<ContentRef>> =
                error("Native content must not use the byte bridge")
            override suspend fun retainOffline(path: AccessPath, variant: FsContentVariant) = FsResult.Success(Unit)
            override suspend fun removeOffline(path: AccessPath): FsResult<Unit> {
                contents.keys.filter { it.first == path }.forEach { contents.remove(it) }
                return FsResult.Success(Unit)
            }
            override suspend fun invalidate(change: FsInvalidation) = FsResult.Success(Unit)
        }
        val remote = object : FsRemoteSource {
            override val scope = this@Fixture.scope
            override suspend fun directory(path: AccessPath, options: FsListOptions): FsResult<FsRead<FsDirectory>> {
                directoryWait?.await()
                directoryFailure?.let { return FsResult.Failure(it) }
                return FsResult.Success(this@Fixture.directory(path, options.page))
            }
            override suspend fun stat(path: AccessPath): FsResult<FsRead<FsNode>> = error("unused")
            override suspend fun read(path: AccessPath, variant: FsContentVariant): FsResult<FsRead<RemoteContent>> = error("No byte bridge")
            override suspend fun delete(paths: List<AccessPath>, permanent: Boolean): FsResult<FsMutationReceipt> = error("unused")
            override suspend fun restore(paths: List<AccessPath>, overwrite: Boolean): FsResult<FsMutationReceipt> = error("unused")
        }
        val native = object : FsNativeContentAccess {
            override val scope = this@Fixture.scope
            override suspend fun fetchNative(path: AccessPath, variant: FsContentVariant): FsResult<FsNativeContent> {
                fetches++
                fetchWait?.await()
                if (fetchFails) return FsResult.Failure(FsError.RemoteFailure("network_failed"))
                val ref = ContentRef("native-$fetches")
                transient += ref
                return FsResult.Success(FsNativeContent(ref, 100))
            }
            override suspend fun retainNative(path: AccessPath, variant: FsContentVariant, content: FsNativeContent): FsResult<Unit> {
                if (saveFails) return FsResult.Failure(FsError.LocalContentMissing)
                content.previewVersion?.let { versions[path] = it }
                content.thumbnailSource?.let { thumbnailSource = it }
                contents[path to variant] = read(content.ref)
                transient -= content.ref
                return FsResult.Success(Unit)
            }
            override suspend fun releaseNative(ref: ContentRef) { transient -= ref }
        }
        fun create(provider: FsNativeContentAccess = native) = DefaultFileSystem(scope, local, remote,
            object : FsNetworkState { override suspend fun isOnline() = online }, clock = { 42L }, nativeContent = provider)
        val fs = create()
    }
}
