package com.hea.cli

import com.hea.cli.common.scope.*
import com.hea.cli.mobile.client.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class SpaceCatalogSnapshotsTest {
    private val scope = AccountScope(ServerIdentity("server-a"), "alice")
    private class Store(override val scope: AccountScope) : SpaceCatalogStore {
        var value: String? = null
        var commits = 0
        var beforeRead: suspend () -> Unit = {}
        var beforeCommit: suspend () -> Unit = {}
        var failWrite = false
        override suspend fun read(): String? { beforeRead(); return value }
        override suspend fun replace(value: String, commit: (() -> Unit) -> Unit) {
            beforeCommit()
            commit {
                if (failWrite) error("disk unavailable")
                this.value = value
                commits++
            }
        }
    }
    private fun catalog(name: String) = ClientSpaceCatalog(listOf(
        ClientSpaceDescriptor("sp_alice", name, ClientSpaceKind.PERSONAL, false, listOf("Docs%20")),
        ClientSpaceDescriptor("sp_future", "Future", null, false, emptyList()),
    ))
    private fun owner(store: Store, session: String = "session-1", fetch: suspend () -> ClientSpaceCatalog = { error("unexpected network") }) =
        SpaceCatalogSnapshots(store.scope, session, store, fetch)

    @Test fun onlineAlwaysRefreshesAndEmptySuccessReplacesNonempty() = runTest {
        val store = Store(scope)
        var requests = 0
        var next = catalog("Old")
        val current = owner(store) { requests++; next }
        assertEquals(next, current.online().catalog)
        next = catalog("New")
        val fresh = current.online()
        assertEquals(next, fresh.catalog)
        assertEquals(SpaceCatalogSource.ONLINE, fresh.source)
        assertTrue(fresh.persisted)
        current.close()
        assertEquals(next, owner(store, "session-2").offline()?.catalog)
        assertEquals(2, requests)
        val empty = owner(store, "session-3") { requests++; ClientSpaceCatalog(emptyList()) }
        assertTrue(empty.online().catalog.spaces.isEmpty())
        empty.close()
        assertEquals(ClientSpaceCatalog(emptyList()), owner(store, "session-4").offline()?.catalog)
        assertEquals(3, store.commits)
        assertEquals(3, requests)
    }

    @Test fun onlineErrorsNeverBecomeCachedSuccess() = runTest {
        val store = Store(scope)
        val seed = owner(store) { catalog("Old") }
        seed.online(); seed.close()
        val old = store.value
        for (code in listOf("permission_denied", "identity_mismatch", "invalid_response", "network_unavailable")) {
            var requests = 0
            val current = owner(store) { requests++; throw ClientException(code) }
            assertEquals(code, assertFailsWith<ClientException> { current.online() }.code)
            assertEquals(1, requests)
            assertEquals(old, store.value)
            assertEquals(1, store.commits)
            current.close()
        }
    }

    @Test fun offlineValidatesScopeSchemaAndCatalogWithoutNetwork() = runTest {
        val store = Store(scope)
        val seed = owner(store) { catalog("Old") }
        seed.online(); seed.close()
        val saved = store.value!!
        var networkCalls = 0
        val forbiddenFetch: suspend () -> ClientSpaceCatalog = { networkCalls++; error("unexpected network") }
        val local = owner(store, "new-session", forbiddenFetch)
        val restored = local.offline()!!
        assertEquals(catalog("Old"), restored.catalog)
        assertEquals(SpaceCatalogSource.LOCAL, restored.source)
        assertTrue(restored.persisted)
        for (otherScope in listOf(AccountScope(ServerIdentity("server-b"), "alice"), AccountScope(scope.server, "bob"))) {
            val other = Store(otherScope).apply { value = saved }
            assertNull(owner(other, fetch = forbiddenFetch).offline())
        }
        val envelope = Json.parseToJsonElement(saved).jsonObject
        val malformed = fields("spaces" to JsonArray(listOf(fields("spaceId" to "sp_alice"))))
        val invalid = listOf(null, "broken", "[]",
            JsonObject(envelope + ("schema" to JsonPrimitive(2))).toString(),
            JsonObject(envelope + ("schema" to JsonPrimitive("1"))).toString(),
            JsonObject(envelope + ("value" to malformed)).toString())
        for (text in invalid) { store.value = text; assertNull(local.offline()) }
        assertEquals(1, store.commits)
        assertEquals(0, networkCalls)
    }

    @Test fun malformedFetchedCatalogDoesNotReplaceKnownSnapshot() = runTest {
        val store = Store(scope)
        val seed = owner(store) { catalog("Old") }
        seed.online(); seed.close()
        val saved = store.value
        var requests = 0
        val current = owner(store) {
            requests++
            ClientSpaceCatalog(listOf(catalog("Bad").spaces.first().copy(roots = listOf("../outside"))))
        }
        assertEquals("invalid_response", assertFailsWith<ClientException> { current.online() }.code)
        assertEquals(1, requests)
        assertEquals(1, store.commits)
        assertEquals(saved, store.value)
    }

    @Test fun laterReadWinsBeforeSlowFetchFinishes() = runTest {
        val store = Store(scope)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var requests = 0
        val current = owner(store) {
            requests++
            if (requests == 1) { started.complete(Unit); release.await(); catalog("Slow") }
            else catalog("Fast")
        }
        val slow = async { runCatching { current.online() } }
        started.await()
        assertEquals(catalog("Fast"), current.online().catalog)
        assertFalse(slow.isCompleted)
        release.complete(Unit)
        assertEquals("stale_space_catalog", (slow.await().exceptionOrNull() as ClientException).code)
        current.close()
        assertEquals(catalog("Fast"), owner(store, "new").offline()?.catalog)
        assertEquals(1, store.commits)
        assertEquals(2, requests)
    }

    @Test fun oldSessionCannotCommitAfterSameScopeSuccessor() = runTest {
        val store = Store(scope)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        store.beforeCommit = { entered.complete(Unit); release.await() }
        val old = owner(store, "old") { catalog("Slow") }
        val slow = async { runCatching { old.online() } }
        entered.await() // Fetch and encode are complete; the store is awaiting commit admission.
        old.close()
        store.beforeCommit = {}
        val newer = owner(store, "new") { catalog("New") }
        assertEquals(catalog("New"), newer.online().catalog)
        assertFalse(slow.isCompleted)
        release.complete(Unit)
        assertEquals("session_closed", (slow.await().exceptionOrNull() as ClientException).code)
        assertEquals(1, store.commits)
        newer.close()
        assertEquals(catalog("New"), owner(store, "restart").offline()?.catalog)
    }

    @Test fun laterReadAlsoWinsWhenSlowWriteIsAlreadyPrepared() = runTest {
        val store = Store(scope)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        store.beforeCommit = { entered.complete(Unit); release.await() }
        var requests = 0
        val current = owner(store) { catalog(if (++requests == 1) "Slow" else "Fast") }
        val slow = async { runCatching { current.online() } }
        entered.await()
        store.beforeCommit = {}
        assertEquals(catalog("Fast"), current.online().catalog)
        assertFalse(slow.isCompleted)
        release.complete(Unit)
        assertEquals("stale_space_catalog", (slow.await().exceptionOrNull() as ClientException).code)
        current.close()
        assertEquals(catalog("Fast"), owner(store).offline()?.catalog)
        assertEquals(1, store.commits)
        assertEquals(2, requests)
    }

    @Test fun closedOtherScopeCannotWriteOrAffectCurrentAccount() = runTest {
        val a = Store(scope)
        val b = Store(AccountScope(ServerIdentity("server-b"), "alice"))
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        a.beforeCommit = { entered.complete(Unit); release.await() }
        val old = owner(a) { catalog("A") }
        val slow = async { runCatching { old.online() } }
        entered.await(); old.close()
        val current = owner(b) { catalog("B") }
        assertEquals(catalog("B"), current.online().catalog)
        release.complete(Unit)
        assertEquals("session_closed", (slow.await().exceptionOrNull() as ClientException).code)
        assertNull(a.value)
        assertEquals(0, a.commits)
        current.close()
        assertEquals(catalog("B"), owner(b).offline()?.catalog)
        assertEquals(1, b.commits)
    }

    @Test fun cancellationDuringFetchAndStoragePropagates() = runTest {
        val store = Store(scope)
        val seed = owner(store) { catalog("Old") }
        seed.online(); seed.close()
        val saved = store.value
        for (swallow in listOf(false, true)) {
            val entered = CompletableDeferred<Unit>()
            val current = owner(store) {
                entered.complete(Unit)
                try { awaitCancellation() } catch (cancelled: CancellationException) {
                    if (!swallow) throw cancelled
                }
                catalog("Cancelled")
            }
            val job = async { current.online() }
            entered.await(); job.cancel()
            assertFailsWith<CancellationException> { job.await() }
            current.close()
            assertEquals(saved, store.value)
        }
        val current = owner(store) { catalog("Cancelled") }
        store.beforeRead = { throw CancellationException("read cancelled") }
        assertFailsWith<CancellationException> { current.offline() }
        store.beforeCommit = { throw CancellationException("replace cancelled") }
        assertFailsWith<CancellationException> { current.online() }
        assertEquals(saved, store.value)
        assertEquals(1, store.commits)
    }

    @Test fun failedPersistenceKeepsOnlineFactAndDoesNotRetry() = runTest {
        val store = Store(scope)
        val seed = owner(store) { catalog("Old") }
        seed.online(); seed.close()
        val saved = store.value
        store.failWrite = true
        var requests = 0
        val current = owner(store) { requests++; catalog("New") }
        val result = current.online()
        assertEquals(catalog("New"), result.catalog)
        assertEquals(SpaceCatalogSource.ONLINE, result.source)
        assertFalse(result.persisted)
        assertEquals(1, requests)
        assertEquals(saved, store.value)
        assertEquals(1, store.commits)
        assertEquals(catalog("New"), current.online().catalog)
        assertEquals(2, requests)
        current.close()
        assertEquals(catalog("Old"), owner(store).offline()?.catalog)
    }

    @Test fun cancelledJobCannotCommitEvenIfStorePreparationSwallowsCancellation() = runTest {
        val store = Store(scope)
        val seed = owner(store) { catalog("Old") }
        seed.online(); seed.close()
        val saved = store.value
        val entered = CompletableDeferred<Unit>()
        store.beforeCommit = {
            entered.complete(Unit)
            try { awaitCancellation() } catch (_: CancellationException) { /* Bad adapter. */ }
        }
        val current = owner(store) { catalog("Cancelled") }
        val job = async { current.online() }
        entered.await(); job.cancel()
        assertFailsWith<CancellationException> { job.await() }
        assertEquals(saved, store.value)
        assertEquals(1, store.commits)
    }

    @Test fun lateOfflineReadCannotPublishAfterNewOnlineRead() = runTest {
        val store = Store(scope)
        val seed = owner(store) { catalog("Old") }
        seed.online(); seed.close()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        store.beforeRead = { entered.complete(Unit); release.await() }
        val current = owner(store) { catalog("New") }
        val slow = async { runCatching { current.offline() } }
        entered.await()
        assertEquals(catalog("New"), current.online().catalog)
        release.complete(Unit)
        assertEquals("stale_space_catalog", (slow.await().exceptionOrNull() as ClientException).code)
        assertEquals(2, store.commits)
    }

    @Test fun storeCannotSkipDuplicateOrRetainCommit() = runTest {
        var saved: String? = null
        var retained: ((() -> Unit) -> Unit)? = null
        var mode = "skip"
        val store = object : SpaceCatalogStore {
            override val scope = this@SpaceCatalogSnapshotsTest.scope
            override suspend fun read() = saved
            override suspend fun replace(value: String, commit: (() -> Unit) -> Unit) {
                retained = commit
                if (mode == "duplicate") {
                    commit { saved = value }
                    commit { error("second write must not run") }
                }
            }
        }
        val current = SpaceCatalogSnapshots(scope, "session", store) { catalog("New") }
        assertEquals("invalid_snapshot_store", assertFailsWith<ClientException> { current.online() }.code)
        assertEquals("invalid_snapshot_store", assertFailsWith<ClientException> {
            retained!! { error("late write must not run") }
        }.code)
        assertNull(saved)
        mode = "duplicate"
        assertEquals("invalid_snapshot_store", assertFailsWith<ClientException> { current.online() }.code)
        assertNotNull(saved) // A committed atomic write is not rolled back by a later adapter error.
    }

    @Test fun cacheBytesAreBoundedAndStrictAcrossChunks() {
        val text = "中文😀%20"
        val bytes = SpaceCatalogBytes.encode(text)
        var offset = 0
        assertEquals(text, SpaceCatalogBytes.read {
            if (offset == bytes.size) byteArrayOf() else byteArrayOf(bytes[offset++])
        }) // Multi-byte characters may straddle IO chunks.
        for (bad in listOf(byteArrayOf(0x22, 0xc3.toByte(), 0x28, 0x22), byteArrayOf(0xe4.toByte(), 0xb8.toByte()))) {
            var emitted = false
            assertFails { SpaceCatalogBytes.read { if (emitted) byteArrayOf() else bad.also { emitted = true } } }
        }
        for (length in listOf(SpaceCatalogBytes.MAX_BYTES - 1, SpaceCatalogBytes.MAX_BYTES, SpaceCatalogBytes.MAX_BYTES + 1)) {
            var consumed = 0
            val reader: (Int) -> ByteArray = { count ->
                val size = minOf(count, length - consumed)
                consumed += size
                ByteArray(size) { 'a'.code.toByte() }
            }
            if (length > SpaceCatalogBytes.MAX_BYTES) {
                assertEquals("storage_read_failed", assertFailsWith<ClientException> { SpaceCatalogBytes.read(reader) }.code)
            } else assertEquals(length, SpaceCatalogBytes.read(reader).length)
            assertEquals(length, consumed)
        }
        assertEquals("storage_write_failed", assertFailsWith<ClientException> {
            SpaceCatalogBytes.encode("界".repeat(SpaceCatalogBytes.MAX_BYTES / 3 + 1))
        }.code) // The limit is bytes, not characters.
    }

    @Test fun oversizedEnvelopePreservesOldDiskAndValidOnlineResult() = runTest {
        var disk: String? = null
        var commits = 0
        val store = object : SpaceCatalogStore {
            override val scope = this@SpaceCatalogSnapshotsTest.scope
            override suspend fun read() = disk
            override suspend fun replace(value: String, commit: (() -> Unit) -> Unit) {
                SpaceCatalogBytes.encode(value)
                commit { disk = value; commits++ }
            }
        }
        var next = catalog("Old")
        var requests = 0
        val current = SpaceCatalogSnapshots(scope, "session", store) { requests++; next }
        assertTrue(current.online().persisted)
        val old = disk
        next = catalog("N".repeat(SpaceCatalogBytes.MAX_BYTES))
        val result = current.online()
        assertEquals(next, result.catalog)
        assertFalse(result.persisted)
        assertEquals(SpaceCatalogSource.ONLINE, result.source)
        assertEquals(old, disk)
        assertEquals(1, commits)
        assertEquals(2, requests)
        current.close()
        val restarted = SpaceCatalogSnapshots(scope, "new", store) { error("unexpected network") }
        assertEquals(catalog("Old"), restarted.offline()?.catalog)
    }
}
