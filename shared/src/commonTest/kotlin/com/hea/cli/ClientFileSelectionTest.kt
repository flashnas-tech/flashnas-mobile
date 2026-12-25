package com.hea.cli

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.mobile.client.*
import kotlin.test.*

class ClientFileSelectionTest {
    private val source = ClientFileSelectionSource(AccountScope(ServerIdentity("server-a"), "user-a"),
        "session-a", false, "files-entry-a", "/spaces/sp_a/files/Documents", "all", false)
    private val owner = ClientFileSelectionOwner(source, "selection-a")
    private fun item(name: String) = ClientFileSelectionItem("observed-$name", "${source.directory}/$name", name, false)

    @Test fun selectionReceiptSeparatesAccountSourceAndSelectionLifetime() {
        val variants = listOf(
            source.copy(scope = AccountScope(ServerIdentity("server-b"), "user-a")),
            source.copy(scope = AccountScope(ServerIdentity("server-a"), "user-b")),
            source.copy(generation = "session-b"), source.copy(local = true),
            source.copy(presentation = "files-entry-b"), source.copy(directory = "/spaces/sp_a/files/Other"),
            source.copy(category = "documents"), source.copy(includeHidden = true),
        )
        val receipt = ClientFileSelections.capture(owner, listOf(item("a")))
        val result = FileBatchResult(listOf(FileBatchItem(item("a").path, "failed")))
        for (changed in variants) {
            assertFalse(ClientFileSelections.sameSource(source, changed))
            assertNull(ClientFileSelections.remaining(receipt, owner.copy(source = changed), result))
        }
        val restarted = owner.copy(selection = "selection-b")
        assertTrue(ClientFileSelections.sameSource(owner.source, restarted.source))
        assertFalse(ClientFileSelections.sameSelection(owner, restarted))
        assertNull(ClientFileSelections.remaining(receipt, restarted, result))
        assertNull(ClientFileSelections.remaining(receipt, restarted,
            FileBatchResult(listOf(FileBatchItem("/outside-receipt", "unknown-status")))))
        assertEquals(listOf(item("a")), ClientFileSelections.remaining(receipt, owner, result)?.items)
    }

    @Test fun selectionReceiptFreezesItemsIndependentlyOfInputAndLoadedWindow() {
        val first = item("same.txt")
        val second = first.copy(observedId = "other-space-id", path = "/spaces/sp_public/files/same.txt")
        val input = mutableListOf(first, second)
        val receipt = ClientFileSelections.capture(owner, input)
        input.clear()
        assertEquals(2, receipt.count)
        val exported = receipt.items
        (exported as MutableList<ClientFileSelectionItem>).clear()
        assertEquals(listOf(first, second), receipt.items)
        assertEquals(0, ClientFileSelections.capture(owner, emptyList()).count)
        assertEquals("invalid_params", assertFailsWith<ClientException> {
            ClientFileSelections.capture(owner, listOf(first, first.copy(observedId = "replacement")))
        }.code)
    }

    @Test fun batchRemainderUsesSubmittedEvidenceAndRejectsMalformedOutcomes() {
        val items = listOf("a", "b", "c", "d", "e").map(::item)
        val receipt = ClientFileSelections.capture(owner, items)
        val rows = items.zip(listOf("success", "failed", "pending", "uncertain", "skipped")) { node, status ->
            FileBatchItem(node.path, status)
        }
        val remaining = assertNotNull(ClientFileSelections.remaining(receipt, owner, FileBatchResult(rows.reversed())))
        assertEquals(listOf(items[1], items[2]), remaining.items)
        for (status in listOf("success", "skipped", "uncertain")) {
            assertEquals(0, ClientFileSelections.remaining(receipt, owner,
                FileBatchResult(items.map { FileBatchItem(it.path, status) }))?.count)
        }
        val malformed = listOf(rows.dropLast(1), rows + rows.first(),
            rows.dropLast(1) + FileBatchItem("/outside-receipt", "failed"),
            rows.dropLast(1) + FileBatchItem(items.last().path, "unknown-status"))
        for (result in malformed) {
            assertEquals("invalid_response", assertFailsWith<ClientException> {
                ClientFileSelections.remaining(receipt, owner, FileBatchResult(result))
            }.code)
        }
        assertEquals(items, receipt.items)
    }

    @Test fun loadedSelectionUnionsOutsideWindowWithoutReplacingEvidence() {
        val outside = item("outside")
        val overlap = item("overlap")
        val added = item("added")
        val original = ClientFileSelections.capture(owner, listOf(outside, overlap))
        val changedEvidence = overlap.copy(observedId = "replacement", name = "new name", directory = true)
        val next = ClientFileSelections.toggleLoaded(original, listOf(changedEvidence, added), "selection-b")
        assertEquals(listOf(outside, overlap, added), next.items)
        assertEquals(source, next.owner.source)
        assertFalse(ClientFileSelections.sameSelection(original.owner, next.owner))
        assertEquals(listOf(outside, overlap), original.items)
        val cleared = ClientFileSelections.toggleLoaded(next, listOf(added, changedEvidence), "selection-c")
        assertEquals(0, cleared.count) // Also removes the item outside this loaded window.
        assertEquals(source, cleared.owner.source)
        val removed = ClientFileSelections.toggle(next, changedEvidence, "selection-d")
        assertEquals(listOf(outside, added), removed.items)
        val appended = ClientFileSelections.toggle(removed, overlap, "selection-e")
        assertEquals(listOf(outside, added, overlap), appended.items)
    }

    @Test fun loadedSelectionRejectsInvalidWindowsAndEmptyWindowPreservesOwner() {
        val first = item("first")
        val receipt = ClientFileSelections.capture(owner, listOf(first))
        assertSame(receipt, ClientFileSelections.toggleLoaded(receipt, emptyList(), "unused-next-id"))
        for (window in listOf(listOf(first, first.copy(observedId = "replacement")),
            listOf(first.copy(observedId = "")), listOf(first.copy(path = "")))) {
            assertEquals("invalid_params", assertFailsWith<ClientException> {
                ClientFileSelections.toggleLoaded(receipt, window, "selection-b")
            }.code)
        }
        for (invalidId in listOf("", " ", owner.selection)) {
            assertEquals("invalid_params", assertFailsWith<ClientException> {
                ClientFileSelections.toggleLoaded(receipt, listOf(first), invalidId)
            }.code)
            assertEquals("invalid_params", assertFailsWith<ClientException> {
                ClientFileSelections.toggle(receipt, first, invalidId)
            }.code)
        }
        assertEquals(listOf(first), receipt.items)
        assertEquals(owner, receipt.owner)
    }

}
