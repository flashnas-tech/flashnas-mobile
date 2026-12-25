package com.hea.cli.mobile.ui

import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import com.hea.cli.mobile.ui.localization.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hea.cli.fs.FsNode
import com.hea.cli.mobile.client.ClientSpaceKind
import com.hea.cli.mobile.client.ClientPathDisplay
import com.hea.cli.mobile.client.ClientFileLocation
import com.hea.cli.mobile.testhost.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** One visible object, shared by preview and its details. Never an account-wide catalog cache. */
internal class FileLocationPresentation {
    var receipt by mutableStateOf<AppModel.FileLocationReceipt?>(null)
    var loading by mutableStateOf(true)
    var failed by mutableStateOf(false)
    var revision by mutableIntStateOf(0)
    var active = true
}

@Composable internal fun rememberFileLocation(node: FsNode?, state: AppModel.State, model: AppModel): FileLocationPresentation {
    val local = state.cachedSession || state.offlineBrowsing
    val result = remember(node?.id, node?.path, state.activeSession, local, state.authenticationNavigation, state.needsPassword, state.directory) {
        FileLocationPresentation()
    }
    DisposableEffect(result) { onDispose { result.active = false } }
    LaunchedEffect(result, result.revision) {
        result.receipt = null; result.failed = false; result.loading = true
        if (node == null || state.activeSession == null || state.needsPassword) { result.loading = false; return@LaunchedEffect }
        try {
            val receipt = model.fileLocation(node, state.activeSession)
            currentCoroutineContext().ensureActive()
            if (result.active) result.receipt = receipt
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { if (result.active) result.failed = true }
        finally { if (result.active) result.loading = false }
    }
    return result
}

@Composable internal fun fileLocationLabel(location: ClientFileLocation?): String = location?.let {
    val root = when (it.kind) {
        ClientSpaceKind.PERSONAL -> stringResource(R.string.mobile_personal_space)
        ClientSpaceKind.PUBLIC -> stringResource(R.string.mobile_public_space)
        ClientSpaceKind.DIRECT -> it.spaceName
    }
    ClientPathDisplay.location(it, root)
} ?: "—"

@Composable internal fun fileBoundaryLabel(target: com.hea.cli.mobile.client.ClientAuthorizedPath?, descendants: List<String> = emptyList()): String {
    if(target == null) return "—"
    val scope = when(target.kind) {
        ClientSpaceKind.PERSONAL -> stringResource(R.string.mobile_personal_space)
        ClientSpaceKind.PUBLIC -> stringResource(R.string.mobile_public_space)
        ClientSpaceKind.DIRECT -> target.spaceName
    }
    return ClientPathDisplay.boundary(target, scope, descendants)
}

@Composable internal fun FileLocationField(value: FileLocationPresentation, label: Int = R.string.mobile_directory_path, aligned: Boolean = false, preview: Boolean = false) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val name = fileLocationLabel(value.receipt?.location)
        val display=if(value.failed) stringResource(R.string.mobile_page_failed) else name
        if (preview) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(label), style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (value.loading) {
                    val loading = stringResource(R.string.mobile_loading_data)
                    CircularProgressIndicator(Modifier.size(14.dp).semantics { contentDescription = loading },
                        strokeWidth = 2.dp)
                }
            }
            ExpandableDetailText(if (value.loading) " " else display, MaterialTheme.typography.bodyMedium, minLines = 2)
        } else if (aligned) {
            val style = MaterialTheme.typography.bodySmall
            // Mixed scripts can use a taller fallback font, even on one line.
            val lineHeight = with(LocalDensity.current) { maxOf(18.dp, 20.sp.toDp()) }
            Row(
                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(label), style = style, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Box(Modifier.weight(1f).heightIn(min = lineHeight), contentAlignment = Alignment.CenterEnd) {
                    when {
                        value.loading -> {
                            val loading = stringResource(R.string.mobile_loading_data)
                            CircularProgressIndicator(Modifier.size(16.dp).semantics { contentDescription = loading }, strokeWidth = 2.dp)
                        }
                        else -> Text(display, style = style, textAlign = androidx.compose.ui.text.style.TextAlign.End)
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        } else {
            Text(stringResource(label) + ": " + display)
            if (value.loading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        }
        if (value.failed) TextButton(onClick = { value.receipt = null; value.failed = false; value.loading = true; value.revision++ }) {
            Text(stringResource(R.string.mobile_retry))
        }
    }
}

/** Reserve the second path line before lookup finishes. Only a deliberate tap grows it. */
@Composable internal fun ExpandableDetailText(value: String, style: TextStyle, minLines: Int = 1) {
    var expanded by remember(value) { mutableStateOf(false) }
    var overflows by remember(value) { mutableStateOf(false) }
    val canToggle = expanded || overflows
    Row(Modifier.fillMaxWidth().then(if (canToggle) Modifier.clickable { expanded = !expanded } else Modifier),
        verticalAlignment = Alignment.CenterVertically) {
        Text(value, Modifier.weight(1f), style = style, minLines = minLines,
            maxLines = if (expanded) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis,
            onTextLayout = { if (!expanded) overflows = it.hasVisualOverflow })
        // Keep the same measure width when collapsed, even as a very long path arrives.
        Box(Modifier.width(22.dp), contentAlignment = Alignment.CenterEnd) {
            if (canToggle) Icon(ImageVector.vectorResource(R.drawable.material_symbol_chevron),
                null, Modifier.size(18.dp).rotate(if (expanded) -90f else 90f),
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
