package com.hea.cli

import com.hea.cli.common.scope.*
import com.hea.cli.mobile.client.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class ClientRecentDestinationTest {
    private val scope = AccountScope(ServerIdentity("computer-a"), "alice")
    private val root = "/spaces/sp_alice/files"
    private class Store(override val scope: AccountScope) : RecentDestinationStore {
        var value: String? = null
        var commits = 0
        var failWrite = false
        var reads = 0
        var beforeRead: suspend () -> Unit = {}
        var beforeCommit: suspend () -> Unit = {}
        override suspend fun read(access: (() -> String?) -> String?): String? {
            beforeRead(); return access { reads++; value }
        }
        override suspend fun replace(value: String, commit: (() -> Unit) -> Unit) {
            beforeCommit()
            commit {
                if (failWrite) error("unavailable")
                this.value = value; commits++
            }
        }
    }
    private fun owner(store: Store, session: String = "first") = ClientRecentDestination(store.scope, session, store)

    @Test fun recentDestinationRecordsDirectoryAndReopensOnlyMatchingScope() = runTest {
        val store = Store(scope)
        val first = owner(store)
        assertEquals(RecentDestinationReadState.ABSENT, first.read().state)
        assertEquals(RecentDestinationSave.SAVED, first.rememberCompleted("$root/P", "$root/P/A (1)"))
        first.close()
        assertEquals("$root/P", owner(store, "restart").read().path)
        assertEquals(1, store.commits)
        val raw = Json.parseToJsonElement(store.value!!).jsonObject
        assertEquals(fields("spaceId" to "sp_alice", "path" to "P"), raw["destination"])
        for (other in listOf(AccountScope(scope.server, "bob"), AccountScope(ServerIdentity("computer-b"), "alice"))) {
            val wrong = Store(other).apply { value = store.value }
            val result = owner(wrong).read()
            assertEquals(RecentDestinationReadState.UNAVAILABLE, result.state)
            assertNull(result.path); assertEquals(0, wrong.commits)
        }
    }

    @Test fun recentDestinationRejectsBrokenRecordsAndNonDirectoryReceipts() = runTest {
        val store = Store(scope)
        val current = owner(store)
        current.rememberCompleted(root, "$root/A")
        val saved = store.value!!
        val envelope = Json.parseToJsonElement(saved).jsonObject
        val targets = listOf(fields("spaceId" to "sp_alice", "itemId" to "A"),
            fields("spaceId" to "sp_alice/files/P", "path" to "Q"),
            fields("spaceId" to "sp_alice"), fields("spaceId" to "sp_alice", "path" to 5),
            fields("spaceId" to "sp_alice", "path" to "../outside"),
            fields("spaceId" to "sp_alice", "path" to "C:\\Users\\folder"))
        val invalid = listOf("broken", "[]", JsonObject(envelope + ("schema" to JsonPrimitive("1"))).toString(),
            JsonObject(envelope + ("schema" to JsonPrimitive(2))).toString()) +
            targets.map { JsonObject(envelope + ("destination" to it)).toString() }
        for (text in invalid) {
            store.value = text
            val result = current.read()
            assertEquals(RecentDestinationReadState.UNAVAILABLE, result.state)
            assertNull(result.path); assertEquals(text, store.value)
        }
        store.value = saved
        for ((destination, actual) in listOf(root to root, root to "$root/Other/A",
                "https://example.invalid/folder" to "$root/A", "$root/P" to "/spaces/sp_alice/items/A")) {
            assertFailsWith<ClientException> { current.rememberCompleted(destination, actual) }
            assertEquals(saved, store.value)
        }
        store.beforeRead = { error("read failed") }
        assertEquals(RecentDestinationReadState.UNAVAILABLE, current.read().state)
        assertEquals(1, store.commits)
    }

    @Test fun recentDestinationCloseFencesPreparedWriteAndLateRead() = runTest {
        val store = Store(scope)
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        store.beforeCommit = { entered.complete(Unit); release.await() }
        val old = owner(store)
        val slow = async { runCatching { old.rememberCompleted("$root/Q", "$root/Q/A") } }
        entered.await(); old.close(); store.beforeCommit = {}
        val newer = owner(store, "replacement")
        newer.rememberCompleted("$root/R", "$root/R/A")
        release.complete(Unit)
        assertEquals("session_closed", (slow.await().exceptionOrNull() as ClientException).code)
        assertEquals("$root/R", newer.read().path); assertEquals(1, store.commits)
        val readEntered = CompletableDeferred<Unit>(); val readRelease = CompletableDeferred<Unit>()
        store.beforeRead = { readEntered.complete(Unit); readRelease.await() }
        val slowRead = async { runCatching { newer.read() } }
        readEntered.await(); newer.close(); readRelease.complete(Unit)
        assertEquals("session_closed", (slowRead.await().exceptionOrNull() as ClientException).code)
        store.beforeRead = {}
        assertEquals("$root/R", owner(store, "restart").read().path)
    }

    @Test fun recentDestinationSaveFailureDoesNotTurnConfirmedTransferIntoFailure() = runTest {
        val store = Store(scope); val current = owner(store)
        current.rememberCompleted("$root/P", "$root/P/A")
        store.failWrite = true
        var save: RecentDestinationSave? = null
        var attempts = 0
        val outcome = FileBatchOperations.execute(listOf("$root/B"), { true }) {
            attempts++
            val confirmed = "$root/Q/B"
            save = current.rememberCompleted("$root/Q", confirmed)
            confirmed
        }
        assertEquals("success", outcome.items.single().status)
        assertEquals(RecentDestinationSave.UNAVAILABLE, save)
        assertEquals(1, attempts)
        assertEquals("$root/P", current.read().path); assertEquals(1, store.commits)
    }

    @Test fun recentDestinationConfirmedItemSurvivesLaterBatchCancellation() = runTest {
        val store = Store(scope); val current = owner(store)
        val entered = CompletableDeferred<Unit>()
        val sent = mutableListOf<String>()
        var returned = false
        val job = launch {
            FileBatchOperations.execute(listOf("A", "B", "C"), { true }) { name ->
                sent += name
                if (name == "B") { entered.complete(Unit); awaitCancellation() }
                val actual = "$root/Q/$name"
                current.rememberCompleted("$root/Q", actual)
                actual
            }
            returned = true
        }
        entered.await(); job.cancelAndJoin(); current.close()
        assertTrue(job.isCancelled); assertFalse(returned)
        assertEquals(listOf("A", "B"), sent)
        assertEquals(1, store.commits)
        assertEquals("$root/Q", owner(store, "restart").read().path)
    }

    @Test fun recentDestinationCancelledPreparationCannotCommit() = runTest {
        val store = Store(scope); val current = owner(store)
        current.rememberCompleted("$root/P", "$root/P/A")
        val entered = CompletableDeferred<Unit>()
        store.beforeCommit = {
            entered.complete(Unit)
            try { awaitCancellation() } catch (_: CancellationException) { /* Defective adapter. */ }
        }
        val job = async { current.rememberCompleted("$root/Q", "$root/Q/A") }
        entered.await(); job.cancel()
        assertFailsWith<CancellationException> { job.await() }
        assertEquals("$root/P", current.read().path); assertEquals(1, store.commits)
    }

    @Test fun recentDestinationStoreCannotSkipDuplicateOrRetainCommit() = runTest {
        var saved: String? = null
        var retained: ((() -> Unit) -> Unit)? = null
        var duplicate = false
        val store = object : RecentDestinationStore {
            override val scope = this@ClientRecentDestinationTest.scope
            override suspend fun read(access: (() -> String?) -> String?) = access { saved }
            override suspend fun replace(value: String, commit: (() -> Unit) -> Unit) {
                retained = commit
                if (duplicate) {
                    commit { saved = value }
                    commit { error("second write must not run") }
                }
            }
        }
        val current = ClientRecentDestination(scope, "first", store)
        assertEquals("invalid_destination_store", assertFailsWith<ClientException> {
            current.rememberCompleted("$root/P", "$root/P/A")
        }.code)
        assertEquals("invalid_destination_store", assertFailsWith<ClientException> {
            retained!! { error("retained write must not run") }
        }.code)
        assertNull(saved)
        duplicate = true
        assertEquals("invalid_destination_store", assertFailsWith<ClientException> {
            current.rememberCompleted("$root/P", "$root/P/A")
        }.code)
        assertEquals("$root/P", current.read().path) // First atomic commit cannot be undone by bad adapter code.
    }

    @Test fun recentDestinationCancelledReadNeverPublishesEvenIfAdapterSwallows() = runTest {
        val store = Store(scope); val current = owner(store)
        current.rememberCompleted("$root/P", "$root/P/A")
        for (swallow in listOf(false, true)) {
            val entered = CompletableDeferred<Unit>()
            store.beforeRead = {
                entered.complete(Unit)
                try { awaitCancellation() } catch (error: CancellationException) { if (!swallow) throw error }
            }
            var returned = false
            val job = launch { current.read(); returned = true }
            entered.await(); job.cancelAndJoin()
            assertTrue(job.isCancelled); assertFalse(returned)
        }
        store.beforeRead = {}
        assertEquals("$root/P", current.read().path); assertEquals(1, store.commits)
    }

    @Test fun recentDestinationStackUsesActualGrantAndAllSources() {
        val catalog = ClientSpaceCatalog(listOf(ClientSpaceDescriptor("sp_alice", "Alice",
            ClientSpaceKind.PERSONAL, true, listOf("X/y"))))
        val path = "$root/X/y/z/%20"
        val resolved = assertNotNull(ClientDestinationPaths.resolve(path, catalog, listOf("$root/A"), true))
        assertEquals(listOf("$root/X/y", "$root/X/y/z", path), resolved.stack.map { it.path })
        assertEquals("%20", resolved.stack.last().name)
        assertEquals("$root/X/y", resolved.boundary.authorizedRoot)
        for (source in listOf(path, "$root/X/y/z", "$path/A")) {
            assertNull(ClientDestinationPaths.resolve(path, catalog, listOf("$root/B", source), true))
        }
        assertNotNull(ClientDestinationPaths.resolve(path, catalog, listOf("$path/A"), false))
        assertNull(ClientDestinationPaths.resolve("$root/X", catalog, listOf("$root/B"), false))
        assertNull(ClientDestinationPaths.resolve(path, catalog, emptyList(), false))
        assertNull(ClientDestinationPaths.resolve(path, catalog.copy(spaces = catalog.spaces.map { it.copy(writable = false) }), listOf("$root/B"), false))
    }
    @Test fun openingRecentTargetUsesOnlyCatalogAndDirectoryListing() = runTest {
        val path = "$root/Destination"
        val calls = mutableListOf<String>()
        val api = ServerAccountApi { method, params, _ ->
            calls += method
            when (method) {
                "storage.spaces" -> fields("spaces" to JsonArray(listOf(fields(
                    "spaceId" to "sp_alice", "kind" to "personal", "name" to "Personal",
                    "writable" to true, "roots" to JsonArray(listOf(JsonPrimitive("")))
                ))))
                ServerContract.READDIR -> {
                    assertEquals(ServerContract.target(path), params["target"])
                    fields("files" to JsonArray(emptyList()), "pagination" to fields("hasMore" to false))
                }
                else -> error("Unexpected request: $method")
            }
        }
        val stack = assertNotNull(api.recentDestinationPath(path, listOf("$root/source.txt"), false)).stack
        assertEquals(listOf(root, path), stack.map { it.path })
        assertTrue(api.restoreDestinations(stack.last().path, 1).first.isEmpty())
        assertEquals(listOf("storage.spaces", ServerContract.READDIR), calls)
    }
}
