package com.hea.cli.mobile.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import com.hea.cli.mobile.ui.localization.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.hea.cli.common.session.AccountSession
import com.hea.cli.common.session.SessionMode
import com.hea.cli.mobile.client.ClientAccountRole
import com.hea.cli.mobile.client.NasTestPlan
import com.hea.cli.mobile.client.ServerUpdateController
import com.hea.cli.mobile.client.UpdateOrigins
import com.hea.cli.mobile.testhost.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal fun AppModel.State.canReadNasPlan(session: AccountSession?): Boolean =
    session != null && session == activeSession && session.mode == SessionMode.ONLINE &&
        session.account.scope == account?.scope && consentAccepted && !localFileSource && !needsPassword &&
        currentRole != ClientAccountRole.MEMBER

internal fun AppModel.State.acceptsNasPlan(session: AccountSession?, plan: NasTestPlan, administrator: Boolean): Boolean =
    administrator && canReadNasPlan(session) && session?.account?.scope?.server?.deviceId == plan.deviceId

@Composable
internal fun TestVersionSettings(model: AppModel, state: AppModel.State) {
    val session = state.activeSession
    val scope = rememberCoroutineScope()
    var controller by remember { mutableStateOf<ServerUpdateController?>(null) }
    var plan by remember { mutableStateOf<NasTestPlan?>(null) }
    var failed by remember { mutableStateOf(false) }
    var unchanged by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var prompt by remember(session, plan, state.currentRole) { mutableStateOf(false) }
    var includeNas by remember(session, plan, state.currentRole) { mutableStateOf(false) }
    var independentChange by remember(session, plan, state.currentRole) { mutableStateOf<Boolean?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    val eligible = isFlashNas && state.canReadNasPlan(session)
    LaunchedEffect(refresh, eligible, session) {
        controller = null
        plan = null
        if (!eligible || session == null) return@LaunchedEffect
        failed = false
        unchanged = false
        try {
            val owner = model.openUpdates(session)
            controller = owner
            if (owner.administrator) plan = owner.readPlan()
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
    }
    fun changeNas(current: NasTestPlan, enabled: Boolean) {
        val owner = controller ?: return
        val latestState = model.state.value
        if (saving || plan != current || !eligible || !latestState.acceptsNasPlan(session, current, owner.administrator)) return
        saving = true
        unchanged = false
        scope.launch {
            try {
                val latest = owner.setPlan(current, enabled)
                if (model.state.value.activeSession != session || controller !== owner) return@launch
                plan = latest
                unchanged = latest.test != enabled
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                plan = null
                failed = true
            } finally { saving = false }
        }
    }
    val current = plan?.takeIf { eligible && state.acceptsNasPlan(session, it, controller?.administrator == true) }
    Column(Modifier.fillMaxWidth().padding(horizontal = if (isFlashNas) 0.dp else 12.dp)) {
        SettingSwitch(stringResource(R.string.mobile_mini_test_updates), state.miniTestUpdates,
            enabled = !state.busy && !saving) { value ->
            if (value && current?.test == false) {
                includeNas = false
                prompt = true
            } else model.miniTestUpdates(value)
        }
        if (isFlashNas) {
            DownloadSourceRow(state.miniTestUpdates, state.updateSource, !state.busy && !saving) { source ->
                model.chooseUpdateSource(state.miniTestUpdates, source)
            }
            if (state.miniTestUpdates) {
                LocalTestApkRow(model, enabled = !state.busy && !saving)
            }
        }
        // Updates are last in Settings. A pending role can never push another section down.
        val admin = controller?.administrator ?: (state.currentRole == ClientAccountRole.ADMIN)
        if (eligible && (admin || controller == null && state.currentRole == null)) {
            NasPlanRow(state.computer, admin, current?.test, saving, failed, unchanged,
                !state.busy, retry = { refresh++ }, change = { if (current != null) independentChange = it })
        }
    }
    val requested = independentChange
    if (requested != null && current != null && requested != current.test) {
        val action = stringResource(if (requested) R.string.mobile_join_testing else R.string.mobile_leave_testing)
        AlertDialog(
            onDismissRequest = { independentChange = null },
            title = { Text(stringResource(R.string.mobile_nas_test)) },
            text = { Text(state.computer.ifBlank { current.deviceId }, Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(enabled = !state.busy && !saving, onClick = {
                independentChange = null
                changeNas(current, requested)
            }) { Text(action) } },
            dismissButton = { TextButton(onClick = { independentChange = null }) { Text(stringResource(R.string.mobile_cancel)) } }
        )
    }
    if (prompt && current != null) AlertDialog(
        onDismissRequest = { prompt = false },
        title = { Text(stringResource(R.string.mobile_mini_test_updates)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(state.computer.ifBlank { current.deviceId }, style = MaterialTheme.typography.titleMedium)
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .toggleable(includeNas, role = Role.Checkbox, onValueChange = { includeNas = it }),
                    verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(includeNas, onCheckedChange = null)
                    Text(stringResource(R.string.mobile_join_nas), Modifier.padding(start = 12.dp))
                }
            }
        },
        confirmButton = { TextButton(enabled = !state.busy && !saving, onClick = {
            prompt = false
            if (model.state.value.activeSession != session || model.state.value.busy) return@TextButton
            val also = includeNas
            model.miniTestUpdates(true) {
                if (also && model.state.value.activeSession == session) changeNas(current, true)
            }
        }) { Text(stringResource(R.string.mobile_confirm)) } },
        dismissButton = { TextButton(onClick = { prompt = false }) { Text(stringResource(R.string.mobile_cancel)) } }
    )
}

internal fun acceptsLocalTestApk(enabled: Boolean, request: Long?, generation: Long): Boolean =
    enabled && request != null && request == generation

@Composable
private fun LocalTestApkRow(model: AppModel, enabled: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val error = stringResource(R.string.mobile_local_apk_error)
    val permissionHint = stringResource(R.string.mobile_local_apk_permission)
    var request by rememberSaveable { mutableStateOf<Long?>(null) }
    var opening by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val generation = request
        request = null
        if (uri != null) scope.launch {
            val latest = model.state.value
            if (!acceptsLocalTestApk(latest.miniTestUpdates, generation, latest.sourceGeneration)) return@launch
            opening = true
            try {
                installLocalTestApk(context, uri)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                Toast.makeText(context, error, Toast.LENGTH_LONG).show()
            } finally {
                opening = false
            }
        }
    }
    MineValueRow(
        icon = R.drawable.material_symbol_download,
        label = stringResource(R.string.mobile_local_apk),
        detail = stringResource(R.string.mobile_local_apk_hint),
        inlineDetail = false,
        modifier = Modifier.clickable(enabled = enabled && request == null && !opening, role = Role.Button) {
            val latest = model.state.value
            if (latest.miniTestUpdates) {
                try {
                    if (Build.VERSION.SDK_INT >= 26 && !context.packageManager.canRequestPackageInstalls()) {
                        context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.fromParts("package", context.packageName, null)))
                        Toast.makeText(context, permissionHint, Toast.LENGTH_LONG).show()
                    } else {
                        request = latest.sourceGeneration
                        picker.launch(arrayOf("application/vnd.android.package-archive"))
                    }
                } catch (_: ActivityNotFoundException) {
                    request = null
                    Toast.makeText(context, error, Toast.LENGTH_LONG).show()
                }
            }
        }
    )
}

internal fun downloadSourceSelection(selected: String, sites: List<String>): String? = when {
    sites.isEmpty() -> null
    sites.size == 1 -> sites.single()
    selected in sites -> selected
    else -> "auto"
}

@Composable
internal fun updateSourceName(id: String?) = when (id) {
    null -> stringResource(R.string.mobile_source_none)
    "auto" -> stringResource(R.string.mobile_source_auto)
    "r2" -> if (isFlashNas) stringResource(R.string.mobile_source_primary) else "R2"
    "vps" -> if (isFlashNas) stringResource(R.string.mobile_source_backup) else "VPS"
    else -> error("Unknown update source")
}

@Composable
private fun DownloadSourceRow(test: Boolean, selected: String, enabled: Boolean, change: (String) -> Unit) {
    val sites = UpdateOrigins.available(test)
    val choice = downloadSourceSelection(selected, sites)
    val ready = enabled && sites.size > 1
    var open by remember(test, selected, ready) { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth()) {
        MineValueRow(
            icon = R.drawable.material_symbol_download,
            label = stringResource(R.string.mobile_source_label),
            detail = updateSourceName(choice),
            inlineDetail = true,
            modifier = Modifier.clickable(enabled = ready, role = Role.Button) { open = true },
            showChevron = sites.size > 1
        )
        Box(Modifier.align(Alignment.BottomEnd)) {
            DropdownMenu(expanded = ready && open, onDismissRequest = { open = false }) {
                for (id in listOf("auto") + sites) {
                    DropdownMenuItem(text = { Text(updateSourceName(id)) }, leadingIcon = {
                        RadioButton(selected = choice == id, onClick = null)
                    }, onClick = { open = false; change(id) })
                }
            }
        }
    }
}

@Composable internal fun NasPlanRow(
    name: String, administrator: Boolean, checked: Boolean?, saving: Boolean, failed: Boolean,
    unchanged: Boolean, enabled: Boolean, retry: () -> Unit, change: (Boolean) -> Unit,
) {
    val interactive = administrator && checked != null && !failed && !saving
    val control = if (interactive) Modifier.toggleable(checked == true, enabled, Role.Switch, change) else Modifier
    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).then(control).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        MineRowIcon(R.drawable.material_symbol_computer)
        Column(Modifier.weight(1f)) {
            Text(if (administrator) stringResource(R.string.mobile_nas_test) else name,
                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            Text(when {
                failed -> stringResource(R.string.mobile_nas_plan_retry)
                saving -> stringResource(R.string.mobile_nas_saving)
                unchanged -> stringResource(R.string.mobile_nas_unchanged)
                !administrator -> stringResource(R.string.mobile_loading_data)
                else -> name
            }, style = MaterialTheme.typography.bodySmall, maxLines = 2,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                color = if (failed || unchanged) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Box(Modifier.widthIn(min = 56.dp), contentAlignment = Alignment.CenterEnd) {
            when {
                failed -> IconButton(onClick = retry) {
                    Icon(ImageVector.vectorResource(R.drawable.material_symbol_refresh), stringResource(R.string.mobile_retry))
                }
                interactive -> Switch(checked = checked == true, onCheckedChange = null, enabled = enabled)
                else -> CircularProgressIndicator(Modifier.padding(end = 16.dp).size(20.dp), strokeWidth = 2.dp)
            }
        }
    }
}

@Composable
private fun SettingSwitch(label: String, checked: Boolean, enabled: Boolean, detail: String = "", set: (Boolean) -> Unit) {
    val spacing = if (isFlashNas) 10.dp else 12.dp
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).toggleable(checked, enabled, Role.Switch, set)
        .padding(horizontal = if (isFlashNas) spacing else 0.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(spacing)) {
        if (isFlashNas) MineRowIcon(R.drawable.material_symbol_apps)
        Column(Modifier.weight(1f)) {
            Text(label)
            if (detail.isNotBlank()) Text(detail, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}
