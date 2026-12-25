package com.hea.cli.mobile.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable internal fun AlbumInformationSheet(album: ClientAlbum, state: AppModel.State, model: AppModel, close: () -> Unit) {
    var location by remember(album.id, album.uploadDirectory, state.activeSession) { mutableStateOf<ClientFileLocation?>(null) }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    LaunchedEffect(album.id, album.uploadDirectory, state.activeSession, revision) {
        location=null; loading=true; failed=false
        try {
            state.activeSession?.let { session ->
                val receipt=model.readLocationCatalog(session)
                location=receipt.catalog?.let { ClientAlbumPresentation.uploadLocation(album.uploadDirectory,it) }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed=true }
        finally { loading=false }
    }
    PaneSheet(close, compactHandle=true) {
        Column(Modifier.fillMaxWidth().padding(start=24.dp,end=24.dp,bottom=24.dp)) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                Text(stringResource(R.string.mobile_album_info),Modifier.weight(1f),style=MaterialTheme.typography.titleLarge)
                IconButton(onClick=close) { Icon(ImageVector.vectorResource(R.drawable.material_symbol_close),stringResource(R.string.mobile_close)) }
            }
            FileDetailProperty(R.string.mobile_name,album.name)
            if (album.collections.isNotEmpty()) FileDetailProperty(R.string.mobile_collection_info, album.collections.joinToString("\n") { it.name })
            FileDetailProperty(R.string.mobile_album_content,if(album.count>=0) stringResource(R.string.mobile_items_count,album.count) else "—")
            FileDetailProperty(R.string.mobile_album_upload_location,if(failed) stringResource(R.string.mobile_page_failed) else fileLocationLabel(location))
            AlbumOptionSwitch(R.string.mobile_album_show_in_all, album.showInAll,
                !state.busy && !state.localFileSource && !state.needsPassword) { model.setAlbumVisibility(album, it) }
            if(loading) CircularProgressIndicator(Modifier.size(18.dp),strokeWidth=2.dp)
            if(failed) TextButton(onClick={revision++}) { Text(stringResource(R.string.mobile_retry)) }
        }
    }
}

@Composable internal fun AlbumOptionSwitch(label: Int, checked: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, enabled = enabled,
        role = androidx.compose.ui.semantics.Role.Switch, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(label), Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable internal fun FolderAlbumSheet(name: String, state: AppModel.State, model: AppModel, close: () -> Unit,
    submit: (Boolean, Boolean, Boolean, String?, Boolean) -> Unit) {
    val busy = state.busy
    var choices by remember(state.activeSession) { mutableStateOf<List<ClientCollection>?>(null) }
    var target by remember { mutableStateOf<ClientCollection?>(null) }
    var future by remember { mutableStateOf(true) }
    var choosing by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf<String?>(null) }
    var submitting by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf(AlbumCollections.create()) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(state.activeSession) {
        try { val result = model.collectionApi(state.activeSession).library(1)
            choices = result.collections.takeIf { result.supported }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
    }
    var merged by remember { mutableStateOf(true) }
    var track by remember { mutableStateOf(true) }
    var show by remember { mutableStateOf(true) }
    PaneSheet(close, compactHandle = true) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp)) {
            Text(name, style = MaterialTheme.typography.titleLarge)
            for ((value, label) in listOf(true to R.string.mobile_album_merge, false to R.string.mobile_album_split)) {
                Row(Modifier.fillMaxWidth().selectable(merged == value, enabled = !busy,
                    role = androidx.compose.ui.semantics.Role.RadioButton, onClick = { merged = value }).padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = merged == value, onClick = null)
                    Text(stringResource(label), Modifier.padding(start = 12.dp))
                }
            }
            AlbumOptionSwitch(R.string.mobile_album_auto_track, track, !busy) { track = it }
            AlbumOptionSwitch(R.string.mobile_album_show_in_all, show, !busy) { show = it }
            choices?.let { items ->
                Box {
                    TextButton(onClick = { choosing = true }, enabled = !busy && !submitting) {
                        Text(target?.name ?: stringResource(if (newName == null) R.string.mobile_collection_no_target else R.string.mobile_collection_create_here))
                    }
                    DropdownMenu(choosing, { choosing = false }) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.mobile_collection_no_target)) },
                            onClick = { choosing = false; target = null; newName = null })
                        DropdownMenuItem(text = { Text(stringResource(R.string.mobile_new_collection)) },
                            onClick = { choosing = false; target = null; newName = name })
                        items.forEach { item -> DropdownMenuItem(text = { Text(item.name) },
                            onClick = { choosing = false; target = item; newName = null }) }
                    }
                }
                newName?.let { text -> OutlinedTextField(text, { newName = it }, singleLine = true,
                    enabled = !busy && !submitting, label = { Text(stringResource(R.string.mobile_collection_name)) }) }
                if (!merged && track && (target != null || newName != null))
                    AlbumOptionSwitch(R.string.mobile_collection_add_future, future, !busy && !submitting) { future = it }
            }
            if (failed) Text(stringResource(R.string.mobile_failed), color = MaterialTheme.colorScheme.error)
            Button(onClick = {
                val input = newName
                if (input == null) submit(merged, track, show, target?.id, future)
                else scope.launch {
                    submitting = true; failed = false
                    try {
                        val created = model.collectionApi(state.activeSession).saveCollection(draft.renamed(input))
                        target = created; newName = null
                        submit(merged, track, show, created.id, future)
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { failed = true }
                    finally { submitting = false }
                }
            }, enabled = !busy && !submitting && newName?.isBlank() != true,
                modifier = Modifier.align(Alignment.End)) { Text(stringResource(R.string.mobile_folder_album)) }
        }
    }
}
