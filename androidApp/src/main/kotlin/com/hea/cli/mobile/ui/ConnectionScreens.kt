package com.hea.cli.mobile.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import com.hea.cli.mobile.ui.localization.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.shape.RoundedCornerShape
import com.hea.cli.mobile.client.ClientConnectionStep
import com.hea.cli.mobile.client.disambiguatingNumber
import com.hea.cli.common.scope.AccountRecord
import com.hea.cli.mobile.client.ClientAccessFields
import com.hea.cli.mobile.client.ComputerAccountRow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hea.cli.mobile.client.DirectServerAddress
import com.hea.cli.mobile.testhost.R

internal enum class ConnectionPage { CHOICES, CODE, NEARBY, ADDRESS }

@Composable
internal fun ConnectPage(
    s: AppModel.State, model: AppModel, route: ConnectionPage,
    navigate: (ConnectionPage) -> Unit, returnToAccount: () -> Unit,
    trialInfoTarget: (String?) -> Unit, authorize: (() -> Unit) -> Unit,
) {
    var host by rememberSaveable { mutableStateOf("") }
    var port by rememberSaveable { mutableStateOf("39090") }
    var secure by rememberSaveable { mutableStateOf(false) }
    var expectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var savedAccountScope by rememberSaveable(stateSaver = androidx.compose.runtime.saveable.listSaver<com.hea.cli.common.scope.AccountScope?, String>(
        save = { scope -> scope?.let { listOf(it.server.deviceId, it.userId) } ?: emptyList() },
        restore = { values -> if (values.size == 2) com.hea.cli.common.scope.AccountScope(
            com.hea.cli.common.scope.ServerIdentity(values[0]), values[1]) else null },
    )) { mutableStateOf<com.hea.cli.common.scope.AccountScope?>(null) }
    val device by model.deviceState.collectAsStateWithLifecycle()
    var help by remember { mutableStateOf(false) }
    var scan by rememberSaveable(route, s.activeSession) { mutableStateOf(false) }
    var scannedAddress by remember { mutableStateOf<String?>(null) }
    val address = remember(host, port, secure) {
        try { DirectServerAddress.origin(host.trim(), port, secure) } catch (_: IllegalArgumentException) { null }
    }
    val setup = s.connectionSetup?.takeIf {
        (savedAccountScope != null || it.candidate.address == address) && (expectedId == null || expectedId == it.server.deviceId)
    }
    var name by rememberSaveable() { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(route, s.busy, model.savedLogin, model.savedReauthentication, s.error == "password_changed_login_required") {
        // Authentication and navigation can arrive in separate frames. Keep the intent until
        // its destination is visible, otherwise the route effect clears the native scope.
        if (route != ConnectionPage.ADDRESS || s.busy || s.error == "password_changed_login_required") return@LaunchedEffect
        val pending = model.savedLogin?.let { it.first.candidate to it.second } ?: model.savedReauthentication
        pending?.let { (candidate, userName) ->
            model.clearLoginPassword()
            visible = false
            savedAccountScope = model.savedLoginScope
            expectedId = candidate.expectedDeviceId
            name = userName
            if (savedAccountScope != null) {
                val scope = savedAccountScope!!
                model.consumeSavedLogin()
                model.prepareSavedConnection(scope)
            } else {
                val uri = java.net.URI(candidate.address)
                host = uri.host.orEmpty().removePrefix("[").removeSuffix("]")
                secure = uri.scheme == "https"
                port = (if(uri.port >= 0) uri.port else if(secure) 443 else 80).toString()
                model.consumeSavedLogin()
                model.prepareConnection(host, port, secure, expectedId)
            }
        }
    }
    // ViewModel memory survives Activity recreation; never SavedStateHandle or rememberSaveable.
    LaunchedEffect(address, expectedId, route) { if (route == ConnectionPage.ADDRESS && savedAccountScope == null) model.bindLoginTarget("$address:$expectedId") }
    LaunchedEffect(route, s.consentAccepted) { if(route == ConnectionPage.NEARBY && s.consentAccepted) model.discover() }
    DisposableEffect(route) { onDispose { if (route == ConnectionPage.NEARBY) model.stopDiscovery() } }
    fun check() = authorize {
        savedAccountScope?.let(model::prepareSavedConnection) ?: model.prepareConnection(host.trim(), port, secure, expectedId)
    }
    LaunchedEffect(route) { if (route != ConnectionPage.ADDRESS) savedAccountScope = null }
    LaunchedEffect(route, address, scannedAddress) {
        if (route == ConnectionPage.ADDRESS && scannedAddress != null) {
            val target = scannedAddress
            scannedAddress = null
            if (target == address) check()
        }
    }
    fun acceptQr(fields: ClientAccessFields) {
        model.clearConnectionSetup()
        model.clearLoginPassword()
        name = ""
        if (fields.accessName.isNotEmpty()) {
            model.acceptImportedConnection(fields)
            name = fields.userName
            model.updateLoginPassword(fields.password)
            navigate(ConnectionPage.CODE)
        } else {
            val uri = java.net.URI(fields.directURL)
            host = uri.host.orEmpty().removePrefix("[").removeSuffix("]")
            secure = uri.scheme == "https"
            port = (if (uri.port >= 0) uri.port else if (secure) 443 else 80).toString()
            expectedId = null
            scannedAddress = DirectServerAddress.origin(host, port, secure)
            navigate(ConnectionPage.ADDRESS)
        }
    }
    val clipboardContext = androidx.compose.ui.platform.LocalContext.current
    fun pasteConnection() {
        if (model.state.value.busy || model.state.value.activeSession != s.activeSession) return
        val text = runCatching {
            clipboardContext.getSystemService(android.content.ClipboardManager::class.java)
                .primaryClip?.let { clip -> connectionClipboardText(clip.itemCount) { clip.getItemAt(0).text } }
        }.getOrNull()
        val fields = model.parsePastedConnection(text) ?: return
        scan = false
        acceptQr(fields)
    }
    DisposableEffect(route) {
        if (route == ConnectionPage.CODE) model.observeDeviceNetwork()
        onDispose { if (route == ConnectionPage.CODE) model.cancelDeviceConnection() }
    }
    LaunchedEffect(route, s.consentAccepted) {
        if (route == ConnectionPage.CODE && s.consentAccepted && model.accessName.isNotBlank()) model.checkDeviceCode()
    }
    val codeSetup = device.setup
    val registrationSetup = if (route == ConnectionPage.CODE) codeSetup else setup
    if (registrationSetup?.step == ClientConnectionStep.REGISTER && route in listOf(ConnectionPage.CODE, ConnectionPage.ADDRESS)) {
        if (isFlashNas && registrationSetup.trialOnPersonalSpace) {
            DisposableEffect(registrationSetup.server.deviceId) {
                trialInfoTarget(registrationSetup.server.deviceId)
                onDispose { trialInfoTarget(null) }
            }
        }
        RegistrationPage(s, model, registrationSetup.server, name, { name = it }) {
            authorize {
                if (route == ConnectionPage.CODE) model.connectDeviceCode(name, model.loginPassword, null, null)
                else model.connectAddress(host, port, secure, expectedId, name, model.loginPassword, null, null)
            }
        }
        return
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 520.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(if (route == ConnectionPage.CODE || route == ConnectionPage.ADDRESS) 0.dp else 12.dp)) {
            if (s.error == "authentication_required" && s.offlineAccount == null) Text(errorText(s.error),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            when (route) {
                ConnectionPage.CHOICES -> {
                    SavedConnectionChoices(model, s, model::mineOverview) { record ->
                        if (s.account?.scope == record.scope && !s.needsPassword) returnToAccount()
                        else authorize { model.selectSavedAccount(record) { navigate(ConnectionPage.ADDRESS) } }
                    }
                    if (!isFlashNas) Text(stringResource(R.string.mobile_connect_methods_hint, stringResource(R.string.app_name)), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Column {
                        ConnectionChoice(ImageVector.vectorResource(R.drawable.material_symbol_scan), R.string.mobile_scan_qr, R.string.mobile_scan_hint) { scan = true }
                        if (isFlashNas) {
                            ConnectionChoice(ImageVector.vectorResource(R.drawable.material_symbol_link),
                                R.string.mobile_connection_paste, R.string.mobile_connection_paste_hint, ::pasteConnection)
                        } else {
                            ConnectionChoice(ImageVector.vectorResource(R.drawable.material_symbol_lock), R.string.mobile_access_code, R.string.mobile_access_code_hint) { navigate(ConnectionPage.CODE) }
                        }
                        ConnectionChoice(ImageVector.vectorResource(R.drawable.material_symbol_wifi), R.string.mobile_discover, R.string.mobile_discover_hint) {
                            authorize { navigate(ConnectionPage.NEARBY); model.discover() }
                        }
                        ConnectionChoice(ImageVector.vectorResource(R.drawable.material_symbol_computer), R.string.mobile_direct_address, R.string.mobile_direct_hint) { navigate(ConnectionPage.ADDRESS) }
                    }
                    TextButton(onClick = { help = true }, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text(stringResource(R.string.mobile_connection_help)) }
                }
                ConnectionPage.CODE -> {
                    if (codeSetup != null) LoginDeviceHeader(codeSetup.server.displayName.ifBlank { model.accessName }, codeSetup.server)
                    else if (isFlashNas) Text(model.accessName.ifBlank { stringResource(R.string.mobile_connection_nas) },
                        Modifier.padding(top = 6.dp, bottom = 4.dp), style = MaterialTheme.typography.titleLarge)
                    else Text(stringResource(R.string.mobile_code_heading), Modifier.padding(top = 6.dp, bottom = 4.dp),
                        style = MaterialTheme.typography.titleLarge.copy(fontSize = 19.sp))
                    var addressDetails by remember { mutableStateOf(false) }
                    if (isFlashNas && codeSetup == null) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = ::pasteConnection, enabled = !s.busy, modifier = Modifier.weight(1f)) {
                                Text(stringResource(R.string.mobile_connection_paste))
                            }
                            IconButton(onClick = { scan = true }, enabled = !s.busy) {
                                Icon(ImageVector.vectorResource(R.drawable.material_symbol_scan), stringResource(R.string.mobile_scan_qr))
                            }
                        }
                    }
                    if (!isFlashNas) ConnectionField(model.accessName, { value ->
                        if (com.hea.cli.mobile.client.isNasConnectionLink(value)) model.parseQr(value)?.let(::acceptQr)
                        else model.editDeviceCode(value, model.accessCode)
                    },
                        R.string.mobile_device_access_name, R.string.mobile_device_name_hint, enabled = !s.busy,
                        trailing = { IconButton(onClick = { scan = true }, enabled = !s.busy) {
                            Icon(ImageVector.vectorResource(R.drawable.material_symbol_scan), stringResource(R.string.mobile_scan_qr), Modifier.size(22.dp))
                        } })
                    Row(Modifier.padding(vertical = 4.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (device.resolving) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Text(stringResource(when {
                            device.resolving -> R.string.mobile_resolving
                            device.setup != null -> R.string.mobile_address_ready
                            device.error == "no_candidates" -> R.string.mobile_no_addresses
                            device.error == "no_reachable_candidates" -> R.string.mobile_no_reachable_addresses
                            device.error != null -> R.string.mobile_resolve_failed_short
                            else -> R.string.mobile_address_automatic
                        }), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        IconButton(onClick = { addressDetails = true }) {
                            Icon(ImageVector.vectorResource(R.drawable.material_symbol_info), stringResource(R.string.mobile_connection_addresses), Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (codeSetup?.step == ClientConnectionStep.SETUP_UNAVAILABLE) Text(stringResource(R.string.mobile_setup_unavailable))
                    if (codeSetup?.step == ClientConnectionStep.LOGIN) {
                        ConnectionField(name, { name = it }, R.string.mobile_username, R.string.mobile_username_hint, enabled = !s.busy)
                        ConnectionField(model.loginPassword, model::updateLoginPassword, R.string.mobile_password, R.string.mobile_password_hint, enabled = !s.busy,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            transformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
                            trailing = { VisibilityText(visible, if (visible) R.string.mobile_hide_password else R.string.mobile_show_password) { visible = !visible } })

                        Button(colors = productButtonColors(), onClick = { authorize { model.connectDeviceCode(name, model.loginPassword, null, null) } },
                            enabled = !s.busy, modifier = Modifier.padding(top = 10.dp).fillMaxWidth().heightIn(min = 48.dp), shape = RoundedCornerShape(9.dp)) {
                            Text(stringResource(R.string.mobile_login_connect))
                        }
                    } else if (!device.resolving) {
                        OutlinedButton(onClick = { authorize { model.refreshDeviceCode() } }, enabled = !s.busy && model.accessName.isNotBlank()) { Text(stringResource(R.string.mobile_check_addresses)) }
                    }
                    if (addressDetails) PaneDialog({ addressDetails = false }) {
                        Text(stringResource(R.string.mobile_connection_addresses), style = MaterialTheme.typography.titleLarge)
                        if (device.candidates.isEmpty()) Text(stringResource(if (device.resolving) R.string.mobile_resolving else R.string.mobile_no_addresses))
                        device.candidates.forEach { candidate ->
                            Text(candidate.displayAddress ?: "Tailcat", style = MaterialTheme.typography.bodyMedium)
                            Text(stringResource(if (candidate.address == device.setup?.candidate?.address) R.string.mobile_address_selected else R.string.mobile_address_alternative), style = MaterialTheme.typography.bodySmall)
                        }
                        if (device.error != null) Text(stringResource(if (isFlashNas) R.string.mobile_no_reachable_addresses else R.string.mobile_resolve_failed), color = MaterialTheme.colorScheme.error)
                        TextButton(onClick = { authorize { model.refreshDeviceCode() } }, enabled = !device.resolving && !s.busy && model.accessName.isNotBlank()) { Text(stringResource(R.string.mobile_check_addresses)) }
                        TextButton(onClick = { addressDetails = false }) { Text(stringResource(R.string.mobile_close)) }
                    }
                }
                ConnectionPage.NEARBY -> {
                    Text(stringResource(R.string.mobile_discover), style = MaterialTheme.typography.headlineSmall)
                    Text(stringResource(R.string.mobile_nearby_hint), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (s.discovering) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text(stringResource(if (s.discovering) R.string.mobile_discovering else R.string.mobile_discovery_stopped))
                    }
                    s.devices.forEach { device ->
                        val label = device.info?.displayName?.takeIf { it.isNotBlank() } ?: device.advertised.attributes["displayName"] ?: device.advertised.instance
                        ListItem(headlineContent = { DeviceName(label, device.info) },
                            supportingContent = { Text(device.endpoint.entry.address) },
                            leadingContent = { Icon(ImageVector.vectorResource(R.drawable.material_symbol_computer), null) },
                            trailingContent = { Icon(Icons.AutoMirrored.Rounded.ArrowForward, null) },
                            modifier = Modifier.clickable(enabled = !s.busy) {
                                val uri = java.net.URI(device.endpoint.entry.address)
                                host = uri.host.orEmpty().removePrefix("[").removeSuffix("]")
                                secure = uri.scheme == "https"
                                port = (if (uri.port >= 0) uri.port else if (secure) 443 else 80).toString()
                                expectedId = device.server.deviceId
                                model.stopDiscovery(); navigate(ConnectionPage.ADDRESS); check()
                            })
                    }
                    if (s.devices.isEmpty()) Text(stringResource(R.string.mobile_no_devices_hint), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton(onClick = { model.stopDiscovery(); navigate(ConnectionPage.ADDRESS); check() }) { Text(stringResource(R.string.mobile_direct_address)) }
                    if (!s.discovering) OutlinedButton(onClick = { authorize(model::discover) }) { Text(stringResource(R.string.mobile_retry)) }
                }
                ConnectionPage.ADDRESS -> {
                    if (setup != null) LoginDeviceHeader(setup.server.displayName.ifBlank { host }, setup.server)
                    else if (expectedId != null && savedAccountScope != null) {
                        val server = s.knownComputers.firstOrNull { it.server.identity.deviceId == expectedId }?.server
                        Text(server?.displayName ?: server?.accessName ?: expectedId.orEmpty(), style = MaterialTheme.typography.titleLarge)
                    }
                    else Text(stringResource(if (savedAccountScope != null || model.savedLoginScope != null) R.string.mobile_login_computer else R.string.mobile_direct_heading), Modifier.padding(top = 6.dp, bottom = 4.dp), style = MaterialTheme.typography.titleLarge.copy(fontSize = 19.sp))
                    if (s.authenticationNavigation > 0 && savedAccountScope != null &&
                        s.offlineAccount?.scope == savedAccountScope && s.offlineAccount?.user?.userName == name) {
                        Text(stringResource(R.string.mobile_signin_ended), Modifier.padding(vertical = 8.dp),
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (savedAccountScope == null && model.savedLoginScope == null) {
                        ConnectionField(host, { host = it; expectedId = null; model.clearConnectionSetup() }, R.string.mobile_host, R.string.mobile_host_placeholder,
                            enabled = !s.busy, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Column(Modifier.weight(1f)) {
                                Text(stringResource(R.string.mobile_protocol), Modifier.padding(top = 12.dp, bottom = 5.dp), style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 18.sp))
                                var protocols by remember { mutableStateOf(false) }
                                Box {
                                    OutlinedButton(onClick = { protocols = true }, enabled = !s.busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = RoundedCornerShape(9.dp),
                                        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                        contentPadding = PaddingValues(horizontal = 12.dp), colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)) {
                                        Text(if (secure) "HTTPS" else "HTTP", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                                        Icon(Icons.Rounded.ExpandMore, null, Modifier.size(18.dp))
                                    }
                                    DropdownMenu(protocols, { protocols = false }) {
                                        listOf(false to "HTTP", true to "HTTPS").forEach { (tls, label) ->
                                            DropdownMenuItem(text = { Text(label) }, onClick = {
                                                protocols = false
                                                if (secure != tls) { secure = tls; expectedId = null; model.clearConnectionSetup() }
                                            })
                                        }
                                    }
                                }
                            }
                            Column(Modifier.weight(1f)) {
                                ConnectionField(port, { port = it; expectedId = null; model.clearConnectionSetup() }, R.string.mobile_port,
                                    enabled = !s.busy, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                            }
                        }
                    }
                    if (setup?.step == ClientConnectionStep.SETUP_UNAVAILABLE) {
                        Text(stringResource(R.string.mobile_setup_unavailable))
                        OutlinedButton(onClick = { check() }, enabled = !s.busy) { Text(stringResource(R.string.mobile_refresh)) }
                    } else if (setup?.step == ClientConnectionStep.LOGIN) {
                        ConnectionField(name, { next ->
                            if (savedAccountScope != null && name != next) {
                                model.clearLoginPassword()
                                visible = false
                            }
                            name = next
                        }, R.string.mobile_username, R.string.mobile_username_hint, enabled = !s.busy)
                        ConnectionField(model.loginPassword, model::updateLoginPassword, R.string.mobile_password, R.string.mobile_password_hint, enabled = !s.busy,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            transformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
                            trailing = { VisibilityText(visible, if (visible) R.string.mobile_hide_password else R.string.mobile_show_password) { visible = !visible } })

                        Button(colors = productButtonColors(), onClick = { authorize {
                            val scope = savedAccountScope
                            if (scope != null) model.connectOnSavedServer(scope, name, model.loginPassword)
                            else model.connectAddress(host, port, secure, expectedId, name, model.loginPassword, null, null)
                        } },
                            enabled = !s.busy && (savedAccountScope == null || name.isNotBlank() && model.loginPassword.isNotEmpty()), modifier = Modifier.padding(top = 10.dp).fillMaxWidth().heightIn(min = 48.dp), shape = RoundedCornerShape(9.dp)) {
                            Text(stringResource(R.string.mobile_login_connect))
                        }
                    } else {
                        Button(colors = productButtonColors(), onClick = { check() }, enabled = !s.busy && (savedAccountScope != null || address != null),
                            modifier = Modifier.padding(top = 10.dp).fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.mobile_check_addresses)) }
                    }

                }
            }
            if (route in listOf(ConnectionPage.ADDRESS, ConnectionPage.CODE) &&
                (s.knownComputers.isNotEmpty() || s.computersFailed || s.computersLoading)) {
                TextButton(onClick = {
                    model.consumeSavedLogin(); model.clearConnectionSetup(); model.clearLoginPassword()
                    host = ""; expectedId = null; name = ""; savedAccountScope = null
                    navigate(ConnectionPage.CHOICES)
                }) { Text(stringResource(R.string.mobile_saved_computers)) }
            }
            if (s.offlineAccount != null && !s.needsPassword &&
                (route == ConnectionPage.CHOICES || route == ConnectionPage.ADDRESS &&
                    (savedAccountScope == null || savedAccountScope == s.offlineAccount.scope) &&
                    expectedId == s.offlineAccount.scope.server.deviceId && name == s.offlineAccount.user.userName)) {
                TextButton(onClick = model::browseCachedContent, enabled = !s.busy,
                    modifier = Modifier.align(Alignment.CenterHorizontally)) {
                    Text(stringResource(R.string.mobile_browse_cached))
                }
            }
        }
    }
    if (scan) QrScanSheet(model, onDismiss = { scan = false }, onResult = {
        if (scan && model.state.value.activeSession == s.activeSession) {
            scan = false
            acceptQr(it)
        }
    }, onManual = {
        scan = false
        if (isFlashNas) pasteConnection() else navigate(ConnectionPage.CODE)
    })
    if (help) PaneDialog({ help = false }) {
        Text(stringResource(R.string.mobile_connection_help), style = MaterialTheme.typography.titleLarge)
        Text(stringResource(R.string.mobile_connection_help_text))
        TextButton(onClick = { help = false }) { Text(stringResource(R.string.mobile_close)) }
    }
}

/** Only an explicit paste may read the single text item. Never resolve a URI or Intent. */
internal inline fun connectionClipboardText(count: Int, read: () -> CharSequence?): String? =
    if (count == 1) read()?.toString()?.takeIf { it.isNotBlank() } else null

internal val AppModel.State.effectiveScope get() = activeSession?.takeIf {
    !needsPassword && it.mode != com.hea.cli.common.session.SessionMode.AUTHENTICATION_REQUIRED &&
        it.account.scope == account?.scope
}?.account?.scope

internal fun AppModel.State.accountNumber(record: AccountRecord) =
    record.disambiguatingNumber(knownComputers.filter { it.server.identity == record.scope.server }.flatMap { it.accounts })

@Composable
internal fun ComputerAccountRow.spokenAccount(): String {
    val label = subtitle ?: account.user.userName
    val name = accountNumber?.let { stringResource(R.string.mobile_numbered_account, it, label) } ?: label
    return if (selected) name + ", " + stringResource(R.string.mobile_current_label) else name
}

@Composable
internal fun CurrentAccountLabel() {
    Text(stringResource(R.string.mobile_current_label), style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary)
}

@Composable
internal fun AccountIdentityLabel(label: String, number: String?, current: Boolean, compact: Boolean = false) {
    val spoken = number?.let { stringResource(R.string.mobile_numbered_account, it, label) }
    Column {
        Text(number?.let { stringResource(R.string.mobile_account_with_number, label, it) } ?: label,
            modifier = if (spoken == null) Modifier else Modifier.clearAndSetSemantics { text = AnnotatedString(spoken) },
            style = if (compact) MaterialTheme.typography.bodySmall else LocalTextStyle.current,
            maxLines = if (compact && number == null) 1 else Int.MAX_VALUE,
            overflow = if (compact && number == null) TextOverflow.Ellipsis else TextOverflow.Clip)
        if (current) CurrentAccountLabel()
    }
}

@Composable
internal fun SavedAccountLabel(row: ComputerAccountRow, compact: Boolean = false) {
    AccountIdentityLabel(row.subtitle ?: row.account.user.userName, row.accountNumber, row.selected, compact)
}

@Composable
private fun SavedConnectionChoices(model: AppModel, s: AppModel.State, retry: () -> Unit,
    select: (com.hea.cli.common.scope.AccountRecord) -> Unit) {
    if (s.knownComputers.isEmpty() && !s.computersFailed && !s.computersLoading) return
    var expanded by rememberSaveable { mutableStateOf<String?>(null) }
    var detail by remember { mutableStateOf<Pair<com.hea.cli.common.scope.ServerRecord, com.hea.cli.common.scope.AccountRecord?>?>(null) }
    detail?.let { (server, account) -> SavedDeviceDetails(model, server, account, s) { detail = null } }
    Text(stringResource(R.string.mobile_saved_computers), style = MaterialTheme.typography.titleMedium)
    Column {
        val rows = com.hea.cli.mobile.client.computerAccountRows(
            s.knownComputers, s.accountPresentations, s.effectiveScope, s.nickname, "")
            .groupBy { it.account.scope.server }
        for (computer in s.knownComputers.distinctBy { it.server.identity }) {
            val id = computer.server.identity
            val accounts = rows[id].orEmpty()
            val name = accounts.firstOrNull()?.name ?: computer.server.displayName ?: computer.server.accessName ?: id.deviceId
            val single = accounts.singleOrNull()
            ListItem(headlineContent = { Text(name) },
                supportingContent = when {
                    single != null -> { { SavedAccountLabel(single) } }
                    accounts.size > 1 && expanded != id.deviceId && accounts.any { it.selected } ->
                        { { SavedAccountLabel(accounts.first { it.selected }) } }
                    else -> null
                },
                leadingContent = { Icon(Icons.Rounded.Computer, null) },
                trailingContent = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (accounts.size > 1) Icon(if (expanded == id.deviceId) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
                        IconButton(onClick = { detail = computer.server to single?.account }) {
                            Icon(ImageVector.vectorResource(R.drawable.material_symbol_info),
                                "${stringResource(R.string.mobile_computer_info)} · $name")
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth().clickable(enabled = !s.busy) {
                    if (single != null) select(single.account)
                    else if (accounts.isEmpty()) detail = computer.server to null
                    else expanded = if (expanded == id.deviceId) null else id.deviceId
                })
            if (accounts.size > 1 && expanded == id.deviceId) accounts.forEach { row ->
                Row(Modifier.fillMaxWidth().padding(start = 40.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { select(row.account) }, enabled = !s.busy, modifier = Modifier.weight(1f)) {
                        SavedAccountLabel(row)
                    }
                    IconButton(onClick = { detail = computer.server to row.account }) {
                        Icon(ImageVector.vectorResource(R.drawable.material_symbol_info),
                            "${stringResource(R.string.mobile_computer_info)} · ${row.spokenAccount()}")
                    }
                }
            }
        }
        if (s.computersLoading) Text(stringResource(R.string.mobile_loading_data))
        if (s.computersFailed) {
            Text(stringResource(R.string.mobile_accounts_load_failed))
            TextButton(onClick = retry, enabled = !s.computersLoading) { Text(stringResource(R.string.mobile_retry)) }
        }
    }
}

@Composable
private fun ConnectionChoice(icon: ImageVector, title: Int, subtitle: Int, onClick: () -> Unit) {
    if (isFlashNas) {
        val scan = title == R.string.mobile_scan_qr
        val colors = MaterialTheme.colorScheme
        Surface(onClick = onClick, shape = RoundedCornerShape(12.dp),
            color = if (scan) colors.surfaceContainer else colors.surface, contentColor = colors.onSurface) {
            Row(Modifier.fillMaxWidth().heightIn(min = 68.dp).padding(horizontal = 12.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Surface(shape = RoundedCornerShape(10.dp), color = if (scan) FlashAction else colors.surface,
                    contentColor = if (scan) FlashActionInk else colors.onSurfaceVariant) {
                    Box(Modifier.size(38.dp), contentAlignment = Alignment.Center) { Icon(icon, null, Modifier.size(23.dp)) }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(subtitle), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                }
                Icon(ImageVector.vectorResource(R.drawable.material_symbol_chevron), null, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
            }
        }
        return
    }
    Surface(onClick = onClick, color = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.onSurface) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 10.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(icon, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurface)
            Column(Modifier.weight(1f)) { Text(stringResource(title), style = MaterialTheme.typography.bodyLarge); Text(stringResource(subtitle), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            Icon(ImageVector.vectorResource(R.drawable.material_symbol_chevron), null, Modifier.size(16.dp))
        }
    }
}

/** The verified login target is a heading, not an editable field between address and credentials. */
@Composable
private fun LoginDeviceHeader(name: String, server: com.hea.cli.mobile.client.ClientServerInfo) {
    Surface(modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 12.dp),
        shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surface) {
                Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                    Icon(ImageVector.vectorResource(R.drawable.material_symbol_computer), null,
                        Modifier.size(24.dp), tint = MaterialTheme.colorScheme.primary)
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.mobile_login_target), style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    server.updatePlanBadge?.let { channel ->
                        Surface(shape = RoundedCornerShape(4.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
                            Text(channel, Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSecondaryContainer)
                        }
                    }
                }
                Text(name, style = MaterialTheme.typography.titleMedium.copy(fontSize = 16.sp, lineHeight = 22.sp),
                    fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
            }
        }
    }
}
