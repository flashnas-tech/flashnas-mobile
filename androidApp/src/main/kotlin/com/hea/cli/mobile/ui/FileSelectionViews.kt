package com.hea.cli.mobile.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import com.hea.cli.mobile.ui.localization.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.dp
import com.hea.cli.mobile.client.*
import com.hea.cli.mobile.testhost.R

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun FileSelectionHeader(value: FileSelectionPresentation, state: AppModel.State) {
    FlowRow(Modifier.fillMaxWidth().padding(horizontal = 8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = value::exitSelection) {
            Icon(ImageVector.vectorResource(R.drawable.material_symbol_close), stringResource(R.string.mobile_exit_selection))
        }
        Text(stringResource(R.string.mobile_selected_files, value.receipt?.count ?: 0), style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.weight(1f))
        TextButton(onClick = value::toggleLoaded, enabled = !value.busy && !state.busy && value.loadedItems(state).isNotEmpty()) {
            Text(stringResource(R.string.mobile_select_loaded))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun FileSelectionActions(value: FileSelectionPresentation, state: AppModel.State) {
    val enabled = value.current() && !value.busy && !state.busy && !value.source.local && (value.receipt?.count ?: 0) > 0
    var more by remember(value.identity) { mutableStateOf(false) }
    Surface(tonalElevation = 2.dp) {
        FlowRow(Modifier.fillMaxWidth().padding(horizontal = 8.dp), itemVerticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly) {
            TextButton(onClick = value::download, enabled = enabled) { Text(stringResource(R.string.mobile_download)) }
            if (!value.gallery) TextButton(onClick = { value.chooseTarget(true) }, enabled = enabled) { Text(stringResource(R.string.mobile_move_to)) }
            TextButton(onClick = value::requestDelete, enabled = enabled) { Text(stringResource(R.string.mobile_delete)) }
            if (!value.gallery) Box {
                TextButton(onClick = { more = true }, enabled = enabled) { Text(stringResource(R.string.mobile_more)) }
                DropdownMenu(more, { more = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.mobile_copy_to)) },
                        onClick = { more = false; value.chooseTarget(false) }, enabled = enabled)
                }
            }
        }
    }
}

@Composable private fun batchState(status: String, action: String) = stringResource(when(status) {
    "success" -> if(action == "download") R.string.mobile_batch_queued else R.string.mobile_batch_success
    "failed" -> R.string.mobile_batch_failed
    "pending" -> R.string.mobile_batch_pending
    "uncertain" -> R.string.mobile_batch_uncertain
    else -> R.string.mobile_batch_skipped
})

@Composable private fun batchSummary(value: FileSelectionPresentation.Result): String =
    listOf("success", "failed", "pending", "uncertain", "skipped").mapNotNull { status ->
        val count = value.value.items.count { it.status == status }
        if(count == 0) null else "${batchState(status, value.action)} $count"
    }.joinToString(" · ")

@Composable internal fun FileSelectionSummary(value: FileSelectionPresentation) {
    value.result?.let { result ->
        TextButton(onClick = { value.showResult(result) }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.mobile_batch_results) + " · " + batchSummary(result))
        }
    }
    if(value.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
}

@Composable private fun destinationLabel(stack: List<ClientSpaceRoot>, boundary: ClientAuthorizedPath?, suffix: List<String> = emptyList()): String =
    if(stack.isEmpty()) "" else fileBoundaryLabel(boundary, stack.drop(1).map { it.name } + suffix)

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun FileSelectionDialogs(value: FileSelectionPresentation) {
    if(!value.current()) return
    value.confirmation?.let { confirmation ->
        PaneDialog({ value.cancel(confirmation) }) {
            Text(stringResource(R.string.mobile_selected_files, confirmation.receipt.count), style = MaterialTheme.typography.titleLarge)
            if(confirmation.permanent) {
                Text(stringResource(R.string.mobile_batch_delete_confirm, confirmation.receipt.count))
                TextButton(onClick = { value.delete(confirmation) }, enabled = !value.busy) { Text(stringResource(R.string.mobile_delete_permanently)) }
            } else {
                TextButton(onClick = { value.delete(confirmation) }, enabled = !value.busy) { Text(stringResource(if(value.direct) R.string.mobile_move_system_trash else R.string.mobile_trash)) }
                TextButton(onClick = { value.permanent(confirmation) }, enabled = !value.busy) { Text(stringResource(R.string.mobile_delete_permanently)) }
            }
            TextButton(onClick = { value.cancel(confirmation) }) { Text(stringResource(R.string.mobile_cancel)) }
        }
    }
    value.destination?.let { target ->
        val pathLabel = destinationLabel(target.stack, target.stack.firstOrNull()?.let(target::boundary))
        // The dialog's system Back returns one level; explicit Cancel ends the whole picker.
        PaneDialog(target::back) {
            Text(stringResource(R.string.mobile_choose_target), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.mobile_selected_files, target.receipt.count))
            if(target.devices && target.stack.isEmpty()) Text(stringResource(R.string.mobile_storage_devices))
            if(pathLabel.isNotEmpty()) Text(pathLabel)
            val scroll = key(target.path) { rememberLazyListState() }
            AutoListPaging(target.path, target.page.takeIf { target.more }, target.loading, target.failed,
                { scroll.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let { it >= scroll.layoutInfo.totalItemsCount - 3 } == true }, target::next)
            LazyColumn(state = scroll, modifier = Modifier.fillMaxWidth().heightIn(max = 300.dp)) {
                if(target.stack.isEmpty() && !target.devices && target.rows.any { it.direct }) item {
                    ListItem(headlineContent = { Text(stringResource(R.string.mobile_storage_devices)) },
                        modifier = Modifier.clickable(enabled = !target.loading, onClick = target::showDevices))
                }
                items(target.displayedRows, key = { it.path }) { row ->
                    ListItem(headlineContent = { Text(if(target.stack.isEmpty()) fileBoundaryLabel(target.boundary(row)) else row.name) },
                        modifier = Modifier.clickable(enabled = !target.loading && row.writable && (target.stack.isNotEmpty() || target.boundary(row) != null)) { target.enter(row) })
                }
                item { ListPagingFooter(target.loading, target.failed, target::retry) }
                if(!target.loading && !target.failed && target.page > 0 && target.rows.isEmpty())
                    item { Text(stringResource(R.string.mobile_empty), Modifier.padding(16.dp)) }
            }
            Column {
                listOf(true to R.string.mobile_keep_both, false to R.string.mobile_skip_same_name).forEach { (keep, label) ->
                    Row(Modifier.fillMaxWidth().clickable { target.keepBoth = keep }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(target.keepBoth == keep, onClick = { target.keepBoth = keep }); Text(stringResource(label))
                    }
                }
            }
            FlowRow {
                if(target.stack.isNotEmpty() || target.devices) TextButton(onClick = target::back) { Text(stringResource(R.string.mobile_back)) }
                TextButton(onClick = target::submit, enabled = target.canSubmit()) {
                    Text(stringResource(if(target.moving) R.string.mobile_move_here else R.string.mobile_copy_here))
                }
                TextButton(onClick = target::cancel) { Text(stringResource(R.string.mobile_cancel)) }
            }
        }
    }
    value.result?.takeIf { value.resultVisible }?.let { result ->
        PaneSheet({ value.hideResult(result) }) {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                Text(stringResource(R.string.mobile_batch_results), style = MaterialTheme.typography.titleLarge)
                Text(batchSummary(result), Modifier.padding(vertical = 8.dp))
                result.value.items.firstOrNull { it.status == "pending" && it.code.isNotEmpty() }?.let { stopped ->
                    Text(errorText(stopped.code), style = MaterialTheme.typography.bodySmall)
                }
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                    items(result.value.items, key = { it.path }) { item ->
                        Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                            Text(result.receipt.items.first { it.path == item.path }.name)
                            Text(batchState(item.status, result.action), style = MaterialTheme.typography.bodySmall)
                            if(item.code.isNotEmpty() && item.status != "pending") Text(
                                if(item.status == "uncertain") stringResource(R.string.mobile_batch_check_result) else errorText(item.code),
                                style = MaterialTheme.typography.bodySmall)
                            if(item.status == "success" && result.action in setOf("copy", "move") && item.result.isNotEmpty())
                                Text(destinationLabel(result.target, result.boundary, listOf(item.result.substringAfterLast('/'))), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                TextButton(onClick = { value.hideResult(result) }) { Text(stringResource(R.string.mobile_close)) }
            }
        }
    }
}
