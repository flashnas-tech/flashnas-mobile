package com.hea.cli.mobile.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import com.hea.cli.mobile.ui.localization.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.hea.cli.mobile.client.ClientException
import com.hea.cli.mobile.miniapp.*
import com.hea.cli.mobile.sdk.miniapp.MiniWebView
import com.hea.cli.mobile.testhost.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.NonCancellable
import kotlinx.serialization.json.*

internal fun miniTitle(id: String) = when(id) { "sync" -> R.string.mini_sync; "network" -> R.string.mini_network; "management" -> R.string.mini_management; "access" -> R.string.mini_access; "download" -> R.string.mini_download; "nvr" -> R.string.mini_nvr; else -> R.string.mobile_mini_details }
private fun miniIcon(id: String) = when(id) { "sync" -> R.drawable.material_symbol_refresh; "network" -> R.drawable.material_symbol_folder; "management" -> R.drawable.material_symbol_settings; "access" -> R.drawable.material_symbol_remoteaccess; "download" -> R.drawable.material_symbol_remotedownload; "nvr" -> R.drawable.material_symbol_camera; else -> R.drawable.material_symbol_computer }
private fun miniNote(id: String) = when(id) { "sync" -> R.string.mini_sync_note; "network" -> R.string.mini_network_note; "management" -> R.string.mini_management_note; "access" -> R.string.mini_access_note; "download" -> R.string.mini_download_note; else -> R.string.mini_nvr_note }
@Composable internal fun MorePage(model:AppModel,editing:Boolean,closeEditor:()->Unit,update:(String)->Unit,open: (String) -> Unit) {
  val state by model.state.collectAsState()
  key(state.activeSession,state.miniTestUpdates,state.sourceGeneration,if (isFlashNas) null else state.serverInfo?.cloudRpcUrl,state.consentAccepted) {
  val directory by model.miniDirectory.state.collectAsState()
  val session=state.activeSession?.generation
  val snapshot=directory.snapshot.takeIf { directory.session==session }
  if(editing && session!=null && snapshot!=null && !directory.loading && !directory.failed)
      MiniOrderEditor(model,session,closeEditor) { closeEditor() }
  var detailId by remember {mutableStateOf<String?>(null)}
  detailId?.let { id -> MiniDetailSheet(id,model::miniAppDetail,model::miniLocalVersion,state.account!=null,open,{detailId=null},repair={model.openMiniResources(it, redownload=true)},update=update) }
  CompositionLocalProvider(LocalOverscrollFactory provides null) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
      key(editing) { FeatureDirectory(model::searchMiniApps,onDetail={detailId=it}) {
        if(directory.failed && directory.session==session) item(key="directory-error") {
            Column(horizontalAlignment=Alignment.CenterHorizontally) {
                Text(stringResource(R.string.mini_failed))
                TextButton(onClick={model.miniDirectory.refresh()}) { Text(stringResource(R.string.mobile_retry)) }
            }
        }
        if(snapshot==null && (!directory.failed || directory.session!=session)) item(key="directory-loading") {
            Box(Modifier.fillMaxWidth().padding(24.dp),contentAlignment=Alignment.Center) { CircularProgressIndicator() }
        }
        snapshot?.order?.forEach { id -> item(key = id) {
            MiniFeatureCard(id,snapshot.versions[id]?.label,open={open(id)},details={detailId=id})
        } }

      } }
    }
  }
}
}
@Composable internal fun MiniFeatureCard(id:String,label:String?,open:()->Unit,details:()->Unit) {
            val cameraColor = if (LocalProductDark.current) Color(0xFF92D4AE) else Color(0xFF24624A)
            val iconColor = if (id == "nvr") cameraColor else MaterialTheme.colorScheme.primary
            val iconBackground = if (id == "nvr") { if (LocalProductDark.current) Color(0xFF2B333D) else Color(0xFFEEF2F7) } else MaterialTheme.colorScheme.primary.copy(alpha = 0.09f)
            val cardShape = RoundedCornerShape(if (isFlashNas) 14.dp else 24.dp)
            Surface(modifier = Modifier.fillMaxWidth().clip(cardShape).combinedClickable(
                onClick=open,onLongClick=details,onLongClickLabel=stringResource(R.string.mobile_mini_details)),
                shape = cardShape, color = MaterialTheme.colorScheme.surfaceContainer, contentColor = MaterialTheme.colorScheme.onSurface,
                border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f))) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 15.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Surface(Modifier.size(if (isFlashNas) 44.dp else 48.dp), shape = RoundedCornerShape(if (isFlashNas) 12.dp else 15.dp),
                        color = iconBackground) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(ImageVector.vectorResource(miniIcon(id)), null, Modifier.size(24.dp), tint = iconColor)
                        }
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(stringResource(miniTitle(id)), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(stringResource(miniNote(id)), style = if (isFlashNas) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        MiniTestTag(label)
                    }
                }
            }
}

@Composable internal fun MiniAppPage(id: String, model: AppModel, accountScope: String, exit: () -> Unit, registerBack: ((() -> Unit)?) -> Unit = {}, initialUpdate:Boolean = false) {
    var nvrSession by remember { mutableStateOf<String?>(null) }
    var nvrPlayer by remember { mutableStateOf<com.hea.cli.mobile.media.AndroidPlayback?>(null) }
    var view by remember { mutableStateOf<MiniWebView?>(null) }
    val scope = rememberCoroutineScope()
    var loaded by remember(id, accountScope) { mutableStateOf<InstalledMiniApp?>(null) }
    var readyHost by remember(id, accountScope) { mutableStateOf<MiniHost?>(null) }
    var failed by remember(id, accountScope) { mutableStateOf(false) }
    var failureText by remember(id, accountScope) { mutableIntStateOf(R.string.mini_failed) }
    var requiredUpdate by remember(id,accountScope) { mutableStateOf<com.hea.cli.mobile.client.NasUpdateCheck?>(null) }
    var retry by remember(id) { mutableIntStateOf(0) }
    var redownload by remember(id, accountScope) { mutableStateOf(false) }
    var updateRequested by remember(id, accountScope) { mutableStateOf(initialUpdate) }
    var availableVersion by remember(id, accountScope) { mutableStateOf<String?>(null) }
    val presentation by model.state.collectAsState()
    val miniTestUpdates = presentation.miniTestUpdates
    var confirmRepair by remember(id, accountScope, miniTestUpdates, presentation.sourceGeneration, presentation.consentAccepted) { mutableStateOf(false) }
    var containerRevision by remember(id, accountScope) { mutableIntStateOf(0) }
    var toolsOpen by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    val currentScope by rememberUpdatedState(accountScope)
    val currentServer by rememberUpdatedState(model.state.collectAsState().value.serverInfo)
    val currentId by rememberUpdatedState(id)
    var active by remember { mutableStateOf(true) }
    LaunchedEffect(id, accountScope, retry) {
        failed = false
        loading = true
        var stage="catalog"
        try {
            requiredUpdate=null
            val preflight=if(redownload || updateRequested) model.miniPreflight(id) else null
            if(preflight!=null && (preflight.items.isNotEmpty() || preflight.reason !in setOf("ready","noCompatibleRelease"))) {
                requiredUpdate=preflight;return@LaunchedEffect
            }
            stage="resources"
            var verifyBackend: (suspend () -> Boolean)? = null
            val installed = try { model.openMiniResources(id, redownload = redownload, update = updateRequested) { verifyBackend = it } }
            catch(e:com.hea.cli.mobile.client.ClientException) {
                if(e.code !in setOf("mini_backend_required","server_upgrade_required")) throw e
                val pairing=model.miniPreflight(id) ?: throw e
                if(pairing.items.isEmpty() && pairing.reason in setOf("ready","noCompatibleRelease")) throw e
                requiredUpdate=pairing;return@LaunchedEffect
            }
            stage="host"
            val host = when {
                !installed.release.preview && id == "download" -> model.downloadHost()
                !installed.release.preview && id == "access" -> model.accessHost()
                !installed.release.preview && id == "network" -> model.networkHost()
                !installed.release.preview && id == "sync" -> model.syncHost()
                !installed.release.preview && id == "management" -> model.managementHost()
                !installed.release.preview && id == "nvr" -> model.nvrHost { player, session ->
                    if(!active || currentScope != accountScope || currentId != id) { player.close(); error("session_closed") }
                    nvrPlayer = player; nvrSession = session
                }
                else -> miniPageHost(installed, model.miniPackages)
            }
            readyHost = verifyBackend?.let { verify ->
                com.hea.cli.mobile.miniapp.deferredMiniHost(host, allowDownloadStatus = isFlashNas && id == "download", verify = verify)
            } ?: host
            loaded = installed
        }
        catch(e: CancellationException) { throw e }
        catch(e: Exception) { model.recordMiniOpenFailure(id,stage,e); failureText=if(e.message=="repair_would_downgrade") R.string.mobile_mini_repair_downgrade else if(redownload) R.string.mobile_mini_repair_failed else R.string.mini_failed; failed = true }
        finally { loading = false }
    }
    val showHostActions = !isFlashNas
    if (showHostActions) LaunchedEffect(loaded, accountScope, miniTestUpdates, presentation.sourceGeneration) {
        availableVersion=null
        val current=loaded ?: return@LaunchedEffect
        try {
            val candidate=model.miniAppDetail(id)
            if(isNewerMiniVersion(candidate.version,current.release.app.version) && candidate.version != current.release.app.version)
                availableVersion=candidate.version
        } catch(e:CancellationException) { throw e }
        catch(e:Exception) { model.recordMiniOpenFailure(id,"background_update",e) }
    }
    fun closeVideo() {
        val player=nvrPlayer; val session=nvrSession; val host=readyHost
        nvrPlayer=null; nvrSession=null
        if(session!=null) view?.evaluateJavascript(
            "window.dispatchEvent(new CustomEvent('mini-media-closed',{detail:{sessionId:${JsonPrimitive(session)}}}))", null)
        scope.launch(NonCancellable) {
            player?.close()
            if(session!=null) try { host?.invoke("rpc", buildJsonObject { put("method","nvr.live.close");put("sessionId",session) }) } catch(_:Exception) { }
        }
    }
    DisposableEffect(Unit) { active = true; onDispose { active = false; closeVideo() } }
    if(nvrPlayer != null) androidx.compose.ui.window.Dialog(onDismissRequest = { closeVideo() },
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize(), color = androidx.compose.ui.graphics.Color.Black, contentColor = androidx.compose.ui.graphics.Color.White) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    IconButton(onClick = { closeVideo() }) { Icon(ImageVector.vectorResource(R.drawable.material_symbol_back), stringResource(R.string.mobile_back)) }
                    MediaOrientationButton()
                }
                PlaybackSurface(nvrPlayer!!, Modifier.fillMaxWidth().weight(1f), showRates = nvrSession == null)
            }
        }
    }
    val required=requiredUpdate
    val selected=model.state.collectAsState().value.activeSession
    if(required!=null && selected!=null) {
        ServerUpdateSheet(model,selected,required.miniAppReleaseId,onReady={requiredUpdate=null;retry++}) {requiredUpdate=null;exit()}
    }
    fun reload(repair: Boolean, update: Boolean = !repair) {
        closeVideo()
        loaded = null; readyHost = null
        failed = false; redownload = repair; updateRequested = update; availableVersion=null; loading = true; retry++
    }
    if (confirmRepair) MiniRepairConfirmation({ confirmRepair = false }) { confirmRepair = false; reload(true) }
    Column(Modifier.fillMaxSize()) {
    Box(Modifier.weight(1f).fillMaxWidth()) {
    val app = loaded
    if(app == null) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Icon(ImageVector.vectorResource(miniIcon(id)), null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
            Text(stringResource(miniTitle(id)))
            if (failed) {
                Text(stringResource(failureText))
                val repairAvailable = if (!isFlashNas) true else key(id, accountScope, retry, miniTestUpdates,
                    presentation.sourceGeneration, presentation.consentAccepted) {
                    var available by remember { mutableStateOf(false) }
                    if (presentation.consentAccepted && presentation.account != null) {
                        LaunchedEffect(Unit) {
                            try {
                                available = canRepairMiniApp(id, model.miniLocalVersion(id), model.miniAppDetail(id))
                            } catch (e: CancellationException) { throw e }
                            catch (_: Exception) { /* The local open error and retry remain available. */ }
                        }
                    }
                    available
                }
                TextButton(onClick = { reload(redownload && repairAvailable, updateRequested) }) { Text(stringResource(R.string.mobile_retry)) }
                if (repairAvailable) TextButton(onClick = { confirmRepair = true }) { Text(stringResource(R.string.mobile_mini_redownload)) }
            }
            else {
                if (loading && (redownload || updateRequested)) UpgradeWaitMark()
                else CircularProgressIndicator(Modifier.size(24.dp))
                Text(stringResource(R.string.mini_loading))
            }
        }
    } else key(id, accountScope, app.payload, app.storageRevision, retry, containerRevision, presentation.localFileSource && id in setOf("network","management")) {
        val dark = LocalProductDark.current
        val textZoom = (androidx.compose.ui.platform.LocalConfiguration.current.fontScale * 100).toInt()
        val host = requireNotNull(readyHost)
        val locale by rememberUpdatedState(stringResource(R.string.mini_locale))
        val clipboardContext = androidx.compose.ui.platform.LocalContext.current
        val bridge = remember { MiniBridge(id, accountScope, { currentScope }, host, locale = { locale }, serverPlatform = { currentServer?.platform }, diagnosticSink = model.miniDiagnosticSink,
            localServerName = isFlashNas, preparationServer = {
                val state = model.state.value
                state.serverInfo?.takeIf { it.deviceId == state.activeSession?.account?.scope?.server?.deviceId &&
                    accountScope == state.account?.scope?.toString().orEmpty() + ":" + state.activeSession?.generation.orEmpty() }
            }, readClipboardText = {
                val clipboard = clipboardContext.getSystemService(android.content.ClipboardManager::class.java)
                // Read plain text only; do not resolve clipboard URIs or log the value.
                clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
            }) }
        val currentExit by rememberUpdatedState(exit)
        DisposableEffect(view) {
            registerBack { view?.back(currentExit) ?: currentExit() }
            onDispose { registerBack(null) }
        }
        BackHandler { view?.back(currentExit) ?: currentExit() }
        AndroidView(factory = { context ->
            // WebView derives prefers-color-scheme from its Android theme, not Compose colors.
            val themed = android.view.ContextThemeWrapper(context, if (dark)
                android.R.style.Theme_Material_NoActionBar else android.R.style.Theme_Material_Light_NoActionBar)
            MiniWebView(themed, app, model.miniPackages, bridge, diagnosticSink = model.miniDiagnosticSink).also { view = it }
        }, modifier = Modifier.fillMaxSize(),
            onRelease = { it.release() }, update = {
                if (it.settings.textZoom != textZoom) it.settings.textZoom = textZoom
            })
    }
    }
    val showDisconnected = presentation.localFileSource && id !in setOf("network","management")
    if (showDisconnected || showHostActions) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment=Alignment.CenterVertically) {
        if (showDisconnected) {
            Text(stringResource(R.string.mobile_not_connected), modifier = Modifier.weight(1f).padding(start = 16.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (showHostActions) {
            availableVersion?.let { version -> TextButton(onClick={reload(false)},enabled=!loading) { Text(stringResource(R.string.mobile_app_update_available,version)) } }
            Box {
                IconButton(onClick = { toolsOpen = true }) { Icon(ImageVector.vectorResource(R.drawable.material_symbol_more), stringResource(R.string.mobile_more)) }
                DropdownMenu(expanded = toolsOpen, onDismissRequest = { toolsOpen = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.mobile_mini_reopen)) }, enabled = !loading && loaded != null, onClick = { toolsOpen = false; closeVideo(); containerRevision++ })
                    DropdownMenuItem(text = { Text(stringResource(R.string.mobile_update_check)) }, enabled = !loading, onClick = { toolsOpen = false; reload(false) })
                    DropdownMenuItem(text = { Text(stringResource(R.string.mobile_mini_redownload)) }, enabled = !loading, onClick = { toolsOpen = false; confirmRepair = true })
                }
            }
        }
    }
    }
}

@Composable private fun MiniRepairConfirmation(dismiss: () -> Unit, confirm: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss, title = { Text(stringResource(R.string.mobile_mini_redownload)) },
        text = { Text(stringResource(R.string.mobile_mini_redownload_note)) },
        confirmButton = { TextButton(onClick = confirm) { Text(stringResource(R.string.mobile_confirm)) } },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.mobile_cancel)) } })
}

@Composable internal fun MiniVersionLine(version: String, label: String?, caption: Int? = null) {
    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        Text(listOfNotNull(caption?.let { stringResource(it) },version).joinToString(" · "),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        MiniTestTag(label)
    }
}

@Composable private fun MiniTestTag(label:String?) {
        if(label=="test") Surface(color=MaterialTheme.colorScheme.tertiaryContainer,shape=RoundedCornerShape(4.dp)) {
            Text("test",Modifier.padding(horizontal=5.dp,vertical=1.dp),style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onTertiaryContainer)
        }
}

private fun Exception.directoryError(fallback: Int) = when ((this as? ClientException)?.code) {
    "source_disabled" -> R.string.mobile_source_none
    "source_unavailable" -> R.string.mobile_source_unavailable
    else -> fallback
}

@Composable internal fun FeatureDirectory(
    search:suspend (String)->MiniCatalogPage,onDetail:(String)->Unit,
    content:androidx.compose.foundation.lazy.LazyListScope.()->Unit,
) {
    var query by remember {mutableStateOf("")}
    var rows by remember {mutableStateOf<List<MiniCatalogEntry>>(emptyList())}
    var failure by remember {mutableStateOf<Int?>(null)}
    var busy by remember {mutableStateOf(false)}
    var retry by remember {mutableIntStateOf(0)}
    val locale=stringResource(R.string.mini_locale)
    LaunchedEffect(query,retry) {
        rows=emptyList();failure=null;busy=query.isNotBlank()
        if(!busy) return@LaunchedEffect
        try { kotlinx.coroutines.delay(250);rows=search(query.trim()).items }
        catch(e:CancellationException){throw e}catch(e:Exception){failure=e.directoryError(R.string.mobile_feature_search_failed)}
        finally {busy=false}
    }
    FeatureSearchList(query,onQuery={query=it;rows=emptyList();failure=null;busy=it.isNotBlank()}) {
        if(query.isBlank()) content()
        else {
            if(busy) item {LinearProgressIndicator(Modifier.fillMaxWidth())}
            failure?.let { message -> item {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Text(stringResource(message),Modifier.weight(1f),color=MaterialTheme.colorScheme.error)
                    TextButton(onClick={retry++}) {Text(stringResource(R.string.mobile_retry))}
                }
            } }
            if(!busy && failure == null && rows.isEmpty()) item {Text(stringResource(R.string.mobile_mini_empty))}
            rows.forEach {entry -> item(key=entry.id) {
                Surface(onClick={onDetail(entry.id)},shape=RoundedCornerShape(12.dp),color=MaterialTheme.colorScheme.surfaceContainer) {
                    Row(Modifier.fillMaxWidth().padding(12.dp),verticalAlignment=Alignment.CenterVertically) {
                        Icon(ImageVector.vectorResource(miniIcon(entry.id)),null,Modifier.size(24.dp));Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                            Text(entry.metadata.displayName(locale),style=MaterialTheme.typography.titleMedium)
                            if(entry.metadata.displayDescription(locale).isNotBlank()) Text(entry.metadata.displayDescription(locale),style=MaterialTheme.typography.bodySmall,
                                color=MaterialTheme.colorScheme.onSurfaceVariant,maxLines=2,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            MiniTestTag(entry.label)
                        }
                        Icon(ImageVector.vectorResource(R.drawable.material_symbol_chevron),null,Modifier.size(18.dp))
                    }
                }
            }}
        }
    }
}

@Composable internal fun MiniDetailSheet(
    id:String,detail:suspend (String)->MiniCatalogEntry,
    localVersion:suspend (String)->MiniLocalVersion?,connected:Boolean,open:(String)->Unit,dismiss:()->Unit,
    repair:(suspend (String)->Unit)? = null,
    update:(String)->Unit = open,
) {
    var selected by remember(id) {mutableStateOf<MiniCatalogEntry?>(null)}
    var local by remember(id) {mutableStateOf<MiniLocalVersion?>(null)}
    var failure by remember(id) {mutableStateOf<Int?>(null)}
    var busy by remember(id) {mutableStateOf(true)}
    var retry by remember(id) {mutableIntStateOf(0)}
    var repairFailure by remember(id) {mutableStateOf<Int?>(null)}
    var confirmRepair by remember(id) {mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    if(confirmRepair) MiniRepairConfirmation({confirmRepair=false}) {
        confirmRepair=false;busy=true;repairFailure=null
        scope.launch {try {repair?.invoke(id);dismiss();open(id)} catch(e:CancellationException){throw e} catch(e:Exception){repairFailure=if(e.message=="repair_would_downgrade") R.string.mobile_mini_repair_downgrade else R.string.mobile_mini_repair_failed} finally{busy=false}}
    }
    val locale=stringResource(R.string.mini_locale)
    val keyboard=androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val focus=androidx.compose.ui.platform.LocalFocusManager.current
    LaunchedEffect(id,retry) {
        focus.clearFocus();keyboard?.hide()
        busy=true;failure=null;selected=null;local=null
        try {if(id in MINI_APP_IDS)local=localVersion(id);selected=detail(id)}
        catch(e:CancellationException){throw e}catch(e:Exception){failure=e.directoryError(R.string.mobile_mini_version_failed)}finally{busy=false}
    }
    PaneSheet(dismiss,compactHandle=true) {
        Column(Modifier.fillMaxWidth().padding(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                IconButton(onClick=dismiss) {Icon(ImageVector.vectorResource(R.drawable.material_symbol_back),stringResource(R.string.mobile_back))}
                Text(stringResource(R.string.mobile_mini_details),style=MaterialTheme.typography.titleLarge)
            }
            Text(selected?.metadata?.displayName(locale) ?: stringResource(miniTitle(id)),style=MaterialTheme.typography.titleMedium)
            local?.let {MiniVersionLine(it.version,it.label,if(it.bundled) R.string.mobile_mini_bundled else R.string.mobile_mini_installed)}
                ?: run {if(!busy && failure == null) Text(stringResource(R.string.mobile_mini_not_installed),style=MaterialTheme.typography.bodySmall)}
            selected?.let {entry ->
                MiniVersionLine(entry.version,entry.label,R.string.mobile_mini_available)
                if(entry.metadata.displayDescription(locale).isNotBlank()) Text(entry.metadata.displayDescription(locale),style=MaterialTheme.typography.bodyMedium)
                entry.metadata.modules.forEach {Text("${it.moduleId} ≥ ${it.minVersion}",style=MaterialTheme.typography.bodySmall)}
                val action=miniPrimaryAction(local,entry.version)
                Button(onClick={dismiss();if(connected && action==MiniPrimaryAction.UPDATE) update(entry.id) else open(entry.id)},enabled=!busy&&entry.hostSupported,modifier=Modifier.fillMaxWidth()) {
                    Text(stringResource(if(!entry.hostSupported) R.string.mobile_mini_host_update_required else if(!connected) R.string.mobile_connect else when(action) {
                        MiniPrimaryAction.INSTALL -> R.string.mobile_mini_install_open
                        MiniPrimaryAction.UPDATE -> R.string.mobile_mini_update_open
                        MiniPrimaryAction.OPEN -> R.string.mobile_mini_open
                    }))
                }
            }
            repairFailure?.let { Text(stringResource(it),color=MaterialTheme.colorScheme.error) }
            if (repair != null && connected && id in MINI_APP_IDS && (!isFlashNas || canRepairMiniApp(id, local, selected))) {
                TextButton(enabled=!busy,onClick={confirmRepair=true}) {Text(stringResource(R.string.mobile_mini_redownload))}
            }
            if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            failure?.let { message -> Text(stringResource(message),color=MaterialTheme.colorScheme.error)
                TextButton(onClick={retry++}) {Text(stringResource(R.string.mobile_retry))}}
        }
    }
}
