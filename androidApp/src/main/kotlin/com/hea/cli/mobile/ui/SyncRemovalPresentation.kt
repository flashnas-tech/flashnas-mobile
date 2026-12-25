package com.hea.cli.mobile.ui

import androidx.compose.runtime.*
import com.hea.cli.mobile.app.AndroidClientRuntime
import com.hea.cli.mobile.app.AndroidSyncRemoval
import com.hea.cli.mobile.client.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** The page owns consent. Once submitted, a read-only receipt belongs to this login. */
internal class SyncRemovalPresentation(
    private val model: AppModel,
    private val runtime: AndroidClientRuntime,
    private val scope: CoroutineScope,
) {
    var dialog by mutableStateOf<Request?>(null)
        private set
    private val history = mutableStateListOf<Request>()

    init {
        scope.launch {
            model.state.map { it.activeSession }.distinctUntilChanged().collect { session ->
                dialog?.takeIf { it.session != session }?.let { it.retire() }
                history.toList().filter { it.session != session }.forEach { it.retire() }
            }
        }
    }

    fun start(page: FileSelectionPresentation, value: ClientFileSelectionSnapshot, permanent: Boolean,
              singleItem: AppModel.RemovalSelection? = null, ordinary: () -> Unit) {
        if (!page.current() || page.busy || model.state.value.busy || page.source != value.owner.source ||
            value.count == 0 || page.source.local) return
        if (value.items.none { it.directory }) { ordinary(); return }
        if (dialog != null) return
        val request = Request(page, value, permanent, singleItem)
        if (!request.validSelection()) return
        dialog = request
        request.review(ordinary)
    }

    fun results(state: AppModel.State) = history.filter { it.atSource(state) }

    inner class Request(
        page: FileSelectionPresentation,
        val value: ClientFileSelectionSnapshot,
        val permanent: Boolean,
        private val singleItem: AppModel.RemovalSelection?,
    ) {
        val session = page.session
        val direct = page.direct
        private var source: FileSelectionPresentation? = page
        private var adapter: AndroidSyncRemoval? = null
        private var work: Job? = null
        var folders by mutableStateOf<List<SyncRemovalFolder>>(emptyList())
            private set
        var status by mutableStateOf<SyncRemovalStatus?>(null)
            private set
        var failure by mutableStateOf<String?>(null)
            private set
        var submitting by mutableStateOf(false)
            private set
        var reading by mutableStateOf(false)
            private set
        val canQuery get() = status?.canQuery == true

        fun atSource(state: AppModel.State) = state.activeSession == session && !state.needsPassword &&
            !state.localFileSource && state.directory == value.owner.source.directory
        fun validSelection(): Boolean {
            val owner = source ?: return false
            if (!owner.current() || owner.busy || !atSource(model.state.value)) return false
            return if (singleItem == null) owner.selectionStillCurrent(value)
            else owner.receipt == null && model.state.value.files.any {
                it.id == singleItem.node.id && it.path == singleItem.node.path && it.kind == singleItem.node.kind
            }
        }

        private fun current(): Boolean {
            val state = model.state.value
            return state.activeSession == session && !state.needsPassword &&
                (if (source != null) dialog === this && validSelection() else this in history)
        }

        fun visible(page: FileSelectionPresentation?) = page != null && !page.gallery && page.current() &&
            atSource(model.state.value) && current()

        fun review(ordinary: () -> Unit) {
            work = scope.launch {
                try {
                    val resources = runtime.currentAccount() ?: throw ClientException("unauthenticated")
                    if (!current() || resources.session != session) { retire(); return@launch }
                    val pinned = AndroidSyncRemoval(runtime, resources, value, permanent, ::current)
                    val affected = pinned.operation.review()
                    if (!current()) { retire(); return@launch }
                    if (affected.isEmpty()) {
                        dialog = null
                        ordinary()
                    } else {
                        adapter = pinned
                        folders = affected
                    }
                } catch (error: CancellationException) { retire(); throw error }
                catch (error: Exception) {
                    if (current()) failure = (error as? ClientException)?.code ?: "check_failed" else retire()
                }
            }
        }

        fun confirm() {
            val pinned = adapter ?: return
            if (dialog !== this || submitting || status != null || failure != null || !validSelection() ||
                model.state.value.busy) return
            submitting = true
            work = scope.launch {
                try {
                    val result = pinned.operation.submit()
                    if (!current()) { retire(); return@launch }
                    source?.takeIf { singleItem == null }?.exitSelection()
                    source = null
                    history.add(this@Request)
                    publish(result)
                } catch (error: CancellationException) { retire(); throw error }
                catch (error: Exception) {
                    if (current()) failure = (error as? ClientException)?.code ?: "operation_uncertain" else retire()
                } finally { submitting = false }
                // A manual refresh replaces this poller, never the submitted receipt.
                follow()
            }
        }

        private suspend fun publish(result: SyncRemovalStatus) {
            if (!current()) return
            if (!result.running) {
                try { adapter?.invalidateResult() }
                catch (error: CancellationException) { throw error }
                catch (_: Exception) { /* The NAS result is independent of local cache availability. */ }
                if (!current()) return
                model.filesChanged()
            }
            status = result
            submitting = false
        }

        private suspend fun follow() {
            // Stop polling when hidden or uncertain. Refresh is always a read of this same job.
            repeat(8) { attempt ->
                if (status?.running != true || dialog !== this) return
                delay(if (attempt < 2) 800L else 2_500L)
                if (dialog !== this || !current()) return
                read()
            }
        }

        private suspend fun read() {
            if (reading || !current() || !canQuery) return
            reading = true
            try { publish(requireNotNull(adapter).operation.query()) }
            finally { reading = false }
        }

        fun refresh() {
            if (!current() || dialog !== this || !canQuery || reading) return
            work?.cancel()
            work = scope.launch { read(); follow() }
        }

        fun open() {
            if (dialog != null || !current() || !atSource(model.state.value)) return
            dialog = this
            if (canQuery) refresh()
        }

        fun dismiss() {
            if (dialog !== this || submitting) return
            if (canQuery) dialog = null else retire()
        }

        fun retire() {
            if (dialog === this) dialog = null
            history.remove(this)
            work?.cancel()
            source = null
        }
    }
}
