package com.hea.cli

import com.hea.cli.fs.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class FsStreamingContractsTest {
    @Test fun slowRemoteHeadersDoNotBlockSavedContentAndCannotPublishAcrossRemoval() = runTest {
        val scope = com.hea.cli.common.scope.AccountScope(com.hea.cli.common.scope.ServerIdentity("stream-fixture"), "user")
        val hot = AccessPath("/hot")
        val cold = AccessPath("/cold")
        val entered = CompletableDeferred<Unit>()
        val headers = CompletableDeferred<Unit>()
        var commits = 0
        var aborts = 0
        var opened = 0
        val bytes = object : BinarySource {
            override val sizeBytes = 1L
            override suspend fun open(offset: Long): BinaryReader {
                opened++
                return object : BinaryReader {
                    var sent = offset == 1L
                    override suspend fun read(maxBytes: Int): ByteArray? = if (sent) null else byteArrayOf(1).also { sent = true }
                    override suspend fun close() = Unit
                }
            }
        }
        val local = object : FsStreamingStore {
            override val scope = scope
            override suspend fun directory(path: AccessPath, options: FsListOptions) = FsRead(FsDirectory(path, emptyList(), 1, false), FsSource.LOCAL, 0, false)
            override suspend fun stat(path: AccessPath): FsRead<FsNode>? = null
            override suspend fun content(path: AccessPath, variant: FsContentVariant) =
                if (path == hot) FsRead(ContentRef("hot"), FsSource.LOCAL, 0, false) else null
            override suspend fun saveDirectory(value: FsRead<FsDirectory>, options: FsListOptions) = FsResult.Success(Unit)
            override suspend fun saveStat(value: FsRead<FsNode>) = FsResult.Success(Unit)
            override suspend fun saveContent(path: AccessPath, variant: FsContentVariant, value: RemoteContent, offline: Boolean): FsResult<FsRead<ContentRef>> = error("stream required")
            override suspend fun retainOffline(path: AccessPath, variant: FsContentVariant) = FsResult.Success(Unit)
            override suspend fun removeOffline(path: AccessPath) = FsResult.Success(Unit)
            override suspend fun invalidate(change: FsInvalidation) = FsResult.Success(Unit)
            override suspend fun source(ref: ContentRef) = bytes
            override suspend fun beginContent(path: AccessPath, variant: FsContentVariant, metadata: RemoteContent) = object : FsContentWriter {
                override suspend fun append(bytes: ByteArray) = Unit
                override suspend fun commit(): ContentRef { commits++; return ContentRef("new") }
                override suspend fun abort() { aborts++ }
            }
        }
        val remote = object : FsRemoteSource {
            override val scope = scope
            override suspend fun directory(path: AccessPath, options: FsListOptions): FsResult<FsRead<FsDirectory>> = error("hot metadata must remain local")
            override suspend fun stat(path: AccessPath): FsResult<FsRead<FsNode>> = error("unused")
            override suspend fun read(path: AccessPath, variant: FsContentVariant): FsResult<FsRead<RemoteContent>> {
                entered.complete(Unit); headers.await()
                return FsResult.Success(FsRead(RemoteContent(bytes, 1), FsSource.REMOTE, 0, false))
            }
            override suspend fun delete(paths: List<AccessPath>, permanent: Boolean): FsResult<FsMutationReceipt> = error("unused")
            override suspend fun restore(paths: List<AccessPath>, overwrite: Boolean): FsResult<FsMutationReceipt> = error("unused")
        }
        val fs = DefaultFileSystem(scope, local, remote, object : FsNetworkState { override suspend fun isOnline() = true })
        val pending = async { fs.open(cold) }
        entered.await()
        withTimeout(100) {
            assertEquals(FsSource.LOCAL, assertIs<FsResult.Success<FsRead<RemoteContent>>>(fs.open(hot)).value.source)
            assertIs<FsResult.Success<FsRead<FsDirectory>>>(fs.list(hot, policy = ReadPolicy.LOCAL_ONLY))
            assertIs<FsResult.Success<Unit>>(fs.removeOffline(cold))
        }
        assertFalse(pending.isCompleted)
        headers.complete(Unit)
        val reader = assertIs<FsResult.Success<FsRead<RemoteContent>>>(pending.await()).value.value.source.open()
        try { assertFailsWith<IllegalStateException> { reader.read(1) } } finally { reader.close() }
        assertEquals(1, opened)
        assertEquals(0, commits)
        assertEquals(1, aborts)
    }

    @Test fun rpcRequestsAreEqualAndLastReleaseUnblocksTransfer() = runTest {
        val gate = RpcPriorityGate()
        val a = gate.beginRpc()
        val b = gate.beginRpc()
        var granted = false
        val transfer = launch(start = CoroutineStart.UNDISPATCHED) { gate.awaitTransfer(); granted = true }
        assertFalse(granted)
        a.close(); a.close()
        assertEquals(1, gate.pending)
        assertFalse(granted)
        b.close(); transfer.join()
        assertTrue(granted)
        assertEquals(0, gate.pending)
    }

    @Test fun transferWaitingForRpcCanBeCancelledWithoutLeakingCounter() = runTest {
        val gate = RpcPriorityGate()
        val lease = gate.beginRpc()
        val waiter = launch(start = CoroutineStart.UNDISPATCHED) { gate.awaitTransfer(); fail("must wait") }
        waiter.cancelAndJoin()
        assertEquals(1, gate.pending)
        lease.close()
        gate.awaitTransfer()
    }

    @Test fun completeSequentialContentPublishesButSeekingAndTruncationDoNot() = runTest {
        val fixture = StreamFixture()
        val reader = fixture.source().open()
        assertContentEquals(byteArrayOf(1, 2), reader.read(2))
        assertFalse(fixture.committed)
        assertContentEquals(byteArrayOf(3), reader.read(2))
        assertTrue(fixture.committed)
        reader.close()
        assertFalse(fixture.aborted)

        val seek = StreamFixture()
        val seeking = seek.source().open(1)
        assertContentEquals(byteArrayOf(2, 3), seeking.read(64))
        assertNull(seeking.read(64)); seeking.close()
        assertFalse(seek.committed)

        val partial = StreamFixture()
        val incomplete = partial.source().open()
        incomplete.read(1); incomplete.close()
        assertTrue(partial.aborted)
        assertFalse(partial.committed)

        val truncated = StreamFixture(actualSize = 1)
        val broken = truncated.source().open()
        broken.read(64)
        assertFailsWith<IllegalStateException> { broken.read(64) }
        broken.close()
        assertFalse(truncated.committed)
        assertTrue(truncated.aborted)
    }

    private class StreamFixture(val actualSize: Int = 3) {
        var committed = false
        var aborted = false
        private val data = byteArrayOf(1, 2, 3).take(actualSize).toByteArray()
        fun source(): BinarySource = RetainingSource(RemoteContent(object : BinarySource {
            override val sizeBytes = 3L
            override suspend fun open(offset: Long) = object : BinaryReader {
                var position = offset.toInt()
                override suspend fun read(maxBytes: Int): ByteArray? {
                    if (position >= data.size) return null
                    val end = minOf(position + maxBytes, data.size)
                    return data.copyOfRange(position, end).also { position = end }
                }
                override suspend fun close() = Unit
            }
        }, 3L), begin = { object : FsContentWriter {
            override suspend fun append(bytes: ByteArray) = Unit
            override suspend fun commit(): ContentRef { committed = true; return ContentRef("complete") }
            override suspend fun abort() { aborted = true }
        } }, publish = { it.commit() })
    }
}
