package com.hea.cli.mobile.client

import com.hea.cli.common.scope.AccountScope

/** Selection survives ordering and paging, but never a different source or filtering scope. */
data class ClientFileSelectionSource(
    val scope: AccountScope,
    val generation: String,
    val local: Boolean,
    val presentation: String,
    val directory: String,
    val category: String,
    val includeHidden: Boolean,
)

data class ClientFileSelectionOwner(val source: ClientFileSelectionSource, val selection: String)

/** Evidence received when selected, not a promise of durable object identity or write permission. */
data class ClientFileSelectionItem(val observedId: String, val path: String, val name: String, val directory: Boolean)

class ClientFileSelectionSnapshot internal constructor(
    val owner: ClientFileSelectionOwner,
    items: List<ClientFileSelectionItem>,
) {
    private val captured = items.toList()
    // Neither a caller's input nor a platform-exported mutable collection can modify the receipt.
    val items: List<ClientFileSelectionItem> get() = captured.toList()
    val count: Int get() = captured.size
}

/** Pure receipt rules. Native code supplies presentation IDs; execution still uses FileBatchOperations. */
object ClientFileSelections {
    fun sameSource(first: ClientFileSelectionSource, second: ClientFileSelectionSource): Boolean = first == second
    fun sameSelection(first: ClientFileSelectionOwner, second: ClientFileSelectionOwner): Boolean = first == second

    @Throws(ClientException::class)
    fun capture(owner: ClientFileSelectionOwner, items: List<ClientFileSelectionItem>): ClientFileSelectionSnapshot {
        if (owner.source.generation.isBlank() || owner.source.presentation.isBlank() ||
            owner.source.directory.isBlank() || owner.source.category.isBlank() || owner.selection.isBlank())
            fail("invalid_params")
        val paths = mutableSetOf<String>()
        items.forEach {
            if (it.observedId.isBlank() || it.path.isBlank() || !paths.add(it.path)) fail("invalid_params")
        }
        return ClientFileSelectionSnapshot(owner, items)
    }

    /** Native adapters supply fresh IDs; a selection can never be moved to another source. */
    private fun changed(receipt: ClientFileSelectionSnapshot, selection: String,
                        items: List<ClientFileSelectionItem>): ClientFileSelectionSnapshot {
        if (selection == receipt.owner.selection) fail("invalid_params")
        return capture(receipt.owner.copy(selection = selection), items)
    }

    @Throws(ClientException::class)
    fun toggle(receipt: ClientFileSelectionSnapshot, item: ClientFileSelectionItem,
               selection: String): ClientFileSelectionSnapshot {
        capture(receipt.owner, listOf(item)) // Validate even when the action removes an existing path.
        val selected = receipt.items
        return changed(receipt, selection, if (selected.any { it.path == item.path })
            selected.filterNot { it.path == item.path } else selected + item)
    }

    /** Empty windows are a no-op. Existing selected evidence wins over a reloaded row at that path. */
    @Throws(ClientException::class)
    fun toggleLoaded(receipt: ClientFileSelectionSnapshot, loaded: List<ClientFileSelectionItem>,
                     selection: String): ClientFileSelectionSnapshot {
        val window = capture(receipt.owner, loaded).items
        if (window.isEmpty()) return receipt
        val selected = receipt.items
        val paths = selected.map { it.path }.toSet()
        return changed(receipt, selection, if (window.all { it.path in paths }) emptyList()
            else selected + window.filterNot { it.path in paths })
    }

    /** An expired selection yields no update, rather than an empty update that could clear a new one.
     * Result paths must refer to this receipt exactly once. Use its original evidence and order;
     * a newly loaded page is not evidence that an absent selected object has ceased to exist.
     */
    @Throws(ClientException::class)
    fun remaining(
        receipt: ClientFileSelectionSnapshot,
        currentOwner: ClientFileSelectionOwner,
        result: FileBatchResult,
    ): ClientFileSelectionSnapshot? {
        if (!sameSelection(receipt.owner, currentOwner)) return null
        val submitted = receipt.items
        val paths = submitted.map { it.path }.toSet()
        val outcomes = result.items.associateBy { it.path }
        if (outcomes.size != result.items.size || outcomes.keys != paths ||
            outcomes.values.any { it.status !in setOf("success", "failed", "pending", "uncertain", "skipped") })
            fail("invalid_response")
        return ClientFileSelectionSnapshot(receipt.owner, submitted.filter {
            outcomes.getValue(it.path).status in setOf("failed", "pending")
        })
    }
}
