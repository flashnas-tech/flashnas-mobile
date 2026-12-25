package com.hea.cli.mobile.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import com.hea.cli.mobile.ui.localization.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.hea.cli.mobile.client.ClientAccessFields
import com.hea.cli.mobile.interaction.AndroidQrCameraView
import com.hea.cli.mobile.testhost.R
import kotlinx.coroutines.launch

/** Scanner is a child sheet; closing it preserves its connection form. */
@Composable
internal fun QrScanSheet(model: AppModel, onDismiss: () -> Unit, onResult: (ClientAccessFields) -> Unit, onManual: () -> Unit) {
    val scope = rememberCoroutineScope()
    val owner = LocalLifecycleOwner.current
    val session = remember(model) { model.state.value.activeSession }
    val result by rememberUpdatedState(onResult)
    var scanning by remember { mutableStateOf(false) }
    var cameraError by remember { mutableStateOf(false) }
    var camera by remember { mutableStateOf<AndroidQrCameraView?>(null) }
    var permission by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    fun stopReading() {
        permission?.cancel()
        camera?.stop()
        camera = null
        scanning = false
        model.cancelQr()
    }
    fun dismiss() { stopReading(); onDismiss() }
    DisposableEffect(model) { onDispose { stopReading() } }
    PaneSheet(onDismiss = ::dismiss, compactHandle = true) {
        Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 24.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.mobile_scan_qr), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                IconButton(onClick = ::dismiss) { Icon(Icons.Rounded.Close, stringResource(R.string.mobile_close), Modifier.size(23.dp)) }
            }
            Box(Modifier.padding(vertical = 18.dp).size(150.dp).align(Alignment.CenterHorizontally)
                .border(3.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(15.dp)).clip(RoundedCornerShape(15.dp)), contentAlignment = Alignment.Center) {
                if (scanning) AndroidView(factory = { context ->
                    AndroidQrCameraView(context).also { view ->
                        camera = view
                        view.start(owner, onCode = { text ->
                            stopReading()
                            if (model.state.value.activeSession == session) model.parseQr(text)?.let { result(it) }
                        }, onError = { cameraError = true; scanning = false; view.stop() })
                    }
                }, modifier = Modifier.fillMaxSize().padding(3.dp), onRelease = { it.stop() })
                else Icon(ImageVector.vectorResource(R.drawable.material_symbol_scan), null, Modifier.size(72.dp), tint = MaterialTheme.colorScheme.primary)
            }
            Text(stringResource(R.string.mobile_scan_instructions), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (cameraError) Text(stringResource(R.string.mobile_camera_unavailable), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            Spacer(Modifier.height(24.dp))
            FilledTonalButton(onClick = { stopReading(); model.readQrImage { result(it) } },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = RoundedCornerShape(9.dp),
                colors = ButtonDefaults.filledTonalButtonColors(containerColor = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.primary)) {
                Icon(ImageVector.vectorResource(R.drawable.material_symbol_photos), null, Modifier.size(23.dp))
                Spacer(Modifier.width(5.dp)); Text(stringResource(R.string.mobile_scan_from_image), style = MaterialTheme.typography.bodyLarge)
            }
            TextButton(onClick = {
                stopReading()
                permission = scope.launch {
                    cameraError = false
                    scanning = try { model.requestCamera() }
                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (_: Exception) { false }
                    cameraError = !scanning
                }
            }, enabled = !scanning, modifier = Modifier.padding(top = 10.dp).fillMaxWidth().heightIn(min = 48.dp)) {
                Text(stringResource(R.string.mobile_start_scanning), style = MaterialTheme.typography.bodyLarge)
            }
            TextButton(onClick = { stopReading(); onManual() }, modifier = Modifier.padding(top = 10.dp).fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(if (isFlashNas) R.string.mobile_connection_paste else R.string.mobile_scan_manual), style = MaterialTheme.typography.bodyLarge) }
        }
    }
}
