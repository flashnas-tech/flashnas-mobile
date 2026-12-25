package com.hea.cli.mobile.ui

import androidx.compose.runtime.*
import com.hea.cli.fs.FsNode
import com.hea.cli.fs.FsNodeKind
import com.hea.cli.mobile.client.*
import kotlinx.coroutines.*
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** ViewModel-retained native presentation. Common owns selection and batch outcome rules. */
internal class FileSelectionPresentation(
    private val model: AppModel, private val scope: CoroutineScope, initial: AppModel.State,
    private val previewNode: FsNode? = null,
    val gallery: Boolean = false,
) {
    val identity = UUID.randomUUID().toString()
    private val navigation = initial.fileNavigation?.identity
    val session = requireNotNull(initial.activeSession)
    val source = source(initial)
    val direct = initial.fileBoundary?.kind == ClientSpaceKind.DIRECT
    private val closed = AtomicBoolean(false)
    private val operation = AtomicReference<UUID?>(null)
    var receipt by mutableStateOf<ClientFileSelectionSnapshot?>(null); private set
    var confirmation by mutableStateOf<Confirmation?>(null); private set
    var destination by mutableStateOf<Destination?>(null); private set
    var result by mutableStateOf<Result?>(null); private set
    var resultVisible by mutableStateOf(false); private set
    var busy by mutableStateOf(false); private set
    private var job: Job? = null

    /** Capture completion without exposing cancellation or changing the operation's lifetime. */
    internal fun operationCompletion(): (suspend () -> Unit)? {
        val active = job ?: return null
        return { active.join() }
    }

    private fun source(state: AppModel.State) = ClientFileSelectionSource(session.account.scope,
        session.generation, state.localFileSource, identity, if (gallery) state.album?.id ?: "gallery" else state.directory,
        if (gallery) "media/${state.mediaFilter}" else if (state.documentsOnly) "documents" else "all", state.hidden)

    // Safe for IO: only immutable fields, atomics and the model's StateFlow are read.
    fun sourceCurrent(): Boolean {
        val now = model.state.value
        return !closed.get() && now.activeSession == session && !now.needsPassword &&
            (if(previewNode == null) now.preview == null else now.preview?.id == previewNode.id && now.preview?.path == previewNode.path) &&
            (gallery || now.fileNavigation?.identity == navigation) && source(now) == source
    }
    fun current(): Boolean = sourceCurrent() && (if(previewNode == null) model.fileSelectionPageCurrent(this) else model.previewFileSelection === this)
    private fun selectionCurrent(value: ClientFileSelectionSnapshot) = current() && receipt?.owner == value.owner
    fun selected(path: String): Boolean = receipt?.items?.any { it.path == path } == true
    fun begin(node: FsNode? = null) {
        if (!current() || busy || model.state.value.busy) return
        if (receipt == null) receipt = ClientFileSelections.capture(ClientFileSelectionOwner(source, UUID.randomUUID().toString()), emptyList())
        if (node != null) toggle(node)
    }
    private fun item(node: FsNode) = ClientFileSelectionItem(node.id, node.path.value, node.name, node.kind == FsNodeKind.DIRECTORY)
    fun toggle(node: FsNode) {
        val old = receipt ?: return
        if (!selectionCurrent(old) || busy || model.state.value.busy) return
        receipt = ClientFileSelections.toggle(old, item(node), UUID.randomUUID().toString())
        dismissPending()
    }
    var wallItems by mutableStateOf<List<FsNode>?>(null)
    fun loadedItems(state: AppModel.State) = if (gallery) wallItems ?: state.media else state.files
    fun setGridSelection(paths: Set<String>) {
        val old = receipt ?: return
        if (!selectionCurrent(old) || busy || model.state.value.busy) return
        val next = old.items.filter { it.path in paths }.toMutableList()
        val retained = next.mapTo(mutableSetOf()) { it.path }
        for (node in loadedItems(model.state.value)) {
            if (node.path.value in paths && retained.add(node.path.value)) next.add(item(node))
        }
        receipt = ClientFileSelections.capture(old.owner.copy(selection = UUID.randomUUID().toString()), next)
        dismissPending()
    }
    fun toggleLoaded() {
        val old = receipt ?: return
        if (!selectionCurrent(old) || busy || model.state.value.busy) return
        receipt = ClientFileSelections.toggleLoaded(old, loadedItems(model.state.value).distinctBy { it.path }.map(::item), UUID.randomUUID().toString())
        dismissPending()
    }
    private fun dismissPending() { confirmation = null; destination?.close(); destination = null }
    fun exitSelection() {
        receipt = null; dismissPending()
    }
    fun close() {
        closed.set(true); operation.set(null); job?.cancel(); job = null; busy = false
        exitSelection(); result = null; resultVisible = false
    }
    fun selectionStillCurrent(value: ClientFileSelectionSnapshot) = selectionCurrent(value)

    class Confirmation(val receipt: ClientFileSelectionSnapshot, val permanent: Boolean = false)
    class Result(val receipt: ClientFileSelectionSnapshot, val action: String, val target: List<ClientSpaceRoot>, val boundary: ClientAuthorizedPath?,
                 val value: FileBatchResult)
    fun requestDelete() {
        val value = receipt ?: return
        if (selectionCurrent(value) && value.count > 0 && !busy && !source.local && !model.state.value.busy) confirmation = Confirmation(value)
    }
    fun cancel(value: Confirmation) { if (confirmation === value) confirmation = null }
    fun reviewFolder(selection: AppModel.RemovalSelection, permanent: Boolean) {
        if (!current() || receipt != null || session != selection.session || busy || source.local || gallery) return
        val single = ClientFileSelections.capture(ClientFileSelectionOwner(source, UUID.randomUUID().toString()),
            listOf(item(selection.node)))
        model.syncRemovals.start(this, single, permanent, singleItem = selection) {
            if (permanent) ordinaryFolder = selection else model.remove(selection, false)
        }
    }
    var ordinaryFolder by mutableStateOf<AppModel.RemovalSelection?>(null)
        private set
    fun finishFolder(selection: AppModel.RemovalSelection, confirm: Boolean) {
        if (ordinaryFolder !== selection) return
        ordinaryFolder = null
        if (confirm && current() && receipt == null && !busy) model.remove(selection, true)
    }
    fun permanent(value: Confirmation) {
        if (confirmation !== value || !selectionCurrent(value.receipt) || value.permanent) return
        confirmation = null
        model.syncRemovals.start(this, value.receipt, permanent = true) {
            confirmation = Confirmation(value.receipt, true)
        }
    }
    fun delete(value: Confirmation) {
        if (confirmation !== value || !selectionCurrent(value.receipt)) return
        confirmation = null
        if (value.permanent) execute(value.receipt, "delete")
        else model.syncRemovals.start(this, value.receipt, permanent = false) {
            execute(value.receipt, "recycle")
        }
    }
    fun download() { receipt?.let { execute(it, "download") } }
    fun chooseTarget(moving: Boolean) {
        val value = receipt ?: return
        if (!selectionCurrent(value) || value.count == 0 || busy || source.local || model.state.value.busy) return
        destination?.close()
        val target = Destination(value, moving)
        destination = target; target.load(null)
    }
    fun showResult(value: Result) { if (current() && result === value) resultVisible = true }
    fun hideResult(value: Result) {
        if(result !== value) return
        resultVisible=false
        if(previewNode != null && value.action == "move" && value.value.items.any { it.status == "success" }) model.closePreview()
    }

    private fun execute(value: ClientFileSelectionSnapshot, action: String, target: String = "", keepBoth: Boolean = true,
                        targetStack: List<ClientSpaceRoot> = emptyList(), targetBoundary: ClientAuthorizedPath? = null) {
        if (!selectionCurrent(value) || value.count == 0 || busy || source.local || model.state.value.busy) return
        dismissPending()
        val token = UUID.randomUUID(); operation.set(token); busy = true
        job = scope.launch {
            fun owns() = sourceCurrent() && operation.get() == token
            try {
                val outcome = model.executeFileSelection(this@FileSelectionPresentation, value, action, target, keepBoth, ::owns)
                currentCoroutineContext().ensureActive()
                if (!owns() || !current()) return@launch
                result = Result(value, action, targetStack.toList(), targetBoundary, outcome); resultVisible = true
                receipt?.let { active ->
                    ClientFileSelections.remaining(value, active.owner, outcome)?.let { remaining ->
                        if (gallery && action in setOf("recycle", "delete")) {
                            val successes = outcome.items.filter { it.status == "success" }.map { it.path }.toSet()
                            model.galleryDeleted(value.items.filter { it.path in successes })
                        }
                        receipt = remaining.takeIf { it.count > 0 }
                    }
                }
            } catch (error: CancellationException) {
                if (currentCoroutineContext().isActive && owns() && current()) {
                    result = Result(value, action, targetStack.toList(), targetBoundary,
                        FileBatchResult(value.items.map { FileBatchItem(it.path, "uncertain", "operation_uncertain") }))
                    resultVisible = true; receipt = null
                }
                throw error
            }
            catch (_: Exception) {
                if (owns() && current()) {
                    // An unexpected boundary failure cannot prove a write or enqueue never happened.
                    result = Result(value, action, targetStack.toList(), targetBoundary,
                        FileBatchResult(value.items.map { FileBatchItem(it.path, "uncertain", "operation_uncertain") }))
                    resultVisible = true; receipt = null
                }
            } finally {
                if (operation.compareAndSet(token, null)) {
                    busy = false; job = null
                    if (current() && action != "download") {
                        model.fileSelectionChangedContent(this@FileSelectionPresentation, gallery && (action == "delete" || action == "recycle"))
                    }
                }
            }
        }
    }

    inner class Destination(val receipt: ClientFileSelectionSnapshot, val moving: Boolean) {
        private var retired = false
        private var request = 0L
        private var readJob: Job? = null
        /** Capture this read's completion only; callers cannot cancel or replace the read. */
        internal fun readCompletion(): (suspend () -> Unit)? {
            val active = readJob ?: return null
            return { active.join() }
        }
        var stack by mutableStateOf<List<ClientSpaceRoot>>(emptyList()); private set
        var catalog by mutableStateOf<ClientSpaceCatalog?>(null); private set
        var devices by mutableStateOf(false); private set
        var rows by mutableStateOf<List<ClientSpaceRoot>>(emptyList()); private set
        var loading by mutableStateOf(false); private set
        var failed by mutableStateOf(false); private set
        var page by mutableIntStateOf(0); private set
        var more by mutableStateOf(false); private set
        var keepBoth by mutableStateOf(true)
        private var failedPage = 1
        val path: String? get() = stack.lastOrNull()?.path
        val displayedRows: List<ClientSpaceRoot> get() = if(stack.isEmpty()) rows.filter { it.direct == devices } else rows
        fun showDevices() { if(current() && !loading && stack.isEmpty()) devices = true }
        fun boundary(root: ClientSpaceRoot) = catalog?.let { SpacePaths.navigationPath(root.path, root.path, it) }
        fun current() = !retired && destination === this && selectionCurrent(receipt) && !busy
        fun canSubmit() = current() && !loading && !failed && path?.let { target ->
            receipt.items.all { FileTransferRules.destinationAllowed(it.path, target, moving) }
        } == true
        fun close() { retired = true; request++; readJob?.cancel() }
        fun cancel() { if (destination === this) { close(); destination = null } }
        fun back() {
            if (!current()) return
            if (stack.isEmpty()) { if(devices) devices = false else cancel() }
            else { stack = stack.dropLast(1); load(path) }
        }
        fun enter(row: ClientSpaceRoot) {
            if (!current() || loading || !row.writable || stack.isEmpty() && boundary(row) == null) return
            stack = stack + row; load(row.path)
        }
        fun retry() { if (current() && !loading) load(path, failedPage) }
        fun next() { if (current() && !loading && !failed && more) load(path, page + 1) }
        fun load(directory: String?, requestedPage: Int = 1) {
            if (!current()) return
            val ticket = ++request
            readJob?.cancel(); loading = true; failed = false; failedPage = requestedPage
            if (requestedPage == 1) { rows = emptyList(); page = 0; more = false }
            readJob = scope.launch {
                fun owner() = current() && request == ticket
                try {
                    val response = model.fileSelectionDestinations(this@FileSelectionPresentation, directory, requestedPage, ::owner)
                    currentCoroutineContext().ensureActive()
                    if (!owner()) return@launch
                    val combined = (if (requestedPage == 1) response.rows else rows + response.rows).distinctBy { it.path }
                    if (requestedPage > 1 && response.more && combined.size == rows.size) throw ClientException("invalid_response")
                    response.catalog?.let { catalog = it }
                    rows = combined; page = requestedPage; more = response.more
                } catch (error: CancellationException) {
                    if (currentCoroutineContext().isActive && owner()) failed = true
                    throw error
                }
                catch (_: Exception) { if (owner()) failed = true }
                finally { if (owner()) loading = false }
            }
        }
        fun submit() {
            if (!canSubmit()) return
            execute(receipt, if (moving) "move" else "copy", requireNotNull(path), keepBoth,
                stack.toList(), stack.firstOrNull()?.let(::boundary))
        }
    }
}
