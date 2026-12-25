package com.hea.cli.mobile.client

import com.hea.cli.common.scope.AccountScope
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

data class SavedComputerDirectoryState(
    val computers: List<KnownComputer> = emptyList(),
    val presentations: Map<AccountScope, ClientAccountPresentation> = emptyMap(),
    val loaded: Boolean = false,
    val loading: Boolean = false,
    val failed: Boolean = false,
)

/** App-lifetime local directory, independent of authorization and account-content jobs.
 * Call refresh on the owning UI scope. No credential reads, selection changes or network calls. */
class SavedComputerDirectory(
    private val scope: CoroutineScope,
    private val computers: suspend () -> List<KnownComputer>,
    private val presentations: suspend () -> Map<AccountScope, ClientAccountPresentation>,
    private val diagnostic: (String, Map<String, String>) -> Unit = { _, _ -> },
) {
    private val mutable = MutableStateFlow(SavedComputerDirectoryState())
    val state: StateFlow<SavedComputerDirectoryState> = mutable.asStateFlow()
    private var job: Job? = null
    private var refreshAgain = false

    /** Discard in-flight results before publishing a committed removal, even if reread fails. */
    fun afterRemoval(result: LocalRemovalResult) {
        job?.cancel()
        job = null
        refreshAgain = false
        mutable.update { old -> old.copy(
            computers = old.computers.filterNot { it.server.identity == result.forgotten }.map { row ->
                row.copy(accounts = row.accounts.filterNot { it.scope in result.removed })
            },
            presentations = old.presentations.filterKeys { it !in result.removed && it.server != result.forgotten },
            loading = false,
        ) }
        refresh()
    }

    fun refresh() {
        // A login/removal during a read needs one subsequent snapshot, not a cancelled/empty list.
        if (job?.isActive == true) { refreshAgain = true; return }
        job = scope.launch {
            do {
                refreshAgain = false
                mutable.update { it.copy(loading = true, failed = false) }
                diagnostic("directory.started", emptyMap())
                try {
                    val rows = computers()
                    ensureActive()
                    val scopes = rows.flatMap { it.accounts }.map { it.scope }.toSet()
                    // Optional display metadata must not hide the authoritative directory.
                    val labels = try { presentations() }
                    catch (e: CancellationException) { throw e }
                    catch (e: Exception) {
                        diagnostic("directory.presentation_failed", mapOf("type" to (e::class.simpleName ?: "Exception")))
                        mutable.value.presentations
                    }.filterKeys { it in scopes }
                    ensureActive()
                    mutable.update { it.copy(computers = rows, presentations = labels, loaded = true) }
                    diagnostic("directory.loaded", mapOf("servers" to rows.size.toString(), "accounts" to scopes.size.toString()))
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    ensureActive()
                    mutable.update { it.copy(failed = true) }
                    diagnostic("directory.failed", mapOf("type" to (e::class.simpleName ?: "Exception")))
                } finally {
                    if (isActive) mutable.update { it.copy(loading = false) }
                }
            } while (refreshAgain)
        }
    }
}
