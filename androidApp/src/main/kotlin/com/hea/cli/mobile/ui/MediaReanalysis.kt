package com.hea.cli.mobile.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.hea.cli.mobile.ui.localization.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.hea.cli.fs.FsNode
import com.hea.cli.fs.FsNodeKind
import com.hea.cli.mobile.client.ClientMediaRules
import com.hea.cli.mobile.client.SpacePaths
import com.hea.cli.mobile.testhost.R

internal data class ReanalysisTarget(
    val name: String, val reference: String? = null, val albumId: String? = null, val folder: Boolean = false,
) {
    val title get() = when {
        folder -> R.string.mobile_reanalyze_folder
        albumId != null -> R.string.mobile_reanalyze_album
        else -> R.string.mobile_reanalyze
    }
}

internal fun reanalysisTarget(node: FsNode): ReanalysisTarget? {
    val folder = node.kind == FsNodeKind.DIRECTORY
    val mime = node.mimeType.orEmpty()
    if (!folder && (node.kind != FsNodeKind.FILE || !(ClientMediaRules.image(node.name, mime) ||
            ClientMediaRules.video(node.name, mime) || ClientMediaRules.playable(node.name, mime)))) return null
    val reference = SpacePaths.storageReference(node.path.value, node.id) ?: return null
    return ReanalysisTarget(node.name, reference = reference, folder = folder)
}

@Composable
internal fun MediaReanalysisForm(
    target: ReanalysisTarget, busy: Boolean, close: () -> Unit, submit: (String, Boolean) -> Unit,
) {
    var type by remember(target) { mutableStateOf("all") }
    var recursive by remember(target) { mutableStateOf(true) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp)) {
        Text(stringResource(target.title), style = MaterialTheme.typography.titleLarge)
        Text(target.name, Modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (target.folder || target.albumId != null) {
            val choices = buildList {
                add("all" to if (target.folder) R.string.mobile_reanalyze_all else R.string.mobile_reanalyze_album_all)
                add("images" to R.string.mobile_reanalyze_images)
                add("videos" to R.string.mobile_reanalyze_videos)
                if (target.folder) add("audio" to R.string.mobile_reanalyze_audio)
            }
            Column(Modifier.selectableGroup()) {
                for ((key, label) in choices) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .selectable(type == key, enabled = !busy, role = Role.RadioButton) { type = key }
                        .padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = type == key, onClick = null)
                        Text(stringResource(label), Modifier.padding(start = 12.dp))
                    }
                }
            }
        }
        if (target.folder) AlbumOptionSwitch(R.string.mobile_reanalyze_recursive, recursive, !busy) { recursive = it }
        Button(onClick = { submit(type, target.folder && recursive) }, enabled = !busy,
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) { Text(stringResource(R.string.mobile_reanalyze)) }
        TextButton(onClick = close, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.mobile_cancel)) }
    }
}
