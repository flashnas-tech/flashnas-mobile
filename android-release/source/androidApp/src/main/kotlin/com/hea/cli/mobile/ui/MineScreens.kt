package com.hea.cli.mobile.ui

import com.hea.cli.common.routing.hasNoNetwork
import com.hea.cli.mobile.client.ConnectionDisplay
import com.hea.cli.mobile.client.ConnectionIndicator
import com.hea.cli.mobile.client.TailcatPath
import com.hea.cli.mobile.client.accountConnectionDisplay

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.hea.cli.mobile.interaction.NotificationAccess
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import com.hea.cli.mobile.client.ClientFeedbackController
import com.hea.cli.mobile.client.ClientFeedbackDraft
import com.hea.cli.mobile.client.ClientFeedbackState
import com.hea.cli.mobile.client.FeedbackDelivery
import com.hea.cli.mobile.client.FeedbackStage
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import com.hea.cli.mobile.client.OpeningGesture
import kotlinx.coroutines.ensureActive
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import com.hea.cli.mobile.ui.localization.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.core.graphics.drawable.toBitmap
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hea.cli.mobile.media.MediaGrant
import com.hea.cli.mobile.app.Appearance
import com.hea.cli.mobile.app.LegalDocument
import com.hea.cli.mobile.testhost.BuildConfig
import com.hea.cli.mobile.testhost.R

internal enum class MinePage { ROOT, SETTINGS, ABOUT, STORAGE, LANGUAGE }

@Composable
internal fun AboutIdentity() {
    val context = LocalContext.current
    val size = with(LocalDensity.current) { 82.dp.roundToPx() }
    val gesture = remember { OpeningGesture() }
    val replay = LocalReplayOpening.current
    val replayLabel = stringResource(R.string.mobile_replay_opening)
    val appName = stringResource(R.string.app_name)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            try { kotlinx.coroutines.awaitCancellation() } finally { gesture.reset() }
        }
    }
    val icon = remember(context, size) {
        context.applicationInfo.loadIcon(context.packageManager).toBitmap(size, size).asImageBitmap()
    }
    Column(Modifier.fillMaxWidth().padding(top = 36.dp, bottom = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Image(icon, contentDescription = null, modifier = Modifier.size(82.dp)
            .clearAndSetSemantics {
                contentDescription = appName
                onClick(replayLabel) { gesture.reset(); replay(); true }
            }
            .clickable(interactionSource = null, indication = null) {
                if (gesture.tap(android.os.SystemClock.elapsedRealtime())) replay()
            })
        Text(stringResource(R.string.app_name), Modifier.padding(top = 12.dp), textAlign = TextAlign.Center,
            style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        Text(BuildConfig.VERSION_NAME, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (isFlashNas) BrandSignature(Modifier.padding(top = 8.dp))
    }
}

@Composable
internal fun MineRow(icon: Int, label: String, detail: String? = null, inlineDetail: Boolean = false, click: () -> Unit) {
    MineValueRow(icon, label, detail, inlineDetail, Modifier.clickable(onClick = click))
}

@Composable
internal fun MineRowIcon(icon: Int) {
    Icon(ImageVector.vectorResource(icon), null, Modifier.size(22.dp),
        tint = if (isFlashNas) MaterialTheme.colorScheme.primary else LocalContentColor.current)
}

@Composable
internal fun MineValueRow(
    icon: Int, label: String, detail: String?, inlineDetail: Boolean, modifier: Modifier, showChevron: Boolean = true,
) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).then(modifier).padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        MineRowIcon(icon)
        BoxWithConstraints(Modifier.weight(1f)) {
            val measure = rememberTextMeasurer()
            val labelStyle = MaterialTheme.typography.bodyLarge
            val detailStyle = if (isFlashNas) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodySmall
            val available = with(LocalDensity.current) { maxWidth.toPx() }
            val gap = with(LocalDensity.current) { 10.dp.toPx() }
            val fitsInline = detail != null && inlineDetail &&
                measure.measure(AnnotatedString(label), labelStyle, softWrap = false, maxLines = 1).size.width +
                measure.measure(AnnotatedString(detail), detailStyle, softWrap = false, maxLines = 1).size.width + gap <= available
            if (fitsInline) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(label, style = labelStyle)
                    Text(requireNotNull(detail), style = detailStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else Column {
                Text(label, style = labelStyle)
                if (detail != null) Text(detail, style = detailStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (showChevron) {
            Icon(ImageVector.vectorResource(R.drawable.material_symbol_chevron), null, Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun mediaGrantLabel(grant: MediaGrant): Int = when (grant) {
    MediaGrant.FULL -> R.string.mobile_all
    MediaGrant.SELECTED -> R.string.mobile_permission_selected
    MediaGrant.DENIED -> R.string.mobile_permission_denied
}

@Composable private fun GroupLabel(label: Int) {
    Text(stringResource(label), Modifier.padding(start = 12.dp, end = 12.dp, top = 16.dp, bottom = 6.dp),
        style = if (isFlashNas) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodySmall.copy(fontSize = 11.7.sp, lineHeight = 16.4.sp), color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MineContent(page: MinePage, model: AppModel, state: AppModel.State, navigate: (MinePage) -> Unit,
    connect: () -> Unit, consent: () -> Unit, legal: (LegalDocument) -> Unit,
    computers: () -> Unit = connect, transfers: () -> Unit = {}, backup: () -> Unit = {},
    computerInfo: () -> Unit = {}, connectionInfo: () -> Unit = {}) {
    val openGuide = userGuideAction()
    var permissionRevision by remember { mutableIntStateOf(0) }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) { permissionRevision++ }
    val photoAccess = remember(permissionRevision, page) { model.photoAccess() }
    val requestPhotos = photoPermissionAction(model) { permissionRevision++ }
    val notifications = remember(permissionRevision, page) { model.notificationAccess() }
    val permissionScope = rememberCoroutineScope()
    var notificationBusy by remember { mutableStateOf(false) }
    var notificationFailed by remember(page) { mutableStateOf(false) }
    var feedback by rememberSaveable { mutableStateOf(false) }
    var licensing by remember { mutableStateOf(false) }
    var updates by remember { mutableStateOf(false) }
    var appearance by remember { mutableStateOf(false) }
    var revoke by remember { mutableStateOf(false) }
    var logout by remember(state.activeSession) { mutableStateOf(false) }
    LaunchedEffect(page, state.account?.scope) {
        if(page == MinePage.ROOT) model.mineOverview()
        if(page == MinePage.STORAGE) model.storageUsage()
    }
    val mainScroll = rememberScrollState()
    val content: @Composable () -> Unit = {
    val scroll = if (page == MinePage.LANGUAGE) rememberScrollState() else mainScroll
    Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = 18.dp)) {
        when (page) {
            MinePage.ROOT -> {
                if(state.account == null) {
                    if (state.legalReady && model.startupIdentityLoaded && !(model.restoringAccount && state.consentAccepted)) {
                        Spacer(Modifier.height(8.dp))
                        MineRow(R.drawable.material_symbol_computer, stringResource(R.string.mobile_connect), click = connect)
                    }
                } else {
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClick = computerInfo).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) {
                            ProvideTextStyle(if (isFlashNas) MaterialTheme.typography.titleLarge else LocalTextStyle.current) {
                                DeviceName(state.computer, state.serverInfo)
                            }
                        }
                        Icon(ImageVector.vectorResource(R.drawable.material_symbol_info), stringResource(R.string.mobile_computer_info), Modifier.size(19.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Spacer(Modifier.height(4.dp))
                    GroupLabel(R.string.mobile_common_group)
                    MineRow(R.drawable.material_symbol_computer, stringResource(R.string.mobile_my_computers), if(state.computersLoaded) state.knownComputers.size.toString() else "—", true, computers)
                    MineRow(R.drawable.material_symbol_lock, stringResource(R.string.mobile_license_title)) { licensing = true }
                    MineRow(R.drawable.material_symbol_download, stringResource(R.string.mobile_server_updates)) { updates = true }
                    MineRow(R.drawable.material_symbol_transfer, stringResource(R.string.mobile_transfer_history), state.tasks.count { it.state !in setOf(com.hea.cli.mobile.task.TaskState.SUCCEEDED, com.hea.cli.mobile.task.TaskState.CANCELLED, com.hea.cli.mobile.task.TaskState.FAILED) }.toString(), true, transfers)
                    MineRow(R.drawable.material_symbol_download, stringResource(R.string.mobile_offline_storage)) { navigate(MinePage.STORAGE) }
                    Spacer(Modifier.height(14.dp))
                    GroupLabel(R.string.mobile_backup_group)
                    val automatic = state.policy?.let { it.enabled && it.conditions.triggers.any { trigger -> trigger != com.hea.cli.mobile.backup.BackupTrigger.MANUAL } } == true
                    val backupState = backupPresentation(state.tasks, state.backupScanning)
                    MineRow(R.drawable.material_symbol_cloud, stringResource(R.string.mobile_album_backup),
                        stringResource(backupState.label ?: if(automatic) R.string.mobile_enabled else R.string.mobile_disabled), true, backup)
                    Spacer(Modifier.height(14.dp))
                }
                if(state.account == null) MineRow(R.drawable.material_symbol_download, stringResource(R.string.mobile_offline_storage)) { navigate(MinePage.STORAGE) }
                GroupLabel(R.string.mobile_help_settings)
                if (BuildConfig.USER_GUIDE_URL.isNotBlank()) MineRow(R.drawable.material_symbol_doc, stringResource(R.string.mobile_help), click = openGuide)
                MineRow(R.drawable.material_symbol_feedback, brandSupportTitle()) { feedback = true }
                val hostUpdate by model.appUpdates.state.collectAsState()
                MineRow(R.drawable.material_symbol_settings, stringResource(R.string.mobile_settings),hostUpdate.release?.version) { navigate(MinePage.SETTINGS) }
                if(state.account != null) {
                    Spacer(Modifier.height(32.dp))
                    TextButton(onClick = {logout=true}, enabled = !state.busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.mobile_logout_current), color = MaterialTheme.colorScheme.error)
                    }
                }
                Spacer(Modifier.height(18.dp))
            }
            MinePage.STORAGE -> AccountStoragePage(state, model)
            MinePage.LANGUAGE -> LanguageChoices(model) { navigate(MinePage.SETTINGS) }
            MinePage.SETTINGS -> {
                GroupLabel(R.string.mobile_permissions_privacy)
                MineRow(R.drawable.material_symbol_photos, stringResource(R.string.mobile_photo_permission), stringResource(R.string.mobile_photo_access_ranges, stringResource(mediaGrantLabel(photoAccess.images)), stringResource(mediaGrantLabel(photoAccess.videos))), click = requestPhotos)
                MineRow(R.drawable.material_symbol_bell, stringResource(R.string.mobile_notifications),
                    stringResource(when (notifications) {
                        NotificationAccess.ALLOWED -> R.string.mobile_permission_allowed
                        NotificationAccess.DISABLED -> R.string.mobile_permission_denied
                        NotificationAccess.NOT_REQUESTED -> R.string.mobile_notification_not_requested
                        null -> R.string.mobile_failed
                    }), click = {
                        if (!notificationBusy) {
                            notificationBusy = true
                            notificationFailed = false
                            permissionScope.launch {
                                try { model.manageNotifications() }
                                catch (e: CancellationException) { throw e }
                                catch (_: Exception) { notificationFailed = true }
                                finally { notificationBusy = false; permissionRevision++ }
                            }
                        }
                    })
                if (notificationFailed) Text(stringResource(R.string.mobile_failed), color = MaterialTheme.colorScheme.error)
                MineRow(R.drawable.material_symbol_lock, stringResource(R.string.mobile_network_consent), stringResource(if(state.consentAccepted) R.string.mobile_consent_accepted else R.string.mobile_consent_local)) {
                    if (state.consentAccepted) revoke = true else consent()
                }
                GroupLabel(if (isFlashNas) R.string.mobile_appearance_language else R.string.mobile_appearance)
                MineRow(R.drawable.material_symbol_sun, stringResource(R.string.mobile_display_mode), stringResource(appearanceLabel(state.appearance)), inlineDetail = true) { appearance = true }
                if (isFlashNas) MineRow(R.drawable.material_symbol_language, stringResource(R.string.mobile_language),
                    LocalSelectedLanguage.current?.nativeName ?: stringResource(R.string.mobile_follow_system),
                    inlineDetail = true) { navigate(MinePage.LANGUAGE) }
                GroupLabel(R.string.mobile_about)
                val hostUpdate by model.appUpdates.state.collectAsState()
                MineRow(R.drawable.material_symbol_info, stringResource(R.string.mobile_about_app, stringResource(R.string.app_name)), hostUpdate.release?.version) { navigate(MinePage.ABOUT) }
                GroupLabel(R.string.mobile_app_updates_group)
                key(state.activeSession, state.offlineBrowsing, state.consentAccepted) {
                    TestVersionSettings(model, state)
                }
            }
            MinePage.ABOUT -> {
                val documents: @Composable () -> Unit = {
                    MineRow(R.drawable.material_symbol_lock, stringResource(R.string.mobile_privacy)) { legal(LegalDocument.PRIVACY_POLICY) }
                    if (isFlashNas) HorizontalDivider(Modifier.padding(start = 42.dp))
                    MineRow(R.drawable.material_symbol_doc, stringResource(R.string.mobile_terms)) { legal(LegalDocument.TERMS_OF_SERVICE) }
                }
                if (isFlashNas) {
                    Column(Modifier.align(Alignment.CenterHorizontally).widthIn(max = 520.dp).padding(bottom = 24.dp)) {
                        AboutIdentity()
                        AppUpdateControls(model, state)
                        Spacer(Modifier.height(24.dp))
                        Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                            Column { documents() }
                        }
                    }
                } else {
                    Text(stringResource(R.string.app_name), Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleLarge)
                    Text(BuildConfig.VERSION_NAME, Modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    AppUpdateControls(model, state)
                    documents()
                }
            }

        }
    }
    }
    if (page == MinePage.STORAGE) RefreshSurface(state.cacheLoading, model::storageUsage, content)
    else content()
    if (logout) LogoutConfirmation(model, state) { logout = false }
    if (licensing) key(state.activeSession) {
        val session = state.activeSession
        if (session != null && !state.localFileSource && !state.needsPassword) LicenseSheet(model, session) { licensing = false }
        else PaneDialog({ licensing = false }) { Text(stringResource(R.string.mobile_license_connect)) }
    }
    if (updates) key(state.activeSession) {
        val session=state.activeSession
        if(session!=null && !state.localFileSource && !state.needsPassword) ServerUpdateSheet(model,session) {updates=false}
        else PaneDialog({updates=false}) {Text(stringResource(R.string.mobile_license_connect))}
    }
    if (feedback) key(state.activeSession) {
        FeedbackSheet(model, state.busy) { feedback = false }
    }
    if (appearance) PaneDialog({ appearance = false }) {
        Text(stringResource(R.string.mobile_display_mode), style = MaterialTheme.typography.titleLarge)
        Appearance.entries.forEach { mode ->
            Row(Modifier.fillMaxWidth().clickable { model.appearance(mode); appearance = false }, verticalAlignment = Alignment.CenterVertically) {
                RadioButton(state.appearance == mode, onClick = { model.appearance(mode); appearance = false })
                Text(stringResource(appearanceLabel(mode)))
            }
        }
    }
    if (revoke) PaneDialog({ revoke = false }) {
        Text(stringResource(R.string.mobile_network_consent), style = MaterialTheme.typography.titleLarge)
        Text(stringResource(R.string.mobile_withdraw_hint))
        TextButton(onClick = { legal(LegalDocument.PRIVACY_POLICY) }) { Text(stringResource(R.string.mobile_privacy)) }
        TextButton(onClick = { model.revokeConsent(); revoke = false }) { Text(stringResource(R.string.mobile_withdraw)) }
        TextButton(onClick = { revoke = false }) { Text(stringResource(R.string.mobile_cancel)) }
    }
}

/** Both photo permission entries request access first; settings are an explicit recovery action. */
@Composable internal fun photoPermissionAction(model: AppModel, onComplete: () -> Unit): () -> Unit {
    var settings by remember { mutableStateOf(false) }
    val completed by rememberUpdatedState(onComplete)
    if (settings) PaneDialog({ settings = false }) {
        Text(stringResource(R.string.mobile_photo_permission), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.mobile_permission_denied))
        TextButton(onClick = { settings = false; model.openPermissionSettings() }) { Text(stringResource(R.string.mobile_system_manage)) }
        TextButton(onClick = { settings = false }) { Text(stringResource(R.string.mobile_cancel)) }
    }
    return { model.requestPhotoPermission { needsSettings -> settings = needsSettings; completed() } }
}

private fun appearanceLabel(mode: Appearance) = when(mode) {
    Appearance.SYSTEM -> R.string.mobile_follow_system
    Appearance.LIGHT -> R.string.mobile_light
    Appearance.DARK -> R.string.mobile_dark
}

internal fun AppModel.State.connectionDisplay(): ConnectionDisplay {
    val session = activeSession
    val online = session?.mode == com.hea.cli.common.session.SessionMode.ONLINE && !offlineBrowsing
    return accountConnectionDisplay(
        account?.scope?.takeIf { it == session?.account?.scope }, activeRoute, network, tailcatPath,
        cacheOnly = !online || cachedSession, checking = online && checkingConnection,
    )
}

internal fun networkLabel(state: AppModel.State, display: ConnectionDisplay) = when {
    state.network?.hasNoNetwork() == true -> R.string.mobile_network_unavailable
    display.localNetworkOnly -> com.hea.cli.mobile.shared.R.string.hea_route_lan
    else -> when (state.network?.transport) {
        com.hea.cli.common.routing.NetworkTransport.WIFI -> R.string.mobile_network_wifi
        com.hea.cli.common.routing.NetworkTransport.CELLULAR -> R.string.mobile_network_cellular
        com.hea.cli.common.routing.NetworkTransport.ETHERNET -> R.string.mobile_network_ethernet
        else -> R.string.mobile_network_unknown
    }
}

@Composable internal fun connectionLabel(state: AppModel.State, display: ConnectionDisplay = state.connectionDisplay()): String {
    if (state.network?.hasNoNetwork() == true) return stringResource(R.string.mobile_network_unavailable)
    return stringResource(networkLabel(state, display)) + " · " + connectionPathLabel(state, display)
}

@Composable internal fun connectionPathLabel(state: AppModel.State, display: ConnectionDisplay): String {
    if (state.network?.hasNoNetwork() == true) return stringResource(R.string.mobile_network_unavailable)
    val label = stringResource(when (display.indicator) {
        ConnectionIndicator.OFFLINE -> R.string.mobile_not_connected
        ConnectionIndicator.CHECKING -> R.string.mobile_resolving
        ConnectionIndicator.UNCONFIRMED -> R.string.mobile_connection_unconfirmed
        ConnectionIndicator.DIRECT -> R.string.mobile_direct_connection
        ConnectionIndicator.RELAY -> com.hea.cli.mobile.shared.R.string.hea_route_relay
    })
    if (display.route?.endpoint?.entry?.transport != com.hea.cli.protocol.common.EndpointTransport.TAILCAT) return label
    if (display.tailcatPath == TailcatPath.UNKNOWN) return "Tailcat · " + stringResource(R.string.mobile_path_pending)
    return "Tailcat · " + label + when (display.tailcatPath) {
        TailcatPath.DIRECT_IPV4 -> " (IPv4)"
        TailcatPath.DIRECT_IPV6 -> " (IPv6)"
        else -> ""
    }
}

@Composable internal fun AccountProperty(label: String, value: String, fullWidth: Boolean = false) {
    if (fullWidth) {
        Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyMedium)
        }
        return
    }
    AccountPropertyRow(label) { modifier ->
        Text(value, modifier, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.End)
    }
}

@Composable internal fun AccountPropertyRow(label: String, value: @Composable (Modifier) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        value(Modifier.weight(1f))
    }
}

@Composable private fun AccountStoragePage(state: AppModel.State, model: AppModel) {
    var details by rememberSaveable { mutableStateOf(false) }
    fun amount(value: Long) = com.hea.cli.mobile.client.ClientStorageCapacity.format(value)
    DisposableEffect(Unit) {onDispose {model.cancelAppCache()}}
    if(state.cacheFailed) TextButton(onClick = model::storageUsage) { Text(stringResource(R.string.mobile_retry)) }
    state.appStorageUsage?.let { usage ->
        Column(Modifier.fillMaxWidth().padding(top=24.dp,bottom=16.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Text(amount(usage.reclaimableBytes),style=MaterialTheme.typography.headlineLarge,fontWeight=androidx.compose.ui.text.font.FontWeight.Bold)
            Text(stringResource(R.string.mobile_storage_reclaimable))
        }
        Text(stringResource(R.string.mobile_storage_scope),style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
        Button(onClick=model::prepareAppCache,enabled=usage.reclaimableBytes>0 && !state.busy && !state.cacheLoading && !state.cacheFailed,modifier=Modifier.fillMaxWidth().padding(vertical=12.dp)) {
            Text(stringResource(R.string.mobile_clear_account_cache))
        }
        Text(stringResource(R.string.mobile_storage_observed,java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT, appLocale()).format(java.util.Date(usage.observedAtMillis))),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        PreviewCacheList(state, model)
        TextButton(onClick={details = !details}) {Text(stringResource(R.string.mobile_storage_details));Icon(ImageVector.vectorResource(R.drawable.material_symbol_chevron),null,Modifier.size(18.dp).rotate(if(details)90f else 0f))}
        if(details) {
            Surface(Modifier.fillMaxWidth(),shape=RoundedCornerShape(14.dp),color=MaterialTheme.colorScheme.surfaceContainerLow) {
                Column(Modifier.padding(horizontal=16.dp)) {
                    AccountProperty(stringResource(R.string.mobile_storage_managed_total),amount(usage.managedBytes));HorizontalDivider()
                    AccountProperty(stringResource(R.string.mobile_cache_content),amount(usage.temporaryCacheBytes));HorizontalDivider()
                    AccountProperty(stringResource(R.string.mobile_saved_offline),amount(usage.savedBytes));HorizontalDivider()
                    AccountProperty(stringResource(R.string.mobile_cache_work),amount(usage.transferBytes));HorizontalDivider()
                    AccountProperty(stringResource(R.string.mobile_storage_other),amount(usage.otherDataBytes))
                    if(!usage.classificationComplete) {HorizontalDivider();AccountProperty(stringResource(R.string.mobile_storage_unknown),amount(usage.unclassifiedBytes))}
                }
            }
            Text(stringResource(R.string.mobile_storage_explanation),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    state.storageClearedBytes?.let {Text(stringResource(R.string.mobile_storage_cleared,amount(it)),style=MaterialTheme.typography.bodySmall)}
    if(state.storagePartial) Text(stringResource(R.string.mobile_storage_partial),style=MaterialTheme.typography.bodySmall)
    state.storageReview?.let {review -> PaneDialog(model::cancelAppCache) {
        Text(stringResource(R.string.mobile_clear_account_cache),style=MaterialTheme.typography.titleLarge)
        Text(stringResource(R.string.mobile_storage_clear_all))
        Text(stringResource(R.string.mobile_storage_clear_amount,amount(review.bytes)))
        TextButton(onClick=model::clearAppCache){Text(stringResource(R.string.mobile_confirm))}
        TextButton(onClick=model::cancelAppCache){Text(stringResource(R.string.mobile_cancel))}
    }}
}

@Composable internal fun FeedbackSubmitLabel(stage: FeedbackStage?) {
    if (stage == null) {
        Text(stringResource(R.string.mobile_submit_feedback))
        return
    }
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
        color = if (LocalProductDark.current) androidx.compose.ui.graphics.Color(0xff1d3048) else androidx.compose.ui.graphics.Color(0xffe9f3ff),
        contentColor = MaterialTheme.colorScheme.onSurface) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 5.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
        FlightProgress()
        Text(stringResource(when (stage) {
            FeedbackStage.COLLECTING -> R.string.mobile_feedback_collecting
            FeedbackStage.SENDING -> R.string.mobile_feedback_transmitting
            FeedbackStage.UPLOADING -> R.string.mobile_feedback_uploading
            FeedbackStage.WAITING_FOR_NAS -> R.string.mobile_feedback_waiting_nas
        }), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center)
        }
    }
}

@Composable private fun FeedbackSheet(model: AppModel, busy: Boolean, dismiss: () -> Unit) {
    var saved by remember { mutableStateOf(false) }
    var description by rememberSaveable { mutableStateOf("") }
    var appLogs by rememberSaveable { mutableStateOf(false) }
    var serverLogs by rememberSaveable { mutableStateOf(false) }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var controller by remember { mutableStateOf<ClientFeedbackController?>(null) }
    var feedback by remember { mutableStateOf(ClientFeedbackState()) }
    var stage by remember { mutableStateOf<FeedbackStage?>(null) }
    var removal by remember { mutableStateOf<ClientFeedbackDraft?>(null) }
    var changing by remember { mutableStateOf(false) }
    var removeFailed by remember { mutableStateOf(false) }
    val sending = stage != null || changing
    var failure by remember { mutableStateOf(false) }
    var nasStatusFailed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val feedbackFocus = androidx.compose.ui.platform.LocalFocusManager.current
    val feedbackKeyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val appState by model.state.collectAsState()
    val session = appState.activeSession
    fun showResult(result: ClientFeedbackState) {
        feedback = result
        if (result.delivery == FeedbackDelivery.COMPLETE) {
            selectedId = null
            description = ""
            appLogs = false
            serverLogs = false
            removal = null
        } else {
            selectedId = result.draft?.submissionId
        }
    }
    LaunchedEffect(session, appState.consentAccepted) {
        controller = null; stage = null; failure = false; feedback = ClientFeedbackState()
        removal = null; changing = false; removeFailed = false
        // Editing/export is local. Do not treat an unopened network gate as a failed submission.
        if(!appState.consentAccepted) {
            feedback = ClientFeedbackState(serverState = "offline")
            return@LaunchedEffect
        }
        try {
            val owner = model.openFeedback()
            val prepared = owner.prepare()
            val pending = prepared.pending.find { it.submissionId == selectedId && it.savedDelivery != FeedbackDelivery.COMPLETE }
            if (pending != null) {
                feedback = owner.resume(pending.submissionId)
                description = pending.description
                appLogs = pending.includeAppLogs
                serverLogs = pending.includeServer
            } else {
                if (selectedId != null) {
                    selectedId = null; description = ""; appLogs = false; serverLogs = false
                }
                if (prepared.serverState != "available") serverLogs = false
                feedback = prepared
            }
            controller = owner
        }
        catch(e: CancellationException) { throw e }
        catch(e: Exception) { feedback = ClientFeedbackState(serverState = "offline"); failure = !model.handleConsentRequired(e) }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(controller, feedback.draft?.submissionId, feedback.nasState, feedback.canPollNas, lifecycle, sending) {
        nasStatusFailed = false
        if (sending || !feedback.canPollNas) return@LaunchedEffect
        val owner = controller ?: return@LaunchedEffect
        val id = feedback.draft?.submissionId ?: return@LaunchedEffect
        fun current() = controller === owner && feedback.draft?.submissionId == id && feedback.canPollNas && !sending
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (current()) {
                kotlinx.coroutines.delay(3000)
                if (!current()) break
                try {
                    val result = owner.refreshServerStatus()
                    ensureActive()
                    if (!current() || result.draft?.submissionId != id) break
                    showResult(result)
                    nasStatusFailed = false
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { ensureActive(); if (current()) nasStatusFailed = true }
            }
        }
    }
    fun startNew() {
        val owner = controller ?: return
        if (sending) return
        changing = true
        scope.launch {
            try {
                val result = owner.newSubmission()
                if (controller === owner) {
                    feedback = result; selectedId = null; description = ""; appLogs = false
                    serverLogs = false; failure = false; saved = false
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (controller === owner) failure = true }
            finally { if (controller === owner) changing = false }
        }
    }
    fun askRemove(record: ClientFeedbackDraft) {
        if (sending) return
        feedbackFocus.clearFocus()
        feedbackKeyboard?.hide()
        removal = record
    }
    fun discard(record: ClientFeedbackDraft) {
        val owner = controller ?: return
        if (sending) return
        removal = null; changing = true; removeFailed = false
        val current = feedback.draft?.submissionId == record.submissionId
        scope.launch {
            try {
                val result = owner.discard(record.submissionId)
                ensureActive()
                if (controller !== owner) return@launch
                feedback = result
                if (current) {
                    selectedId = null; description = ""; appLogs = false; serverLogs = false
                    failure = false; saved = false; nasStatusFailed = false
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (controller === owner) removeFailed = true }
            finally { if (controller === owner) changing = false }
        }
    }
    PaneSheet(dismiss, scrollable = false, compactHandle = true, fitKeyboard = true) {
        FeedbackLayout(dismiss, stage, !changing && (!appState.consentAccepted || controller != null) &&
            (feedback.offerNew || (description.isNotBlank() && (!feedback.appUnavailable || serverLogs))),
            action = when {
                feedback.offerNew -> R.string.mobile_feedback_new
                feedback.draft != null -> R.string.mobile_retry
                else -> R.string.mobile_submit_feedback
            },
            submit = submit@{
                feedbackFocus.clearFocus()
                feedbackKeyboard?.hide()
                if (sending) return@submit
                if (feedback.offerNew) { startNew(); return@submit }
                if (!model.networkPermitted()) return@submit
                val owner = controller ?: return@submit
                stage = FeedbackStage.SENDING; failure = false
                scope.launch {
                    try {
                        val result = owner.submitWithProgress(description, appLogs, serverLogs) {
                            if (controller === owner) stage = it
                        }
                        if (controller === owner) {
                            showResult(result)
                            model.handleConsentRequired(result.appError)
                        }
                    } catch(e: CancellationException) { throw e }
                    catch(e: Exception) { if(controller === owner) failure = !model.handleConsentRequired(e) }
                    finally { if (controller === owner) stage = null }
                }
            }, receipt = {
                if (removeFailed) Text(stringResource(R.string.mobile_feedback_remove_failed), color = MaterialTheme.colorScheme.error)
                if(failure || feedback.appState in listOf("failed", "materialMissing") && feedback.appError != "consent_required") Text(stringResource(
                    when {
                        feedback.appState == "materialMissing" -> R.string.mobile_feedback_unavailable
                        feedback.appError == "invalid_address" -> R.string.mobile_feedback_cloud_address
                        feedback.appError == "feedback_cloud_rejected" -> R.string.mobile_feedback_cloud_rejected
                        else -> R.string.mobile_feedback_failed
                    }))
                if (feedback.retired) Text(stringResource(R.string.mobile_feedback_retired))
                else if(feedback.appState == "sent") Text(stringResource(R.string.mobile_feedback_sent, feedback.feedbackId.orEmpty()))
                if(nasStatusFailed && feedback.nasState != "uncertain") Text(stringResource(R.string.mobile_feedback_status_unavailable))
                if(!feedback.retired && feedback.nasState != "none") Text(stringResource(when(feedback.nasState) {
                    "desktopRequired" -> R.string.mobile_feedback_desktop
                    "cancelled", "cancelRequested", "expired" -> R.string.mobile_feedback_status_unavailable
                    "attachmentDeleted" -> R.string.mobile_feedback_attachment_removed
                    "ready" -> R.string.mobile_feedback_nas_ready
                    "queued", "pending" -> R.string.mobile_feedback_nas_queued
                    "uncertain" -> R.string.mobile_feedback_status_unavailable
                    else -> R.string.mobile_feedback_nas_failed
                }))
            }) {
            if (!feedback.offerNew) {
                FeedbackEditor(description, !sending && feedback.draft == null) { description = it }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = appLogs, onCheckedChange = { appLogs = it },
                        enabled = !sending && feedback.draft == null && !feedback.appUnavailable)
                    Text(stringResource(R.string.mobile_feedback_app_logs))
                }
                if (feedback.serverState == "available" || serverLogs) Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = serverLogs, onCheckedChange = { serverLogs = it }, enabled = !sending && feedback.draft == null)
                    Text(stringResource(R.string.mobile_feedback_server_logs))
                } else Text(stringResource(when(feedback.serverState) {
                    "checking" -> R.string.mobile_feedback_checking
                    else -> R.string.mobile_feedback_desktop
                }), style = MaterialTheme.typography.bodySmall)
                Text(stringResource(R.string.mobile_feedback_consent), style = MaterialTheme.typography.bodySmall)
            }
            feedback.pending.filterNot { it.savedDelivery == FeedbackDelivery.COMPLETE }.forEach { pending ->
                val active = pending.submissionId == feedback.draft?.submissionId
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (!active) TextButton(onClick = {
                        val owner = controller ?: return@TextButton
                        changing = true; removeFailed = false
                        scope.launch {
                            try {
                                val result = owner.resume(pending.submissionId)
                                ensureActive()
                                if (controller === owner) {
                                    feedback = result; selectedId = pending.submissionId; description = pending.description
                                    appLogs = pending.includeAppLogs; serverLogs = pending.includeServer; failure = false
                                }
                            } catch (e: CancellationException) { throw e }
                            catch (_: Exception) { if (controller === owner) failure = true }
                            finally { if (controller === owner) changing = false }
                        }
                    }, enabled = !sending, modifier = Modifier.weight(1f)) {
                        Text(stringResource(if (pending.statusOnly) R.string.mobile_feedback_status else R.string.mobile_feedback_resume) + " · " + pending.description,
                            maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    } else if (feedback.offerNew) {
                        Text(pending.description, modifier = Modifier.weight(1f),
                            maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    } else TextButton(onClick = ::startNew, enabled = !sending, modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.mobile_feedback_new))
                    }
                    TextButton(onClick = { askRemove(pending) }, enabled = !sending) {
                        Text(stringResource(R.string.mobile_feedback_remove), color = if (sending)
                            LocalContentColor.current else MaterialTheme.colorScheme.error)
                    }
                }
            }
            FilledTonalButton(onClick = { model.exportDiagnostics { saved = true } }, enabled = !busy && !sending, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.mobile_export_diagnostics)) }
            if(saved) Text(stringResource(R.string.mobile_exported), style = MaterialTheme.typography.bodySmall)
            BrandSupportSection()
        }
    }
    removal?.let { pending ->
        AlertDialog(
            onDismissRequest = { removal = null },
            title = { Text(stringResource(R.string.mobile_feedback_remove_title)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(pending.description, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    Text(stringResource(R.string.mobile_feedback_remove_note))
                }
            },
            dismissButton = { TextButton(onClick = { removal = null }) { Text(stringResource(R.string.mobile_cancel)) } },
            confirmButton = {
                TextButton(onClick = { discard(pending) }, enabled = !sending) {
                    Text(stringResource(R.string.mobile_feedback_remove), color = MaterialTheme.colorScheme.error)
                }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun FeedbackEditor(description: String, enabled: Boolean, edit: (String) -> Unit) {
    OutlinedTextField(value = description, onValueChange = edit, readOnly = !enabled,
        label = { Text(stringResource(R.string.mobile_feedback_message)) },
        minLines = if (WindowInsets.isImeVisible) 2 else 3, maxLines = 6, modifier = Modifier.fillMaxWidth())
}

/** A bounded editor and one bottom action, even when the keyboard or an old draft is visible. */
@Composable internal fun FeedbackLayout(
    dismiss: () -> Unit, stage: FeedbackStage?, enabled: Boolean, submit: () -> Unit,
    receipt: @Composable () -> Unit = {}, action: Int = R.string.mobile_submit_feedback,
    body: @Composable ColumnScope.() -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val short = maxHeight < 330.dp
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = if (short) 4.dp else 12.dp)) {
            if (!short) Row(verticalAlignment = Alignment.CenterVertically) {
                Text(brandSupportTitle(), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                IconButton(onClick = dismiss) {
                    Icon(ImageVector.vectorResource(R.drawable.material_symbol_close), stringResource(R.string.mobile_close))
                }
            }
            Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (stage == null && short) Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) { receipt() }
                body()
            }
            if (stage == null && !short) Column(Modifier.fillMaxWidth().heightIn(max = 104.dp)
                .verticalScroll(rememberScrollState()).semantics { liveRegion = LiveRegionMode.Polite }) { receipt() }
            Box(Modifier.fillMaxWidth().heightIn(min = if (short) 48.dp else 68.dp), contentAlignment = Alignment.Center) {
                if (stage != null) FeedbackSubmitLabel(stage)
                else Button(onClick = submit, enabled = enabled,
                    modifier = Modifier.fillMaxWidth().heightIn(min = if (short) 48.dp else 52.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp)) { Text(stringResource(action)) }
            }
        }
    }
}

@Composable
internal fun LogoutConfirmation(model: AppModel, state: AppModel.State, dismiss: () -> Unit) {
    val session = state.activeSession ?: return
    AlertDialog(onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.mobile_logout_confirm)) },
        text = { Text(stringResource(R.string.mobile_logout_note)) },
        confirmButton = { TextButton(enabled = !state.busy, onClick = {
            dismiss()
            val current = model.state.value
            if (!current.busy && current.activeSession == session) model.logout()
        }) { Text(stringResource(R.string.mobile_logout_current), color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.mobile_cancel)) } })
}
