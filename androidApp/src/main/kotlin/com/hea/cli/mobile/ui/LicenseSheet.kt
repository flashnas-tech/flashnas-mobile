package com.hea.cli.mobile.ui

import android.os.SystemClock
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.layout.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import com.hea.cli.mobile.ui.localization.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.hea.cli.common.session.AccountSession
import com.hea.cli.mobile.client.*
import com.hea.cli.mobile.testhost.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun TrialInfoDialog(days: Int?, dismiss: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.mobile_trial_info)) },
        text = { Text(if (days == null) stringResource(R.string.mobile_trial_personal_folder_unspecified)
            else stringResource(R.string.mobile_trial_personal_folder, days)) },
        confirmButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.mobile_close)) } })
}

@Composable
internal fun LicenseSheet(model: AppModel, session: AccountSession, dismiss: () -> Unit) {
    var controller by remember { mutableStateOf<ServerLicenseController?>(null) }
    var status by remember { mutableStateOf<ClientLicenseStatus?>(null) }
    var operation by remember { mutableStateOf<ClientLicenseOperation?>(null) }
    var busy by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    var invalidCertificate by remember { mutableStateOf(false) }
    var code by remember { mutableStateOf("") }
    var receivedAt by remember(session) { mutableLongStateOf(0L) }
    var elapsed by remember(session) { mutableLongStateOf(0L) }
    val scope = rememberCoroutineScope()
    suspend fun update(action: suspend (ServerLicenseController) -> ClientLicenseStatus) {
        busy = true; failed = false; invalidCertificate = false
        try {
            val owner = controller ?: model.openLicensing(session).also { controller = it }
            val response = action(owner)
            receivedAt = SystemClock.elapsedRealtime()
            elapsed = 0L
            status = response; operation = owner.operation
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) {
            failed = true
            operation = controller?.operation
        }
        finally { busy = false }
    }
    val resolver = LocalContext.current.contentResolver
    val pickCertificate = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null || busy) return@rememberLauncherForActivityResult
        scope.launch {
            update { owner ->
                val original = try {
                    withContext(Dispatchers.IO) {
                        requireNotNull(resolver.openInputStream(uri)).use { input ->
                            val bytes = ByteArray(16 * 1024 + 1)
                            var size = 0
                            while (size < bytes.size) {
                                val count = input.read(bytes, size, bytes.size - size)
                                if (count < 0) break
                                require(count > 0)
                                size += count
                            }
                            require(size in 1 until bytes.size)
                            bytes.decodeToString(0, size, throwOnInvalidSequence = true)
                        }
                    }
                } catch (error: CancellationException) { throw error }
                catch (error: Exception) { invalidCertificate = true; throw error }
                if (!owner.acceptsActivationFile(original)) {
                    invalidCertificate = true
                    throw ClientException("invalid_params")
                }
                owner.submit(original)
            }
        }
    }
    LaunchedEffect(session) { update { it.load() } }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, status, receivedAt) {
        val current = status ?: return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                elapsed = SystemClock.elapsedRealtime() - receivedAt
                val display = current.presentation(elapsed)
                if (display.phase != ClientLicensePhase.TRIAL) break
                val remaining = (display.until ?: break) - current.observedAt - elapsed
                delay(remaining.coerceIn(1L, 30_000L))
            }
        }
    }
    PaneSheet(dismiss, compactHandle = true) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row {
                Text(stringResource(R.string.mobile_license_title), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                IconButton(onClick = dismiss) { Icon(ImageVector.vectorResource(R.drawable.material_symbol_close), stringResource(R.string.mobile_close)) }
            }
            val current = status
            val summary = current?.status
            val display = current?.presentation(elapsed)
            val statusLabel = when (display?.phase) {
                ClientLicensePhase.CLOCK_INVALID -> stringResource(R.string.mobile_license_clock)
                ClientLicensePhase.ACTIVE -> stringResource(R.string.mobile_license_active)
                ClientLicensePhase.UNSTARTED -> stringResource(R.string.mobile_license_unstarted)
                ClientLicensePhase.EXPIRED -> stringResource(R.string.mobile_license_expired)
                ClientLicensePhase.TRIAL -> {
                    val minutes = display.minutes
                    when {
                        minutes >= 1440 -> stringResource(R.string.mobile_license_days, minutes / 1440, minutes % 1440 / 60)
                        minutes >= 60 -> stringResource(R.string.mobile_license_hours, minutes / 60, minutes % 60)
                        else -> stringResource(R.string.mobile_license_remaining, minutes)
                    }
                }
                else -> stringResource(R.string.mobile_license_unknown)
            }
            if (isFlashNas && display?.phase == ClientLicensePhase.UNSTARTED && !failed) {
                var showingInfo by remember(session, display.trialDays) { mutableStateOf(false) }
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text(statusLabel, Modifier.weight(1f, fill = false))
                    IconButton(onClick = { showingInfo = true }) {
                        Icon(ImageVector.vectorResource(R.drawable.material_symbol_info), stringResource(R.string.mobile_trial_info))
                    }
                }
                if (showingInfo) TrialInfoDialog(display.trialDays) { showingInfo = false }
            } else Text(statusLabel)
            if (isFlashNas && display?.phase == ClientLicensePhase.EXPIRED && summary?.trial != null && !failed) {
                Text(stringResource(R.string.mobile_trial_expired_access), style = MaterialTheme.typography.bodyMedium)
                if (controller?.administrator == false) Text(stringResource(R.string.mobile_trial_contact_admin))
            }
            display?.until?.let { until ->
                val format = if (isFlashNas) java.text.DateFormat.getDateTimeInstance(
                    java.text.DateFormat.MEDIUM, java.text.DateFormat.LONG, appLocale()) else java.text.DateFormat.getDateTimeInstance()
                Text(stringResource(R.string.mobile_license_until, format.format(java.util.Date(until))))
            }
            when {
                controller?.awaitingResult == true -> Text(stringResource(R.string.mobile_license_pending))
                invalidCertificate || controller?.certificateRejected == true ->
                    Text(stringResource(R.string.mobile_license_invalid_certificate), color = MaterialTheme.colorScheme.error)
                failed -> Text(stringResource(R.string.mobile_license_failed), color = MaterialTheme.colorScheme.error)
                operation?.state == ClientLicenseOperationState.REJECTED -> Text(stringResource(R.string.mobile_license_rejected))
                operation?.state == ClientLicenseOperationState.NEEDS_INPUT ->
                    Text(stringResource(if (isFlashNas) R.string.mobile_license_invalid_certificate else R.string.mobile_license_input))
            }
            TextButton(enabled = !busy, onClick = { scope.launch { update { it.refresh() } } }) { Text(stringResource(R.string.mobile_license_refresh)) }
            if (controller?.administrator == true && current != null && (!isFlashNas || summary != null)) {
                val mayStartTrial = !isFlashNas && summary?.formalActivation != true && summary?.trial == null
                if (mayStartTrial) Button(enabled = !busy && controller?.awaitingResult != true,
                    onClick = { scope.launch { update { it.submit() } } }) { Text(stringResource(R.string.mobile_license_start)) }
                if (isFlashNas) {
                    Button(enabled = !busy && controller?.awaitingResult != true, onClick = {
                        pickCertificate.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
                    }) { Text(stringResource(R.string.mobile_license_import)) }
                } else {
                    OutlinedTextField(value = code, onValueChange = { code = it }, singleLine = true, enabled = !busy,
                        label = { Text(stringResource(R.string.mobile_license_code)) }, modifier = Modifier.fillMaxWidth())
                    Button(enabled = !busy && code.isNotBlank() && controller?.awaitingResult != true, onClick = {
                        val submitted = code.trim(); code = ""
                        scope.launch { update { it.submit(submitted) } }
                    }) { Text(stringResource(R.string.mobile_license_activate)) }
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}
