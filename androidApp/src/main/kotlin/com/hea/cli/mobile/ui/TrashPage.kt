package com.hea.cli.mobile.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.style.TextAlign
import com.hea.cli.mobile.ui.localization.stringResource
import androidx.compose.ui.unit.dp
import com.hea.cli.mobile.client.SpacePaths
import com.hea.cli.mobile.testhost.R

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun TrashPage(s: AppModel.State, model: AppModel) {
    val presentation = s.trashPresentation
    val range = s.trashRange
    val locale = appLocale()
    val formatter = remember(locale) {
        java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.DEFAULT, java.text.DateFormat.DEFAULT, locale)
    }
    fun trashDate(millis: Long) = formatter.format(java.util.Date(millis))
    val busy = s.busy || s.trashBusy
    var details by remember(presentation?.identity, range) { mutableStateOf<String?>(null) }
    LaunchedEffect(presentation?.identity, range, s.busy) {
        val current = model.state.value
        if(current.trashPage == 0 && !current.trashBusy && !current.trashScopeFailed && !current.trashLoadFailed)
            model.trash(presentation = presentation, range = range)
    }
    Column(Modifier.fillMaxSize()) {
        val projection = s.trashScope
        val showDeletedBy = !s.systemTrashSelected && projection?.application?.kind == com.hea.cli.mobile.client.ClientSpaceKind.PUBLIC
        if(projection == null) {
            if(!s.trashBusy) {
                Column(Modifier.fillMaxWidth().padding(24.dp)) {
                    Text(stringResource(R.string.mobile_search_location_failed))
                    TextButton(onClick = { model.trash(presentation = presentation, range = range) }, enabled = !busy && model.trashPresentationCurrent(presentation)) {
                        Text(stringResource(R.string.mobile_retry))
                    }
                }
            }
        } else {
            val labels = buildList {
                projection.application?.let { application ->
                    add(if(application.kind == com.hea.cli.mobile.client.ClientSpaceKind.PUBLIC) R.string.mobile_public_trash else R.string.mobile_personal_trash)
                }
                if(projection.systemVisible) add(R.string.mobile_system_trash)
            }
            AlbumTabs(labels, if(s.systemTrashSelected) labels.lastIndex else 0, enabled = !busy) { index ->
                model.selectTrash(projection.systemVisible && index == labels.lastIndex, presentation, range)
            }
        }
        val list = key(presentation?.identity, s.systemTrashSelected) { rememberLazyListState() }
        AutoListPaging(Pair(presentation?.identity, range), s.trashPage.takeIf { s.trashMore && projection != null }, busy,
            s.trashLoadFailed, { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let { it >= list.layoutInfo.totalItemsCount - 4 } == true }, { model.trash(true, presentation, range) })
        val loadingNextPage = projection != null && s.trashAppending
        PagePullToRefreshBox(isRefreshing = s.trashBusy && !loadingNextPage, onRefresh = { if(!busy) model.trash(presentation = presentation, range = range) }) {
            LazyColumn(state = list, modifier = Modifier.fillMaxSize()) {
                if(s.systemTrashSelected) items(s.systemTrash, key = { it.id }) { entry ->
                    ListItem(headlineContent = { Text(entry.name) },
                        supportingContent = { Text(listOfNotNull(entry.deletedAt?.let(::trashDate), entry.size?.let { "$it B" }).joinToString(" · ")) },
                        modifier = Modifier.clickable(enabled = model.trashPresentationCurrent(presentation)) { if(model.state.value.trashRange == range) details = listOfNotNull(entry.name, entry.originalPath?.let(SpacePaths::nativeDisplay), entry.deletedAt?.let(::trashDate)).joinToString("\n") },
                        trailingContent = { Row {
                            IconButton(onClick = { model.restoreSystemTrash(entry, s.activeSession, presentation, range) }, enabled = !busy) { Icon(Icons.Rounded.Restore, stringResource(R.string.mobile_restore)) }
                            IconButton(onClick = { model.prepareSystemTrashDeletion(entry, presentation, range) }, enabled = !busy) { Icon(Icons.Rounded.DeleteForever, stringResource(R.string.mobile_delete_permanently)) }
                        } })
                } else items(s.trash, key = { it.id }) { entry ->
                    ListItem(headlineContent = { Text(entry.name) }, supportingContent = {
                        Text(listOfNotNull(entry.deletedBy.displayName.takeIf { showDeletedBy }, entry.deletedAt?.let(::trashDate)).joinToString(" · ")) },
                        modifier = Modifier.clickable(enabled = model.trashPresentationCurrent(presentation)) { if(model.state.value.trashRange == range) details = listOfNotNull(entry.name, SpacePaths.relativeDisplay(entry.path), entry.deletedBy.displayName.takeIf { showDeletedBy }, entry.deletedAt?.let(::trashDate)).joinToString("\n") },
                        trailingContent = { if(!entry.systemTrash) Row {
                            IconButton(onClick = { model.restoreTrash(entry.id, s.activeSession, presentation, range) }, enabled = !busy) { Icon(Icons.Rounded.Restore, stringResource(R.string.mobile_restore)) }
                            IconButton(onClick = { model.prepareTrashDeletion(entry, presentation, range) }, enabled = !busy) { Icon(Icons.Rounded.DeleteForever, stringResource(R.string.mobile_delete_permanently)) }
                        } })
                }
                item { if(projection != null) ListPagingFooter(s.trashBusy && loadingNextPage, s.trashLoadFailed) { model.trash(s.trashAppending, presentation, range) } }
                if(projection != null && !busy && !s.trashLoadFailed && s.trashPage > 0 && (if(s.systemTrashSelected) s.systemTrash.isEmpty() else s.trash.isEmpty()))
                    item {
                        Column(Modifier.fillMaxWidth().padding(start = 26.dp, end = 26.dp, top = 65.dp, bottom = 30.dp),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(Modifier.size(100.dp).background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(30.dp)),
                                contentAlignment = Alignment.Center) {
                                Icon(ImageVector.vectorResource(R.drawable.material_symbol_trash), contentDescription = null,
                                    modifier = Modifier.size(43.dp), tint = MaterialTheme.colorScheme.primary)
                            }
                            Spacer(Modifier.height(18.dp))
                            Text(stringResource(R.string.mobile_trash_empty), style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface, textAlign = TextAlign.Center)
                        }
                    }
            }
        }
    }
    details?.let { text -> PaneDialog({ details = null }) {
        Text(stringResource(R.string.mobile_details), style = MaterialTheme.typography.titleLarge)
        Text(text)
        TextButton(onClick = { details = null }) { Text(stringResource(R.string.mobile_close)) }
    } }
}

@Composable internal fun SystemTrashDialogs(s: AppModel.State, model: AppModel) {
    s.trashConfirmation?.takeIf { it.systemEntry != null && model.trashPresentationCurrent(it.presentation) }?.let { confirmation ->
        PaneDialog({ model.cancelTrashConfirmation(confirmation) }) {
            Text(requireNotNull(confirmation.systemEntry).name, style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.mobile_delete_file_confirm))
            TextButton(onClick = { model.confirmTrashDeletion(confirmation) }, enabled = !s.busy && !s.trashBusy) { Text(stringResource(R.string.mobile_delete_permanently)) }
            TextButton(onClick = { model.cancelTrashConfirmation(confirmation) }, enabled = !s.busy && !s.trashBusy) { Text(stringResource(R.string.mobile_cancel)) }
        }
    }
    s.restoredPath?.let { path -> PaneDialog(model::dismissRestoredPath) {
        Text(stringResource(R.string.mobile_restored), style = MaterialTheme.typography.titleLarge)
        Text(SpacePaths.nativeDisplay(SpacePaths.relativeDisplay(path)))
        TextButton(onClick = model::dismissRestoredPath) { Text(stringResource(R.string.mobile_close)) }
    } }
}
