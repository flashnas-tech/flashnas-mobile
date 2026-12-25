package com.hea.cli.mobile.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hea.cli.fs.FsNode
import com.hea.cli.mobile.client.*
import com.hea.cli.mobile.testhost.R
import com.hea.cli.mobile.ui.localization.pluralStringResource
import com.hea.cli.mobile.ui.localization.stringResource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable internal fun CollectionTile(item: ClientCollection, model: AppModel, enabled: Boolean) {
    Column(Modifier.fillMaxWidth().clickable(enabled) { model.albums(collection = item) },
        verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(1.4f).clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer).clearAndSetSemantics {},
            contentAlignment = Alignment.Center) {
            val photos = item.covers
            @Composable fun tile(index: Int, modifier: Modifier) = Thumbnail(photos[index], model, modifier)
            if (photos.isEmpty() || item.iconOnly) {
                Icon(ImageVector.vectorResource(R.drawable.material_symbol_folder), null,
                    Modifier.size(44.dp), tint = MaterialTheme.colorScheme.primary)
            } else if (photos.size == 1) tile(0, Modifier.fillMaxSize())
            else Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                if (photos.size == 4) Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    tile(0, Modifier.fillMaxWidth().weight(1f)); tile(2, Modifier.fillMaxWidth().weight(1f))
                } else tile(0, Modifier.weight(if (photos.size == 3) 2f else 1f).fillMaxHeight())
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    tile(1, Modifier.fillMaxWidth().weight(1f))
                    if (photos.size > 2) tile(photos.lastIndex, Modifier.fillMaxWidth().weight(1f))
                }
            }
            Surface(Modifier.align(Alignment.TopStart).padding(8.dp), shape = RoundedCornerShape(8.dp),
                color = Color.Black.copy(alpha = .62f), contentColor = Color.White) {
                Icon(ImageVector.vectorResource(R.drawable.album_stack), null, Modifier.padding(5.dp).size(16.dp))
            }
        }
        Text(item.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        val count = item.albumIds.size
        val albums = pluralStringResource(R.plurals.mobile_collection_album_count, count, count)
        Text(stringResource(R.string.mobile_collection) + " · " + albums,
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable internal fun AlbumChoices(model: AppModel, state: AppModel.State, content: @Composable (List<ClientAlbum>) -> Unit) {
    var albums by remember(state.activeSession) { mutableStateOf<List<ClientAlbum>?>(null) }
    var fail by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(state.activeSession, retry) {
        fail = false
        try { albums = model.collectionApi(state.activeSession).albumChoices() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { fail = true }
    }
    if (fail) TextButton(onClick = { retry++ }) { Text(stringResource(R.string.mobile_retry)) }
    else albums?.let { content(it) } ?: LinearProgressIndicator(Modifier.fillMaxWidth())
}

@Composable internal fun CollectionEditor(initial: CollectionDraft, original: ClientCollection?,
    model: AppModel, state: AppModel.State, dismiss: () -> Unit) {
    var draft by remember(initial) { mutableStateOf(initial) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var askRemove by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(false) }
    var coverAlbum by remember { mutableStateOf<ClientAlbum?>(null) }
    val scope = rememberCoroutineScope()
    fun commit(remove: Boolean) {
        if (busy) return
        busy = true; failed = false
        scope.launch {
            try {
                val api = model.collectionApi(state.activeSession)
                val result = if (remove) { api.removeCollection(requireNotNull(original)); null }
                    else api.saveCollection(draft)
                dismiss()
                model.albums(collection = if (state.collection?.id == original?.id && original != null) result else null)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { failed = true }
            finally { busy = false }
        }
    }
    PaneSheet(onDismiss = { if (!busy) dismiss() }, scrollable = false, compactHandle = true) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 20.dp).weight(1f, false)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (choosing) IconButton(onClick = { if (coverAlbum == null) choosing = false else coverAlbum = null }) {
                    Icon(ImageVector.vectorResource(R.drawable.material_symbol_back), stringResource(R.string.mobile_back))
                }
                Text(stringResource(when { choosing -> R.string.mobile_collection_pick_cover
                    original == null -> R.string.mobile_new_collection
                    else -> R.string.mobile_edit_collection }), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                if (!choosing) TextButton(onClick = { commit(false) }, enabled = draft.name.isNotBlank() && !busy) {
                    Text(stringResource(R.string.mobile_collection_save))
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (failed) Text(stringResource(R.string.mobile_collection_failed), color = MaterialTheme.colorScheme.error)
            if (coverAlbum != null) {
                CoverPicker(requireNotNull(coverAlbum), state, model) { file ->
                    draft = draft.select(file); choosing = false; coverAlbum = null
                }
            } else AlbumChoices(model, state) { all ->
                val ordered = remember(all, draft.albumIds) { draft.ordered(all) }
                LazyColumn(Modifier.weight(1f, false)) {
                    if (!choosing) item {
                        OutlinedTextField(draft.name, { draft = draft.renamed(it) }, Modifier.fillMaxWidth(),
                            label = { Text(stringResource(R.string.mobile_collection_name)) }, singleLine = true, enabled = !busy)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(!draft.iconOnly && draft.cover == null, { draft = draft.automatic() },
                                label = { Text(stringResource(R.string.mobile_collection_auto)) }, enabled = !busy)
                            FilterChip(draft.iconOnly, { draft = draft.icon() },
                                label = { Text(stringResource(R.string.mobile_collection_icon)) }, enabled = !busy)
                        }
                        TextButton(onClick = { choosing = true }, enabled = !busy && draft.albumIds.isNotEmpty()) {
                            if (draft.cover != null) Icon(ImageVector.vectorResource(R.drawable.material_symbol_check), null)
                            Text(stringResource(R.string.mobile_collection_pick_cover))
                        }
                        HorizontalDivider()
                    }
                    items(if (choosing) ordered.filter { it.id in draft.albumIds } else ordered, key = { it.id }) { album ->
                        val index = draft.albumIds.indexOf(album.id)
                        Row(Modifier.fillMaxWidth().clickable(!busy) {
                            if (choosing) coverAlbum = album else draft = draft.toggle(album.id)
                        }.padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (!choosing) Checkbox(index >= 0, null, Modifier.padding(end = 10.dp))
                            album.cover?.let { Thumbnail(it, model, Modifier.size(40.dp).clip(RoundedCornerShape(6.dp))) }
                            Text(album.name, Modifier.weight(1f).padding(10.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (index >= 0 && !choosing) for (delta in listOf(-1, 1)) {
                                IconButton(onClick = { draft = draft.move(album.id, delta) },
                                    enabled = !busy && index + delta in draft.albumIds.indices) {
                                    Icon(ImageVector.vectorResource(R.drawable.material_symbol_down),
                                        stringResource(if (delta < 0) R.string.mobile_collection_up else R.string.mobile_collection_down),
                                        Modifier.rotate(if (delta < 0) 180f else 0f))
                                }
                            }
                        }
                    }
                    if (original != null && !choosing) item {
                        TextButton(onClick = { askRemove = true }, enabled = !busy) {
                            Text(stringResource(R.string.mobile_collection_remove), color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }
    }
    if (askRemove) AlertDialog(onDismissRequest = { askRemove = false },
        title = { Text(stringResource(R.string.mobile_collection_remove)) },
        text = { Text(stringResource(R.string.mobile_collection_remove_note)) },
        confirmButton = { TextButton(onClick = { askRemove = false; commit(true) }) { Text(stringResource(R.string.mobile_confirm)) } },
        dismissButton = { TextButton(onClick = { askRemove = false }) { Text(stringResource(R.string.mobile_cancel)) } })
}

@Composable private fun CoverPicker(album: ClientAlbum, state: AppModel.State, model: AppModel, select: (FsNode) -> Unit) {
    var files by remember(album.id) { mutableStateOf(emptyList<FsNode>()) }
    var page by remember(album.id) { mutableIntStateOf(1) }
    var retry by remember { mutableIntStateOf(0) }
    var more by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(album.id, page, retry) {
        busy = true; failed = false
        try {
            val next = model.collectionApi(state.activeSession).media(album.id, page)
            files = (files + next.items).distinctBy { it.id }; more = next.hasMore
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
        finally { busy = false }
    }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (!busy && files.isEmpty() && !failed) Text(stringResource(R.string.mobile_empty))
    LazyVerticalGrid(GridCells.Adaptive(92.dp), Modifier.fillMaxWidth().heightIn(max = 440.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        gridItems(files, key = { it.id }) { file ->
            Thumbnail(file, model, Modifier.aspectRatio(1f).clickable { select(file) })
        }
        if (!busy && (failed || more)) item {
            TextButton(onClick = { if (failed) retry++ else page++ }) { Text(stringResource(if (failed) R.string.mobile_retry else R.string.mobile_more)) }
        }
    }
}
