package com.hea.cli

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.fs.*
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertFailsWith
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest

class FsContractsTest {
    @Test
    fun metadataMutationRejectsReadStartedBeforeServerWrite() = runTest {
        val fixture = Fixture().apply { online = true }
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        fixture.beforeDirectory = { entered.complete(Unit); release.await() }
        val read = async { fixture.fs.list(fixture.path, policy = ReadPolicy.ONLINE_ONLY) }
        entered.await()
        var writes = 0
        assertIs<FsResult.Success<Unit>>(fixture.fs.mutateMetadata(fixture.change) { writes++ })
        release.complete(Unit)
        assertEquals(FsError.RemoteFailure("metadata_invalidated"), assertIs<FsResult.Failure>(read.await()).error)
        assertEquals(null, fixture.savedDirectory)
        assertEquals(fixture.change, fixture.invalidated)
        assertEquals(1, writes)
    }

    @Test
    fun metadataMutationCancellationInvalidatesWithoutReplay() = runTest {
        val fixture = Fixture().apply { online = true }
        var writes = 0
        assertFailsWith<CancellationException> {
            fixture.fs.mutateMetadata(fixture.change) { writes++; throw CancellationException("response lost") }
        }
        assertEquals(fixture.change, fixture.invalidated)
        assertEquals(1, writes)
    }

    @Test
    fun metadataMutationOfflineDoesNotExecuteAndCacheFailureDoesNotReplaySuccess() = runTest {
        val fixture = Fixture()
        var writes = 0
        assertEquals(FsError.OnlineRequired, assertIs<FsResult.Failure>(fixture.fs.mutateMetadata(fixture.change) { writes++ }).error)
        assertEquals(0, writes)
        fixture.online = true
        fixture.invalidateFailure = FsResult.Failure(FsError.LocalContentMissing)
        assertIs<FsResult.Success<Unit>>(fixture.fs.mutateMetadata(fixture.change) { writes++ })
        assertEquals(1, writes)
    }

    @Test
    fun cachedContentIsReadableOfflineWithoutNetworkOrRemoteAccess() = immediate {
        val fixture = Fixture()
        fixture.cachedContent = FsRead(ContentRef("cached-image"), FsSource.LOCAL, 10L, stale = true)

        val result: FsResult<FsRead<ContentRef>> = fixture.fs.read(fixture.path)
        assertSame(fixture.cachedContent, assertIs<FsResult.Success<FsRead<ContentRef>>>(result).value)
        assertEquals(listOf("retain.offline"), fixture.events)
    }

    @Test
    fun remoteDirectoryIsPublishedBeforeReturningOneReadEnvelope() = immediate {
        val fixture = Fixture()
        fixture.online = true

        val result: FsResult<FsRead<FsDirectory>> = fixture.fs.list(fixture.path)
        val read = assertIs<FsResult.Success<FsRead<FsDirectory>>>(result).value
        assertEquals(listOf("network", "remote.directory", "save.directory"), fixture.events)
        assertEquals(fixture.path, read.value.path)
        assertEquals(FsSource.REMOTE, read.source)
        assertEquals(42L, read.cachedAtEpochMillis)
        assertEquals(FsSource.LOCAL, fixture.savedDirectory?.source)
        assertEquals(read.value, fixture.savedDirectory?.value)
        assertFalse(read.stale)
    }

    @Test
    fun localPublicationFailureIsNotReportedAsRemoteReadSuccess() = immediate {
        val fixture = Fixture()
        fixture.online = true
        fixture.saveFailure = FsResult.Failure(FsError.LocalContentMissing)

        val result: FsResult<FsRead<FsDirectory>> = fixture.fs.list(fixture.path)
        assertSame(fixture.saveFailure, assertIs<FsResult.Failure>(result))
        assertEquals(listOf("network", "remote.directory", "save.directory"), fixture.events)
    }

    @Test
    fun offlinePinAndRemovalReturnCommandPayloads() = immediate {
        val fixture = Fixture()
        fixture.cachedContent = FsRead(ContentRef("cached-image"), FsSource.LOCAL, 10L, stale = false)

        val pinned: FsResult<OfflineReceipt> = fixture.fs.pinOffline(fixture.path)
        val receipt = assertIs<FsResult.Success<OfflineReceipt>>(pinned).value
        assertEquals(fixture.path, receipt.path)
        assertEquals(setOf(FsContentVariant.ORIGINAL), receipt.variants)
        assertEquals(42L, receipt.completedAtEpochMillis)
        assertEquals(listOf("retain.offline"), fixture.events)

        val removed: FsResult<Unit> = fixture.fs.removeOffline(fixture.path)
        assertEquals(Unit, assertIs<FsResult.Success<Unit>>(removed).value)
    }

    @Test
    fun deleteDefaultsToTrashAndInvalidatesAfterServerConfirmation() = immediate {
        val fixture = Fixture().apply { online = true }
        val result = fixture.fs.delete(fixture.path)
        assertIs<FsResult.Success<FsMutationReceipt>>(result)
        assertEquals(false, fixture.permanent)
        assertEquals(listOf("network", "remote.delete", "invalidate"), fixture.events)
        assertEquals(fixture.change, fixture.invalidated)
    }

    @Test
    fun permanentDeletionMustBeExplicit() = immediate {
        val fixture = Fixture().apply { online = true }
        fixture.fs.delete(fixture.path, permanent = true)
        assertEquals(true, fixture.permanent)
    }

    @Test
    fun offlineMutationsDoNotCallRemoteOrRemoveCachedContent() = immediate {
        val fixture = Fixture()
        assertEquals(FsError.OnlineRequired, assertIs<FsResult.Failure>(fixture.fs.delete(fixture.path)).error)
        assertEquals(FsError.OnlineRequired, assertIs<FsResult.Failure>(fixture.fs.restore(fixture.path)).error)
        assertEquals(listOf("network", "network"), fixture.events)
    }

    @Test
    fun restoreInvalidatesBothTrashAndOriginalDestination() = immediate {
        val fixture = Fixture().apply { online = true }
        fixture.fs.restore(fixture.path)
        assertEquals(false, fixture.overwrite)
        assertEquals(fixture.change, fixture.invalidated)
        assertEquals(listOf("network", "remote.restore", "invalidate"), fixture.events)
    }

    @Test
    fun cacheFailureDoesNotTurnConfirmedMutationIntoRetryableRemoteFailure() = immediate {
        val fixture = Fixture().apply {
            online = true
            invalidateFailure = FsResult.Failure(FsError.LocalContentMissing)
        }
        val result = assertIs<FsResult.Success<FsMutationReceipt>>(fixture.fs.delete(fixture.path))
        assertEquals(FsError.LocalContentMissing, result.value.cacheError)
        assertEquals(1, fixture.events.count { it == "remote.delete" })
    }

    @Test
    fun uncertainMutationInvalidatesButIsNeverReplayed() = immediate {
        val fixture = Fixture().apply {
            online = true
            mutationFailure = FsResult.Failure(FsError.MutationUncertain(change))
        }
        assertSame<FsResult<*>?>(fixture.mutationFailure, fixture.fs.delete(fixture.path))
        assertEquals(fixture.change, fixture.invalidated)
        assertEquals(listOf("network", "remote.delete", "invalidate"), fixture.events)
    }

    @Test
    fun definiteRejectionDoesNotInvalidateLocalData() = immediate {
        val fixture = Fixture().apply {
            online = true
            mutationFailure = FsResult.Failure(FsError.RemoteFailure("permission_denied"))
        }
        assertSame<FsResult<*>?>(fixture.mutationFailure, fixture.fs.delete(fixture.path))
        assertEquals(listOf("network", "remote.delete"), fixture.events)
    }

    @Test
    fun promotionReturnsNewHandleWhenPlatformMovesCachedFile() = immediate {
        val fixture = Fixture()
        fixture.cachedContent = FsRead(ContentRef("cache-old"), FsSource.LOCAL, 10, false)
        fixture.promotedRef = ContentRef("offline-new")
        val result = assertIs<FsResult.Success<FsRead<ContentRef>>>(fixture.fs.read(fixture.path))
        assertEquals(ContentRef("offline-new"), result.value.value)
    }

    @Test
    fun completeRemoteContentIsProtectedByDefaultAndRefreshFailureKeepsOldSnapshot() = immediate {
        val fixture = Fixture().apply { online = true }
        assertIs<FsResult.Success<FsRead<ContentRef>>>(fixture.fs.read(fixture.path))
        assertEquals(true, fixture.savedOffline)
        val old = fixture.cachedContent
        fixture.saveFailure = FsResult.Failure(FsError.LocalContentMissing)
        assertSame<FsResult<*>?>(fixture.saveFailure, fixture.fs.read(fixture.path, policy = ReadPolicy.ONLINE_ONLY))
        assertSame(old, fixture.cachedContent)
        assertSame(old, assertIs<FsResult.Success<FsRead<ContentRef>>>(fixture.fs.read(fixture.path)).value)
    }

    @Test
    fun partialContentIsNotReturnedAsCompleteOfflineContent() = immediate {
        val fixture = Fixture()
        fixture.cachedContent = FsRead(ContentRef("partial"), FsSource.LOCAL, 0, false, complete = false)
        assertEquals(FsError.OfflineNotCached, assertIs<FsResult.Failure>(fixture.fs.read(fixture.path)).error)
    }

    private class Fixture {
        val scope = AccountScope(ServerIdentity("device-a"), "user-a")
        val path = AccessPath("/photos")
        val events = mutableListOf<String>()
        var online = false
        var savedOffline: Boolean? = null
        var promotedRef: ContentRef? = null
        var cachedContent: FsRead<ContentRef>? = null
        var savedDirectory: FsRead<FsDirectory>? = null
        var saveFailure: FsResult.Failure? = null
        val change = FsInvalidation(setOf(path, AccessPath("/.Trash/item")), setOf(AccessPath("/"), AccessPath("/.Trash")))
        var invalidated: FsInvalidation? = null
        var invalidateFailure: FsResult.Failure? = null
        var mutationFailure: FsResult.Failure? = null
        var permanent: Boolean? = null
        var overwrite: Boolean? = null
        var beforeDirectory: (suspend () -> Unit)? = null

        private val local = object : FsLocalStore {
            override val scope = this@Fixture.scope
            override suspend fun directory(path: AccessPath, options: FsListOptions): FsRead<FsDirectory>? = null
            override suspend fun stat(path: AccessPath): FsRead<FsNode>? = null
            override suspend fun content(path: AccessPath, variant: FsContentVariant): FsRead<ContentRef>? = cachedContent

            override suspend fun saveDirectory(value: FsRead<FsDirectory>, options: FsListOptions): FsResult<Unit> {
                events += "save.directory"
                saveFailure?.let { return it }
                savedDirectory = value
                return FsResult.Success(Unit)
            }

            override suspend fun saveStat(value: FsRead<FsNode>): FsResult<Unit> = error("Unexpected stat write")
            override suspend fun saveContent(
                path: AccessPath,
                variant: FsContentVariant,
                value: RemoteContent,
                offline: Boolean,
            ): FsResult<FsRead<ContentRef>> {
                events += "save.content"
                saveFailure?.let { return it }
                savedOffline = offline
                val saved = FsRead(ContentRef("complete"), FsSource.LOCAL, 42, false)
                cachedContent = saved
                return FsResult.Success(saved)
            }

            override suspend fun retainOffline(path: AccessPath, variant: FsContentVariant): FsResult<Unit> {
                events += "retain.offline"
                promotedRef?.let { cachedContent = cachedContent?.copy(value = it) }
                return FsResult.Success(Unit)
            }

            override suspend fun removeOffline(path: AccessPath): FsResult<Unit> = FsResult.Success(Unit)

            override suspend fun invalidate(change: FsInvalidation): FsResult<Unit> {
                events += "invalidate"
                invalidated = change
                return invalidateFailure ?: FsResult.Success(Unit)
            }
        }

        private val remote = object : FsRemoteSource {
            override val scope = this@Fixture.scope
            override suspend fun directory(path: AccessPath, options: FsListOptions): FsResult<FsRead<FsDirectory>> {
                events += "remote.directory"
                beforeDirectory?.invoke()
                return FsResult.Success(FsRead(FsDirectory(path, emptyList()), FsSource.REMOTE, 0L, stale = false))
            }

            override suspend fun stat(path: AccessPath): FsResult<FsRead<FsNode>> = error("Unexpected remote stat read")
            override suspend fun read(path: AccessPath, variant: FsContentVariant): FsResult<FsRead<RemoteContent>> {
                events += "remote.read"
                val source = object : com.hea.cli.protocol.common.BinarySource {
                    override val sizeBytes = 0L
                    override suspend fun open(offset: Long): com.hea.cli.protocol.common.BinaryReader = error("fake store consumes metadata only")
                }
                return FsResult.Success(FsRead(RemoteContent(source, 0), FsSource.REMOTE, 0, false))
            }
            override suspend fun delete(paths: List<AccessPath>, permanent: Boolean): FsResult<FsMutationReceipt> {
                events += "remote.delete"
                this@Fixture.permanent = permanent
                return mutationFailure ?: FsResult.Success(FsMutationReceipt(change))
            }
            override suspend fun restore(paths: List<AccessPath>, overwrite: Boolean): FsResult<FsMutationReceipt> {
                events += "remote.restore"
                this@Fixture.overwrite = overwrite
                return mutationFailure ?: FsResult.Success(FsMutationReceipt(change))
            }
        }

        val fs = DefaultFileSystem(scope, local, remote, object : FsNetworkState {
            override suspend fun isOnline(): Boolean {
                events += "network"
                return online
            }
        }, clock = { 42L })
    }

    /** Test doubles complete immediately; no coroutine scheduler dependency is needed. */
    private fun immediate(block: suspend () -> Unit) {
        var completion: Result<Unit>? = null
        block.startCoroutine(object : Continuation<Unit> {
            override val context = EmptyCoroutineContext
            override fun resumeWith(result: Result<Unit>) { completion = result }
        })
        checkNotNull(completion) { "Test double unexpectedly suspended" }.getOrThrow()
    }
}
