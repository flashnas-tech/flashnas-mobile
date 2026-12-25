package com.hea.cli.mobile.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.vector.ImageVector
import com.hea.cli.mobile.ui.localization.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hea.cli.mobile.client.*
import com.hea.cli.mobile.testhost.R
import com.hea.cli.fs.FsNodeKind
import kotlinx.coroutines.*

/** Presentation state survives opening a result; account changes discard the whole instance. */
internal class SearchPresentation(private val model: AppModel, private val coroutineScope: CoroutineScope,
    private val session: com.hea.cli.common.session.AccountSession?, private val local: Boolean) {
    var draft by mutableStateOf("")
    var term by mutableStateOf("")
    var selected by mutableStateOf<ClientSearchScope?>(null)
    var groups by mutableStateOf(emptyList<ClientSearchGroup>())
    var history by mutableStateOf(emptyList<String>())
    var busy by mutableStateOf(false)
    var error by mutableStateOf(false)
    var appending by mutableStateOf(false)
    var locationLoading by mutableStateOf(false); private set
    var locationFailed by mutableStateOf(false); private set
    var opening by mutableStateOf(false); private set
    private var catalog by mutableStateOf<AppModel.LocationCatalogReceipt?>(null)
    private var locationLoaded = false
    private var locationJob: Job? = null
    private var locationGeneration = 0L
    private var navigationGeneration = 0L
    private var presentation = 0L
    private var covered = false
    private var closed = true
    private var client: ClientSearch? = null
    private var job: Job? = null
    private var generation = 0L
    fun token(): Long = presentation
    fun isCurrent(token: Long = presentation): Boolean {
        val current = model.state.value
        return !closed && token == presentation && session != null && current.activeSession == session &&
            !current.needsPassword && local == (current.cachedSession || current.offlineBrowsing ||
                session.mode == com.hea.cli.common.session.SessionMode.OFFLINE)
    }
    private fun visible() = isCurrent() && !covered
    private suspend fun checkQuery(expected: Long) {
        currentCoroutineContext().ensureActive()
        if(expected != generation || !isCurrent()) throw CancellationException("search_changed")
    }
    private suspend fun service(): ClientSearch {
        currentCoroutineContext().ensureActive()
        if(!visible()) throw CancellationException("search_changed")
        val value = client ?: model.contentSearch(requireNotNull(session))
        currentCoroutineContext().ensureActive()
        if(!visible()) throw CancellationException("search_changed")
        client = value
        return value
    }
    fun loadHistory() = launch { expected ->
        val values = service().history(); checkQuery(expected); history = values
    }
    fun removeHistory(value: String) = launch { expected ->
        service().removeHistory(value); checkQuery(expected)
        val values = service().history(); checkQuery(expected); history = values
    }
    fun clearHistory() = launch { expected -> service().clearHistory(); checkQuery(expected); history = emptyList() }
    fun search(scope: ClientSearchScope? = selected, more: Boolean = false, refresh: Boolean = false) {
        if(!visible()) return
        val query = if(more) term else draft.trim()
        if(query.isBlank()) { reset(); return }
        val changed = selected != scope || term != query
        if(!more) { presentation++; resetLocations() }
        selected = scope; term = query
        val page = if(more) (groups.singleOrNull()?.page ?: 0) + 1 else 1
        appending = more
        if(!more && changed) groups = emptyList()
        launch { expected ->
            val found = service().query(query, scope, page, refresh)
            checkQuery(expected)
            groups = if(more) found.map { next ->
                val old = groups.firstOrNull { it.scope == next.scope }
                if(next.failed) { error = true; old ?: next }
                else {
                    val items = (old?.items.orEmpty() + next.items).distinctBy { it.file?.id ?: it.album?.id }
                    next.copy(items = items, hasMore = next.hasMore && items.size > old?.items.orEmpty().size)
                }
            } else found.map { next ->
                if(next.failed) { error = true; groups.firstOrNull { it.scope == next.scope } ?: next }
                else next.copy(hasMore = next.hasMore && next.items.isNotEmpty())
            }
            ensureLocations()
            try { val values = service().history(); checkQuery(expected); history = values }
            catch(e: CancellationException) { throw e }
            catch(_: Exception) { /* Ancillary history never invalidates a successful page. */ }
        }
    }
    private fun needsLocations() = groups.any { it.scope in listOf(ClientSearchScope.FILES, ClientSearchScope.DOCUMENTS) && it.items.any { hit -> hit.file != null } }
    private fun resetLocations() {
        locationGeneration++; locationJob?.cancel(); locationJob = null
        catalog = null; locationLoaded = false; locationLoading = false; locationFailed = false
        navigationGeneration++; opening = false
    }
    private fun ensureLocations() {
        if(!visible() || !needsLocations() || locationLoaded || locationLoading || locationFailed) return
        val expected = ++locationGeneration
        locationLoading = true
        locationJob = coroutineScope.launch {
            try {
                val loaded = model.readLocationCatalog(requireNotNull(session)) { visible() && expected == locationGeneration }
                currentCoroutineContext().ensureActive()
                if(visible() && expected == locationGeneration) { catalog = loaded; locationLoaded = true }
            } catch(e: CancellationException) { throw e }
            catch(_: Exception) { if(visible() && expected == locationGeneration) locationFailed = true }
            finally { if(expected == locationGeneration) { locationLoading = false; locationJob = null } }
        }
    }
    fun retryLocations() { if(visible() && locationFailed) { resetLocations(); ensureLocations() } }
    fun location(node: com.hea.cli.fs.FsNode): ClientFileLocation? =
        if(!isCurrent() || !locationLoaded || locationFailed) null else catalog?.catalog?.let { SpacePaths.containingLocation(node.path.value, it) }
    fun canOpenDirectory(node: com.hea.cli.fs.FsNode): Boolean = visible() &&
        catalog?.catalog?.let { SpacePaths.authorizedPath(node.path.value, it) } != null
    fun openDirectory(node: com.hea.cli.fs.FsNode, accepted: () -> Unit) {
        val receipt = catalog ?: return
        if(!canOpenDirectory(node) || busy || node.kind != FsNodeKind.DIRECTORY) return
        val expected = ++navigationGeneration; val owner = presentation
        opening = true
        coroutineScope.launch {
            try {
                if(model.openSearchDirectory(node, receipt) {
                    visible() && presentation == owner && navigationGeneration == expected && catalog === receipt &&
                        groups.any { group -> group.items.any { it.file?.let { file -> file.id == node.id && file.path == node.path } == true } }
                }) { cover(); accepted() }
            } catch(e: CancellationException) { throw e }
            finally { if(navigationGeneration == expected) opening = false }
        }
    }
    fun cover() {
        covered = true; cancelQuery(); navigationGeneration++; opening = false
        if(locationLoading) resetLocations()
    }
    fun resume() { if(isCurrent()) { covered = false; ensureLocations() } }
    fun reset() {
        cancelQuery(); resetLocations(); presentation++; closed = false; covered = false
        term = ""; groups = emptyList(); error = false; loadHistory()
    }
    fun cancel() { closed = true; covered = true; presentation++; cancelQuery(); resetLocations() }
    private fun cancelQuery() { generation++; job?.cancel(); job = null; busy = false }
    private fun launch(block: suspend (Long) -> Unit) {
        cancelQuery(); val expected = generation
        if(!isCurrent()) return
        job = coroutineScope.launch {
            busy = true; error = false
            try { checkQuery(expected); block(expected) }
            catch(e: CancellationException) { throw e }
            catch(_: Exception) { if(expected == generation && isCurrent()) error = true }
            finally { if(expected == generation) busy = false }
        }
    }
}

internal fun searchScopeLabel(scope: ClientSearchScope?) = when(scope) {
    null -> R.string.mobile_all
    ClientSearchScope.FILES -> R.string.mobile_files
    ClientSearchScope.DOCUMENTS -> R.string.mobile_documents
    ClientSearchScope.ALBUMS -> R.string.mobile_search_albums
    else -> R.string.mobile_photos
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun SearchPage(state: SearchPresentation, model: AppModel, close: () -> Unit,
    open: (ClientSearchHit, List<com.hea.cli.fs.FsNode>) -> Unit) {
    DisposableEffect(state) { state.resume(); onDispose { state.cover() } }
    var clearConfirmation by remember { mutableStateOf(false) }
    val list = rememberLazyListState()
    var lastQuery by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(state.term, state.selected) {
        val key = state.term + ":" + state.selected
        if(lastQuery != key) { lastQuery = key; list.scrollToItem(0) }
    }
    Column(Modifier.fillMaxSize().imePadding().padding(horizontal = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BasicTextField(state.draft, { if(it.length <= 200) state.draft = it },
                modifier = Modifier.weight(1f), singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { state.search() }),
                decorationBox = { input ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(12.dp)), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { state.search() }) { Icon(ImageVector.vectorResource(R.drawable.material_symbol_search), stringResource(R.string.mobile_search), Modifier.size(22.dp)) }
                        Box(Modifier.weight(1f).padding(vertical = 8.dp)) {
                            if(state.draft.isEmpty()) Text(stringResource(R.string.mobile_search), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            input()
                        }
                        if(state.draft.isNotEmpty()) IconButton(onClick = { state.draft = ""; state.reset() }) { Icon(ImageVector.vectorResource(R.drawable.material_symbol_close), stringResource(R.string.mobile_search_clear), Modifier.size(22.dp)) }
                        else Spacer(Modifier.width(12.dp))
                    }
                })
            TextButton(onClick = close) { Text(stringResource(R.string.mobile_cancel)) }
        }
        val scopes = listOf(null) + ClientSearchScope.content
        ScrollableTabRow(selectedTabIndex = scopes.indexOf(state.selected), edgePadding = 0.dp, divider = {}) {
            scopes.forEach { domain -> Tab(selected = state.selected == domain, onClick = {
                if(state.term.isNotEmpty()) { state.draft = state.term; state.search(domain) } else state.selected = domain
            }, text = { Text(stringResource(searchScopeLabel(domain)), maxLines = 1) }) }
        }
        if(state.error) Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.mobile_failed), Modifier.weight(1f))
            TextButton(onClick = { if(state.term.isEmpty()) state.loadHistory() else state.search(more = state.appending) }) { Text(stringResource(R.string.mobile_retry)) }
        }
        if(state.locationFailed) Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.mobile_search_location_failed), Modifier.weight(1f))
            TextButton(onClick = state::retryLocations) { Text(stringResource(R.string.mobile_retry)) }
        }
        val group = state.groups.singleOrNull()
        AutoListPaging(state.term to state.selected, group?.page?.takeIf { state.selected != null && group.hasMore && !group.failed },
            state.busy, state.error, { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let { it >= list.layoutInfo.totalItemsCount - 4 } == true },
            { state.search(more = true) })
        PagePullToRefreshBox(isRefreshing = state.busy && !state.appending, reading = state.busy,
            onRefresh = { if(!state.busy) { state.draft = state.term; if(state.term.isEmpty()) state.loadHistory() else state.search(refresh = true) } }, modifier = Modifier.fillMaxSize()) {
        LazyColumn(state = list, modifier = Modifier.fillMaxSize()) {
            if(state.term.isEmpty()) {
                if(state.history.isNotEmpty()) item {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.mobile_search_history), Modifier.weight(1f))
                        TextButton(onClick = { clearConfirmation = true }) { Text(stringResource(R.string.mobile_search_clear)) }
                    }
                }
                items(state.history, key = { it }) { value -> ListItem(
                    headlineContent = { Text(value, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    modifier = Modifier.clickable { state.draft = value; state.search() },
                    trailingContent = { IconButton(onClick = { state.removeHistory(value) }) {
                        Icon(ImageVector.vectorResource(R.drawable.material_symbol_close), stringResource(R.string.mobile_search_remove_history))
                    } }) }
            } else {
                state.groups.forEach { group ->
                    if(state.selected == null) item(key = group.scope.wire + "-heading") { Text(stringResource(searchScopeLabel(group.scope)), Modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.titleMedium) }
                    if(group.failed) item(key = group.scope.wire + "-error") {
                        TextButton(onClick = { state.search(group.scope) }) { Text(stringResource(R.string.mobile_retry)) }
                    }
                    if(group.items.isEmpty() && !group.failed && !state.busy) item(key = group.scope.wire + "-empty") { Text(stringResource(R.string.mobile_empty), Modifier.padding(vertical = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    items(group.items, key = { group.scope.wire + ":" + (it.file?.id ?: it.album?.id) }) { hit ->
                        ListItem(headlineContent = { SearchMatchText(hit.file?.name ?: hit.album?.name.orEmpty(), state.term, 2) },
                            supportingContent = { Column {
                                hit.album?.collectionNames?.takeIf { it.isNotBlank() }?.let { Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                                hit.excerpt?.replace(Regex("\\s+"), " ")?.trim()?.takeIf { it.isNotBlank() }?.let { SearchMatchText(it, state.term, 3) }
                                hit.file?.let { file ->
                                    if(group.scope in listOf(ClientSearchScope.FILES, ClientSearchScope.DOCUMENTS)) {
                                        if(state.locationLoading) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                        else Text(fileLocationLabel(state.location(file)), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    } else if(group.scope == ClientSearchScope.MEDIA) {
                                        val locale = appLocale()
                                        val millis = file.takenAt?.toLongOrNull()
                                        Text(millis?.let { java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM, locale).format(java.util.Date(it)) } ?: "—", maxLines = 1)
                                    }
                                }
                            } }, leadingContent = {
                                val file = hit.file
                                if(file != null && file.kind != FsNodeKind.DIRECTORY && (file.mimeType?.startsWith("image/") == true || file.mimeType?.startsWith("video/") == true)) Thumbnail(file, model, Modifier.size(44.dp))
                                else Icon(ImageVector.vectorResource(if(hit.album != null) R.drawable.material_symbol_photos else if(file?.kind == FsNodeKind.DIRECTORY) R.drawable.material_symbol_folder else R.drawable.material_symbol_doc), null)
                            }, modifier = Modifier.clickable(enabled = !state.busy && state.isCurrent() && (hit.file?.kind != FsNodeKind.DIRECTORY || hit.file?.let(state::canOpenDirectory) == true)) { open(hit, group.items.mapNotNull { it.file }) })
                    }
                    if(state.selected == null && group.hasMore) item(key = group.scope.wire + "-more") { TextButton(enabled = !state.busy, onClick = { state.search(group.scope, more = state.selected != null) }) { Text(stringResource(R.string.mobile_search_view_all)) } }
                }
            }
        }
    }
    }
    if(clearConfirmation) AlertDialog(onDismissRequest = { clearConfirmation = false },
        text = { Text(stringResource(R.string.mobile_search_clear_confirm)) },
        confirmButton = { TextButton(onClick = { clearConfirmation = false; state.clearHistory() }) { Text(stringResource(R.string.mobile_search_clear)) } },
        dismissButton = { TextButton(onClick = { clearConfirmation = false }) { Text(stringResource(R.string.mobile_cancel)) } })
}

/** Plain text spans: search terms are never interpreted as markup or regular expressions. */
@Composable internal fun SearchMatchText(text: String, term: String, lines: Int) {
    val style = SpanStyle(color = MaterialTheme.colorScheme.primary,
        background = MaterialTheme.colorScheme.primaryContainer, fontWeight = FontWeight.SemiBold)
    val marked = remember(text, term, style) { markedSearchText(text, term, style) }
    Text(marked, maxLines = lines, overflow = TextOverflow.Ellipsis)
}

internal fun markedSearchText(text: String, term: String, style: SpanStyle) = buildAnnotatedString {
        append(text)
        if(term.isNotBlank()) {
            var start = text.indexOf(term, ignoreCase = true)
            while(start >= 0) { addStyle(style, start, start + term.length); start = text.indexOf(term, start + term.length, ignoreCase = true) }
        }
}
