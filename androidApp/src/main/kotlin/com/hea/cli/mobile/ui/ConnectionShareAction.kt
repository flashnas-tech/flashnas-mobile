package com.hea.cli.mobile.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PersistableBundle
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import com.hea.cli.mobile.ui.localization.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import com.hea.cli.mobile.client.NasSharePreview
import com.hea.cli.mobile.client.NasShareResult
import com.hea.cli.mobile.client.qrBitmap
import com.hea.cli.mobile.testhost.R
import java.net.URI
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ConnectionShareAction(model: AppModel) {
    var open by remember { mutableStateOf(false) }
    TextButton(onClick = { open = true }) { Text(stringResource(R.string.mobile_share_connection)) }
    if (!open) return
    ConnectionShareDialog(model::prepareConnectionShare, model::exportConnectionQr) { open = false }
}

@Composable
internal fun ConnectionShareDialog(
    prepare: suspend () -> NasShareResult,
    export: suspend (android.graphics.Bitmap, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var request by remember { mutableIntStateOf(0) }
    var result by remember(request) { mutableStateOf<NasShareResult?>(null) }
    var failed by remember(request) { mutableStateOf(false) }
    var acceptedOld by remember(request) { mutableStateOf(false) }
    LaunchedEffect(request) {
        try { result = prepare() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
    }
    PaneDialog(onDismiss, maxWidth = 372.dp) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.mobile_share_connection), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                IconButton(onClick = onDismiss) {
                    Icon(ImageVector.vectorResource(R.drawable.material_symbol_close), stringResource(R.string.mobile_close))
                }
            }
            val current = result
            when {
                current != null -> key(current.preview) {
                    val preview = current.preview
                    Text(preview.serverName, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                    if (current.stale) {
                        Text(stringResource(R.string.mobile_share_stale, DateFormat.getDateTimeInstance(DateFormat.DEFAULT, DateFormat.DEFAULT, appLocale()).format(Date(preview.observedAt))),
                            style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
                        TextButton(onClick = { request++ }) { Text(stringResource(R.string.mobile_retry)) }
                    }
                    if (current.stale && !acceptedOld) {
                        ShareAddresses(preview)
                        Button(onClick = { acceptedOld = true }, colors = productButtonColors()) {
                            Text(stringResource(R.string.mobile_share_use_saved))
                        }
                    } else {
                        SharePreview(preview, export)
                    }
                }
                failed -> {
                    Text(stringResource(R.string.mobile_share_missing), textAlign = TextAlign.Center)
                    TextButton(onClick = { request++ }) { Text(stringResource(R.string.mobile_retry)) }
                }
                else -> {
                    ShareLoading()
                    Text(stringResource(R.string.mobile_loading_data), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

@Composable
private fun ShareLoading() {
    Box(Modifier.widthIn(max = 220.dp).fillMaxWidth().aspectRatio(1f), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(Modifier.size(26.dp), strokeWidth = 2.dp)
    }
}

@Composable
private fun ShareAddresses(preview: NasSharePreview) {
    var expanded by remember(preview) { mutableStateOf(false) }
    val count = preview.addresses.size
    val label = listOfNotNull(
        if (count > 0) stringResource(R.string.mobile_connection_addresses) + " · $count" else null,
        if (preview.hasTailcat) "Tailcat" else null,
    ).joinToString(" · ")
    if (count == 0) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        return
    }
    TextButton(onClick = { expanded = !expanded }, modifier = Modifier.heightIn(min = 48.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge)
        Spacer(Modifier.width(4.dp))
        Icon(ImageVector.vectorResource(R.drawable.material_symbol_chevron), null,
            Modifier.size(16.dp).rotate(if (expanded) -90f else 90f))
    }
    if (expanded) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            preview.addresses.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
        }
    }
}

@Composable
private fun SharePreview(preview: NasSharePreview, export: suspend (android.graphics.Bitmap, Boolean) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var bitmap by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var ready by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    var exportMessage by remember { mutableIntStateOf(0) }
    LaunchedEffect(preview) {
        bitmap = withContext(Dispatchers.Default) { preview.qrBitmap() }
        ready = true
    }
    val image = bitmap
    when {
        image != null -> Image(image.asImageBitmap(), stringResource(R.string.mobile_share_qr),
            Modifier.widthIn(max = 220.dp).fillMaxWidth().aspectRatio(1f), filterQuality = FilterQuality.None)
        !ready -> ShareLoading()
        else -> Text(stringResource(R.string.mobile_share_qr_long), textAlign = TextAlign.Center)
    }
    if (image != null) Text(stringResource(R.string.mobile_share_scan, stringResource(R.string.app_name)),
        style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
    ShareAddresses(preview)
    Text(stringResource(R.string.mobile_share_private), color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
    CopyLinkButton(preview)
    if (image != null) {
        fun exportImage(save: Boolean) {
            exporting = true
            exportMessage = 0
            scope.launch {
                try {
                    export(image, save)
                    if (save) exportMessage = R.string.mobile_saved_to_album
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { exportMessage = R.string.mobile_failed }
                finally { exporting = false }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            TextButton(enabled = !exporting, modifier = Modifier.weight(1f), onClick = { exportImage(true) }) {
                val saveLabel = stringResource(R.string.mobile_save_photo)
                Text(stringResource(R.string.mobile_share_save), Modifier.clearAndSetSemantics { contentDescription = saveLabel },
                    textAlign = TextAlign.Center)
            }
            TextButton(enabled = !exporting, modifier = Modifier.weight(1f), onClick = { exportImage(false) }) {
                Text(stringResource(R.string.mobile_share), textAlign = TextAlign.Center)
            }
        }
        if (exportMessage != 0) {
            val message = if (exportMessage == R.string.mobile_saved_to_album)
                stringResource(exportMessage, context.applicationInfo.loadLabel(context.packageManager))
            else stringResource(exportMessage)
            Text(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
    }
}

private fun Context.copyPrivateLink(label: String, value: String) {
    val clip = ClipData.newPlainText(label, value)
    clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
    getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
}

@Composable
private fun CopyLinkButton(preview: NasSharePreview) {
    val context = LocalContext.current
    val label = stringResource(R.string.app_name)
    var feedback by remember { mutableIntStateOf(0) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt) {
        if (attempt > 0) { delay(2000); feedback = 0 }
    }
    Button(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { liveRegion = LiveRegionMode.Polite },
        shape = RoundedCornerShape(10.dp), colors = productButtonColors(), onClick = {
            feedback = try {
                context.copyPrivateLink(label, preview.linkForExport())
                R.string.mobile_share_copied
            } catch (_: RuntimeException) { R.string.mobile_share_copy_failed }
            attempt++
        }) {
        if (feedback == R.string.mobile_share_copied) {
            Icon(ImageVector.vectorResource(R.drawable.material_symbol_check), null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(stringResource(if (feedback == 0) R.string.mobile_share_copy else feedback), textAlign = TextAlign.Center)
    }
}

@Composable
internal fun ConnectionAddressesAction(model: AppModel, networkGeneration: String?) {
    var open by remember { mutableStateOf(false) }
    TextButton(onClick = { open = true }) { Text(stringResource(R.string.mobile_view_saved_addresses)) }
    if (!open) return
    var addresses by remember { mutableStateOf<com.hea.cli.mobile.client.NasAddresses?>(null) }
    var failed by remember { mutableStateOf(false) }
    var request by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(true) }
    LaunchedEffect(request, networkGeneration) {
        busy = true
        failed = false
        try {
            if (addresses == null) {
                val saved = try { model.connectionAddresses(false) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { null }
                ensureActive()
                addresses = saved
            }
            val fresh = model.connectionAddresses(true)
            ensureActive()
            addresses = fresh
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { ensureActive(); failed = true }
        finally { if (isActive) busy = false }
    }
    PaneDialog({ open = false }) {
        Text(stringResource(R.string.mobile_saved_addresses), style = MaterialTheme.typography.titleLarge)
        val saved = addresses
        if (!saved?.lanUrls.isNullOrEmpty()) {
            Text(stringResource(R.string.mobile_lan_addresses), style = MaterialTheme.typography.titleMedium)
            saved?.lanUrls?.forEach { address -> key(address) { SavedAddressRow(address) } }
            Text(stringResource(R.string.mobile_lan_only_hint), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (!saved?.publicUrls.isNullOrEmpty()) {
            Text(stringResource(R.string.mobile_public_addresses), style = MaterialTheme.typography.titleMedium)
            saved?.publicUrls?.forEach { address -> key(address) { SavedAddressRow(address) } }
        }
        val empty = saved?.urls.isNullOrEmpty()
        when {
            failed -> Text(stringResource(if (empty) R.string.mobile_addresses_failed else R.string.mobile_addresses_stale))
            busy && empty -> Text(stringResource(R.string.mobile_loading_data))
            empty -> Text(stringResource(R.string.mobile_addresses_empty))
        }
        TextButton(enabled = !busy, onClick = { request++ }) { Text(stringResource(R.string.mobile_refresh)) }
    }
}

/** Rendering or refreshing a row never dispatches a browser or clipboard operation. */
internal class SavedAddressActions(
    private val address: String,
    private val launchBrowser: (String) -> Unit,
    private val copyText: (String) -> Unit,
) {
    fun open(): Boolean {
        val uri = try { URI.create(address) } catch (_: IllegalArgumentException) { return false }
        if (!(uri.scheme.equals("http", true) || uri.scheme.equals("https", true)) ||
            uri.host.isNullOrBlank() || uri.rawUserInfo != null || uri.rawAuthority.endsWith(':') ||
            (uri.port != -1 && uri.port !in 1..65535)) return false
        return dispatch(launchBrowser)
    }

    fun copy(): Boolean = dispatch(copyText)

    private fun dispatch(action: (String) -> Unit): Boolean = try {
        action(address)
        true
    } catch (_: RuntimeException) { false }
}

@Composable
private fun SavedAddressRow(address: String) {
    val context = LocalContext.current
    val label = stringResource(R.string.app_name)
    val openFailed = stringResource(R.string.mobile_failed)
    val copyFailed = stringResource(R.string.mobile_share_copy_failed)
    val actions = remember(address, context, label) {
        SavedAddressActions(address,
            launchBrowser = { url ->
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
            },
            copyText = { value -> context.copyPrivateLink(label, value) })
    }
    var copied by remember(address) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) { delay(2000); copied = false }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f).heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClickLabel = stringResource(R.string.mobile_open_file)) {
                if (!actions.open()) Toast.makeText(context, openFailed, Toast.LENGTH_SHORT).show()
            }, contentAlignment = Alignment.CenterStart) {
            Text(address, softWrap = true, color = MaterialTheme.colorScheme.primary,
                textDecoration = TextDecoration.Underline,
                style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Ltr))
        }
        IconButton(onClick = {
            copied = actions.copy()
            if (!copied) Toast.makeText(context, copyFailed, Toast.LENGTH_SHORT).show()
        }, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
            val action = stringResource(if (copied) R.string.mobile_share_copied else R.string.mobile_share_copy)
            Icon(if (copied) ImageVector.vectorResource(R.drawable.material_symbol_check) else Icons.Rounded.ContentCopy,
                "$action · $address", tint = MaterialTheme.colorScheme.primary)
        }
    }
}
