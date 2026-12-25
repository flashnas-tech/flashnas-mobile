package com.hea.cli.mobile.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import com.hea.cli.mobile.ui.localization.stringResource
import androidx.compose.ui.unit.dp
import com.hea.cli.mobile.testhost.R
import com.hea.cli.mobile.client.SpacePaths
import com.hea.cli.mobile.client.ClientAccountRole
import com.hea.cli.mobile.client.PersonalSetupFormState
import com.hea.cli.mobile.client.PersonalSetupLocation
import com.hea.cli.mobile.client.PersonalSpaceSuggestion

/** Authenticated step two. No credentials or server path manipulation in UI. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AccountSetupPage(s: AppModel.State, model: AppModel) {
    key(s.account?.scope, s.activeSession?.generation) { PersonalSetupForm(s, model) }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun PersonalSetupForm(s: AppModel.State, model: AppModel) {
    var nickname by rememberSaveable { mutableStateOf("") }
    var manualParent by rememberSaveable { mutableStateOf<String?>(null) }
    var manualName by rememberSaveable { mutableStateOf("") }
    var manualExisting by rememberSaveable { mutableStateOf(false) }
    val session = s.setupSession
    if (session == null) {
        PendingPersonalSpace(s, model::refreshAccountRole, model::refreshAssignedSpace)
        return
    }
    val edited = manualParent?.let { PersonalSetupLocation(it, manualName, manualExisting) }
    fun edit(value: PersonalSetupLocation) {
        manualParent = value.parent
        manualName = value.name
        manualExisting = value.existing
    }
    var suggestion by remember { mutableStateOf<PersonalSpaceSuggestion?>(null) }
    var request by remember { mutableIntStateOf(0) }
    if (s.pendingSetup == null && edited == null) {
        LaunchedEffect(session, request) { suggestion = model.personalSpaceSuggestion(session) }
    }
    val form = PersonalSetupFormState(session.account.user.userName, edited, suggestion, s.pendingSetup)
    val location = form.location
    val (parent, name, existing) = location
    val editable = !s.busy && form.editable
    var browse by rememberSaveable { mutableStateOf(false) }
    var editPath by rememberSaveable { mutableStateOf(false) }
    var pathDraft by rememberSaveable { mutableStateOf("") }
    fun closeBrowser() {
        browse = false
        editPath = false
        pathDraft = ""
        model.closeHostBrowser(session)
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 520.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp)) {
            Text(stringResource(R.string.mobile_setup_heading), style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(R.string.mobile_setup_account_hint), Modifier.padding(top = 8.dp, bottom = 20.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Surface(shape = RoundedCornerShape(10.dp), border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(ImageVector.vectorResource(R.drawable.material_symbol_computer), null, Modifier.size(24.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Column(Modifier.weight(1f)) {
                        ProvideTextStyle(MaterialTheme.typography.bodyMedium) { DeviceName(s.computer, s.serverInfo) }
                        Text(s.account?.user?.userName.orEmpty(), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            ConnectionField(nickname, { nickname = it }, R.string.mobile_nickname, R.string.mobile_nickname_hint, enabled = editable)
            Text(stringResource(R.string.mobile_storage_location), Modifier.padding(top = 20.dp, bottom = 8.dp),
                style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(false, true).forEach { useExisting ->
                    FilterChip(selected = existing == useExisting, enabled = editable, onClick = {
                        if (existing != useExisting) {
                            closeBrowser()
                            edit(location.copy(parent = "", existing = useExisting))
                        }
                    }, label = { Text(stringResource(if (useExisting) R.string.mobile_use_existing_folder else R.string.mobile_new_folder)) })
                }
            }
            val message = when {
                form.refreshOnly -> R.string.mobile_setup_pending
                form.reselect -> R.string.mobile_setup_refused
                form.hint is PersonalSpaceSuggestion.Reserved -> R.string.mobile_setup_reserved
                form.hint == PersonalSpaceSuggestion.NotReserved -> R.string.mobile_setup_not_reserved
                form.hint == PersonalSpaceSuggestion.Unknown -> R.string.mobile_setup_unconfirmed
                else -> null
            }
            if (message != null) Text(stringResource(message), Modifier.padding(vertical = 8.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = if (form.reselect) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
            if (form.hint == PersonalSpaceSuggestion.Unknown || form.hint == PersonalSpaceSuggestion.NotReserved) {
                TextButton(onClick = { suggestion = null; request++ }, enabled = editable) {
                    Text(stringResource(R.string.mobile_refresh))
                }
            }
            Surface(onClick = { browse = true; model.browseHost(session, parent.takeIf { it.isNotBlank() }) }, enabled = editable,
                shape = RoundedCornerShape(10.dp), border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Rounded.Folder, null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.primary)
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(when {
                            form.reselect -> R.string.mobile_setup_reselect
                            parent.isBlank() -> R.string.mobile_choose_computer_folder
                            else -> R.string.mobile_selected_folder
                        }),
                            style = MaterialTheme.typography.bodyMedium)
                        if (parent.isNotBlank()) Text(SpacePaths.nativeDisplay(parent), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Icon(ImageVector.vectorResource(R.drawable.material_symbol_chevron), null, Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Text(stringResource(if (existing) R.string.mobile_existing_folder_index else R.string.mobile_setup_location_hint),
                Modifier.padding(top = 8.dp, bottom = 4.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (!existing) ConnectionField(name, { edit(location.copy(name = it)) }, R.string.mobile_directory_name, enabled = editable)
            if (!existing && parent.isNotBlank()) Surface(Modifier.padding(top = 14.dp), shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Rounded.Folder, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(location.preview, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (!existing) Text(stringResource(R.string.mobile_setup_default_folders), Modifier.padding(top = 12.dp, bottom = 20.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(onClick = { model.initializeAccount(parent, name, nickname, existing = existing,
                    expectedSession = session, expectedPending = s.pendingSetup) },
                enabled = !s.busy && form.canContinue,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = RoundedCornerShape(10.dp)) {
                Text(stringResource(if (form.refreshOnly) R.string.mobile_setup_refresh_status else R.string.mobile_finish_setup))
            }
        }
        if (!browse) key(s.activeSession) { PageRefreshLine(s.busy) }
    }
    if (browse && form.editable) PaneFullScreenDialog(onDismiss = ::closeBrowser) {
      Surface(Modifier.fillMaxSize()) {
      Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 20.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.mobile_browse_server), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            IconButton(onClick = ::closeBrowser) {
                Icon(ImageVector.vectorResource(R.drawable.material_symbol_close), stringResource(R.string.mobile_close))
            }
        }
        val listing = s.hostDirectories
        val pull = key(s.activeSession, listing?.path) {
            val state = rememberPullToRefreshState()
            remember(state) { FilePull(state) }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
        Column(Modifier.fillMaxSize()) {
        listing?.path?.let { selectedPath ->
            Text(stringResource(R.string.mobile_computer_full_path), style = MaterialTheme.typography.labelSmall)
            Text(SpacePaths.nativeDisplay(selectedPath), style = MaterialTheme.typography.bodySmall)
        }
        TextButton(onClick = { pathDraft = SpacePaths.nativeDisplay(listing?.path.orEmpty()); editPath = !editPath }, enabled = !s.busy) {
            Text(stringResource(R.string.mobile_enter_path))
        }
        if (editPath) {
            ConnectionField(pathDraft, { pathDraft = it }, R.string.mobile_storage_location, enabled = !s.busy)
            TextButton(onClick = { model.browseHost(session, if (pathDraft == SpacePaths.nativeDisplay(listing?.path.orEmpty())) listing?.path else pathDraft); editPath = false }, enabled = !s.busy && pathDraft.isNotBlank()) {
                Text(stringResource(R.string.mobile_go_to_folder))
            }
        }
        Row {
            TextButton(onClick = { model.browseHost(session, listing?.parent) }, enabled = !s.busy) { Text(stringResource(R.string.mobile_parent_folder)) }
            TextButton(onClick = {
                listing?.path?.let { edit(location.select(it, suggestion as? PersonalSpaceSuggestion.Reserved)) }
                closeBrowser()
            }, enabled = !s.busy && !editPath && listing?.path != null) {
                Text(stringResource(R.string.mobile_select_directory))
            }
        }
        val list = rememberLazyListState()
        LaunchedEffect(listing?.path) { list.scrollToItem(0) }
        AutoListPaging(s.account?.scope to listing?.path, listing?.nextOffset, s.busy, s.hostLoadFailed,
            { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let { it >= list.layoutInfo.totalItemsCount - 4 } == true },
            { model.browseHost(session, listing?.path, true) })
        PagePullToRefreshBox(isRefreshing = s.busy && !s.hostAppending, pull = pull, reading = false,
            onRefresh = { if(!s.busy) model.browseHost(session, listing?.path) }, modifier = Modifier.weight(1f)) {
        LazyColumn(state = list, modifier = Modifier.fillMaxSize()) {
          items(listing?.entries.orEmpty(), key = { it.path }) { entry ->
            ListItem(headlineContent = { Text(entry.name) }, leadingContent = { Icon(Icons.Rounded.Folder, null) },
                modifier = Modifier.clickable(enabled = !s.busy) { model.browseHost(session, entry.path) })
        }
        item { ListPagingFooter(s.busy && s.hostAppending, s.hostLoadFailed) { model.browseHost(session, s.hostRequestedPath, s.hostAppending) } }
        }
        }
        }
        key(pull) { pull.Indicator(s.busy && !s.hostAppending) }
        }
      }
      }
    }
}

@Composable internal fun PendingPersonalSpace(s: AppModel.State, retryRole: () -> Unit, refreshSpace: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 520.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            DeviceName(s.computer, s.serverInfo)
            Text(s.account?.user?.userName.orEmpty(), style = MaterialTheme.typography.bodyMedium)
            when {
                s.currentRole == ClientAccountRole.MEMBER -> {
                    Text(stringResource(R.string.mobile_space_waiting), style = MaterialTheme.typography.titleMedium)
                    Button(onClick = refreshSpace, enabled = !s.busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.mobile_refresh))
                    }
                }
                s.roleFailed -> TextButton(onClick = retryRole, enabled = !s.busy) {
                    Text(stringResource(R.string.mobile_retry))
                }
                else -> Unit
            }
        }
        key(s.activeSession) {
            PageRefreshLine(s.busy || !s.roleFailed && s.currentRole != ClientAccountRole.MEMBER)
        }
    }
}
