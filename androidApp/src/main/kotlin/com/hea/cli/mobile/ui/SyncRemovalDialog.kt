package com.hea.cli.mobile.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hea.cli.mobile.client.SyncRemovalPhase
import com.hea.cli.mobile.testhost.R
import com.hea.cli.mobile.ui.localization.stringResource

private typealias Removal = SyncRemovalPresentation.Request

@Composable private fun Removal.label() =
    value.items.singleOrNull()?.name ?: stringResource(R.string.mobile_selected_files, value.count)

internal fun removalResultText(phase: SyncRemovalPhase, permanent: Boolean) = when (phase) {
    SyncRemovalPhase.ACCEPTED -> R.string.mobile_sync_remove_accepted
    SyncRemovalPhase.STOPPING -> R.string.mobile_sync_remove_stopping
    SyncRemovalPhase.DELETING -> R.string.mobile_sync_remove_deleting
    SyncRemovalPhase.COMPLETED -> R.string.mobile_completed
    SyncRemovalPhase.STOP_FAILED -> R.string.mobile_sync_remove_stop_failed
    SyncRemovalPhase.CHANGED -> R.string.mobile_sync_remove_changed
    SyncRemovalPhase.DELETE_FAILED -> if (permanent) R.string.mobile_sync_remove_delete_failed else R.string.mobile_sync_remove_trash_failed
    SyncRemovalPhase.PARTIAL -> R.string.mobile_sync_remove_partial
    SyncRemovalPhase.UNKNOWN -> R.string.mobile_sync_remove_unknown
}

@Composable internal fun SyncRemovalSummary(presentation: SyncRemovalPresentation, state: AppModel.State) {
    val results = presentation.results(state)
    if (results.isEmpty()) return
    Column(Modifier.fillMaxWidth().heightIn(max = 144.dp).verticalScroll(rememberScrollState())) {
        for (request in results) {
            val result = request.status ?: continue
            TextButton(onClick = request::open, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth()) {
                    Text(stringResource(removalResultText(result.phase, request.permanent)))
                    val label = if (request.value.count == 1) request.label()
                        else request.label() + " · " + request.value.items.first().name
                    Text(label, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable private fun Removal.selectedNames() {
    if (value.count > 1) Column { value.items.forEach { Text(it.name) } }
}

@Composable internal fun SyncRemovalDialog(presentation: SyncRemovalPresentation, page: FileSelectionPresentation?) {
    val request = presentation.dialog ?: return
    if (!request.visible(page)) {
        SideEffect { if (request.status == null) request.retire() else request.dismiss() }
        return
    }
    key(request) {
        PaneDialog(request::dismiss) {
            Text(request.label(), style = MaterialTheme.typography.titleLarge)
            val error = request.failure
            val result = request.status
            val action = if (request.permanent) R.string.mobile_sync_remove_delete_action else R.string.mobile_sync_remove_trash_action
            when {
                error != null -> Text(when (error) {
                    "permission_denied", "unauthenticated", "entitlement_required", "entitlement_verification_required" -> errorText(error)
                    "conflict", "not_found" -> stringResource(R.string.mobile_sync_remove_changed)
                    else -> if (request.folders.isEmpty()) stringResource(R.string.mobile_sync_remove_check_failed) else errorText(error)
                })
                result != null -> {
                    Text(stringResource(action), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(removalResultText(result.phase, request.permanent)),
                        Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    result.stopped?.let { Text(stringResource(R.string.mobile_sync_remove_stopped_count, it, request.folders.size)) }
                    result.removed?.let { Text(stringResource(R.string.mobile_sync_remove_processed_count, it, request.value.count)) }
                    if (request.canQuery) {
                        if (request.reading) LinearProgressIndicator(Modifier.fillMaxWidth())
                        TextButton(onClick = request::refresh, enabled = !request.reading) { Text(stringResource(R.string.mobile_refresh)) }
                    }
                    request.selectedNames()
                }
                request.folders.isEmpty() || request.submitting -> {
                    Text(stringResource(R.string.mobile_loading_data))
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                else -> {
                    Text(stringResource(if (request.permanent) R.string.mobile_sync_remove_delete_body else R.string.mobile_sync_remove_trash_body))
                    if (request.direct && !request.permanent) Text(stringResource(R.string.mobile_system_trash))
                    request.selectedNames()
                    Text(stringResource(R.string.mobile_sync_remove_folders), style = MaterialTheme.typography.titleMedium)
                    request.folders.forEach { folder ->
                        Column(Modifier.semantics(mergeDescendants = true) {}) {
                            Text(folder.path)
                            Text(stringResource(R.string.mobile_sync_remove_participants, folder.participants),
                                style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    Button(onClick = request::confirm, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError)) { Text(stringResource(action)) }
                }
            }
            TextButton(onClick = request::dismiss, enabled = !request.submitting, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(if (result == null) R.string.mobile_back else R.string.mobile_close))
            }
        }
    }
}
