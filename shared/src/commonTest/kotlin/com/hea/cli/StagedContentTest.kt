package com.hea.cli

import com.hea.cli.common.scope.*
import com.hea.cli.common.storage.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class StagedContentTest {
    private val scope = AccountScope(ServerIdentity("server"), "user")
    private val old = "00000000-0000-0000-0000-000000000001"
    private val current = "00000000-0000-0000-0000-000000000002"
    private fun record(id: Int, owner: String = old) = StagedContent("00000000-0000-0000-0000-${id.toString().padStart(12, '0')}", owner, scope, "ref$id", listOf("ref$id", "partial$id"))
    private class Store : StagingRecoveryStore {
        val rows = linkedMapOf<String, String>()
        val deleted = mutableListOf<String>()
        var refs = emptySet<String>()
        var referenceFailure = false
        var forgetFailure = false
        var cancel = false
        override suspend fun entries() = rows.toMap()
        override suspend fun references(): Set<String> { check(!referenceFailure); return refs }
        override suspend fun deleteFiles(record: StagedContent) { if (cancel) throw CancellationException(); deleted += record.id }
        override suspend fun forget(id: String) { check(!forgetFailure); rows.remove(id) }
        fun add(record: StagedContent) { rows[record.id] = StagedContentCodec.encode(record) }
    }
    @Test fun onlyAbandonedUnreferencedOwnershipIsDeleted() = runTest {
        val store = Store()
        (3..6).forEach { store.add(record(it, if (it == 6) current else old)) }
        store.refs = setOf("ref4", "partial5")
        assertEquals(StagingRecoveryResult(1, 2, 0), recoverStagedContent(scope, current, store))
        assertEquals(listOf(record(3).id), store.deleted)
        assertEquals(setOf(record(6).id), store.rows.keys)
    }
    @Test fun corruptReferenceSnapshotDefersEverything() = runTest {
        val store = Store().also { it.add(record(3)); it.referenceFailure = true }
        assertEquals(StagingRecoveryResult(deferred = 1), recoverStagedContent(scope, current, store))
        assertTrue(store.deleted.isEmpty()); assertEquals(1, store.rows.size)
    }
    @Test fun wrongScopeAndMalformedOwnershipCannotDelete() = runTest {
        val store = Store().also { it.add(record(3).copy(scope = AccountScope(scope.server, "other"))); it.rows["malformed"] = "{}" }
        assertEquals(StagingRecoveryResult(deferred = 2), recoverStagedContent(scope, current, store))
        assertTrue(store.deleted.isEmpty())
    }
    @Test fun interruptedCleanupKeepsJournalAndRetries() = runTest {
        val store = Store().also { it.add(record(3)); it.forgetFailure = true }
        assertEquals(1, recoverStagedContent(scope, current, store).deferred)
        store.forgetFailure = false
        assertEquals(1, recoverStagedContent(scope, current, store).deleted)
        assertTrue(store.rows.isEmpty())
    }
    @Test fun cancellationDoesNotForgetOwnership() = runTest {
        val store = Store().also { it.add(record(3)); it.cancel = true }
        assertFailsWith<CancellationException> { recoverStagedContent(scope, current, store) }
        assertEquals(1, store.rows.size)
    }
    @Test fun nestedTaskReferencesAreExactAndInvalidJsonFailsClosed() {
        val refs = StagedContentCodec.references("""{"checkpoint":{"ref":"ref3"},"payload":["partial3"],"n":3}""")
        assertEquals(setOf("ref3", "partial3"), refs)
        assertFails { StagedContentCodec.references("broken") }
        assertEquals(record(3), StagedContentCodec.decode(StagedContentCodec.encode(record(3)), scope))
    }
    @Test fun reviewedResidualsProtectEveryTaskReferenceAndCurrentWriter() = runTest {
        val store=Store()
        (3..7).forEach {store.add(record(it,if(it==7) current else old))}
        // Running/paused/retry task references are deliberately independent of task state.
        store.refs=setOf("ref3","partial4","ref5")
        assertEquals(listOf(record(6)),reviewAbandonedContent(scope,current,store))
        assertTrue(store.deleted.isEmpty()) // Preparation cannot delete before confirmation.
        store.refs=store.refs+"partial6"
        assertTrue(reviewAbandonedContent(scope,current,store).isEmpty())
        store.referenceFailure=true
        assertFails {reviewAbandonedContent(scope,current,store)}
        assertTrue(store.deleted.isEmpty())
    }
}
