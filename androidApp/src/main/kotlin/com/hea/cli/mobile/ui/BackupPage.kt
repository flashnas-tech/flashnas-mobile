package com.hea.cli.mobile.ui

import com.hea.cli.common.routing.hasNoNetwork

import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import com.hea.cli.mobile.ui.localization.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hea.cli.mobile.backup.*
import com.hea.cli.mobile.task.*
import com.hea.cli.mobile.testhost.R

/** R21 compact settings; selecting source albums is a sheet, never a giant inline form. */
@Composable internal fun BackupPage(s: AppModel.State, model: AppModel, records: () -> Unit) {
    var permissionRevision by remember { mutableIntStateOf(0) }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) { permissionRevision++ }
    val photoAccess = remember(permissionRevision) { model.photoAccess() }
    val requestPhotos = photoPermissionAction(model) { permissionRevision++ }
    var path by rememberSaveable(s.backupRoot, s.suggestedRoot) { mutableStateOf(s.backupRoot ?: s.suggestedRoot) }
    var selected by remember(s.activeSession, s.backupProfile, s.policy) { mutableStateOf(s.policy?.sources?.filterIsInstance<BackupSource.MediaAlbum>()?.map { it.albumId }?.toSet() ?: emptySet()) }
    var wifi by remember(s.policy) { mutableStateOf(s.policy?.conditions?.network != NetworkRequirement.ANY) }
    val automatic = s.policy?.enabled == true && s.policy.conditions.triggers.any { it != BackupTrigger.MANUAL }
    var sourcePurpose by remember(s.activeSession,s.backupProfile) { mutableStateOf("settings") }
    var charging by remember(s.policy) { mutableStateOf(s.policy?.conditions?.chargingOnly == true) }
    var tags by rememberSaveable { mutableStateOf(false) }
    var newTag by rememberSaveable { mutableStateOf("") }
    var albums by remember(s.activeSession, s.backupProfile) { mutableStateOf(false) }
    var sourceDraft by remember(s.activeSession, s.backupProfile) { mutableStateOf(emptySet<String>()) }
    var location by rememberSaveable { mutableStateOf(false) }
    val settings = PhotoBackupSettings(selected, wifi, automatic, charging)
    val profileTasks = remember(s.tasks, s.backupProfile) { s.tasks.filter { record ->
        val id = when(val payload = record.request.payload) { is TaskPayload.Backup -> payload.policyId; is TaskPayload.AlbumMetadataBackup -> payload.policyId; else -> null }
        id == (s.backupProfile?.policyId ?: "phone-photos")
    } }
    val progress = remember(profileTasks) { BackupProgress.from(profileTasks) }
    val presentation = backupPresentation(profileTasks, s.backupScanning)
    fun save(value: PhotoBackupSettings) { if (s.backupReady && !s.backupTagRequired && value.albums.isNotEmpty()) model.saveBackup(path, value) }
    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            BackupQuantitySummary(progress, s.tasksLoaded, s.backupScanning, profileTasks, s.network?.hasNoNetwork() == true)
            BackupGroup {
                BackupRow(ImageVector.vectorResource(R.drawable.material_symbol_files), R.string.mobile_backup_target, com.hea.cli.mobile.client.SpacePaths.relativeDisplay(path), { location = true })
                BackupRow(ImageVector.vectorResource(R.drawable.material_symbol_doc), R.string.mobile_backup_tag,
                    if(s.backupTagRequired) stringResource(R.string.mobile_choose_backup_tag) else s.backupProfile?.tag?.takeUnless { it == DEFAULT_BACKUP_TAG } ?: stringResource(R.string.mobile_default),
                    { if(!s.busy) { tags = true; model.backupTags() } })
            }
            BackupGroup {
                BackupToggle(ImageVector.vectorResource(R.drawable.material_symbol_cloud), R.string.mobile_auto_backup, automatic, s.backupReady && !s.backupTagRequired && !s.busy) {
                    if(it && selected.isEmpty()) {sourcePurpose="enable";sourceDraft=emptySet();albums=true;model.photoSources()}
                    else save(settings.copy(automatic=it))
                }
                BackupRow(ImageVector.vectorResource(R.drawable.material_symbol_photos), R.string.mobile_photo_sources,
                    if(selected.isEmpty()) stringResource(R.string.mobile_choose_albums) else stringResource(R.string.mobile_selected_albums, selected.size),
                    { if(s.backupReady && !s.backupTagRequired && !s.busy) { sourcePurpose="settings"; sourceDraft = selected.toSet(); albums = true; model.photoSources() } })
                BackupRow(ImageVector.vectorResource(R.drawable.material_symbol_photos), R.string.mobile_photo_permission,
                    stringResource(if(photoAccess.full) R.string.mobile_backup_access_full else if(photoAccess.denied) R.string.mobile_permission_denied else R.string.mobile_permission_selected),requestPhotos)
                BackupToggle(ImageVector.vectorResource(R.drawable.material_symbol_wifi), R.string.mobile_wifi_only, wifi, s.backupReady && !s.backupTagRequired && !s.busy) {
                    wifi = it; save(settings.copy(wifiOnly = it))
                }
                BackupToggle(ImageVector.vectorResource(R.drawable.material_symbol_battery), R.string.mobile_charging_only, charging, s.backupReady && !s.backupTagRequired && !s.busy) {
                    charging = it; save(settings.copy(chargingOnly = it))
                }
            }
            if(s.limited) Text(stringResource(R.string.mobile_limited_photos), style = MaterialTheme.typography.bodySmall)
            if(!s.backupReady && !s.busy) TextButton(onClick = model::backupSettings) { Text(stringResource(R.string.mobile_retry)) }

        }
        Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { when { presentation.active -> model.backupTasks("pause"); presentation.paused -> model.backupTasks("resume"); else -> if(selected.isEmpty()) {sourcePurpose="now";sourceDraft=emptySet();albums=true;model.photoSources()} else model.saveAndBackup(path, settings) } }, enabled = s.backupReady && !s.backupTagRequired && !s.busy,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp), shape = MaterialTheme.shapes.medium) { Text(stringResource(when { presentation.active -> R.string.mobile_pause; presentation.paused -> R.string.mobile_resume; else -> R.string.mobile_backup_now })) }
        }
    }
    if (!tags && !albums && !location) key(s.activeSession) { PageRefreshLine(s.busy) }
    }
    if(tags) PaneDialog({ if(!s.busy) tags = false }) {
        Text(stringResource(R.string.mobile_backup_tag), style = MaterialTheme.typography.titleMedium)
        Box(Modifier.fillMaxWidth().height(4.dp)) { key(s.activeSession) { PageRefreshLine(s.busy) } }
        Column(Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState())) {
            for((tag, root) in s.backupTags) TextButton(enabled = !s.busy, onClick = { tags = false; model.selectBackupTag(tag) }) {
                Column(Modifier.fillMaxWidth()) {
                    Text(if(tag == DEFAULT_BACKUP_TAG) stringResource(R.string.mobile_default) else tag)
                    Text(root.value, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        OutlinedTextField(newTag, { newTag = it.take(MAX_BACKUP_TAG_LENGTH) }, label = { Text(stringResource(R.string.mobile_new_backup_tag)) }, singleLine = true)
        val validTag = runCatching { normalizeBackupTag(newTag) }.isSuccess
        Button(enabled = !s.busy && validTag, onClick = { tags = false; model.selectBackupTag(newTag); newTag = "" }) {
            Text(stringResource(R.string.mobile_use_backup_tag))
        }
    }
    if(location) PaneDialog({ location = false }) {
        Text(stringResource(R.string.mobile_backup_target), style = MaterialTheme.typography.titleMedium)
        if(s.backupRoot != null) Text(com.hea.cli.mobile.client.SpacePaths.relativeDisplay(path), style = MaterialTheme.typography.bodyMedium)
        else OutlinedTextField(path, { path = it }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Text(stringResource(R.string.mobile_backup_target_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(onClick = { location = false }) { Text(stringResource(R.string.mobile_confirm)) }
    }
    if(albums) PaneSheet(onDismiss = { albums = false; sourceDraft = emptySet() }, scrollable = false, compactHandle = true) {
        Text(stringResource(R.string.mobile_photo_sources), Modifier.padding(16.dp), style = MaterialTheme.typography.titleMedium)
        Box(Modifier.fillMaxWidth().height(4.dp)) { key(s.activeSession) { PageRefreshLine(s.busy) } }
        if(!s.busy && s.localAlbums.isEmpty()) Text(stringResource(R.string.mobile_no_source_albums),Modifier.padding(16.dp))
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
            items(s.localAlbums, key = { it.id }) { album ->
                ListItem(headlineContent = { Text(album.name) }, supportingContent = { Text(stringResource(R.string.mobile_media_count, album.imageCount, album.videoCount)) },
                    leadingContent = { Icon(ImageVector.vectorResource(R.drawable.material_symbol_photos), null) },
                    trailingContent = { Checkbox(album.id in sourceDraft, { checked -> sourceDraft = if(checked) sourceDraft + album.id else sourceDraft - album.id }, enabled = !s.busy) },
                    modifier = Modifier.clickable(enabled = !s.busy) { sourceDraft = if(album.id in sourceDraft) sourceDraft - album.id else sourceDraft + album.id })
            }
        }
        Button(onClick = {
            if(s.backupReady && !s.backupTagRequired && !s.busy && sourceDraft.isNotEmpty()) {
                val confirmed = sourceDraft.toSet()
                val purpose=sourcePurpose
                val confirmedSettings = settings.copy(albums=confirmed,automatic=automatic || purpose=="enable")
                val saved = { albums=false;sourceDraft=emptySet() }
                if(purpose=="now") model.saveAndBackup(path,confirmedSettings,onSaved=saved)
                else model.saveBackup(path,confirmedSettings,onSaved=saved)
            }
        }, enabled = s.backupReady && !s.backupTagRequired && !s.busy && sourceDraft.isNotEmpty(), modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            Text(stringResource(R.string.mobile_confirm))
        }
    }
}
@Composable private fun BackupGroup(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth(), content = content)
}
@Composable private fun BackupRow(icon: ImageVector, label: Int, value: String, action: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().then(if(action != null) Modifier.clickable(onClick = action) else Modifier)
        .heightIn(min = 56.dp).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(icon, null, Modifier.size(22.dp))
        Column(Modifier.weight(1f)) {
            Text(stringResource(label), style = MaterialTheme.typography.bodyLarge)
            Text(value, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if(action != null) Icon(ImageVector.vectorResource(if(label == R.string.mobile_backup_target) R.drawable.material_symbol_info else R.drawable.material_symbol_chevron), null, Modifier.size(18.dp))
    }
}
@Composable private fun BackupToggle(icon: ImageVector, label: Int, checked: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(icon, null, Modifier.size(22.dp))
        Text(stringResource(label), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Switch(checked, change, enabled = enabled)
    }
}

/** Quantity slots exist from the first frame; transient scanning is not a new row. */
@Composable internal fun BackupQuantitySummary(progress: BackupProgress, loaded: Boolean, scanning: Boolean, records: List<TaskRecord>, noNetwork: Boolean = false) {
    val remaining = if (loaded && !scanning) (progress.total - progress.completed).toString() else "—"
    val status = when {
        noNetwork && progress.running == 0 -> stringResource(R.string.mobile_network_unavailable)
        progress.failed > 0 -> stringResource(com.hea.cli.mobile.shared.R.string.hea_backup_failed_count, progress.failed)
        records.any { it.state == TaskState.WAITING_AUTHENTICATION || it.state == TaskState.WAITING_PERMISSION } -> stringResource(R.string.mobile_backup_waiting_access)
        backupWaitingForNetwork(progress.running, records.any { it.state == TaskState.WAITING_NETWORK }) -> stringResource(R.string.mobile_backup_waiting_network)
        records.any { it.state == TaskState.PAUSED } -> stringResource(R.string.mobile_paused)
        else -> ""
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            listOf(com.hea.cli.mobile.shared.R.string.hea_backup_completed_label to if(loaded) progress.completed.toString() else "—",
                com.hea.cli.mobile.shared.R.string.hea_backup_remaining_label to remaining).forEach { (label, number) ->
                Column(Modifier.weight(1f)) {
                    Text(stringResource(label), style = MaterialTheme.typography.bodySmall)
                    Text(number, style = MaterialTheme.typography.headlineSmall.copy(fontFeatureSettings = "tnum"))
                }
            }
        }
        // Reserve only the height required by the localized statuses at this width/font scale.
        // Invisible measuring text is excluded from accessibility, not clipped to a pixel height.
        Box(Modifier.fillMaxWidth()) {
            listOf(stringResource(com.hea.cli.mobile.shared.R.string.hea_backup_failed_count, Int.MAX_VALUE),
                stringResource(R.string.mobile_backup_waiting_access), stringResource(R.string.mobile_backup_waiting_network),
                stringResource(R.string.mobile_network_unavailable),
                stringResource(R.string.mobile_paused)).forEach { candidate ->
                Text(candidate, Modifier.fillMaxWidth().alpha(0f).clearAndSetSemantics {}, style = MaterialTheme.typography.bodySmall)
            }
            Text(status, Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodySmall,
                color = if(progress.failed > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
