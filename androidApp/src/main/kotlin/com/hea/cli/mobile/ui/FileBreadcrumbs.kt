package com.hea.cli.mobile.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import com.hea.cli.mobile.ui.localization.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hea.cli.mobile.testhost.R

/** Presentation of logical FS paths. Names are not URLs: never URL-decode these segments. */
@Composable
internal fun FileBreadcrumbs(s: AppModel.State, model: AppModel, devices: () -> Unit) {
    val boundary = s.fileBoundary
    val rootPath = s.navigationRoot
    val direct = boundary?.kind == com.hea.cli.mobile.client.ClientSpaceKind.DIRECT
    val rootName = fileBoundaryLabel(boundary)
    val segments = remember(rootPath, s.directory) {
        if (s.directory != rootPath && com.hea.cli.mobile.client.SpacePaths.withinDirectory(s.directory, rootPath))
            s.directory.removePrefix(rootPath + "/").split('/') else emptyList()
    }
    var expanded by remember(s.fileNavigation, s.activeSession, s.localFileSource, s.root, s.directory) { mutableStateOf(false) }
    val description = stringResource(R.string.mobile_directory_path)
    Row(Modifier.fillMaxWidth().semantics { contentDescription = description }
        .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (direct) {
            Crumb(stringResource(R.string.mobile_storage_devices), false, !s.busy, onClick = devices)
            CrumbSeparator()
        }
        if (!direct || segments.isEmpty()) Crumb(rootName, segments.isEmpty(), !s.busy,
            Modifier.widthIn(max = 140.dp)) { if(segments.isEmpty()) expanded = true else model.navigateFilePath(rootPath, s) }
        if (segments.isNotEmpty()) {
            if (!direct) CrumbSeparator()
            // Direct storage also folds the volume between the device entry and its child.
            if(direct || segments.size > 1) {
                TextButton(onClick = { expanded = true }, enabled = !s.busy,
                    modifier = Modifier.width(48.dp).heightIn(min = 48.dp).semantics { contentDescription = description },
                    contentPadding = PaddingValues(0.dp),
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant)) {
                    Text("…", style = MaterialTheme.typography.titleLarge, maxLines = 1)
                }
                CrumbSeparator()
            }
            Crumb(segments.last(), true, !s.busy, Modifier.weight(1f)) { expanded = true }
        }
    }
    if(expanded) PaneSheet(onDismiss = { expanded = false }, scrollable = false) {
        Text(description, Modifier.padding(16.dp), style = MaterialTheme.typography.titleMedium)
        if(s.navigationLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
        if(s.navigationFailed) {
            Text(stringResource(R.string.mobile_search_location_failed), Modifier.padding(horizontal = 16.dp))
            TextButton(onClick = { model.retryNavigationCatalog(s) }) { Text(stringResource(R.string.mobile_retry)) }
        }
        LazyColumn(Modifier.weight(1f, false)) {
            itemsIndexed(listOf(rootName) + segments) { index, name ->
                val path = rootPath + if(index == 0) "" else "/" + segments.take(index).joinToString("/")
                ListItem(headlineContent = { Text(name) },
                    leadingContent = { Text((index + 1).toString()) },
                    modifier = Modifier.clickable(enabled = !s.busy) {
                        expanded = false
                        if(path != s.directory) model.navigateFilePath(path, s)
                    })
            }
        }
    }
}

@Composable
private fun Crumb(label: String, current: Boolean, enabled: Boolean, modifier: Modifier = Modifier,
                  onClick: () -> Unit) {
    Box(modifier.heightIn(min = 48.dp).widthIn(min = 48.dp)
        .clickable(enabled = enabled, role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
        .padding(horizontal = 6.dp), contentAlignment = Alignment.CenterStart) {
        Text(label, textAlign = TextAlign.Start, style = MaterialTheme.typography.bodySmall,
            color = if(current) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = if(current) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun CrumbSeparator() {
    Icon(ImageVector.vectorResource(R.drawable.material_symbol_chevron), null,
        Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
}
