package com.hea.cli.mobile.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import com.hea.cli.mobile.ui.localization.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.dp
import com.hea.cli.fs.*
import com.hea.cli.mobile.client.*
import com.hea.cli.mobile.testhost.R
import kotlinx.coroutines.*

/** Native presentation only: protocol and atomic window rebuilding are shared. Retained by AppModel. */
internal class FileFavoritesPresentation(private val model: AppModel, private val scope: CoroutineScope,
    initial: AppModel.State) {
    val identity = java.util.UUID.randomUUID()
    val session = requireNotNull(initial.activeSession)
    val local = initial.localFileSource
    private var origin = initial.copy(previewImage = null, player = null)
    private var sourceCovered = false
    private var originNavigation = initial.fileNavigation?.identity
    var nodes by mutableStateOf<List<FsNode>>(emptyList()); private set
    var page by mutableIntStateOf(0); private set
    var more by mutableStateOf(false); private set
    var loading by mutableStateOf(false); private set
    var failed by mutableStateOf(false); private set
    var loaded by mutableStateOf(false); private set
    var grid by mutableStateOf(false)
    var directoryGrid by mutableStateOf(false)
    var opening by mutableStateOf(false); private set
    var directoryEntry by mutableStateOf<String?>(null); private set
    var locationLoading by mutableStateOf(false); private set
    var locationFailed by mutableStateOf(false); private set
    private var catalog: AppModel.LocationCatalogReceipt? by mutableStateOf(null)
    private var locationLoaded = false
    private var closed = false
    private var request = 0L
    private var locationRequest = 0L
    private var job: Job? = null
    private var locationJob: Job? = null
    private var failedPage = 1
    private var failedRefresh = false
    val appending get() = loading && failedPage > 1
    fun current(): Boolean {
        val state = model.state.value
        return !closed && state.activeSession == session && state.localFileSource == local && !state.needsPassword
    }
    fun close() { closed = true; request++; locationRequest++; job?.cancel(); locationJob?.cancel() }
    fun load(next: Boolean = false, refresh: Boolean = false) {
        if(!current() || loading || opening || next && (!more || page == 0)) return
        fetch(if(next) page + 1 else 1, refresh)
    }
    fun retry() { if(current() && !loading) fetch(failedPage, failedRefresh) }
    private fun fetch(target: Int, refresh: Boolean) {
        val ticket = ++request
        job?.cancel(); loading = true; failed = false
        failedPage = target; failedRefresh = refresh
        job = scope.launch {
            fun owner() = current() && request == ticket
            try {
                val api = model.fileFavoritesApi(session, local, ::owner)
                val result = if(refresh) api.refreshFileFavorites(page.coerceAtLeast(1)) else {
                    val value = api.fileFavorites(target)
                    ClientFileWindow(value.items, target, value.hasMore)
                }
                currentCoroutineContext().ensureActive()
                if(!owner()) return@launch
                val combined = (if(target == 1) result.items else nodes + result.items).distinctBy { it.path.value }
                if(target > 1 && result.hasMore && combined.size == nodes.size) throw ClientException("invalid_response")
                nodes = combined; page = result.page; more = result.hasMore; loaded = true
                ensureLocations()
            } catch(e: CancellationException) { throw e }
            catch(_: Exception) { if(owner()) failed = true }
            finally { if(owner()) loading = false }
        }
    }
    private fun ensureLocations() {
        if(!current() || nodes.isEmpty() || locationLoaded || locationLoading || locationFailed) return
        val ticket = ++locationRequest
        locationLoading = true
        locationJob = scope.launch {
            fun owner() = current() && ticket == locationRequest
            try {
                val value = model.readLocationCatalog(session, ::owner)
                currentCoroutineContext().ensureActive()
                if(owner()) { catalog = value; locationLoaded = true }
            } catch(e: CancellationException) { throw e }
            catch(_: Exception) { if(owner()) locationFailed = true }
            finally { if(owner()) locationLoading = false }
        }
    }
    fun retryLocations() { if(current() && !locationLoading) { locationFailed = false; ensureLocations() } }
    fun location(node: FsNode) = catalog?.takeIf { current() && locationLoaded }?.catalog?.let {
        SpacePaths.containingLocation(node.path.value, it)
    }
    fun canOpen(node: FsNode) = current() && !opening && !model.state.value.busy &&
        (node.kind != FsNodeKind.DIRECTORY || catalog?.catalog?.let { SpacePaths.authorizedPath(node.path.value, it) } != null)
    // The saved origin can be restored more than once during this journey. Keep it
    // invalid until the journey ends; refreshing a visited directory does not refresh it.
    private var originFilesInvalidated = false
    fun invalidateOriginFiles() { if(current()) originFilesInvalidated = true }
    fun trashEntryOrigin(): AppModel.State? = origin.takeIf { current() && directoryEntry == null }
    fun trashOrigin(): AppModel.State? {
        if(!current() || opening || loading || directoryEntry != null) return null
        captureOrigin()
        return origin
    }
    private fun captureOrigin() {
        val state = model.state.value
        if(!sourceCovered && state.fileNavigation?.identity == originNavigation && state.directory == origin.directory)
            origin = state.copy(previewImage = null, player = null)
        sourceCovered = true
    }
    suspend fun openContainingFolder(receipt: AppModel.FileLocationReceipt, isPresented: () -> Boolean): Boolean {
        if(!current() || opening || !isPresented()) return false
        captureOrigin()
        return model.openContainingFolder(receipt) { current() && isPresented() }.also { accepted ->
            if(accepted) enterContainingDirectory(requireNotNull(receipt.location).directoryPath)
        }
    }
    fun open(node: FsNode, entered: () -> Unit) {
        if(!canOpen(node)) return
        if(node.kind != FsNodeKind.DIRECTORY) { captureOrigin(); model.openFavoriteFile(node, nodes); return }
        val receipt = catalog ?: return
        opening = true
        scope.launch {
            try {
                // Capture the latest source window after any initialization that finished while the collection was open.
                captureOrigin()
                if(model.openReferencedDirectory(node, receipt) { current() && opening }) {
                    directoryEntry = node.path.value; entered()
                }
            } finally { if(current()) opening = false }
        }
    }
    fun enterContainingDirectory(path: String) {
        if(current() && directoryEntry == null) directoryEntry = path
    }
    fun acceptExplicitDirectory(path: String) {
        val entry = directoryEntry ?: return
        if(current() && !SpacePaths.withinDirectory(path, entry)) directoryEntry = path
    }
    fun atDirectoryEntry(): Boolean {
        val entry = directoryEntry ?: return false
        val path = model.state.value.directory
        return path == entry || !SpacePaths.withinDirectory(path, entry)
    }
    suspend fun returnToCollection(isPresented: () -> Boolean): Boolean {
        if(!current() || !isPresented()) return false
        if(!sourceCovered) return true
        val restored = model.restoreFavoriteOrigin(origin) { current() && isPresented() }
        if(restored) {
            directoryEntry = null; sourceCovered = false; originNavigation = model.state.value.fileNavigation?.identity
            if(originFilesInvalidated) model.invalidateFilesContent()
        }
        return restored
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable internal fun FileFavoritesPage(value: FileFavoritesPresentation, state: AppModel.State, model: AppModel,
    opened: () -> Unit, trash: () -> Unit) {
    val listScroll = rememberLazyListState()
    val gridScroll = rememberLazyGridState()
    LaunchedEffect(value.identity) { if(!value.loaded && !value.failed) value.load() }
    Column(Modifier.fillMaxSize()) {
        FlowRow(Modifier.fillMaxWidth(), itemVerticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = {}, enabled = false) { Text(stringResource(R.string.mobile_favorites)) }
            Spacer(Modifier.weight(1f))
            value.trashEntryOrigin()?.let { origin -> TrashEntryButton(state, model, origin,
                enabled = value.current() && !state.busy && !value.loading && !value.opening && state.preview == null, open = trash) }
            IconButton(onClick = { value.grid = !value.grid }, modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)) {
                Icon(ImageVector.vectorResource(if(value.grid) R.drawable.material_symbol_list else R.drawable.material_symbol_grid), stringResource(R.string.mobile_layout))
            }
        }
        if(value.locationFailed) Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.mobile_search_location_failed), Modifier.weight(1f))
            TextButton(onClick = value::retryLocations) { Text(stringResource(R.string.mobile_retry)) }
        }
        PagePullToRefreshBox(isRefreshing = value.loading && value.loaded && !value.appending,
            reading = value.loading && !value.appending, onRefresh = { value.load(refresh = true) }, modifier = Modifier.weight(1f)) {
            if(value.grid) {
                val scroll = gridScroll
                AutoListPaging(value.identity, value.page.takeIf { value.more }, value.loading || value.opening || state.busy, value.failed,
                    { scroll.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let { it >= scroll.layoutInfo.totalItemsCount - 4 } == true }, { value.load(next = true) })
                LazyVerticalGrid(columns = GridCells.Adaptive(160.dp), state = scroll, modifier = Modifier.fillMaxSize()) {
                    items(value.nodes, key = { it.path.value }) { node -> FavoriteTile(node, value) { value.open(node, opened) } }
                    item(span = { GridItemSpan(maxLineSpan) }) { FavoriteFooter(value) }
                }
            } else {
                val scroll = listScroll
                AutoListPaging(value.identity, value.page.takeIf { value.more }, value.loading || value.opening || state.busy, value.failed,
                    { scroll.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let { it >= scroll.layoutInfo.totalItemsCount - 4 } == true }, { value.load(next = true) })
                LazyColumn(state = scroll, modifier = Modifier.fillMaxSize()) {
                    items(value.nodes, key = { it.path.value }) { node -> FavoriteRow(node, value) { value.open(node, opened) } }
                    item { FavoriteFooter(value) }
                }
            }
        }
    }
}
@Composable private fun FavoriteRow(node: FsNode, value: FileFavoritesPresentation, open: () -> Unit) {
    ListItem(headlineContent = { Text(node.name) }, supportingContent = {
        if(value.locationLoading) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
        else Text(fileLocationLabel(value.location(node)))
    }, leadingContent = {
        Icon(ImageVector.vectorResource(if(node.kind == FsNodeKind.DIRECTORY) R.drawable.material_symbol_folder else R.drawable.material_symbol_doc), null)
    }, modifier = Modifier.clickable(enabled = value.canOpen(node), onClick = open))
}
@Composable private fun FavoriteFooter(value: FileFavoritesPresentation) {
    if (value.loading && !value.appending && LocalPagePull.current != null) return
    when {
        value.loading -> Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(20.dp)) }
        value.failed -> Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(stringResource(if(value.local) R.string.mobile_no_offline_content else R.string.mobile_page_failed))
            TextButton(onClick = value::retry) { Text(stringResource(R.string.mobile_retry)) }
        }
        value.loaded && value.nodes.isEmpty() -> Text(stringResource(R.string.mobile_favorites_empty), Modifier.padding(24.dp))
    }
}

@Composable private fun FavoriteTile(node: FsNode, value: FileFavoritesPresentation, open: () -> Unit) {
    Column(Modifier.padding(8.dp).clickable(enabled = value.canOpen(node), onClick = open)) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f), contentAlignment = Alignment.Center) {
            Icon(ImageVector.vectorResource(if(node.kind == FsNodeKind.DIRECTORY) R.drawable.material_symbol_folder else R.drawable.material_symbol_doc), null, Modifier.size(56.dp))
        }
        Text(node.name, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        if(value.locationLoading) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
        else Text(fileLocationLabel(value.location(node)), style = MaterialTheme.typography.bodySmall, maxLines = 2,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
    }
}
