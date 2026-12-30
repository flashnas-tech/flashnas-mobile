package com.hea.cli.mobile.ui

import com.hea.cli.mobile.client.ConnectionIndicator
import com.hea.cli.mobile.client.AlbumImportResult
import com.hea.cli.mobile.client.albumImportResult
import com.hea.cli.mobile.client.albumProgress
import com.hea.cli.mobile.client.PhotoGridZoom
import com.hea.cli.mobile.client.P2pConnectionState
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics

import android.graphics.Bitmap
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.Job
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.motionEventSpy
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.painterResource
import com.hea.cli.mobile.ui.localization.pluralStringResource
import com.hea.cli.mobile.ui.localization.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hea.cli.fs.*
import com.hea.cli.mobile.backup.*
import com.hea.cli.mobile.app.LegalDocument
import com.hea.cli.mobile.client.ClientAlbum
import com.hea.cli.mobile.client.AlbumTimeline
import com.hea.cli.mobile.client.AlbumCollections
import com.hea.cli.mobile.client.CollectionDraft
import com.hea.cli.mobile.client.ClientConnectionStep
import com.hea.cli.mobile.client.ClientServerInfo
import com.hea.cli.mobile.client.DirectServerAddress
import com.hea.cli.mobile.task.*
import com.hea.cli.mobile.testhost.R
import com.hea.cli.protocol.filecenter.DownloadSource
import kotlinx.coroutines.launch

private enum class Page { HOME, CONNECT, BACKUP, BACKUP_RECORDS, TRANSFERS, DEVICES, TRASH, SEARCH, FILE_FAVORITES, FAVORITE_DIRECTORY }
private class InputAction(val title: Int, val value: String = "", val checkedSubmit: ((String, (String?) -> Unit) -> Unit)? = null, val submit: (String) -> Unit = {})

/** Native R21 shell. No protocol, credentials or task execution are implemented in this file. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun App(model: AppModel, folds: List<androidx.window.layout.FoldingFeature> = emptyList(), gateway: com.hea.cli.mobile.interaction.AndroidActivityGateway? = null, showingIntro: Boolean = false,
        windowReported: Boolean = true, recreated: Boolean = false) {
    val openGuide = userGuideAction()
    val s by model.state.collectAsStateWithLifecycle()
    val favorites = model.fileFavorites?.takeIf { it.current() }
    val presented = s // Freeze the state which produced these callbacks; do not read the delegate later.
    val deviceConnection by model.deviceState.collectAsStateWithLifecycle()
    var minePage by rememberSaveable { mutableStateOf(MinePage.ROOT) }
    var miniOrderEditing by remember(s.activeSession) { mutableStateOf(false) }
    var miniUpdate by rememberSaveable(s.account?.scope) { mutableStateOf(false) }
    var requestedMiniApp by rememberSaveable(s.account?.scope) { mutableStateOf<String?>(null) }
    val miniApp = requestedMiniApp?.takeIf { it in com.hea.cli.mobile.miniapp.MINI_APP_IDS }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var page by rememberSaveable { mutableStateOf(Page.HOME) }
    LaunchedEffect(tab, page, miniApp) { if(tab != 2 || page != Page.HOME || miniApp != null) miniOrderEditing=false }
    var fileUtilityParent by rememberSaveable { mutableStateOf(Page.HOME) }
    var connectionPage by rememberSaveable { mutableStateOf(ConnectionPage.CHOICES) }
    val initializing = s.account != null && s.personalRoot == null && !s.cachedSession
    val registrationSetup = if (connectionPage == ConnectionPage.CODE) deviceConnection.setup else s.connectionSetup
    val registering = page == Page.CONNECT && registrationSetup?.step == ClientConnectionStep.REGISTER
    val onboarding = initializing || registering
    var trialInfoDevice by remember { mutableStateOf<String?>(null) }
    val trialInfoAvailable = registering && trialInfoDevice != null && registrationSetup?.server?.deviceId == trialInfoDevice &&
        registrationSetup?.trialOnPersonalSpace == true
    var showTrialInfo by remember(trialInfoDevice, registrationSetup?.trialDays, trialInfoAvailable) { mutableStateOf(false) }
    if (trialInfoAvailable && showTrialInfo) {
        TrialInfoDialog(registrationSetup?.trialDays) { showTrialInfo = false }
    }
    val directRoot = s.fileBoundary?.kind == com.hea.cli.mobile.client.ClientSpaceKind.DIRECT
    val navigationRoot = s.navigationRoot
    val spaceEntries = s.roots.mapNotNull { root -> s.rootTarget(root.path)?.takeIf {
        it.kind != com.hea.cli.mobile.client.ClientSpaceKind.DIRECT
    }?.let { root to it } }
    var albumTab by rememberSaveable { mutableIntStateOf(0) }
    var grid by rememberSaveable { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var checkFileTrash by remember(s.activeSession, s.directory, page) { mutableStateOf(false) }
    var trashHelp by remember(s.trashPresentation?.identity, s.trashRange, page) { mutableStateOf(false) }
    var trashMenu by remember(s.trashPresentation?.identity, s.trashRange, page) { mutableStateOf(false) }
    var add by remember { mutableStateOf(false) }
    var spacesMenu by remember(s.activeSession, s.localFileSource, s.fileNavigation?.identity, s.navigationRequest) { mutableStateOf(false) }
    var pickAlbum by remember(s.activeSession) { mutableStateOf(false) }
    var collectionEditor by remember(s.activeSession, s.localFileSource) { mutableStateOf<CollectionDraft?>(null) }
    var reanalysis by remember(s.account?.scope, s.activeSession, s.localFileSource, s.preview?.id, s.album?.id) {
        mutableStateOf<ReanalysisTarget?>(null)
    }
    var folderAlbum by remember(s.activeSession) { mutableStateOf<FsNode?>(null) }
    var nodeMenu by remember(s.activeSession, s.fileNavigation?.identity, s.directory, s.preview?.id, s.preview?.path) { mutableStateOf<FsNode?>(null) }
    var input by remember(s.account?.scope, s.activeSession) { mutableStateOf<InputAction?>(null) }
    var deletingFile by remember(s.activeSession, s.authenticationNavigation, s.fileNavigation?.identity, s.directory) { mutableStateOf<AppModel.RemovalSelection?>(null) }
    var removalChoices by remember(s.activeSession, s.authenticationNavigation, s.fileNavigation?.identity, s.directory) { mutableStateOf<AppModel.RemovalSelection?>(null) }
    var deletingAlbum by remember { mutableStateOf<ClientAlbum?>(null) }
    var permissionRetry by remember(s.activeSession) { mutableStateOf(emptyList<ClientAlbum>()) }
    var downloadAlbums by remember(s.activeSession, s.authenticationNavigation) { mutableStateOf(emptyList<ClientAlbum>()) }
    var albumInformation by remember(s.account?.scope, s.authenticationNavigation) { mutableStateOf<ClientAlbum?>(null) }
    var computerInfo by remember { mutableStateOf(false) }
    var computerDetail by remember { mutableStateOf<Pair<com.hea.cli.common.scope.AccountRecord, String>?>(null) }
    var connectionInfo by remember { mutableStateOf(false) }
    var connectionFromComputer by remember { mutableStateOf(false) }
    var details by remember { mutableStateOf<String?>(null) }
    var fileDetails by remember(s.account?.scope, s.activeSession, s.directory, s.preview?.id, s.preview?.path) { mutableStateOf<FsNode?>(null) }
    val locationNode = fileDetails ?: s.preview
    val fileLocation = rememberFileLocation(locationNode, s, model)
    var consentPrompt by rememberSaveable { mutableStateOf(false) }
    var initialConsentHandled by rememberSaveable { mutableStateOf(false) }
    var legalDocument by rememberSaveable { mutableStateOf<LegalDocument?>(null) }
    var pendingNetwork by remember { mutableStateOf<(() -> Unit)?>(null) }
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val searchLocal = s.cachedSession || s.offlineBrowsing || s.activeSession?.mode == com.hea.cli.common.session.SessionMode.OFFLINE
    val search = remember(s.activeSession, searchLocal, s.needsPassword, s.authenticationNavigation) { SearchPresentation(model, scope, s.activeSession, searchLocal) }
    var searchResult by remember(search) { mutableStateOf(false) }
    var searchFolder by remember(search) { mutableStateOf<String?>(null) }
    val searchDirectoryPresented = searchResult && searchFolder != null
    val homeContent = miniApp == null && (page == Page.HOME || page == Page.FAVORITE_DIRECTORY) &&
        tab < 2 && s.activeSession != null && !s.needsPassword && s.preview == null && !showingIntro
    val filePull = if (isFlashNas && tab == 0 && s.account != null && s.preview == null && miniApp == null &&
        (page == Page.HOME || page == Page.FAVORITE_DIRECTORY)) key(s.account?.scope, s.activeSession, page, s.directory) {
        val pull = rememberPullToRefreshState()
        remember(pull) { FilePull(pull) }
    } else null
    // busy covers the checks on both sides of refreshing. Suppress the generic indicator for
    // the whole request, but only its original pane may draw the line.
    var fileRefreshOwner by remember { mutableStateOf<FilePull?>(null) }
    fun refreshContent(files: Boolean, albumList: Boolean = false) {
        if (files && !model.state.value.busy) fileRefreshOwner = filePull
        model.refreshContent(files, albumList)
    }
    if (fileRefreshOwner != null && !s.busy) LaunchedEffect(fileRefreshOwner) {
        model.state.first { !it.busy }
        fileRefreshOwner = null
    }
    fun mediaPresented() = page == Page.HOME && tab == 1 && (albumTab == 0 || model.state.value.album != null)
    fun itemsPresented() = (mediaPresented() || tab == 0 && (page == Page.FAVORITE_DIRECTORY ||
        page == Page.HOME && (!searchResult || searchDirectoryPresented) && model.fileFavorites == null)) && miniApp == null && model.state.value.preview == null &&
        !onboarding && legalDocument == null && model.state.value.account != null && !model.state.value.needsPassword
    SideEffect { model.presentFileSelectionPage(mediaPresented(), ::itemsPresented) }
    val selection = model.fileSelection?.takeIf { itemsPresented() && it.gallery == mediaPresented() && it.sourceCurrent() }
    fun requestRemoval(target: AppModel.RemovalSelection?, permanent: Boolean) {
        if (target == null || target.session != presented.activeSession || model.state.value.activeSession != target.session) return
        if (target.node.kind == FsNodeKind.DIRECTORY) selection?.reviewFolder(target, permanent)
        else if (permanent) deletingFile = target else model.remove(target, false)
    }
    val albumOverview = page == Page.HOME && tab == 1 && albumTab == 1 && s.album == null &&
        miniApp == null && s.preview == null && s.account != null && !s.needsPassword && !onboarding && legalDocument == null
    var selectedAlbums by remember(albumOverview, s.activeSession, s.localFileSource, s.collection?.id) { mutableStateOf<Set<String>?>(null) }
    fun toggleAlbum(id: String) {
        val ids = selectedAlbums.orEmpty()
        selectedAlbums = if (id in ids) ids - id else ids + id
    }
    var searchOriginTab by remember(search) { mutableIntStateOf(0) }
    var searchOriginAlbumTab by remember(search) { mutableIntStateOf(0) }
    val searchSaveable = key(search) { rememberSaveableStateHolder() }
    val browsingSaveable = rememberSaveableStateHolder()
    val trashSaveable = key(s.trashPresentation?.identity) { rememberSaveableStateHolder() }
    DisposableEffect(search) { onDispose { search.cancel(); model.discardSearchOrigin() } }
    LaunchedEffect(search) { if(page == Page.SEARCH && !search.isCurrent()) page = Page.HOME }
    LaunchedEffect(s.activeSession, s.localFileSource, s.needsPassword, favorites) {
        if(model.fileFavorites?.current() == false) {
            model.endFileFavorites()
        }
        if(favorites == null && (page == Page.FILE_FAVORITES || page == Page.FAVORITE_DIRECTORY)) page = Page.HOME
    }
    LaunchedEffect(s.activeSession, s.localFileSource, s.fileNavigation?.identity, s.directory, s.needsPassword, s.trashPresentation) {
        val entry = s.trashPresentation
        if(entry != null && !model.trashPresentationCurrent(entry, requireVisible = false)) model.endTrash()
        if(page == Page.TRASH && model.state.value.trashPresentation == null) page = fileUtilityParent
    }
    LaunchedEffect(s.activeSession, s.localFileSource, s.needsPassword) {
        if(s.activeSession != null && !s.needsPassword) model.refreshAccountRole()
    }
    fun leaveSearch() {
        model.retireFileSelectionPage()
        model.endFileFavorites()
        search.cancel(); searchResult = false; searchFolder = null
        searchSaveable.removeState("search"); model.discardSearchOrigin()
    }
    fun returnSearch(close: Boolean) {
        val owner = search.token()
        scope.launch {
            if(model.restoreSearchOrigin(consume = close) {
                search.isCurrent(owner) && (if(close) page == Page.SEARCH else searchResult)
            }) {
                tab = searchOriginTab; albumTab = searchOriginAlbumTab; searchResult = false; searchFolder = null
                if(close) { search.cancel(); searchSaveable.removeState("search"); page = Page.HOME }
                else page = Page.SEARCH
            }
        }
    }
    fun closeSearch() = returnSearch(true)
    fun openedContainingFolder(receipt: AppModel.FileLocationReceipt) {
        if(favorites != null && (page == Page.FILE_FAVORITES || page == Page.FAVORITE_DIRECTORY)) {
            favorites.enterContainingDirectory(receipt.location?.directoryPath ?: return)
            page = Page.FAVORITE_DIRECTORY; return
        }
        if(searchResult && search.isCurrent()) {
            searchFolder = receipt.location?.directoryPath
        } else {
            search.cancel(); searchResult = false; searchFolder = null; model.discardSearchOrigin()
        }
        tab = 0; page = Page.HOME
    }

    val refreshSnackbar = remember { SnackbarHostState() }
    var refreshNoticeHeight by remember { mutableIntStateOf(0) }
    val refreshNoticePadding = with(androidx.compose.ui.platform.LocalDensity.current) { refreshNoticeHeight.toDp() }
    val refreshFailedText = stringResource(R.string.mobile_refresh_failed)
    val refreshRetryText = stringResource(R.string.mobile_retry)
    LaunchedEffect(s.refreshCompleted, s.activeSession, page, tab, s.directory, s.album?.id, albumTab) {
        refreshSnackbar.currentSnackbarData?.dismiss()
        val target = s.refreshTarget
        val matches = (page == Page.HOME || page == Page.FAVORITE_DIRECTORY) && (target == "files" && tab == 0 || tab == 1 &&
            (target == "albums" && albumTab == 1 && s.album == null || target == "media" && (albumTab == 0 || s.album != null)))
        if(model.consumeRefreshFailure(s.refreshCompleted) && matches) {
            try {
                if(refreshSnackbar.showSnackbar(refreshFailedText, actionLabel = refreshRetryText) == SnackbarResult.ActionPerformed) {
                    refreshContent(files = target == "files", albumList = target == "albums")
                }
            }
            finally { refreshSnackbar.currentSnackbarData?.dismiss() }
        }
    }
    var returnPage by rememberSaveable { mutableStateOf<Page?>(null) }
    var returnAccount by rememberSaveable { mutableStateOf<String?>(null) }
    var lastAccount by rememberSaveable { mutableStateOf(s.account?.scope?.toString()) }
    // Recreating the activity must not replay an already handled account transition over the saved page.
    var handledAccountNavigation by rememberSaveable { mutableStateOf<ArrayList<String>?>(null) }
    val importedTarget = model.importedLoginTarget
    val accountNavigationEvent = arrayListOf(s.account?.scope?.server?.deviceId.orEmpty(), s.account?.scope?.userId.orEmpty(),
        s.authenticationNavigation.toString(), s.loginNavigation.toString())
    val restoringOwner = !model.restoreAttempted || model.restoringAccount
    LaunchedEffect(accountNavigationEvent, restoringOwner) {
        if (page == Page.BACKUP || page == Page.BACKUP_RECORDS) {
            when (backupNavigation(handledAccountNavigation, accountNavigationEvent, restoringOwner,
                s.needsPassword || s.offlineBrowsing || importedTarget != null || model.incomingConnection != null)) {
                BackupNavigation.WAIT_FOR_OWNER -> return@LaunchedEffect
                BackupNavigation.KEEP -> {
                    handledAccountNavigation = accountNavigationEvent
                    lastAccount = s.account?.scope?.toString()
                    return@LaunchedEffect
                }
                BackupNavigation.NORMAL -> Unit
            }
        }
        if(handledAccountNavigation == accountNavigationEvent) return@LaunchedEffect
        handledAccountNavigation = accountNavigationEvent
        if (model.incomingConnection != null && !s.needsPassword) return@LaunchedEffect
        val explicitTarget = model.importedLoginTarget
        if (explicitTarget != null) {
            if (s.activeSession == null || s.cachedSession || s.account?.scope?.server?.deviceId != explicitTarget) {
                page = Page.CONNECT
                connectionPage = ConnectionPage.CODE
                return@LaunchedEffect
            }
            model.showImportedLogin(null)
        }
        if (s.account == null && s.authenticationNavigation > 0) {
            val removed = s.removalNavigation == s.authenticationNavigation
            val enteringAuthentication = page != Page.CONNECT
            if (removed || s.needsPassword) {
                returnPage = null; returnAccount = null; lastAccount = null
                pendingNetwork = null
                connectionPage = ConnectionPage.CHOICES
                if (drawer.isOpen) drawer.close()
            } else if (enteringAuthentication) {
                returnPage = page.takeUnless { it == Page.SEARCH || it == Page.FILE_FAVORITES || it == Page.FAVORITE_DIRECTORY } ?: Page.HOME
                returnAccount = lastAccount
            }
            model.endFileFavorites()
            search.cancel(); searchResult = false; searchFolder = null; model.discardSearchOrigin(); requestedMiniApp = null
            menu = false; add = false; spacesMenu = false; nodeMenu = null; input = null
            deletingAlbum = null; albumInformation = null; computerInfo = false; computerDetail=null; connectionInfo = false; details = null
            page = Page.CONNECT
            if (model.savedLogin != null || model.savedReauthentication != null) connectionPage = ConnectionPage.ADDRESS
            else if (enteringAuthentication || s.offlineAccount == null) connectionPage = ConnectionPage.CHOICES
        } else {
            page = if (!s.offlineBrowsing && s.account?.scope != null && s.account?.scope?.toString() == returnAccount) returnPage ?: Page.HOME else Page.HOME
            if (s.offlineBrowsing) tab = 0
            lastAccount = s.account?.scope?.toString()
            returnPage = null; returnAccount = null
        }
    }
    val incoming = model.incomingConnection
    LaunchedEffect(incoming, s.legalReady, s.consentAccepted, s.busy, model.restoreAttempted, model.restoringAccount, handledAccountNavigation, accountNavigationEvent) {
        if (incoming == null || s.needsPassword || !s.legalReady || !s.consentAccepted || s.busy || !model.restoreAttempted || model.restoringAccount || handledAccountNavigation != accountNavigationEvent) return@LaunchedEffect
        model.traceConnectionImport("received_by_page", true)
        model.acceptImportedConnection(incoming)
        if (s.activeSession != null && incoming.imported?.deviceId == s.account?.scope?.server?.deviceId && !s.cachedSession) {
            connectionInfo = true
        } else {
            model.showImportedLogin(incoming.imported?.deviceId)
            model.consumeSavedLogin()
            requestedMiniApp = null
            page = Page.CONNECT
            connectionPage = ConnectionPage.CODE
        }
    }
    val noticeNavigation = s.noticeNavigation
    LaunchedEffect(noticeNavigation, accountNavigationEvent, handledAccountNavigation) {
        val event = noticeNavigation ?: return@LaunchedEffect
        val accepted = model.consumeTaskNotice(event) {
            val current = model.state.value
            handledAccountNavigation == accountNavigationEvent && accountNavigationEvent == arrayListOf(
                current.account?.scope?.server?.deviceId.orEmpty(), current.account?.scope?.userId.orEmpty(),
                current.authenticationNavigation.toString(), current.loginNavigation.toString())
        } ?: return@LaunchedEffect
        // No suspension between consumption and navigation: recreation only restores the saved page.
        model.retireFileSelectionPage(); model.endFileFavorites()
        search.cancel(); searchResult = false; searchFolder = null; model.discardSearchOrigin()
        if(s.preview != null) model.closePreview()
        requestedMiniApp = null; tab = 0
        model.endTrash()
        if (accepted.sync) {
            miniUpdate = false
            requestedMiniApp = "sync"
            page = Page.HOME
            tab = 2
        } else page = if(accepted.backup) Page.BACKUP_RECORDS else Page.TRANSFERS
    }
    fun connect() { model.showImportedLogin(null); model.retireFileSelectionPage(); model.endTrash(); leaveSearch(); model.clearConnectionSetup(); model.clearLoginPassword(); connectionPage = ConnectionPage.CHOICES; page = Page.CONNECT }
    fun transfers() {
        model.retireFileSelectionPage()
        if(page == Page.TRASH) { model.suspendTrash(); page = Page.TRANSFERS; return }
        if(favorites != null && (page == Page.FILE_FAVORITES || page == Page.FAVORITE_DIRECTORY)) {
            fileUtilityParent = page
        } else { fileUtilityParent = Page.HOME; leaveSearch() }
        if(s.preview != null) model.closePreview()
        page = Page.TRANSFERS
    }
    val pendingReceipts = s.downloadReceipts.takeIf { s.receiptOwner == s.activeSession }.orEmpty()
    val receipt = remember(pendingReceipts, s.tasks) {
        pendingReceipts.firstOrNull { target ->
            s.tasks.any { it.ref == target && com.hea.cli.mobile.client.DownloadFeedback.phase(it.state.name) != "queued" }
        } ?: pendingReceipts.lastOrNull()
    }
    val receiptRow = receipt?.let { target -> s.tasks.find { it.ref == target } }
    val albumResult = receiptRow?.albumImportResult()
    val phase = when (albumResult) {
        AlbumImportResult.COMPLETE -> "saved"
        AlbumImportResult.PARTIAL, AlbumImportResult.FAILED -> "failed"
        null -> com.hea.cli.mobile.client.DownloadFeedback.phase(receiptRow?.state?.name.orEmpty())
    }
    val receiptMessage = if (albumResult != null) {
        val text = when (albumResult) {
            AlbumImportResult.COMPLETE -> R.string.mobile_album_import_complete
            AlbumImportResult.PARTIAL -> R.string.mobile_album_import_partial
            AlbumImportResult.FAILED -> R.string.mobile_album_import_failed
        }
        stringResource(text) + " · " + receiptRow?.albumProgress().orEmpty()
    } else stringResource(when (phase) {
        "saved" -> R.string.mobile_saved_in_tasks
        "failed" -> R.string.mobile_download_failed_hint
        else -> R.string.mobile_download_added
    })
    val destinationText = stringResource(R.string.mobile_download_saved)
    val openText = stringResource(R.string.mobile_open_file)
    val transfersText = stringResource(R.string.mobile_transfers)
    LaunchedEffect(receipt, phase, s.activeSession) {
        val ref = receipt ?: return@LaunchedEffect
        if (phase == "cancelled") { model.finishReceipt(ref); return@LaunchedEffect }
        val label = if (phase == "saved" && albumResult == null && receiptRow != null) model.destinationLabel(receiptRow) else null
        val message = label?.let { "$destinationText $it" } ?: receiptMessage
        val result = refreshSnackbar.showSnackbar(message, actionLabel = if (label != null) openText else transfersText,
            duration = if (phase == "saved") SnackbarDuration.Long else SnackbarDuration.Short)
        if (phase != "queued") model.finishReceipt(ref)
        if (result == SnackbarResult.ActionPerformed) {
            if (label != null && receiptRow != null) model.taskResult(receiptRow) else transfers()
        }
    }
    fun backup() {
        model.dismissTaskNotice()
        page = Page.BACKUP
        model.backupSettings()
    }
    // Also load the settings after restoring a saved page. Do not start a scan on every refresh.
    LaunchedEffect(page, s.activeSession) {
        if (page == Page.BACKUP && s.activeSession != null && !s.backupReady && !model.loadingBackupSettings) {
            model.state.first { !it.busy }
            if (!model.state.value.backupReady) model.backupSettings()
        }
    }
    var miniBack by remember { mutableStateOf<(() -> Unit)?>(null) }
    fun back() {
        if (page == Page.CONNECT && legalDocument == null) { model.showImportedLogin(null); model.cancelDeviceConnection() }
        when {
            legalDocument != null -> legalDocument = null
            selectedAlbums != null -> selectedAlbums = null
            selection?.receipt != null -> selection.exitSelection()
            page == Page.SEARCH -> closeSearch()
            favorites != null && s.preview != null && (page == Page.FILE_FAVORITES || page == Page.FAVORITE_DIRECTORY) -> model.closePreview()
            page == Page.FILE_FAVORITES -> scope.launch {
                if(favorites == null || favorites.returnToCollection { page == Page.FILE_FAVORITES }) { model.endFileFavorites(); page = Page.HOME }
            }
            page == Page.FAVORITE_DIRECTORY && favorites != null -> {
                if(s.documentsOnly) model.backFiles()
                else if(favorites.atDirectoryEntry()) scope.launch {
                    if(favorites.returnToCollection { page == Page.FAVORITE_DIRECTORY }) page = Page.FILE_FAVORITES
                } else model.backFiles()
            }
            searchResult && s.preview != null -> {
                model.closePreview()
                if(searchFolder == null && s.previewOrigin == PreviewOrigin.SEARCH) { searchResult = false; page = Page.SEARCH }
            }
            page == Page.HOME && searchResult && (searchFolder == null || s.directory == searchFolder ||
                !s.directory.startsWith(requireNotNull(searchFolder) + "/")) -> returnSearch(false)
            miniApp != null -> miniBack?.invoke() ?: run { requestedMiniApp = null }
            s.preview != null -> model.closePreview()
            page == Page.BACKUP_RECORDS -> page = Page.BACKUP
            page == Page.DEVICES -> {
                scope.launch { if(model.restoreDeviceOrigin(presented) { page == Page.DEVICES }) page = fileUtilityParent.takeUnless { it == Page.FAVORITE_DIRECTORY && favorites == null } ?: Page.HOME }
            }
            page == Page.TRANSFERS && model.state.value.trashPresentation != null -> page = Page.TRASH
            page == Page.TRASH || page == Page.TRANSFERS -> {
                if(page == Page.TRASH) model.endTrash()
                if(page == Page.TRANSFERS) model.returnToRemoval()
                page = fileUtilityParent.takeUnless { (it == Page.FAVORITE_DIRECTORY || it == Page.FILE_FAVORITES) && favorites == null } ?: Page.HOME
            }
            page == Page.CONNECT && connectionPage != ConnectionPage.CHOICES -> {
                model.stopDiscovery(); model.cancelDeviceConnection(); model.clearConnectionSetup(); model.clearLoginPassword()
                connectionPage = ConnectionPage.CHOICES
            }
            page != Page.HOME -> { if(page == Page.CONNECT) { model.stopDiscovery(); model.cancelDeviceConnection(); model.clearConnectionSetup(); model.clearLoginPassword() }; page = Page.HOME }
            tab == 3 && minePage != MinePage.ROOT -> { minePage = if(minePage == MinePage.ABOUT || minePage == MinePage.LANGUAGE) MinePage.SETTINGS else MinePage.ROOT }
            tab == 0 && (s.documentsOnly || s.directory != navigationRoot) -> model.backFiles()
            tab == 0 && directRoot -> { if(model.beginDevices(presented)) { model.retireFileSelectionPage(); fileUtilityParent = Page.HOME; page = Page.DEVICES } }
            tab == 1 && s.album != null -> { model.albums(); albumTab = 1 }
            tab == 1 && albumTab == 1 && s.collection != null -> model.albums(collection = null)
        }
    }
    LaunchedEffect(s.legalReady) {
        if (s.legalReady && !initialConsentHandled) {
            initialConsentHandled = true
            if (!s.consentAccepted) consentPrompt = true
        }
    }
    LaunchedEffect(model.consentRequested) { if(model.consentRequested) consentPrompt = true }
    LaunchedEffect(page, s.activeSession) {
        model.leaveRemovalTasks(page == Page.TRANSFERS, s.activeSession)
    }
    LaunchedEffect(page, tab, albumTab, s.album?.id, s.preview, miniApp, searchResult, searchFolder) {
        model.visibleContent(when {
            s.preview != null || miniApp != null -> null
            page == Page.FAVORITE_DIRECTORY && favorites != null && tab == 0 -> AppModel.ContentView.FILES
            page != Page.HOME || searchResult && !searchDirectoryPresented -> null
            tab == 0 -> AppModel.ContentView.FILES
            tab == 1 && albumTab == 1 && s.album == null -> AppModel.ContentView.ALBUMS
            tab == 1 -> AppModel.ContentView.MEDIA
            else -> null
        })
    }
    ProductTheme(s.appearance, showingIntro = showingIntro) {
        if (!s.needsPassword && gateway != null && gateway.notificationOffer.collectAsStateWithLifecycle().value) {
            AlertDialog(onDismissRequest = { gateway.answerNotificationOffer(false) },
                icon = { Icon(ImageVector.vectorResource(R.drawable.material_symbol_bell), null, tint = MaterialTheme.colorScheme.primary) },
                title = { Text(stringResource(R.string.mobile_notifications)) },
                text = { Text(stringResource(com.hea.cli.mobile.shared.R.string.hea_notification_prompt)) },
                confirmButton = { Button(onClick = { gateway.answerNotificationOffer(true) }) {
                    Text(stringResource(com.hea.cli.mobile.shared.R.string.hea_notification_enable)) } },
                dismissButton = { TextButton(onClick = { gateway.answerNotificationOffer(false) }) {
                    Text(stringResource(com.hea.cli.mobile.shared.R.string.hea_notification_later)) } })
        }
      AppWindow(folds, tab, { model.endTrash(); leaveSearch(); if(s.preview != null) model.closePreview(); tab = it; requestedMiniApp = null; model.showImportedLogin(null); page = Page.HOME; model.stopDiscovery(); model.cancelDeviceConnection(); model.clearConnectionSetup(); model.clearLoginPassword() }, s.computer, twoPane = !s.needsPassword && ((s.account == null && tab != 2) || page == Page.CONNECT || initializing), showNavigation = !s.needsPassword && s.preview == null && !onboarding && page != Page.SEARCH && (!searchResult || searchDirectoryPresented || favorites != null), preferences = s.account != null && tab == 3 && page == Page.HOME,
          windowReported = windowReported, recreated = recreated, recordLayout = model::recordWindowLayout) {
        if (s.needsPassword) {
            RequiredPasswordPage(s, model)
            return@AppWindow
        }
        val compactNavigation = LocalCompactNavigation.current
        BackHandler(drawer.isOpen) { scope.launch { drawer.close() } }
        BackHandler(!drawer.isOpen && (selectedAlbums != null || selection?.receipt != null || searchResult || miniApp != null || legalDocument != null || page != Page.HOME || (tab == 3 && minePage != MinePage.ROOT) || s.preview != null || (tab == 0 && (s.directory != navigationRoot || directRoot || s.documentsOnly)) || (tab == 1 && (s.album != null || albumTab == 1 && s.collection != null)))) { back() }
        var confirmDrawerLogout by remember(s.activeSession) { mutableStateOf(false) }
        if (confirmDrawerLogout) LogoutConfirmation(model, s) { confirmDrawerLogout = false }
        ModalNavigationDrawer(drawerState = drawer, gesturesEnabled = drawer.isOpen, drawerContent = {
            ModalDrawerSheet {
                var computerSearch by remember { mutableStateOf("") }
                Text(stringResource(R.string.mobile_my_computers), Modifier.padding(24.dp), style = MaterialTheme.typography.titleLarge)
                OutlinedTextField(computerSearch, { computerSearch = it }, placeholder = { Text(stringResource(R.string.mobile_search_computers)) },
                    singleLine = true, modifier = Modifier.padding(horizontal = 18.dp).fillMaxWidth(),
                    leadingIcon = { Icon(ImageVector.vectorResource(R.drawable.material_symbol_search), null) })
                val computerRows = com.hea.cli.mobile.client.computerAccountRows(
                    s.knownComputers, s.accountPresentations, s.effectiveScope, s.nickname, computerSearch)
                val savedDevices = s.knownComputers.filter { computer ->
                    val server = computer.server
                    computer.accounts.isEmpty() && listOfNotNull(server.accessName, server.displayName, server.identity.deviceId)
                        .any { it.contains(computerSearch.trim(), ignoreCase = true) }
                }
                var deviceDetail by remember { mutableStateOf<com.hea.cli.common.scope.ServerIdentity?>(null) }
                savedDevices.firstOrNull { it.server.identity == deviceDetail }?.let {
                    SavedDeviceDetails(model, it.server, null, s) { deviceDetail = null }
                }
                LazyColumn(Modifier.weight(1f).padding(vertical = 12.dp)) {
                    if(s.computersLoading) item {
                        Text(stringResource(R.string.mobile_loading_data), Modifier.padding(24.dp))
                    }
                    if(!s.computersLoading && !s.computersLoaded && !s.computersFailed) item {
                        TextButton(onClick = model::mineOverview, modifier = Modifier.padding(horizontal = 24.dp)) { Text(stringResource(R.string.mobile_retry)) }
                    }
                    if(s.computersFailed) item {
                        Column(Modifier.padding(horizontal = 24.dp)) {
                            Text(stringResource(R.string.mobile_accounts_load_failed))
                            TextButton(onClick = model::mineOverview, enabled = !s.computersLoading) { Text(stringResource(R.string.mobile_retry)) }
                        }
                    }
                    if(s.computersLoaded && !s.computersLoading && !s.computersFailed && s.knownComputers.isEmpty()) item {
                        Text(stringResource(R.string.mobile_accounts_empty), Modifier.padding(24.dp))
                    }
                    if(s.computersLoaded && s.knownComputers.isNotEmpty() && computerSearch.isNotBlank() && computerRows.isEmpty() && savedDevices.isEmpty()) item {
                        Column(Modifier.padding(horizontal = 24.dp)) {
                            Text(stringResource(R.string.mobile_accounts_no_match))
                            TextButton(onClick = { computerSearch = "" }) { Text(stringResource(R.string.mobile_clear_search)) }
                        }
                    }
                    items(savedDevices, key = { "saved-device:${it.server.identity.deviceId}" }) { row ->
                        NavigationDrawerItem(
                            label = { Text(row.server.displayName ?: row.server.accessName ?: row.server.identity.deviceId) },
                            selected = false, icon = { Icon(ImageVector.vectorResource(R.drawable.material_symbol_computer), null) },
                            badge = { Icon(ImageVector.vectorResource(R.drawable.material_symbol_info), stringResource(R.string.mobile_computer_info)) },
                            onClick = { deviceDetail = row.server.identity }, modifier = Modifier.padding(horizontal = 12.dp))
                    }
                    items(computerRows, key = { "${it.account.scope.server.deviceId}|${it.account.scope.userId}" }) { row ->
                        NavigationDrawerItem(
                            label = { Column {
                                BoxWithConstraints(Modifier.fillMaxWidth()) {
                                    val primaryMaxWidth = maxWidth * 0.65f
                                    val secondary = row.deviceName?.takeIf { row.serviceName != null && it != row.serviceName }
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(row.serviceName ?: row.deviceName ?: row.account.scope.server.deviceId,
                                            modifier = if(secondary != null) Modifier.widthIn(max = primaryMaxWidth) else Modifier.weight(1f),
                                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        secondary?.let { Text("（$it）", modifier = Modifier.weight(1f),
                                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis) }
                                    }
                                }
                                if (row.subtitle != null) SavedAccountLabel(row, compact = true)
                                else if (row.selected) CurrentAccountLabel()
                            } }, selected = row.selected,
                            icon = { Icon(ImageVector.vectorResource(R.drawable.material_symbol_computer), null) },
                            badge = { Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onClick = { computerDetail=row.account to row.name; computerInfo=true }) {
                                    Icon(ImageVector.vectorResource(R.drawable.material_symbol_info),
                                        "${stringResource(R.string.mobile_computer_info)} · ${row.name} · ${row.spokenAccount()}")
                                }
                            } },
                            onClick = { scope.launch { drawer.close() }; model.selectSavedAccount(row.account) { connectionPage = ConnectionPage.ADDRESS; page = Page.CONNECT } },
                            modifier = Modifier.padding(horizontal = 12.dp))
                    }
                }
                NavigationDrawerItem(label = { Text(stringResource(R.string.mobile_add_computer)) }, selected = false,
                    icon = { Icon(ImageVector.vectorResource(R.drawable.material_symbol_plus), null) }, onClick = { scope.launch { drawer.close() }; connect() })
                if (com.hea.cli.mobile.testhost.BuildConfig.USER_GUIDE_URL.isNotBlank()) NavigationDrawerItem(label = { Text(stringResource(R.string.mobile_help)) }, selected = false,
                    icon = { Icon(ImageVector.vectorResource(R.drawable.material_symbol_doc), null) }, onClick = { scope.launch { drawer.close() }; openGuide() })
                if (s.activeSession != null) TextButton(enabled = !s.busy, onClick = {
                    scope.launch { drawer.close() }
                    confirmDrawerLogout = true
                }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.mobile_logout_current), color = MaterialTheme.colorScheme.error)
                }

            }
        }) {
            Scaffold(contentWindowInsets = WindowInsets(0, 0, 0, 0), topBar = {
                if (miniApp == null && tab != 2 && legalDocument == null && s.account == null && page == Page.HOME && !s.needsPassword && (tab < 2 || minePage == MinePage.ROOT)) Spacer(Modifier.height(57.dp))
                if (selectedAlbums != null) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        ActionIcon(ImageVector.vectorResource(R.drawable.material_symbol_close), R.string.mobile_exit_selection) { selectedAlbums = null }
                        Text(stringResource(R.string.mobile_selected_files, selectedAlbums.orEmpty().size), Modifier.weight(1f))
                        TextButton(onClick = {
                            val ids = s.albums.map { it.id }.toSet()
                            selectedAlbums = if (selectedAlbums.orEmpty().containsAll(ids)) emptySet() else ids
                        }) { Text(stringResource(R.string.mobile_select_loaded)) }
                    }
                } else if(selection?.receipt != null) FileSelectionHeader(selection, s)
                else if (page != Page.SEARCH && legalDocument == null && s.preview == null && (tab == 2 || s.account != null || page != Page.HOME || s.needsPassword || tab == 3 && minePage != MinePage.ROOT)) TopAppBar(expandedHeight = 57.dp, windowInsets = WindowInsets(0, 0, 0, 0), title = {
                    Column {
                        if (miniApp == null && page == Page.HOME && !initializing && tab == 0 && s.directory == navigationRoot && !directRoot) Box {
                            TextButton(onClick = { spacesMenu = true }, enabled = !s.busy && (spaceEntries.isNotEmpty() || s.navigationLoading || s.navigationFailed), contentPadding = PaddingValues(0.dp)) {
                                Text(fileBoundaryLabel(s.fileBoundary),
                                    style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
                                if(spaceEntries.isNotEmpty()) Icon(ImageVector.vectorResource(R.drawable.material_symbol_down), null, Modifier.size(18.dp))
                            }
                            DropdownMenu(spacesMenu, { spacesMenu = false }) {
                                if(s.navigationLoading) DropdownMenuItem(text = { Text(stringResource(R.string.mobile_loading_data)) }, onClick = {}, enabled = false)
                                if(s.navigationFailed) {
                                    DropdownMenuItem(text = { Text(stringResource(R.string.mobile_search_location_failed)) }, onClick = {}, enabled = false)
                                    DropdownMenuItem(text = { Text(stringResource(R.string.mobile_retry)) }, onClick = { model.retryNavigationCatalog(presented); spacesMenu = false })
                                }
                                spaceEntries.forEach { (root, target) -> DropdownMenuItem(
                                    text = { Text(fileBoundaryLabel(target)) },
                                    onClick = { if(model.root(root, presented)) { spacesMenu = false; leaveSearch() } }) }
                            }
                        } else if (!(page == Page.HOME && tab == 1 && !initializing)) Text(if (initializing) stringResource(R.string.mobile_setup_account) else when(page) {
                            Page.CONNECT -> stringResource(when(connectionPage) {
                                ConnectionPage.CHOICES -> R.string.mobile_add_computer
                                ConnectionPage.CODE -> if (registering) R.string.mobile_create_account else R.string.mobile_login_computer
                                ConnectionPage.NEARBY -> R.string.mobile_discover
                                ConnectionPage.ADDRESS -> if (registering) R.string.mobile_create_account else R.string.mobile_login_computer
                            })
                            Page.BACKUP -> stringResource(R.string.mobile_backup)
                            Page.BACKUP_RECORDS -> stringResource(R.string.mobile_backup_records)
                            Page.TRANSFERS -> stringResource(R.string.mobile_transfer_history)
                            Page.FILE_FAVORITES -> stringResource(R.string.mobile_favorites)
                            Page.FAVORITE_DIRECTORY -> if(s.directory == navigationRoot) fileBoundaryLabel(s.fileBoundary) else s.directory.substringAfterLast('/')
                            Page.TRASH -> stringResource(R.string.mobile_recycle_bin)
                            Page.DEVICES -> stringResource(R.string.mobile_storage_devices)
                            else -> if(miniApp != null) stringResource(miniTitle(miniApp)) else if(tab == 0) (if(s.directory != navigationRoot) s.directory.substringAfterLast('/') else fileBoundaryLabel(s.fileBoundary))
                                else if(tab == 2) stringResource(R.string.mobile_more) else if(tab == 1) (s.album?.name ?: s.collection?.takeIf { albumTab == 1 }?.name ?: stringResource(R.string.mobile_albums)) else if(minePage == MinePage.ROOT) (s.nickname ?: s.account?.user?.userName ?: stringResource(R.string.mobile_mine)) else stringResource(when(minePage) { MinePage.STORAGE -> R.string.mobile_offline_storage; MinePage.ROOT -> R.string.mobile_mine; MinePage.SETTINGS -> R.string.mobile_settings; MinePage.LANGUAGE -> R.string.mobile_language; MinePage.ABOUT -> R.string.mobile_about })
                        }, style = MaterialTheme.typography.titleMedium, maxLines = if(page == Page.TRASH || page == Page.HOME && tab == 0 && androidx.compose.ui.platform.LocalDensity.current.fontScale < 1.7f) 1 else 2, overflow = TextOverflow.Ellipsis)
                    }
                }, navigationIcon = {
                    if (initializing) Unit
                    else if(searchResult || miniApp != null || page != Page.HOME || tab == 3 && minePage != MinePage.ROOT || tab == 0 && (s.directory != navigationRoot || directRoot) )
                        ActionIcon(ImageVector.vectorResource(R.drawable.material_symbol_back), R.string.mobile_back) { back() }
                    else if(s.account != null) Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { model.mineOverview(); scope.launch { drawer.open() } }) {
                            Box(Modifier.size(40.dp).background(MaterialTheme.colorScheme.secondaryContainer, CircleShape), contentAlignment = Alignment.Center) {
                                Text((s.nickname ?: s.account?.user?.userName).orEmpty().take(1).uppercase(), color = MaterialTheme.colorScheme.onSecondaryContainer, fontWeight = FontWeight.SemiBold)
                            }
                        }
                        IconButton(onClick = { connectionInfo = true }, modifier = Modifier.width(32.dp)) {
                            val display = s.connectionDisplay()
                            val icon = when (display.indicator) {
                                ConnectionIndicator.DIRECT -> R.drawable.material_symbol_direct
                                ConnectionIndicator.RELAY -> R.drawable.material_symbol_relay
                                ConnectionIndicator.CHECKING -> R.drawable.material_symbol_refresh
                                ConnectionIndicator.UNCONFIRMED -> R.drawable.material_symbol_link
                                ConnectionIndicator.OFFLINE -> R.drawable.material_symbol_offline
                            }
                            LaunchedEffect(s.network?.transport, display) {
                                model.recordConnectionIndicator(s.network?.transport, display)
                            }
                            Icon(ImageVector.vectorResource(icon), connectionLabel(s, display) + " · " +
                                stringResource(R.string.mobile_connection_details), Modifier.size(20.dp),
                                tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                }, actions = {
                    if(tab == 2 && page == Page.HOME && miniApp == null && s.account != null && !initializing)
                        TextButton(onClick={miniOrderEditing=true}) {Text(stringResource(R.string.mini_order_edit))}

                    if (trialInfoAvailable) {
                        ActionIcon(ImageVector.vectorResource(R.drawable.material_symbol_info), R.string.mobile_trial_info) {
                            showTrialInfo = true
                        }
                    }
                    if (initializing) TextButton(onClick = model::logout, enabled = !s.busy) {
                        Text(stringResource(R.string.mobile_logout), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if(page == Page.BACKUP) ActionIcon(ImageVector.vectorResource(R.drawable.material_symbol_restore),R.string.mobile_backup_records) {page=Page.BACKUP_RECORDS}
                    if(page == Page.TRASH && s.account != null) {
                        if(s.systemTrashSelected && s.trashScope?.systemVisible == true) ActionIcon(ImageVector.vectorResource(R.drawable.material_symbol_info), R.string.mobile_trash_help) { trashHelp = true }
                        if(!s.systemTrashSelected) Box {
                            ActionIcon(ImageVector.vectorResource(R.drawable.material_symbol_more), R.string.mobile_more) { trashMenu = true }
                            DropdownMenu(trashMenu, { trashMenu = false }) {
                                DropdownMenuItem(text = { Text(stringResource(R.string.mobile_empty_trash)) },
                                    enabled = !s.busy && !s.trashBusy && s.trash.isNotEmpty(), onClick = {
                                        trashMenu = false; model.prepareTrashDeletion(presentation = s.trashPresentation, range = s.trashRange)
                                    })
                            }
                        }
                        ActionIcon(ImageVector.vectorResource(R.drawable.material_symbol_transfer), R.string.mobile_transfers) { transfers() }
                    }
                    if(miniApp == null && (page == Page.HOME || page == Page.FAVORITE_DIRECTORY) && s.account != null && !initializing) {
                        if(tab < 2 && page == Page.HOME) ActionIcon(ImageVector.vectorResource(R.drawable.material_symbol_search), R.string.mobile_search) {
                            model.retireFileSelectionPage()
                            searchResult = false; searchFolder = null
                            model.rememberSearchOrigin(); searchOriginTab = tab; searchOriginAlbumTab = albumTab
                            searchSaveable.removeState("search"); search.draft = ""; search.selected = null; search.reset(); page = Page.SEARCH
                        }
                        if(tab == 1) ActionIcon(ImageVector.vectorResource(R.drawable.material_symbol_plus), R.string.mobile_add) { add = true }
                        if(tab < 2) Box {
                            ActionIcon(ImageVector.vectorResource(R.drawable.material_symbol_more), R.string.mobile_more) { menu = true }
                            DropdownMenu(menu, { menu = false }) {
                                if(selection != null || albumOverview) DropdownMenuItem(text = { Text(stringResource(R.string.mobile_select_files)) },
                                    enabled = !s.busy, onClick = { menu = false; if (albumOverview) selectedAlbums = emptySet() else selection?.begin() })
                                if (tab == 0) {
                                    DropdownMenuItem(text = { Text(stringResource(R.string.mobile_favorites)) }, onClick = {
                                        menu = false
                                        if (page == Page.FAVORITE_DIRECTORY && favorites != null) {
                                            scope.launch { if (favorites.returnToCollection { page == Page.FAVORITE_DIRECTORY }) page = Page.FILE_FAVORITES }
                                        } else if (model.beginFileFavorites(presented)) {
                                            model.retireFileSelectionPage()
                                            page = Page.FILE_FAVORITES
                                        }
                                    })
                                    DropdownMenuItem(text = { Text(stringResource(R.string.mobile_recycle_bin)) }, onClick = {
                                        menu = false
                                        if (s.trashEntryScope(presented)?.entryVisible == true) {
                                            if (model.beginTrash(presented) { tab == 0 && page == Page.TRASH }) {
                                                model.retireFileSelectionPage()
                                                fileUtilityParent = page
                                                page = Page.TRASH
                                                model.trash()
                                            }
                                        } else checkFileTrash = true
                                    })
                                }
                                if(tab == 0) DropdownMenuItem(text = { Text(stringResource(R.string.mobile_hidden)) }, trailingIcon = { Checkbox(s.hidden, null) }, modifier = Modifier.semantics { role = Role.Checkbox; toggleableState = androidx.compose.ui.state.ToggleableState(s.hidden) }, onClick = { menu = false; model.sort(s.sort, s.descending, !s.hidden) })
                                DropdownMenuItem(text = { Text(stringResource(R.string.mobile_refresh)) }, enabled = !s.busy, onClick = { menu = false; refreshContent(files = tab == 0, albumList = albumTab == 1 && s.album == null) })
                                if(tab == 1) {
                                    DropdownMenuItem(text = { Text(stringResource(R.string.mobile_backup)) }, onClick = { menu = false; backup() })
                                    s.album?.let { album ->
                                        if (!s.localFileSource && !s.needsPassword && s.activeSession != null) {
                                            DropdownMenuItem(text = { Text(stringResource(R.string.mobile_reanalyze_album)) },
                                                enabled = !s.busy, onClick = {
                                                    menu = false
                                                    reanalysis = ReanalysisTarget(album.name, albumId = album.id)
                                                })
                                        }
                                        DropdownMenuItem(text = { Text(stringResource(R.string.mobile_rename)) }, onClick = { menu = false; input = InputAction(R.string.mobile_rename, album.name) { model.renameAlbum(album, it) } })
                                        DropdownMenuItem(text = { Text(stringResource(R.string.mobile_remove_album)) }, onClick = { menu = false; deletingAlbum = album })
                                    }
                                }
                            }
                        }
                        if(tab < 2) ActionIcon(ImageVector.vectorResource(R.drawable.material_symbol_transfer), R.string.mobile_transfers) { transfers() }
                    }
                })
            }, bottomBar = {
                Column {
                    if (selectedAlbums != null) {
                        val chosen = s.albums.filter { it.id in selectedAlbums.orEmpty() }
                        var batchMenu by remember { mutableStateOf(false) }
                        val enabled = chosen.isNotEmpty() && !s.localFileSource && !s.busy
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                            TextButton(onClick = { downloadAlbums = chosen; selectedAlbums = null }, enabled = enabled) {
                                Text(stringResource(R.string.mobile_download))
                            }
                            Box {
                                TextButton(onClick = { batchMenu = true }, enabled = enabled) { Text(stringResource(R.string.mobile_more)) }
                                DropdownMenu(batchMenu, { batchMenu = false }) {
                                    for (show in listOf(false, true)) {
                                        DropdownMenuItem(text = { Text(stringResource(if (show) R.string.mobile_album_show_in_all else R.string.mobile_album_hide)) },
                                            enabled = enabled && chosen.any { it.showInAll != show }, onClick = {
                                                batchMenu = false
                                                model.setAlbumsVisibility(chosen, show) { id ->
                                                    selectedAlbums = selectedAlbums?.minus(id)?.takeIf { it.isNotEmpty() }
                                                }
                                            })
                                    }
                                }
                            }
                        }
                    } else if(selection?.receipt != null) FileSelectionActions(selection, s)
                if(s.preview == null && (!searchResult || searchDirectoryPresented || favorites != null) && !onboarding && legalDocument == null && (page == Page.HOME || page == Page.CONNECT || page == Page.BACKUP || page == Page.FILE_FAVORITES || page == Page.FAVORITE_DIRECTORY || page == Page.TRASH || page == Page.DEVICES || page == Page.TRANSFERS || page == Page.BACKUP_RECORDS) && compactNavigation) ProductBottomNavigation(tab) { index ->
                    model.endTrash(); leaveSearch(); if(s.preview != null) model.closePreview(); tab = index; requestedMiniApp = null; model.showImportedLogin(null); page = Page.HOME; model.stopDiscovery(); model.cancelDeviceConnection(); model.clearConnectionSetup(); model.clearLoginPassword()
                }
                }
            }, floatingActionButton = {
                if(selection?.receipt == null && selection?.busy != true && miniApp == null && (page == Page.HOME || page == Page.FAVORITE_DIRECTORY) && tab == 0 && !s.documentsOnly && s.preview == null && s.account != null && s.personalRoot != null && s.directory.isNotEmpty() && !s.busy) FloatingActionButton(
                    onClick = { add = true }, modifier = Modifier.padding(bottom = refreshNoticePadding),
                    containerColor = if (isFlashNas) FlashAction else FloatingActionButtonDefaults.containerColor,
                    contentColor = if (isFlashNas) FlashActionInk else contentColorFor(FloatingActionButtonDefaults.containerColor),
                ) { Icon(ImageVector.vectorResource(R.drawable.material_symbol_plus), stringResource(R.string.mobile_add)) }
            }) { padding ->
                val restoring = s.account == null && page == Page.HOME &&
                    (!s.legalReady || !model.startupIdentityLoaded || model.restoringAccount && s.consentAccepted)
                val setup = s.account != null && s.personalRoot == null && !s.cachedSession && !s.needsPassword
                val reconnect = homeContent && s.recoveringFiles
                val cachedFiles = homeContent && tab == 0 && s.showDirectoryCacheLabel
                val busyTrack = s.busy && fileRefreshOwner == null && !s.filesLoading && !s.refreshing && !s.mediaLoading && !s.albumsLoading &&
                    !(restoring && tab < 2) && !s.preparingFile && s.preview == null && !showingIntro && !setup &&
                    page != Page.BACKUP && selection?.busy != true && !s.cacheLoading && !reconnect
                val panePull = if (!isFlashNas || setup || s.preview != null || miniApp != null ||
                    showingIntro || page == Page.BACKUP) null else filePull ?: key(
                    s.account?.scope, s.activeSession, page, tab, minePage, albumTab, s.album?.id,
                    s.collection?.id, s.mediaFilter, s.needsPassword, s.systemTrashSelected
                ) {
                    val state = rememberPullToRefreshState()
                    remember(state) { FilePull(state) }
                }
                // A request already in flight must not light up a newly selected page.
                val busyOwner = remember(s.busy) { panePull }
                Box(Modifier.padding(padding).fillMaxSize()) {
                CompositionLocalProvider(LocalPagePull provides panePull) {
                Column(Modifier.fillMaxSize()) {
                    if (reconnect || cachedFiles) ConnectionStatusRow(
                        attempting = s.recoveryInProgress, cached = cachedFiles,
                        retry = if (reconnect) ({ model.retryCurrentConnection(presented) }) else null)
                    when {
                        s.preview != null -> Preview(s, model, { nodeMenu = s.preview }, close = { back() }, location = fileLocation)
                        s.account != null && s.personalRoot == null && !s.cachedSession -> AccountSetupPage(s, model)
                        page == Page.CONNECT -> androidx.compose.runtime.key(importedTarget, s.removalNavigation) {
                            ConnectPage(s, model, connectionPage, { if (it != ConnectionPage.CODE) model.showImportedLogin(null); connectionPage = it }, { model.showImportedLogin(null); page = Page.HOME },
                                trialInfoTarget = { trialInfoDevice = it }) { action ->
                                if (model.networkPermitted()) action() else pendingNetwork = action
                            }
                        }
                        page == Page.SEARCH -> searchSaveable.SaveableStateProvider("search") {
                            SearchPage(search, model, ::closeSearch) { hit, siblings ->
                                if(model.state.value.busy) return@SearchPage
                                val node = hit.file
                                if(node?.kind == FsNodeKind.DIRECTORY) {
                                    search.openDirectory(node) { searchResult = true; searchFolder = node.path.value; tab = 0; page = Page.HOME }
                                } else {
                                    search.cover(); searchResult = true; searchFolder = null; page = Page.HOME
                                    hit.album?.let { tab = 1; albumTab = 0; model.media(it) }
                                    node?.let { model.openSearchFile(it, siblings) }
                                }
                            }
                        }
                        miniApp != null -> key(miniApp, s.account?.scope, s.activeSession?.generation) {
                            MiniAppPage(miniApp, model, s.account?.scope?.toString().orEmpty()+":"+s.activeSession?.generation.orEmpty(), exit = { requestedMiniApp = null }, registerBack = { miniBack = it }, initialUpdate=miniUpdate)
                        }
                        page == Page.HOME && tab == 2 -> MorePage(model, editing=miniOrderEditing, closeEditor={miniOrderEditing=false}, update={ id -> miniUpdate=true;requestedMiniApp = id }) { id ->
                            val open = { if(s.account==null) connect() else {miniUpdate=false;requestedMiniApp = id} }
                            if(model.networkPermitted()) open() else { pendingNetwork = open }
                        }
                        s.account == null -> if(tab == 3) MineContent(minePage, model, s, { minePage = it }, ::connect, { consentPrompt = true }, { legalDocument = it })
                        else if(!s.legalReady || !model.startupIdentityLoaded || model.restoringAccount && s.consentAccepted) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            RecoveryWait(showingIntro) {
                                val identity = model.restoringIdentity?.takeIf { s.legalReady && s.consentAccepted }
                                Text(stringResource(if (identity != null) R.string.mobile_restoring_connection
                                    else R.string.mobile_loading_data), maxLines = 2,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        else if(model.restoreFailed) Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(stringResource(R.string.mobile_no_reachable_addresses))
                            TextButton(onClick = { model.retryRestore() }, enabled = !s.busy) { Text(stringResource(R.string.mobile_retry)) }
                        } else Welcome(::connect)
                        page == Page.BACKUP -> BackupPage(s, model) { page = Page.BACKUP_RECORDS }
                        page == Page.TRANSFERS || page == Page.BACKUP_RECORDS -> TaskPage(s, model, page == Page.BACKUP_RECORDS)
                        page == Page.TRASH -> trashSaveable.SaveableStateProvider("trash") { TrashPage(s, model) }
                        page == Page.DEVICES -> {
                            DisposableEffect(model, s.activeSession, s.localFileSource) {
                                val owner = model.presentStorageDevices()
                                onDispose { model.retireStorageDevices(owner) }
                            }
                            val browser = remember(s.activeSession) { com.hea.cli.mobile.client.ClientStorageBrowser() }
                            var revision by remember { mutableIntStateOf(0) }
                            val devices = remember(s.storageDevices, revision) { browser.ordered(s.storageDevices.orEmpty()) }
                            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(stringResource(R.string.mobile_storage_devices), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                                ActionIcon(ImageVector.vectorResource(if(browser.grid) R.drawable.material_symbol_list else R.drawable.material_symbol_grid), R.string.mobile_layout) { browser.toggleLayout(); revision++ }
                            }
                            HorizontalDivider()
                            PagePullToRefreshBox(isRefreshing = s.storageDevicesLoading, onRefresh = model::refreshStorageDevices, modifier = Modifier.fillMaxSize()) {
                                LazyColumn(Modifier.fillMaxSize()) {
                                    if(s.storageDevicesFailed) item { Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Text(stringResource(R.string.mobile_refresh_failed), Modifier.weight(1f))
                                        TextButton(onClick = model::refreshStorageDevices) { Text(stringResource(R.string.mobile_retry)) }
                                    } }
                                    if(devices.isEmpty() && !s.storageDevicesLoading && !s.storageDevicesFailed) item { Text(stringResource(R.string.mobile_no_storage_devices), Modifier.padding(16.dp)) }
                                    items(devices.chunked(if(browser.grid) 2 else 1)) { row ->
                                        Row(Modifier.fillMaxWidth()) {
                                            row.forEach { device ->
                                                val entry = device.entries.singleOrNull()
                                                val open = { if(entry != null && model.root(entry, presented, fromDevices = true)) { page = Page.HOME; tab = 0 } }
                                                Column(Modifier.weight(1f).clickable(enabled = entry != null && !s.storageDevicesLoading && s.rootTarget(entry.path) != null, onClick = open)) {
                                                    if(browser.grid) Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                                        Icon(ImageVector.vectorResource(R.drawable.material_symbol_folder), null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
                                                        Text(device.name, style = MaterialTheme.typography.bodyMedium)
                                                        Text(stringResource(R.string.mobile_device_usage, device.usedCapacity, device.totalCapacity), style = MaterialTheme.typography.bodySmall)
                                                    } else Row(Modifier.fillMaxWidth().heightIn(min = 68.dp).padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                                        Icon(ImageVector.vectorResource(R.drawable.material_symbol_folder), null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.primary)
                                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                            Text(device.name, style = MaterialTheme.typography.bodyMedium)
                                                            Text(stringResource(R.string.mobile_device_usage, device.usedCapacity, device.totalCapacity), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                        }
                                                        Icon(ImageVector.vectorResource(R.drawable.material_symbol_chevron), null, Modifier.size(22.dp))
                                                    }
                                                    if(device.entries.isEmpty()) Text(stringResource(R.string.mobile_unavailable_title), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
                                                    if(device.entries.size > 1) device.entries.forEach { root -> TextButton(onClick = { if(model.root(root, presented, fromDevices = true)) { page = Page.HOME; tab = 0 } }) { Text(root.name) } }
                                                    HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                                                }
                                            }
                                            if(browser.grid && row.size == 1) Spacer(Modifier.weight(1f))
                                        }
                                    }
                                }
                            }
                        }
                        page == Page.FILE_FAVORITES && favorites != null -> browsingSaveable.SaveableStateProvider("favorites:${favorites.identity}") {
                            FileFavoritesPage(favorites, s, model, opened = { page = Page.FAVORITE_DIRECTORY }, trash = {
                                if(favorites.current() && !model.state.value.busy && !favorites.loading && !favorites.opening && model.state.value.preview == null) {
                                    val origin = favorites.trashOrigin()
                                    if(origin != null && model.beginTrash(origin, followsNavigation = false) { tab == 0 && page == Page.TRASH && favorites.current() }) {
                                        fileUtilityParent = Page.FILE_FAVORITES; page = Page.TRASH; model.trash()
                                    }
                                }
                            })
                        }
                        page == Page.FAVORITE_DIRECTORY && favorites != null -> browsingSaveable.SaveableStateProvider("favorite-directory:${favorites.identity}") {
                            FilesPage(s, model, favorites.directoryGrid, { node -> removalChoices = model.removalSelection(node) }, { favorites.directoryGrid = !favorites.directoryGrid },
                                { if(model.beginDevices(presented)) { model.retireFileSelectionPage(); fileUtilityParent = Page.FAVORITE_DIRECTORY; page = Page.DEVICES } }, { nodeMenu = it },
                                filePull, { refreshContent(files = true) })
                        }
                        tab == 0 -> browsingSaveable.SaveableStateProvider("${s.account?.scope}:files") {
                            FilesPage(s, model, grid, { node -> removalChoices = model.removalSelection(node) }, { grid = !grid }, { if(model.beginDevices(presented)) { model.retireFileSelectionPage(); fileUtilityParent = Page.HOME; page = Page.DEVICES } }, { nodeMenu = it },
                                filePull, { refreshContent(files = true) }, selection = selection)
                        }
                        tab == 1 -> {
                            if(s.album == null) AlbumTabs(listOf(R.string.mobile_all, R.string.mobile_album_list), albumTab, enabled = !s.busy) {
                                if(!model.state.value.busy && it != albumTab) {
                                    albumTab = it; if(it == 0) model.media() else model.albums(collection = null)
                                }
                            }
                            s.album?.let { album ->
                                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    ActionIcon(ImageVector.vectorResource(R.drawable.material_symbol_back), R.string.mobile_back) { if(searchResult && searchFolder == null) returnSearch(false) else model.albums() }
                                    Text(album.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    if(album.count >= 0) Text(stringResource(R.string.mobile_items_count, album.count), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    ActionIcon(ImageVector.vectorResource(R.drawable.material_symbol_download), R.string.mobile_download_album) { downloadAlbums = listOf(album) }
                                    ActionIcon(ImageVector.vectorResource(R.drawable.material_symbol_info), R.string.mobile_album_info) { albumInformation = album }
                                }
                            }
                            if (s.localFileSource) Text(stringResource(R.string.mobile_gallery_offline_cache),
                                Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            browsingSaveable.SaveableStateProvider("${s.account?.scope}:photos:$albumTab:${s.collection?.id}") {
                                if(albumTab == 1 && s.album == null) AlbumOverview(s, model, selectedAlbums, ::toggleAlbum, { selectedAlbums = it },
                                    editCollection = { collectionEditor = it },
                                    info = { albumInformation = it },
                                    rename = { album -> input = InputAction(R.string.mobile_rename, album.name) { model.renameAlbum(album, it) } },
                                    remove = { deletingAlbum = it }, download = { downloadAlbums = listOf(it) }) { albumTab = 0; model.media() } else MediaGrid(s, model, selection)
                            }
                        }
                        else -> MineContent(minePage, model, s, { minePage = it }, ::connect,
                            { consentPrompt = true }, { legalDocument = it },
                            computers = { model.mineOverview(); scope.launch { drawer.open() } },
                            transfers = { transfers() }, backup = ::backup,
                            computerInfo = { computerDetail=null;computerInfo = true }, connectionInfo = { connectionInfo = true })
                    }
                }
                }
                if (panePull != null) key(panePull) {
                    val fileRefresh = filePull != null && filePull === fileRefreshOwner && s.busy && s.refreshing
                    // busy includes account checks before the actual file or album read.
                    val pullRequest = homeContent && panePull.triggered && s.busy && busyOwner === panePull
                    val reading = if (pullRequest) s.refreshing else fileRefresh || busyTrack && busyOwner === panePull
                    panePull.Indicator(reading || panePull.readers > 0, waitingForRead = pullRequest && !s.refreshing)
                } else if (!isFlashNas && busyTrack) {
                    FlightProgress()
                }
                Column(Modifier.align(Alignment.BottomCenter), horizontalAlignment = Alignment.CenterHorizontally) {
                    if (s.preparingFile && s.busy) Surface(shape = MaterialTheme.shapes.extraLarge,
                        color = MaterialTheme.colorScheme.inverseSurface, contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                        modifier = Modifier.padding(12.dp)) {
                        Row(Modifier.padding(horizontal = 18.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            CircularProgressIndicator(Modifier.size(18.dp), color = LocalContentColor.current, strokeWidth = 2.dp)
                            Text(stringResource(R.string.mobile_file_preparing), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    SnackbarHost(refreshSnackbar, Modifier.onSizeChanged { refreshNoticeHeight = it.height })
                }
                }
            }
        }
        legalDocument?.let { document -> PaneFullScreenDialog({ legalDocument = null }) {
            Surface(Modifier.fillMaxSize()) {
                LegalScreen(document, model.legalLinks.url(document), model.legalReading(document, stringResource(R.string.mini_locale))) { legalDocument = null }
            }
        } }
        if(!showingIntro && consentPrompt && legalDocument == null) PaneDialog({ if(!s.consentSaving) { consentPrompt = false; pendingNetwork = null; model.dismissConsent() } }) {
            Text(stringResource(if (model.legalUpdated) R.string.mobile_legal_updated_title else R.string.mobile_privacy_title), style = MaterialTheme.typography.titleLarge)
            Text(model.legalVersion, style = MaterialTheme.typography.bodySmall)
            Text(stringResource(R.string.mobile_privacy_intro), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = { legalDocument = LegalDocument.TERMS_OF_SERVICE }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.mobile_terms)) }
            TextButton(onClick = { legalDocument = LegalDocument.PRIVACY_POLICY }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.mobile_privacy)) }
            Button(onClick = { model.acceptConsent { consentPrompt = false; val action = pendingNetwork; pendingNetwork = null; action?.invoke() } },
                enabled = s.legalReady && !s.consentSaving, colors = productButtonColors(), modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium) { Text(stringResource(R.string.mobile_agree_continue)) }
            TextButton(onClick = { consentPrompt = false; pendingNetwork = null; model.dismissConsent() }, enabled = !s.consentSaving, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.mobile_local_continue)) }
        }
        if(add) PaneSheet(onDismiss = { add = false }) {
            if(tab == 0) {
                SheetAction(Icons.Rounded.CreateNewFolder, R.string.mobile_new_folder) { add = false; input = InputAction(R.string.mobile_new_folder, checkedSubmit = model::mkdir) }
                SheetAction(Icons.Rounded.UploadFile, R.string.mobile_upload_file) { add = false; model.upload(false) }
                SheetAction(ImageVector.vectorResource(R.drawable.material_symbol_photos), R.string.mobile_upload_media) { add = false; model.upload(true) }
            } else {
                if (s.collectionsSupported && !s.localFileSource) SheetAction(ImageVector.vectorResource(R.drawable.material_symbol_folder), R.string.mobile_new_collection) {
                    add = false; albumTab = 1; collectionEditor = AlbumCollections.create()
                }
                SheetAction(Icons.Rounded.CreateNewFolder, R.string.mobile_new_album) { add = false; input = InputAction(R.string.mobile_new_album) { model.createAlbum(it) } }
                SheetAction(ImageVector.vectorResource(R.drawable.material_symbol_photos), R.string.mobile_upload_media) { add = false; if(s.album != null) model.upload(true, s.album) else { pickAlbum = true } }
            }
            Spacer(Modifier.height(24.dp))
        }
        collectionEditor?.let { draft ->
            CollectionEditor(draft, s.collection?.takeIf { it.id == draft.id }, model, s) { collectionEditor = null }
        }
        if(pickAlbum) PaneSheet(onDismiss = { pickAlbum = false }, scrollable = false) {
            Text(stringResource(R.string.mobile_select_album), Modifier.padding(16.dp), style = MaterialTheme.typography.titleMedium)
            AlbumChoices(model, s) { choices ->
                LazyColumn(modifier = Modifier.weight(1f, false)) {
                    items(choices, key = { it.id }) { album ->
                        ListItem(headlineContent = { Text(album.name) }, supportingContent = {
                            if (album.collections.isNotEmpty()) Text(album.collectionNames)
                        }, modifier = Modifier.clickable(enabled = !s.busy) { pickAlbum = false; model.upload(true, album) })
                    }
                    item { TextButton(onClick = { pickAlbum = false; input = InputAction(R.string.mobile_new_album) { model.createAlbum(it) } }) { Text(stringResource(R.string.mobile_new_album)) } }
                }
            }
        }
        reanalysis?.let { target ->
            val context = androidx.compose.ui.platform.LocalContext.current
            PaneSheet(onDismiss = { reanalysis = null }, compactHandle = true) {
                MediaReanalysisForm(target, s.busy, close = { reanalysis = null }) { type, recursive ->
                    val session = s.activeSession ?: return@MediaReanalysisForm
                    reanalysis = null
                    model.reanalyzeMedia(session, target, type, recursive) {
                        android.widget.Toast.makeText(context, R.string.mobile_reanalyze_submitted, android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        folderAlbum?.let { folder ->
            val context = androidx.compose.ui.platform.LocalContext.current
            FolderAlbumSheet(folder.name, s, model, { folderAlbum = null }) { merged, track, show, target, future ->
                model.importFolder(folder, merged, track, show, target, future) {
                    folderAlbum = null
                    android.widget.Toast.makeText(context, R.string.mobile_folder_album_accepted, android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }
        nodeMenu?.let { node -> PaneSheet(onDismiss = { nodeMenu = null },compactHandle=s.preview != null) {
            val galleryPreview = s.preview != null && s.previewOrigin == PreviewOrigin.MEDIA
            val filePreview = s.preview != null && !galleryPreview
            val editable = !s.busy && !s.localFileSource && !s.needsPassword
            val currentNode=s.preview?.takeIf { it.id==node.id && it.path==node.path } ?: node
            if(!galleryPreview) {
                Text(node.name, Modifier.padding(16.dp), style = MaterialTheme.typography.titleMedium)
                if (node.kind != FsNodeKind.DIRECTORY) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FileQuickAction(Icons.Rounded.FolderOpen, R.string.mobile_open_file, !s.busy) {
                            nodeMenu = null
                            if (filePreview) model.exportPreview(false, open = true) else model.handOff(node, open = true)
                        }
                        FileQuickAction(ImageVector.vectorResource(R.drawable.material_symbol_share), R.string.mobile_share, !s.busy) {
                            nodeMenu = null
                            if (filePreview) model.exportPreview(false) else model.handOff(node, open = false)
                        }
                        FileQuickAction(ImageVector.vectorResource(R.drawable.material_symbol_download), R.string.mobile_download, !s.busy) {
                            nodeMenu = null
                            model.download(node)
                        }
                    }
                } else SheetAction(ImageVector.vectorResource(R.drawable.material_symbol_download), R.string.mobile_download, enabled = !s.busy) { nodeMenu = null; model.download(node) }
            }
            if (node.kind == FsNodeKind.DIRECTORY && editable) {
                SheetAction(Icons.Rounded.CreateNewFolder, R.string.mobile_folder_album) {
                    nodeMenu = null
                    folderAlbum = node
                }
            }
            if(filePreview) {
                HorizontalDivider()
                SheetAction(Icons.Rounded.ContentCopy,R.string.mobile_copy_to,enabled=editable) {nodeMenu=null;model.choosePreviewTarget(false)}
                SheetAction(ImageVector.vectorResource(R.drawable.material_symbol_folder),R.string.mobile_move_to,enabled=editable) {nodeMenu=null;model.choosePreviewTarget(true)}
                SheetAction(ImageVector.vectorResource(R.drawable.material_symbol_heart),if(currentNode.favorite) R.string.mobile_preview_unfavorite else R.string.mobile_favorite,enabled=editable) {nodeMenu=null;model.toggleFilePreviewFavorite()}
            }
            SheetAction(Icons.Rounded.Edit, R.string.mobile_rename, enabled=editable) { nodeMenu = null; input = InputAction(R.string.mobile_rename, node.name, checkedSubmit = { name, completed -> model.rename(node, name, completed) }) }
            if(!galleryPreview) SheetAction(Icons.Rounded.Info, R.string.mobile_details) {
                nodeMenu = null
                val currentPreview = s.preview
                if (currentPreview == null || (currentPreview.id == node.id && currentPreview.path == node.path)) fileDetails = node
            }
            if (!s.localFileSource && s.activeSession != null && !s.needsPassword) {
                reanalysisTarget(currentNode)?.let { target ->
                    SheetAction(ImageVector.vectorResource(R.drawable.material_symbol_refresh), target.title, enabled = editable) {
                        nodeMenu = null
                        reanalysis = target
                    }
                }
            }
            if(filePreview) HorizontalDivider()
            val trashAction = if (directRoot && !galleryPreview)
                R.string.mobile_move_system_trash else R.string.mobile_trash
            SheetAction(Icons.Rounded.DeleteOutline, trashAction, enabled=editable, destructive=true) {
                if (nodeMenu !== node) return@SheetAction
                nodeMenu = null; requestRemoval(model.removalSelection(node), false)
            }
            if(galleryPreview) SheetAction(Icons.Rounded.FolderOpen, R.string.mobile_open_containing_folder,
                enabled = !s.busy && !fileLocation.loading && fileLocation.receipt?.location != null) {
                val receipt = fileLocation.receipt?.takeIf { it.node.id == node.id && it.node.path == node.path && it.location != null }
                nodeMenu = null
                if (receipt != null) scope.launch { if(model.openContainingFolder(receipt) { fileLocation.active && fileLocation.receipt === receipt }) {
                    openedContainingFolder(receipt)
                } }
            } else SheetAction(Icons.Rounded.DeleteForever, R.string.mobile_delete_permanently, enabled=editable, destructive=true) {
                if (nodeMenu !== node) return@SheetAction
                nodeMenu = null; requestRemoval(model.removalSelection(node), true)
            }
            Spacer(Modifier.height(24.dp))
        } }
        removalChoices?.let { selection -> PaneSheet(onDismiss = { removalChoices = null }) {
            Text(selection.node.name, Modifier.padding(16.dp), style = MaterialTheme.typography.titleMedium)
            val trashAction = if (directRoot) R.string.mobile_move_system_trash else R.string.mobile_trash
            SheetAction(Icons.Rounded.DeleteOutline, trashAction) {
                if (removalChoices !== selection) return@SheetAction
                removalChoices = null; requestRemoval(selection, false)
            }
            SheetAction(Icons.Rounded.DeleteForever, R.string.mobile_delete_permanently) {
                if (removalChoices !== selection) return@SheetAction
                removalChoices = null; requestRemoval(selection, true)
            }
        } }
        (deletingFile ?: selection?.ordinaryFolder)?.let { target ->
            fun finish(confirm: Boolean) {
                if (model.state.value.busy) return
                if (target.node.kind == FsNodeKind.DIRECTORY) selection?.finishFolder(target, confirm)
                else if (deletingFile === target) {
                    deletingFile = null
                    if (confirm) model.remove(target, true)
                }
            }
            PaneDialog({ finish(false) }) {
                Text(target.node.name, style = MaterialTheme.typography.titleLarge)
                Text(stringResource(R.string.mobile_delete_file_confirm))
                TextButton(onClick = { finish(true) }, enabled = !s.busy) { Text(stringResource(R.string.mobile_delete_permanently)) }
                TextButton(onClick = { finish(false) }, enabled = !s.busy) { Text(stringResource(R.string.mobile_cancel)) }
            }
        }
        SyncRemovalDialog(model.syncRemovals, selection)
        input?.let { action -> NameDialog(action, s.busy) { if(input === action) input = null } }
        selection?.let { FileSelectionDialogs(it) }
        model.previewFileSelection?.takeIf { it.current() }?.let { FileSelectionDialogs(it) }
        if (checkFileTrash) TrashEntryStatus(s, model, { checkFileTrash = false }) {
            checkFileTrash = false
            if (model.beginTrash(presented) { tab == 0 && page == Page.TRASH }) {
                model.retireFileSelectionPage()
                fileUtilityParent = page
                page = Page.TRASH
                model.trash()
            }
        }
        if(trashHelp && page == Page.TRASH && s.systemTrashSelected && s.trashScope?.systemVisible == true) PaneSheet(onDismiss = { trashHelp = false }) {
            Text(stringResource(R.string.mobile_system_trash), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.mobile_system_trash_help_contents))
            Text(stringResource(R.string.mobile_system_trash_help_access))
            Button(onClick = { trashHelp = false }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.mobile_understood)) }
        }
        SystemTrashDialogs(s, model)
        s.trashConfirmation?.takeIf { it.systemEntry == null && model.trashPresentationCurrent(it.presentation) }?.let { confirmation ->
            PaneDialog({ model.cancelTrashConfirmation(confirmation) }) {
                Text(stringResource(R.string.mobile_delete_permanently), style = MaterialTheme.typography.titleLarge)
                Text(stringResource(R.string.mobile_delete_trash_confirm, confirmation.entries.size))
                TextButton(onClick = { model.confirmTrashDeletion(confirmation) }, enabled = !s.busy && !s.trashBusy) { Text(stringResource(R.string.mobile_confirm)) }
                TextButton(onClick = { model.cancelTrashConfirmation(confirmation) }, enabled = !s.busy && !s.trashBusy) { Text(stringResource(R.string.mobile_cancel)) }
            }
        }
        deletingAlbum?.let { album -> PaneDialog({ deletingAlbum = null }) {
            Text(album.name, style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.mobile_remove_album_note))
            TextButton(onClick = { deletingAlbum = null; model.removeAlbum(album) }) { Text(stringResource(R.string.mobile_confirm)) }
            TextButton(onClick = { deletingAlbum = null }) { Text(stringResource(R.string.mobile_cancel)) }
        } }
        LocalRemovalDialog(model, s, showTasks = { transfers() }, signIn = {
            connectionPage = ConnectionPage.ADDRESS
            page = Page.CONNECT
        })
        if(computerInfo) PaneSheet({computerInfo=false;computerDetail=null},compactHandle=true) {
            Column(Modifier.fillMaxWidth().padding(start=24.dp,end=24.dp,bottom=24.dp)) {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    Text(stringResource(R.string.mobile_computer_info),Modifier.weight(1f),style=MaterialTheme.typography.titleLarge)
                    ActionIcon(ImageVector.vectorResource(R.drawable.material_symbol_close),R.string.mobile_close) {computerInfo=false;computerDetail=null}
                }
                val detailAccount = computerDetail?.first ?: s.account
                val detailServer = s.knownComputers.firstOrNull { it.server.identity == detailAccount?.scope?.server }?.server
                val detailCurrent = detailAccount?.scope?.server == s.account?.scope?.server
                val serviceName = detailServer?.accessName?.takeIf { it.isNotBlank() }
                    ?: s.serverInfo?.accessName?.takeIf { detailCurrent && it.isNotBlank() }
                val deviceName = detailServer?.displayName?.takeIf { it.isNotBlank() }
                    ?: s.serverInfo?.displayName?.takeIf { detailCurrent && it.isNotBlank() }
                AccountProperty(stringResource(R.string.mobile_service_name),serviceName ?: stringResource(R.string.mobile_service_name_unset))
                AccountProperty(stringResource(R.string.mobile_host_name),deviceName ?: "—")
                AccountProperty(stringResource(R.string.mobile_device_id),(computerDetail?.first ?: s.account)?.scope?.server?.deviceId ?: "—")
                if (detailAccount != null) AccountIdentityProperty(detailAccount, s)
                if(computerDetail == null || computerDetail?.first?.scope == s.account?.scope) {
                AccountProperty(stringResource(R.string.mobile_connection_status),connectionLabel(s))
                AccountProperty(stringResource(R.string.mobile_server_version),s.serverInfo?.serverVersion ?: "—")
                AccountProperty(stringResource(R.string.mobile_unfinished_transfers),s.tasks.count { it.state !in setOf(TaskState.SUCCEEDED,TaskState.FAILED,TaskState.CANCELLED) }.toString())
                MineRow(R.drawable.material_symbol_remoteaccess,stringResource(R.string.mobile_connection_details)) {computerInfo=false;connectionFromComputer=true;connectionInfo=true}
                }
                if (detailAccount != null) RemovalActions(model, detailAccount.scope.server, detailAccount.scope, !s.busy) {
                    computerInfo = false; computerDetail = null
                }
            }
        }
        if(connectionInfo) PaneSheet({connectionInfo=false;if(connectionFromComputer) {computerInfo=true;connectionFromComputer=false}},compactHandle=true) {
            LaunchedEffect(s.network?.generation) { model.refreshWifiName() }
            val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
            val context = androidx.compose.ui.platform.LocalContext.current
            DisposableEffect(lifecycleOwner) {
                val observer = androidx.lifecycle.LifecycleEventObserver { _,event ->
                    if(event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) model.refreshWifiName()
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose {lifecycleOwner.lifecycle.removeObserver(observer)}
            }
            val helpText=stringResource(R.string.mobile_connection_help_text)
            Column(Modifier.fillMaxWidth().padding(start=24.dp,end=24.dp,bottom=24.dp)) {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    if(connectionFromComputer) ActionIcon(ImageVector.vectorResource(R.drawable.material_symbol_back),R.string.mobile_back) {connectionInfo=false;connectionFromComputer=false;computerInfo=true}
                    Text(stringResource(R.string.mobile_connection_details),Modifier.weight(1f),style=MaterialTheme.typography.titleLarge)
                    ActionIcon(ImageVector.vectorResource(R.drawable.material_symbol_close),R.string.mobile_close) {connectionInfo=false;connectionFromComputer=false}
                }
                val display = s.connectionDisplay()
                val route = display.route
                AccountProperty(stringResource(R.string.mobile_network_interface), stringResource(networkLabel(s, display)))
                if(s.network?.transport == com.hea.cli.common.routing.NetworkTransport.WIFI) {
                    AccountProperty(stringResource(R.string.mobile_network_name),s.wifiName ?: stringResource(when(s.wifiNameStatus) {
                        "permission" -> R.string.mobile_wifi_permission
                        "disabled" -> R.string.mobile_wifi_location_off
                        else -> R.string.mobile_system_not_provided
                    }))
                    if(s.wifiNameStatus == "permission") TextButton(onClick={model.refreshWifiName(true)}) {Text(stringResource(R.string.mobile_wifi_read))}
                    if(s.wifiNameStatus == "permission" || s.wifiNameStatus == "disabled") TextButton(onClick={
                        context.startActivity(if(s.wifiNameStatus == "disabled") android.content.Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS) else com.hea.cli.mobile.interaction.AndroidPermissions(context).settingsIntent())
                    }) {Text(stringResource(R.string.mobile_wifi_settings))}
                }
                AccountProperty(stringResource(R.string.mobile_connection_route), connectionPathLabel(s, display))
                display.currentAddress?.let { AccountProperty(stringResource(R.string.mobile_current_address), it) }
                if (s.account != null) key(s.activeSession, s.account?.scope) {
                    ConnectionAddressesAction(model, s.network?.generation)
                    ConnectionShareAction(model)
                }
                if (s.p2pOwner != null) P2pConnectionControls(s, model)

                if (route == null && display.indicator != ConnectionIndicator.CHECKING && !s.recoveryInProgress) {
                    if (!s.missingOfflinePage)
                        Text(stringResource(R.string.mobile_saved_content_available),style=MaterialTheme.typography.bodyMedium)
                    if (!s.missingOfflinePage || !homeContent || tab != 0) {
                        TextButton(onClick={connectionInfo=false;model.retryCurrentConnection(presented)},enabled=!s.busy) {Text(stringResource(R.string.mobile_retry))}
                    }
                    TextButton(onClick={connectionInfo=false;details=helpText}) {Text(stringResource(R.string.mobile_connection_help))}
                }
            }
        }
        fileDetails?.let { node -> PaneDialog({ fileDetails = null }) {
            Text(stringResource(R.string.mobile_details), style = MaterialTheme.typography.titleLarge)
            FileDetailFields(node, model)
            FileLocationField(fileLocation, aligned=true)
            TextButton(enabled = !s.busy && !s.needsPassword && !fileLocation.loading && fileLocation.receipt?.location != null, onClick = {
                val receipt = fileLocation.receipt ?: return@TextButton
                val favoriteOwner = favorites.takeIf { page == Page.FILE_FAVORITES || page == Page.FAVORITE_DIRECTORY }
                scope.launch {
                    val stillPresented = { fileLocation.active && fileDetails?.id == node.id && fileDetails?.path == node.path && fileLocation.receipt === receipt }
                    val accepted = if(favoriteOwner != null) favoriteOwner.openContainingFolder(receipt) {
                        model.fileFavorites === favoriteOwner && stillPresented()
                    } else model.openContainingFolder(receipt, stillPresented)
                    if(accepted) { fileDetails = null; openedContainingFolder(receipt) }
                }
            }) { Text(stringResource(R.string.mobile_open_containing_folder)) }
            TextButton(onClick = { fileDetails = null }) { Text(stringResource(R.string.mobile_close)) }
        } }
        if (downloadAlbums.isNotEmpty()) {
            val albums = downloadAlbums
            var zip by remember(albums) { mutableStateOf(false) }
            fun start(chooseFolder: Boolean) {
                permissionRetry = if (zip) emptyList() else albums
                downloadAlbums = emptyList()
                model.downloadAlbums(albums, chooseFolder, zip)
            }
            AlertDialog(onDismissRequest = { downloadAlbums = emptyList() },
                title = { Text(stringResource(R.string.mobile_download_album)) },
                text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                    Column(Modifier.selectableGroup()) {
                        for (archive in listOf(false,true)) {
                            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected = zip == archive,
                                role = androidx.compose.ui.semantics.Role.RadioButton, onClick = { zip = archive }),
                                verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(selected = zip == archive,onClick = null)
                                Spacer(Modifier.width(12.dp))
                                Text(stringResource(if (archive) R.string.mobile_album_import_zip else R.string.mobile_album_import_library))
                            }
                        }
                    }
                    albums.forEach { album ->
                        Text(com.hea.cli.mobile.client.photoAlbumDirectory(album.name) + if (zip) ".zip" else "")
                    }
                    if (zip) {
                        val context = androidx.compose.ui.platform.LocalContext.current
                        Text(stringResource(R.string.mobile_archive_destination, context.applicationInfo.loadLabel(context.packageManager)))
                        Text(stringResource(R.string.mobile_album_import_extract))
                        TextButton(onClick = { start(true) }) { Text(stringResource(R.string.mobile_choose_download_folder)) }
                    }
                } },
                confirmButton = { TextButton(onClick = { start(false) },enabled = !s.busy) { Text(stringResource(R.string.mobile_download)) } },
                dismissButton = { TextButton(onClick = { downloadAlbums = emptyList() }) { Text(stringResource(R.string.mobile_cancel)) } })
        }
        albumInformation?.let { original ->
            val album = s.album?.takeIf { it.id == original.id } ?: s.albums.find { it.id == original.id } ?: original
            AlbumInformationSheet(album, s, model) { albumInformation = null }
        }
        details?.let { text -> PaneDialog({ details = null }) {
            Text(stringResource(R.string.mobile_details), style = MaterialTheme.typography.titleLarge); Text(text)
            TextButton(onClick = { details = null }) { Text(stringResource(R.string.mobile_close)) }
        } }
        if(s.noticeRequest != null && page != Page.CONNECT && !s.busy && !model.restoringAccount && s.noticeNeedsAccount) PaneDialog(model::dismissTaskNotice) {
            Text(stringResource(com.hea.cli.mobile.shared.R.string.hea_notice_account))
            if (s.noticeTarget.isNotBlank()) Text(s.noticeTarget)
            TextButton(onClick = { model.openNoticeAccount { connectionPage = ConnectionPage.ADDRESS; page = Page.CONNECT } }) { Text(stringResource(com.hea.cli.mobile.shared.R.string.hea_notice_open)) }
            TextButton(onClick = model::dismissTaskNotice) { Text(stringResource(R.string.mobile_cancel)) }
        }
        s.noticeTask?.let { selected -> PaneDialog(model::closeNoticeDetail) {
            val record = s.tasks.firstOrNull { it.ref == selected.ref } ?: selected
            var confirmCancel by remember(selected.ref) {mutableStateOf(false)}
            Text(taskDisplayName(record), style = MaterialTheme.typography.titleMedium)
            val payload=record.request.payload
            val location=when(payload){is TaskPayload.Download->if(payload.albumItems != null) null else when(val source=payload.request.source){is DownloadSource.File->source.path.value;is DownloadSource.Directory->source.path.value;is DownloadSource.Album->payload.request.archive?.fileName};is TaskPayload.Upload->payload.destination.value;is TaskPayload.Backup->payload.destination.value;else->record.checkpoint?.remotePath}
            location?.let {Text(com.hea.cli.mobile.client.SpacePaths.relativeDisplay(it),style=MaterialTheme.typography.bodySmall)}
            (payload as? TaskPayload.Download)?.photos?.takeIf {record.state==TaskState.SUCCEEDED}?.let {Text(stringResource(R.string.mobile_saved_to_album,it.albumName))}
            Text(stringResource(taskStatus(record)))
            taskAmount(record)?.let {Text(if (record.albumProgress() != null) stringResource(R.string.mobile_album_import_progress) + " " + it else it)}
            if (record.albumProgress() != null && record.failureCode in setOf("photo_album_access_denied","permission_denied","photo_group_failed","photo_receipt_unconfirmed")) {
                TextButton(onClick = model::openPermissionSettings) { Text(stringResource(R.string.mobile_album_import_open_settings)) }
            }
            if(record.state==TaskState.SUCCEEDED && record.request.payload is TaskPayload.Download && record.albumProgress() == null) {
                val label by produceState<String?>(null,record.ref,record.revision) { value=model.destinationLabel(record) }
                label?.let { Text(stringResource(R.string.mobile_download_saved)+" "+it,style=MaterialTheme.typography.bodySmall) }
            }
            if(record.state==TaskState.SUCCEEDED && record.request.payload is TaskPayload.Download && record.albumProgress() == null) Row {
                TextButton(onClick={model.taskResult(record)}){Text(stringResource(R.string.mobile_view_result))}
                TextButton(onClick={model.taskResult(record,share=true)}){Text(stringResource(R.string.mobile_share))}
            }
            record.failureCode?.takeUnless { record.sourceRemoved() }?.let { Text(errorText(it)) }
            FlowRow {
                taskActions(record).forEach { action ->
                    TextButton(onClick = { if (action == "cancel") confirmCancel = true else model.task(record, action) },
                        enabled = !s.busy) { Text(stringResource(taskActionLabel(action))) }
                }
            }
            if (confirmCancel) TaskCancelDialog(listOf(record), onDismiss = { confirmCancel = false }) {
                confirmCancel = false
                model.task(record, "cancel")
            }
            TextButton(onClick = model::closeNoticeDetail) { Text(stringResource(R.string.mobile_close)) }
        } }
        s.error?.takeUnless { page == Page.CONNECT && it == "authentication_required" }?.let { error -> PaneDialog(model::dismissError) {
            if (error !in setOf("album_import_empty","album_import_skipped")) Text(stringResource(R.string.mobile_failed), style = MaterialTheme.typography.titleLarge)
            Text(errorText(error))
            if (error == "photo_album_access_denied") {
                TextButton(onClick = model::openPermissionSettings) { Text(stringResource(R.string.mobile_album_import_open_settings)) }
                if (permissionRetry.isNotEmpty()) TextButton(onClick = {
                    model.dismissError()
                    model.downloadAlbums(permissionRetry)
                }) { Text(stringResource(R.string.mobile_retry)) }
            }
            TextButton(onClick = model::dismissError) { Text(stringResource(R.string.mobile_close)) }
        } }
      }
    }
}

@Composable private fun Welcome(connect: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 440.dp).verticalScroll(rememberScrollState()).padding(start = 26.dp, end = 26.dp, top = 65.dp, bottom = 30.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            if (isFlashNas) {
                BoxWithConstraints(Modifier.width(300.dp).aspectRatio(320f / 186f)) {
                    // Use the space after page padding, including split screens and foldable covers.
                    val artwork = if (maxWidth < 268.dp) R.drawable.brand_welcome_compact else R.drawable.brand_welcome
                    Image(painterResource(artwork), contentDescription = null, modifier = Modifier.fillMaxSize())
                }
            } else Surface(shape = RoundedCornerShape(30.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                Box(Modifier.size(100.dp), contentAlignment = Alignment.Center) { Icon(ImageVector.vectorResource(R.drawable.material_symbol_computer), null, Modifier.size(43.dp), tint = MaterialTheme.colorScheme.primary) }
            }
            Text(stringResource(R.string.mobile_connect_intro), Modifier.padding(top = 23.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            Spacer(Modifier.height(20.dp))
            Button(onClick = connect, modifier = Modifier.heightIn(min = 48.dp), colors = productButtonColors(),
                shape = RoundedCornerShape(9.dp), contentPadding = PaddingValues(horizontal = if (isFlashNas) 24.dp else 12.dp, vertical = 9.dp)) {
                Text(stringResource(R.string.mobile_connect), fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable private fun P2pConnectionControls(s: AppModel.State, model: AppModel) {
    val p2p = s.p2pConnection
    var confirmP2pClear by remember(s.activeSession, p2p) { mutableStateOf(false) }
    Box(Modifier.semantics { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite }) {
        AccountProperty(stringResource(R.string.mobile_p2p_information), stringResource(when {
            s.p2pWorking == P2pConnectionState.SAVED -> R.string.mobile_loading_data
            s.p2pWorking != null -> R.string.mobile_p2p_acquiring
            p2p == P2pConnectionState.SAVED -> R.string.mobile_p2p_saved
            p2p == P2pConnectionState.CLEARED -> R.string.mobile_p2p_cleared
            p2p == P2pConnectionState.MISSING -> R.string.mobile_p2p_missing
            p2p == P2pConnectionState.UNAVAILABLE -> R.string.mobile_p2p_unavailable
            else -> R.string.mobile_p2p_reading
        }))
    }
    if (s.p2pWorking != null || p2p == null) {
        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
    } else {
        TextButton(enabled = !s.busy, onClick = {
            if (p2p == P2pConnectionState.SAVED) confirmP2pClear = true else model.changeP2p(s)
        }) {
            Text(stringResource(when (p2p) {
                P2pConnectionState.SAVED -> R.string.mobile_p2p_clear
                P2pConnectionState.CLEARED -> R.string.mobile_p2p_restore
                P2pConnectionState.MISSING -> R.string.mobile_p2p_authorize
                P2pConnectionState.UNAVAILABLE -> R.string.mobile_retry
            }))
        }
    }
    if(confirmP2pClear) AlertDialog(onDismissRequest={confirmP2pClear=false},
        title={Text(stringResource(R.string.mobile_p2p_clear))},
        text={Text(stringResource(R.string.mobile_p2p_clear_hint))},
        confirmButton={TextButton(enabled = !s.busy, onClick={confirmP2pClear=false;model.changeP2p(s)}) {Text(stringResource(R.string.mobile_p2p_clear))}},
        dismissButton={TextButton(onClick={confirmP2pClear=false}) {Text(stringResource(R.string.mobile_cancel))}})
}

@Composable internal fun DeviceName(name: String, server: ClientServerInfo?) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(name, Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis)
        server?.updatePlanBadge?.let { channel ->
            Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.small) {
                Text(channel,
                    Modifier.widthIn(max = 100.dp).padding(horizontal = 6.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable private fun FilesPage(s: AppModel.State, model: AppModel, grid: Boolean, remove: (FsNode) -> Unit, toggle: () -> Unit, devices: () -> Unit, more: (FsNode) -> Unit,
    filePull: FilePull?, refresh: () -> Unit, selection: FileSelectionPresentation? = null) {
    val selecting = selection?.receipt != null
    fun rowClick(node: FsNode) {
        if(selection?.receipt != null) selection.toggle(node)
        else if(node.kind == FsNodeKind.DIRECTORY) model.navigateFilePath(node.path.value, s)
        else model.preview(node, PreviewOrigin.FILES)
    }
    fun rowEnabled(node: FsNode) = !s.busy && selection?.busy != true &&
        (selecting || node.kind != FsNodeKind.DIRECTORY || s.fileBoundary != null && com.hea.cli.mobile.client.SpacePaths.withinDirectory(node.path.value, s.navigationRoot))
    fun rowModifier(node: FsNode) = Modifier.semantics {
        if(selecting) { selected = selection?.selected(node.path.value) == true; role = Role.Checkbox }
    }.combinedClickable(enabled = rowEnabled(node), onLongClick = selection?.let { { it.begin(node) } }, onClick = { rowClick(node) })
    selection?.let { FileSelectionSummary(it) }
    SyncRemovalSummary(model.syncRemovals, s)
    var sort by remember { mutableStateOf(false) }
    val sortFields = listOf("name" to R.string.mobile_name, "modifiedAt" to R.string.mobile_modified, "size" to R.string.mobile_size, "extension" to R.string.mobile_file_type)
    val currentSortName = sortFields.firstOrNull { it.first == s.sort }?.let { stringResource(it.second) }.orEmpty()
    val sortDescription = stringResource(R.string.mobile_sort_description, currentSortName,
        stringResource(if (s.descending) R.string.mobile_descending else R.string.mobile_ascending))
    val boundary = s.fileBoundary
    val spaceRoot = boundary != null && boundary.kind != com.hea.cli.mobile.client.ClientSpaceKind.DIRECT &&
        s.directory == boundary.authorizedRoot && com.hea.cli.mobile.client.SpacePaths.relativeDisplay(boundary.authorizedRoot) == "/"
    val showCategories = spaceRoot || s.missingLocalRoot
    if (!showCategories) {
        FileBreadcrumbs(s, model, devices)
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
    if(s.directory.isEmpty() && !s.missingLocalRoot) return
    FlowRow(Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(0.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        itemVerticalAlignment = Alignment.CenterVertically) {
        if (showCategories) FlowRow(Modifier.selectableGroup().background(MaterialTheme.colorScheme.surfaceContainer, CircleShape), itemVerticalAlignment = Alignment.CenterVertically) {
            listOf(false to R.string.mobile_all, true to R.string.mobile_documents).forEach { (documents, label) ->
                Box(Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).selectable(selected = s.documentsOnly == documents, role = Role.Tab, onClick = { model.documents(documents) }).padding(horizontal = 3.dp), contentAlignment = Alignment.Center) {
                    Text(stringResource(label), Modifier.background(if(s.documentsOnly == documents) MaterialTheme.colorScheme.primaryContainer else androidx.compose.ui.graphics.Color.Transparent, CircleShape).padding(horizontal = 9.dp, vertical = 6.dp),
                        style = MaterialTheme.typography.bodySmall, color = if(s.documentsOnly == documents) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (s.missingLocalRoot) return@FlowRow
        Box { TextButton(onClick = { sort = true }, modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = sortDescription }) { Icon(ImageVector.vectorResource(R.drawable.material_symbol_sort), null, Modifier.size(18.dp)); Text(stringResource(R.string.mobile_sort), style = MaterialTheme.typography.bodySmall) }
            DropdownMenu(sort, { sort = false }) {
                sortFields.forEach { (field, label) ->
                    DropdownMenuItem(text = { Text(stringResource(label)) }, trailingIcon = { RadioButton(selected = s.sort == field, onClick = null) }, modifier = Modifier.semantics { selected = s.sort == field }, onClick = { sort = false; model.sort(field, s.descending, s.hidden) })
                }
                DropdownMenuItem(text = { Text(stringResource(R.string.mobile_descending)) }, trailingIcon = { Checkbox(s.descending, null) }, modifier = Modifier.semantics { role = Role.Checkbox; toggleableState = androidx.compose.ui.state.ToggleableState(s.descending) }, onClick = { sort = false; model.sort(s.sort, !s.descending, s.hidden) })
                DropdownMenuItem(text = { Text(stringResource(R.string.mobile_folders_first)) }, trailingIcon = { Checkbox(s.foldersFirst, null) }, modifier = Modifier.semantics { role = Role.Checkbox; toggleableState = androidx.compose.ui.state.ToggleableState(s.foldersFirst) },
                    onClick = { sort = false; model.sort(s.sort, s.descending, s.hidden, foldersFirst = !s.foldersFirst) })
            }
        }
        Spacer(Modifier.weight(1f))
        ActionIcon(if(grid) ImageVector.vectorResource(R.drawable.material_symbol_list) else ImageVector.vectorResource(R.drawable.material_symbol_grid), R.string.mobile_layout, toggle)
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    if (s.missingLocalRoot) {
        FilePagingFooter(s, model)
        return
    }
    if(spaceRoot && !s.documentsOnly) {
        Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).clickable(enabled = !s.busy, onClick = devices).heightIn(min = 48.dp).padding(horizontal = 18.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(ImageVector.vectorResource(R.drawable.material_symbol_computer), null, Modifier.size(22.dp))
            Text(stringResource(R.string.mobile_storage_devices), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Text(if(s.storageDevicesFailed || s.storageDevices == null) "—" else pluralStringResource(R.plurals.mobile_device_count, s.storageDevices.size, s.storageDevices.size), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Icon(ImageVector.vectorResource(R.drawable.material_symbol_chevron), null, Modifier.size(18.dp))
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
    s.createdDirectory?.takeIf { it.session == s.activeSession && it.parent == s.directory }?.let { receipt ->
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.mobile_directory_created, receipt.node.name), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            ActionIcon(ImageVector.vectorResource(R.drawable.material_symbol_close), R.string.mobile_close) { model.dismissCreatedDirectory(receipt.id) }
        }
    }
    FileRefreshSurface(filePull, s.refreshing, { if (!s.busy) refresh() }) {
    FileViewport(s, grid) {
    if(grid) {
    val gridState = rememberLazyGridState()
    AutoFilePaging(s, { val info = gridState.layoutInfo; info.visibleItemsInfo.lastOrNull()?.index?.let { it >= info.totalItemsCount - 6 } == true }, model)
    LazyVerticalGrid(GridCells.Adaptive(140.dp), modifier = Modifier.fillMaxSize().gridRangeSelection(gridState, selection?.identity,
        s.files.map { it.path.value }, selection?.receipt?.items?.mapTo(mutableSetOf()) { it.path }) { selection?.setGridSelection(it) }, state = gridState, contentPadding = PaddingValues(8.dp, 0.dp, 8.dp, 88.dp)) {
        items(s.files, key = { it.path.value }) { node -> Column(Modifier.padding(4.dp).then(rowModifier(node))) {
            if (node.kind == FsNodeKind.DIRECTORY) {
                Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 6.dp)) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(ImageVector.vectorResource(R.drawable.material_symbol_folder), null, Modifier.size(32.dp), tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.weight(1f))
                        if (selecting) SelectionMark(selection?.selected(node.path.value) == true)
                        else if (selection?.busy != true) ActionIcon(ImageVector.vectorResource(R.drawable.material_symbol_more), R.string.mobile_more) { more(node) }
                    }
                    Text(node.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                    Text(node.childCount?.let { stringResource(R.string.mobile_items_count, it) } ?: "—",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                Box(Modifier.fillMaxWidth().aspectRatio(1f), contentAlignment = Alignment.Center) {
                    Thumbnail(node, model, Modifier.fillMaxSize())
                    if (selecting) SelectionMark(selection?.selected(node.path.value) == true, Modifier.align(Alignment.TopEnd))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(node.name, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (!selecting && selection?.busy != true) ActionIcon(ImageVector.vectorResource(R.drawable.material_symbol_more), R.string.mobile_more) { more(node) }
                }
            }
        } }
        if(s.files.isEmpty() && s.filePage > 0 && !s.filesLoading && !s.fileLoadFailed) item(span = { GridItemSpan(maxLineSpan) }) { Empty() }
        item(key = if(s.files.isEmpty()) "file-empty-footer" else "file-paging-footer", span = { GridItemSpan(maxLineSpan) }) { FilePagingFooter(s, model) }
    }
    } else {
        DirectoryList(s, model, rememberLazyListState(), selection, remove, more, ::rowModifier)
    }
    }
    }
}

// Keep the same viewport when replacing a cached window with the same query
// online. The path key in each layout also anchors the very first row at offset 0.
@Composable internal fun FileViewport(s: AppModel.State, grid: Boolean, content: @Composable () -> Unit) {
    val scrollStates = rememberSaveableStateHolder()
    val query = "${s.documentsOnly}:${s.sort}:${s.descending}:${s.hidden}:${s.foldersFirst}:$grid"
    scrollStates.SaveableStateProvider("${s.activeSession?.generation}:$query:${s.directory}", content)
}

@Composable internal fun DirectoryList(s: AppModel.State, model: AppModel, listState: LazyListState,
    selection: FileSelectionPresentation?, remove: (FsNode) -> Unit, more: (FsNode) -> Unit,
    rowModifier: (FsNode) -> Modifier) {
    val selecting = selection?.receipt != null
    AutoFilePaging(s, { val info = listState.layoutInfo; info.visibleItemsInfo.lastOrNull()?.index?.let { it >= info.totalItemsCount - 4 } == true }, model)
    LazyColumn(modifier = Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = 88.dp)) {
        items(s.files, key = { it.path.value }) { node -> FileSwipeActions(node, !selecting && selection?.busy != true && !s.busy && !s.offlineBrowsing, { remove(node) }) { ListItem(
            headlineContent = { Text(node.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            supportingContent = {
                val locale = appLocale()
                val size = if (node.kind == FsNodeKind.DIRECTORY)
                    node.childCount?.let { stringResource(R.string.mobile_items_count, it) } ?: "—"
                else node.sizeBytes?.let { bytes(it, locale) }
                Text(listOfNotNull(size, node.modifiedAt?.let { date(it, locale) }).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, maxLines = 1)
            },
            leadingContent = { if(node.kind == FsNodeKind.DIRECTORY) Icon(ImageVector.vectorResource(R.drawable.material_symbol_files), null, Modifier.size(if (isFlashNas) 28.dp else 34.dp), tint = MaterialTheme.colorScheme.primary) else Thumbnail(node, model, Modifier.size(40.dp)) },
            trailingContent = { if(selecting) Checkbox(selection?.selected(node.path.value) == true, onCheckedChange = null)
                else if(selection?.busy != true) ActionIcon(ImageVector.vectorResource(R.drawable.material_symbol_more), R.string.mobile_more) { more(node) } },
            modifier = rowModifier(node)) }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.5.dp)
        }
        if(s.files.isEmpty() && s.filePage > 0 && !s.filesLoading && !s.fileLoadFailed) item { Empty() }
        item(key = if(s.files.isEmpty()) "file-empty-footer" else "file-paging-footer") { FilePagingFooter(s, model) }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable private fun AlbumOverview(s: AppModel.State, model: AppModel, selectedIds: Set<String>?, toggle: (String) -> Unit, selectRange: (Set<String>) -> Unit, editCollection: (CollectionDraft) -> Unit, info: (ClientAlbum) -> Unit, rename: (ClientAlbum) -> Unit, remove: (ClientAlbum) -> Unit, download: (ClientAlbum) -> Unit, showAll: () -> Unit) {
    val largeText = androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.7f
    PageReading(s.albumsLoading && !s.albumsAppending)
    RefreshContent(s, { model.refreshContent(files = false, albumList = true) }) {
    val gridState = rememberLazyGridState()
    AutoGalleryPaging(s, true, { val info = gridState.layoutInfo; info.visibleItemsInfo.lastOrNull()?.index?.let { it >= info.totalItemsCount - 6 } == true }, model)
    LazyVerticalGrid(GridCells.Fixed(if(largeText) 1 else 2), state = gridState, modifier = Modifier.fillMaxSize().gridRangeSelection(gridState, s.activeSession, s.albums.map { it.id }, selectedIds, apply = selectRange), contentPadding = PaddingValues(18.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            val collection = s.collection
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (collection != null) IconButton(onClick = { model.albums(collection = null) }) {
                    Icon(ImageVector.vectorResource(R.drawable.material_symbol_back), stringResource(R.string.mobile_back))
                }
                Text(collection?.name ?: stringResource(R.string.mobile_my_albums), Modifier.weight(1f),
                    maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                if (selectedIds == null && s.collectionsSupported && !s.localFileSource && !s.needsPassword) {
                    if (collection == null) {
                        IconButton(onClick = { editCollection(AlbumCollections.create()) }, enabled = !s.busy,
                            colors = IconButtonDefaults.iconButtonColors(contentColor = MaterialTheme.colorScheme.primary)) {
                            Icon(ImageVector.vectorResource(R.drawable.album_stack_add),
                                stringResource(R.string.mobile_new_collection))
                        }
                    } else {
                        TextButton(onClick = { editCollection(collection.edit()) }, enabled = !s.busy) {
                            Text(stringResource(R.string.mobile_edit_collection))
                        }
                    }
                }
            }
        }
        if (s.collection == null) items(s.collections, key = { "collection-" + it.id }) { collection ->
            CollectionTile(collection, model, selectedIds == null && !s.busy)
        }
        items(s.albums, key = { it.id }) { album ->
            Column(Modifier.fillMaxWidth().semantics {
                if (selectedIds != null) { role = Role.Checkbox; selected = album.id in selectedIds }
            }.combinedClickable(onLongClick = { toggle(album.id) }, onClick = {
                if (selectedIds == null) model.media(album) else toggle(album.id)
            }), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Box(Modifier.fillMaxWidth().aspectRatio(1.4f).clip(RoundedCornerShape(9.dp)).background(MaterialTheme.colorScheme.surfaceContainer), contentAlignment = Alignment.Center) {
                    if(album.cover != null) Thumbnail(requireNotNull(album.cover), model, Modifier.fillMaxSize())
                    else Icon(ImageVector.vectorResource(R.drawable.material_symbol_photos), null)
                    if (selectedIds != null) SelectionMark(album.id in selectedIds, Modifier.align(Alignment.TopEnd))
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(album.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium,
                            maxLines = if (largeText) 3 else 1, overflow = TextOverflow.Ellipsis)
                        if (album.collections.isNotEmpty()) Text(album.collectionNames, style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (album.count >= 0) Text(stringResource(R.string.mobile_items_count, album.count), style = MaterialTheme.typography.bodySmall)
                        if (!album.showInAll) Text(stringResource(R.string.mobile_album_hidden), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (selectedIds == null) Box {
                        var open by remember(s.activeSession, album.id) { mutableStateOf(false) }
                        val editable = !s.localFileSource && !s.needsPassword && !s.busy
                        IconButton(onClick = { open = true }) {
                            Icon(ImageVector.vectorResource(R.drawable.material_symbol_more), stringResource(R.string.mobile_album_actions, album.name))
                        }
                        DropdownMenu(open, { open = false }) {
                            s.collection?.let { group ->
                                DropdownMenuItem(text = { Text(stringResource(R.string.mobile_collection_remove_member)) }, enabled = editable,
                                    onClick = { open = false; editCollection(group.edit().toggle(album.id)) })
                            }
                            DropdownMenuItem(text = { Text(stringResource(if (album.showInAll) R.string.mobile_album_hide else R.string.mobile_album_show_in_all)) },
                                enabled = editable, onClick = { open = false; model.setAlbumVisibility(album, !album.showInAll) })
                            DropdownMenuItem(text = { Text(stringResource(R.string.mobile_download_album)) }, enabled = editable, onClick = { open = false; download(album) })
                            DropdownMenuItem(text = { Text(stringResource(R.string.mobile_rename)) }, enabled = editable, onClick = { open = false; rename(album) })
                            DropdownMenuItem(text = { Text(stringResource(R.string.mobile_album_info)) }, onClick = { open = false; info(album) })
                            HorizontalDivider()
                            DropdownMenuItem(text = { Text(stringResource(R.string.mobile_remove_album), color = MaterialTheme.colorScheme.error) }, enabled = editable, onClick = { open = false; remove(album) })
                        }
                    }
                }
            }
        }
        item(key = if(s.albums.isEmpty()) "album-empty-footer" else "album-paging-footer", span = { GridItemSpan(maxLineSpan) }) { GalleryPagingFooter(s, true, model) }
        if(s.albums.isEmpty() && (s.collection != null || s.collections.isEmpty()) && !s.albumsLoading && !s.albumsLoadFailed) item(span = { GridItemSpan(maxLineSpan) }) { AlbumEmptyState(R.string.mobile_albums_empty, showAll) }
    }
}

}

@Composable private fun AlbumEmptyState(message: Int, showAll: (() -> Unit)? = null, favorite: Boolean = false) {
    Column(Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(ImageVector.vectorResource(if(favorite) R.drawable.material_symbol_heart else R.drawable.material_symbol_photos), null, Modifier.size(36.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(stringResource(message), color = MaterialTheme.colorScheme.onSurfaceVariant)
        if(showAll != null) TextButton(onClick = showAll) { Text(stringResource(R.string.mobile_show_all)) }
    }
}

@Composable private fun SelectionMark(checked: Boolean, modifier: Modifier = Modifier) {
    if (!checked) return
    Box(modifier.padding(5.dp).size(21.dp).background(androidx.compose.ui.graphics.Color.White, CircleShape)
        .padding(1.5.dp).background(MaterialTheme.colorScheme.primary, CircleShape), contentAlignment = Alignment.Center) {
        Icon(ImageVector.vectorResource(R.drawable.material_symbol_check), null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onPrimary)
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable internal fun MediaGrid(s: AppModel.State, model: AppModel, selection: FileSelectionPresentation?) {
    key(s.account?.scope, s.activeSession?.generation) { AccountMediaGrid(s, model, selection) }
}

@Composable private fun AccountMediaGrid(s: AppModel.State, model: AppModel, selection: FileSelectionPresentation?) {
    val selecting = selection?.receipt != null
    RefreshSurface(s.refreshing, { if (!s.busy) model.refreshContent(files = false) }) {
    val scrollStates = rememberSaveableStateHolder()
    scrollStates.SaveableStateProvider(s.album?.id ?: "all") {
    val gridState = key(s.mediaFilter) { rememberLazyGridState() }
    var savedZoom by rememberSaveable { mutableIntStateOf(PhotoGridZoom.photos) }
    var ordinaryZoom by rememberSaveable { mutableIntStateOf(PhotoGridZoom.photos) }
    val targetZoom = PhotoGridZoom.restored(savedZoom)
    val zone = java.time.ZoneId.systemDefault()
    // Preserve the sparse position, never the transport, when returning from full-screen preview.
    var useWindows by rememberSaveable(s.mediaFilter) { mutableStateOf(s.timelineFilterOnly) }
    val seek = rememberSaveable(s.mediaFilter) { mutableIntStateOf(0) }
    var endAnchor by rememberSaveable(s.mediaFilter) { mutableIntStateOf(-1) }
    var retry by remember { mutableIntStateOf(0) }
    var windowRetry by remember { mutableIntStateOf(0) }
    val density = androidx.compose.ui.platform.LocalDensity.current
    val touchExploration = touchExplorationEnabled()
    fun rowSize(level: Int, width: Int) = if (level <= PhotoGridZoom.month && !touchExploration && !selecting)
        PhotoGridZoom.columns(level, width) else 1
    val request = remember(s.activeSession, s.album?.id, s.mediaFilter, zone, s.localFileSource, s.timelineRevision, retry) { Any() }
    val pinchMotion = remember(request, gridState, selecting, touchExploration, density) { PhotoPinch() }
    var yearsSupported by remember(s.activeSession) { mutableStateOf(true) }
    val jump = remember(request, gridState, selecting, s.needsPassword, s.refreshing) { PhotoYearJump() }
    val needsTimeline = useWindows || s.timelineFilterOnly || targetZoom <= PhotoGridZoom.compact
    val restored = remember(request) {
        // A saved zoom is a request. Returning before it was displayed must rejoin
        // preparation, even if the owner has already cached the anchor window.
        if (useWindows || s.timelineFilterOnly) model.cachedAlbumTimeline(s, zone.id, allowOffline = endAnchor >= 0)?.takeIf {
            it.total == 0 || it.cachedWindow(seek.intValue.coerceIn(0, it.total - 1) / it.windowSize) != null
        } else null
    }
    var timeline by remember(request) { mutableStateOf(restored) }
    val pages = remember(request) { mutableStateMapOf<Int, List<com.hea.cli.fs.FsNode>>() }
    val ordinary by rememberUpdatedState(remember(s.media) { s.media.inPhotoOrder() })
    var arriving by remember(request) { mutableStateOf<Int?>(null) }
    var failed by remember(request) { mutableStateOf(false) }
    var requested by remember(request) { mutableStateOf(restored != null) }
    val canReadTimeline = needsTimeline && s.canUseAlbumTimeline
    val waitingForPage = s.mediaLoading && !s.mediaAppending
    // A saved dense-year row index has no meaning at month density. Restore its media ordinal.
    if (savedZoom != targetZoom && timeline != null) {
        LaunchedEffect(request, gridState, targetZoom) {
            val result = timeline ?: return@LaunchedEffect
            val width = snapshotFlow { gridState.layoutInfo.viewportSize.width }.first { it > 0 }
            val columns = rowSize(targetZoom, with(density) { width.toDp().value.toInt() })
            val rank = seek.intValue.coerceIn(0, (result.total - 1).coerceAtLeast(0))
            gridState.requestScrollToItem(if (rank == 0) 0 else result.sections(targetZoom).gridIndex(rank, columns))
            savedZoom = targetZoom
        }
    }
    LaunchedEffect(request, canReadTimeline, waitingForPage, targetZoom, requested) {
        if (!requested && canReadTimeline && !waitingForPage) {
            try {
                val result = model.albumTimeline(s, zone.id)
                if (result.total == 0) {
                    pinchMotion.clear()
                    timeline = result
                    useWindows = true
                } else {
                    // The summary alone cannot draw a cell. Leave ordinary cells mounted until
                    // the page under the user's current finger is available, even after a fling.
                    fun anchor(): Pair<Int, Int> {
                        val release = pinchMotion.handoff
                        if (release != null && release.to == targetZoom && release.from != targetZoom) {
                            val ordinal = ordinary.indexOfFirst { it.path.value == release.anchor.key }
                            if (ordinal in 0 until result.total) {
                                val width = gridState.layoutInfo.viewportSize.width
                                val columns = PhotoGridZoom.columns(targetZoom, with(density) { width.toDp().value.toInt() })
                                val gap = with(density) { 2.dp.roundToPx() }
                                val tile = (width - gap * (columns - 1)) / columns
                                return ordinal to (release.destination.y.toInt() - tile / 2)
                            }
                        }
                        val first = gridState.layoutInfo.visibleItemsInfo.firstOrNull { it.isPhoto }
                        val index = if (useWindows) seek.intValue else first?.let { tile ->
                            ordinary.indexOfFirst { it.path.value == tile.key }.takeIf { it >= 0 }
                        } ?: seek.intValue
                        return index.coerceIn(0, result.total - 1) to (first?.offset?.y ?: 0)
                    }
                    var location = anchor()
                    while (true) {
                        val page = location.first / result.windowSize
                        val rows = result.window(page)
                        if (!isActive) return@LaunchedEffect
                        val latest = anchor()
                        location = latest
                        if (page != location.first / result.windowSize) continue
                        pages[page] = rows
                        break
                    }
                    val (ordinal, y) = location
                    savedZoom = targetZoom
                    val width = with(density) { gridState.layoutInfo.viewportSize.width.toDp().value.toInt() }
                    val index = result.sections(targetZoom).gridIndex(ordinal, rowSize(targetZoom, width))
                    if (ordinal == 0 && y >= 0) gridState.requestScrollToItem(0)
                    else gridState.requestScrollToItem(index, -y)
                    pinchMotion.handoff?.let { release ->
                        if (release.to == targetZoom && release.from != targetZoom) {
                            pinchMotion.handoff = release.copy(anchor = release.anchor.copy(key = "@$ordinal"))
                        }
                    }
                    timeline = result
                    useWindows = true
                }
                requested = true
            } catch (e: Exception) {
                if (!isActive) return@LaunchedEffect
                pinchMotion.clear()
                requested = true
                if (com.hea.cli.mobile.client.isTimelineMethodMissing(e)) yearsSupported = false
                failed = !model.fallbackMedia(s, zone.id, e)
                if (!failed) useWindows = false
            }
        }
    }
    val wall = timeline
    // Keep the live layout until the anchor window is available.
    val holdingGrid = wall == null && canReadTimeline && !requested && s.media.isNotEmpty()
    val zoom = if (holdingGrid) PhotoGridZoom.restored(ordinaryZoom) else targetZoom
    val fallbackPending = s.timelineFilterOnly && !failed && !s.mediaLoadFailed && wall == null
    val preparing = canReadTimeline && (!requested || fallbackPending) && s.media.isEmpty()
    val firstWindowFailed = wall == null && failed && s.media.isEmpty()
    val awaitingTimeline = holdingGrid || preparing
    if (wall == null && (!needsTimeline || requested || s.localFileSource || s.activeSession == null)) AutoGalleryPaging(s, false, { val info = gridState.layoutInfo; info.visibleItemsInfo.lastOrNull()?.index?.let { it >= info.totalItemsCount - 6 } == true }, model)
    val locale = appLocale()
    val formatter = remember(zoom, locale) {
        val skeleton = when (zoom) {
            PhotoGridZoom.day -> "yMMMd"
            else -> "yMMMM"
        }
        java.time.format.DateTimeFormatter.ofPattern(android.text.format.DateFormat.getBestDateTimePattern(locale, skeleton), locale)
    }
    val sections = remember(s.media, zone, zoom, wall) { if (wall == null) photoSections(s.media, zone, zoom) else emptyMap() }
    val periods = remember(wall,zoom) { wall?.sections(zoom).orEmpty() }
    if (wall != null) DisposableEffect(wall, gridState) {
        val viewport = {
            val visible = gridState.layoutInfo.visibleItemsInfo.filter { it.isPhoto }
            fun rank(item: androidx.compose.foundation.lazy.grid.LazyGridItemInfo?) =
                (item?.key as? String)?.removePrefix("@")?.toIntOrNull() ?: seek.intValue
            val end = visible.lastOrNull()
            wall to (rank(visible.firstOrNull())..rank(end) + ((end?.contentType as? PhotoRow)?.count ?: 1) - 1)
        }
        model.visibleTimeline = viewport
        onDispose { if (model.visibleTimeline === viewport) model.visibleTimeline = null }
    }
    if (wall != null && savedZoom == targetZoom) LaunchedEffect(wall) {
        failed = false
        snapshotFlow { gridState.layoutInfo.visibleItemsInfo.firstNotNullOfOrNull { item ->
            (item.key as? String)?.takeIf { it.startsWith("@") }?.drop(1)?.toIntOrNull()
        } }.collect { ordinal -> if (ordinal != null && arriving == null) seek.intValue = ordinal }
    }
    if (wall != null) LaunchedEffect(wall, windowRetry, s.canUseAlbumTimeline) {
        // A boundary change must not cancel a still-visible page. The KMP owner caches full windows.
        // Old item keys may remain for one measure pass after swapping the timeline.
        // Never turn them into requests against the newly selected year.
        val jobs = mutableMapOf<Int, Job>()
        val errors = mutableSetOf<Int>()
        snapshotFlow {
            val visible = sortedSetOf<Int>()
            val items = gridState.layoutInfo.visibleItemsInfo
            val destination = arriving
            if (destination != null && items.none { it.key == "@$destination" }) return@snapshotFlow visible
            for (item in items) {
                val first = (item.key as? String)?.removePrefix("@")?.toIntOrNull() ?: continue
                val last = first + ((item.contentType as? PhotoRow)?.count ?: 1) - 1
                for (page in first / wall.windowSize..last / wall.windowSize) visible.add(page)
            }
            visible
        }.collect { visible ->
            if (visible.isEmpty()) return@collect
            arriving = null
            (jobs.keys - visible).forEach { jobs.remove(it)?.cancel() }
            (pages.keys - visible).forEach(pages::remove)
            errors.retainAll(visible)
            failed = errors.isNotEmpty()
            for (page in visible) if (page !in jobs && page !in pages) {
                val cached = wall.cachedWindow(page)
                if (cached != null) { pages[page] = cached; continue }
                if (!s.canUseAlbumTimeline) continue
                jobs[page] = launch {
                    try {
                        val rows = wall.window(page)
                        // A visible page is already authorised. One local batch can also
                        // supply its next few rows without opening another member page.
                        val session = s.activeSession
                        if (session != null) {
                            val visible = gridState.layoutInfo.denseBounds()
                            val base = page * wall.windowSize
                            val from = maxOf(0, visible.first - base)
                            val until = minOf(rows.size, visible.last - base + 1)
                            if (from < until) {
                                val columns = gridState.layoutInfo.visibleItemsInfo
                                    .firstNotNullOfOrNull { (it.contentType as? PhotoRow)?.columns } ?: 0
                                val start = maxOf(0, from - 4 * columns)
                                val end = minOf(rows.size, until + 4 * columns)
                                try {
                                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                                        model.localPhotoRow(session, rows.subList(start, end),
                                            (from - start) until (until - start))
                                    }
                                } catch (e: kotlinx.coroutines.CancellationException) {
                                    if (!isActive || model.state.value.activeSession != session) throw e
                                } catch (_: Exception) {
                                    // A local cache miss or I/O error must not fail the member page.
                                }
                            }
                        }
                        if (isActive && timeline === wall) pages[page] = rows
                    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (_: Exception) {
                        if (kotlinx.coroutines.currentCoroutineContext().isActive) {
                            errors.add(page)
                            failed = true
                        }
                    }
                }
            }
        }
    }
    // Only the visible windows participate in "select loaded". Off-screen selections retain their own nodes.
    val loaded = if (wall != null && selecting) pages.toSortedMap().flatMap { (page, nodes) ->
        nodes.mapIndexed { local, node -> "@${page * wall.windowSize + local}" to node }
    } else emptyList()
    val paths = loaded.associate { (key, node) -> key to node.path.value }
    if (selection != null && wall != null && selecting) {
        DisposableEffect(selection, wall) { onDispose { selection.wallItems = null } }
        SideEffect { selection.wallItems = loaded.map { it.second } }
    }
    val order = if (wall != null && selecting) paths.values.toList() else
        remember(sections) { sections.values.flatMap { items -> items.map { it.path.value } } }
    val ordinaryRanks = remember(order) { order.withIndex().associate { it.value to it.index } }
    Column(Modifier.fillMaxSize()) {
    jump.Host(model, s, zone, gridState, currentYear = {
        // Use the currently displayed media, not its rank in a newly fetched summary.
        val rank = gridState.browsingOrdinal(ordinaryRanks)
        if (rank == null) null else if (wall != null) wall.yearAt(rank) else {
            val node = ordinary.getOrNull(rank)
            val stamp = node?.takenAt?.toLongOrNull() ?: node?.modifiedAt?.toLongOrNull()
            stamp?.let { java.time.Instant.ofEpochMilli(it).atZone(zone).year.toString() }
        }
    }, unsupported = { yearsSupported = false }) { source, ordinal, members ->
        // Commit the summary, destination window, density and header position together.
        val width = with(density) { gridState.layoutInfo.viewportSize.width.toDp().value.toInt() }
        val header = source.sections(zoom).gridIndex(ordinal, rowSize(zoom, width)) - 1
        pinchMotion.clear()
        if (timeline !== source) pages.clear()
        pages[ordinal / source.windowSize] = members
        seek.intValue = ordinal
        endAnchor = ordinal
        arriving = ordinal
        savedZoom = zoom
        timeline = source
        requested = true
        useWindows = true
        failed = false
        gridState.requestScrollToItem(header.coerceAtLeast(0))
    }
    fun switch(next: Int, key: String?, centerY: Float) {
        jump.cancel()
        if (next == targetZoom || selecting) return
        val width = with(density) { gridState.layoutInfo.viewportSize.width.toDp().value.toInt() }
        val gap = with(density) { (if (next <= PhotoGridZoom.month) 1.dp else 2.dp).roundToPx() }
        val columns = PhotoGridZoom.columns(next, width)
        val ordinal = (key?.removePrefix("@")?.toIntOrNull() ?: order.indexOf(key)).coerceAtLeast(0)
        seek.intValue = ordinal
        if (wall != null) {
            val index = wall.sections(next).gridIndex(ordinal, rowSize(next, width))
            val tile = (gridState.layoutInfo.viewportSize.width - gap * (columns - 1)) / columns
            gridState.requestScrollToItem(index, tile / 2 - centerY.toInt())
        } else if (next > PhotoGridZoom.compact || requested || s.localFileSource) {
            if (key != null && next != zoom) gridState.restorePhoto(photoSections(s.media, zone, next), key, centerY, columns, gap)
        }
        if (next > PhotoGridZoom.compact) ordinaryZoom = next
        savedZoom = next
    }
    LaunchedEffect(selecting) {
        if (selecting && targetZoom < PhotoGridZoom.photos) {
            val first = gridState.layoutInfo.visibleItemsInfo.firstOrNull { it.isPhoto }
            if (wall != null && first != null) {
                val index = (first.key as? String)?.removePrefix("@")?.toIntOrNull()
                if (index != null) gridState.requestScrollToItem(index + wall.months.count { it.offset <= index })
            }
            ordinaryZoom = PhotoGridZoom.photos
            savedZoom = PhotoGridZoom.photos
        }
    }
    fun chooseFilter(filter: Int) = model.filterMedia(filter)
    PageReading(waitingForPage || jump.reading != null || awaitingTimeline && !failed && (!s.busy || s.mediaLoading))
    PhotoWallControls(s.mediaFilter, targetZoom, selecting, failed && !firstWindowFailed,
        openYears = if (!yearsSupported) null else ({ pinchMotion.clear(); jump.begin(gridState) }),
        cancelJump = jump::cancel,
        changeFilter = ::chooseFilter,
        changeZoom = { value ->
            pinchMotion.clear()
            jump.cancel()
            val first = gridState.layoutInfo.visibleItemsInfo.firstOrNull { it.isPhoto }
            switch(value, first?.key as? String, first?.let { it.offset.y + it.size.height / 2f } ?: 0f)
        },
        retry = { if (wall == null) retry++ else windowRetry++ })
    BoxWithConstraints(Modifier.fillMaxSize()) {
    val width = maxWidth.value.toInt()
    val rowSize = rowSize(zoom, width)
    val gap = if (zoom <= PhotoGridZoom.month) 1.dp else 2.dp
    val cellHeight = (maxWidth + gap) / rowSize - gap
    // One range shared by all dense rows. Crossing a row boundary, not a pixel, changes it.
    val yearViewport = remember(gridState, wall, rowSize) {
        derivedStateOf(structuralEqualityPolicy()) {
            gridState.layoutInfo.denseBounds()
        }
    }
    val yearOrder = remember(yearViewport, s.activeSession, zoom) { YearRowOrder() }
    if (wall != null && rowSize > 1 && s.activeSession != null) LaunchedEffect(yearViewport, s.activeSession) {
        // A new window often arrives just after its first row. Re-check the two edges on
        // arrival as well as on scroll, without subscribing to any off-screen windows.
        snapshotFlow {
            val bounds = yearViewport.value
            Triple(bounds, pages.containsKey(bounds.first / wall.windowSize), pages.containsKey(bounds.last / wall.windowSize))
        }.collectLatest { (bounds, headReady, tailReady) ->
            if (!bounds.isEmpty() && (headReady || tailReady))
                model.warmPhotoRows(s.activeSession, wall, bounds.first, bounds.last, rowSize)
        }
    }
    val placeholder = MaterialTheme.colorScheme.surfaceContainerHigh
    // A new column count changes row indices. Restore the same photo after a fold or rotation.
    var previousSize by remember(wall, zoom) { mutableIntStateOf(rowSize) }
    if (wall != null && rowSize != previousSize) {
        val ordinal = seek.intValue
        SideEffect {
            previousSize = rowSize
            gridState.requestScrollToItem(if (ordinal == 0) 0 else periods.gridIndex(ordinal, rowSize))
        }
    }
    val pinch = Modifier.photoGridPinch(gridState, !selecting, pinchMotion, zoom, width,
        preview = { focus, next, rtl ->
            val session = s.activeSession
            if (session == null || wall == null) null else model.zoomPreview(focus, gridState.layoutInfo.viewportSize,
                PhotoGridZoom.columns(next, width),
                with(density) { (if (next <= PhotoGridZoom.month) 1.dp else 2.dp).roundToPx() },
                with(density) { 19.dp.roundToPx() + 24.sp.roundToPx() }, rtl, wall, next, session)
        },
        onInterrupt = {
            jump.cancel()
            if (holdingGrid) savedZoom = zoom
        },
        onPinch = { release ->
            val centerY = release.destination.y.coerceIn(0f, gridState.layoutInfo.viewportSize.height.toFloat())
            switch(release.to, release.anchor.key, centerY)
        })
    val columns = PhotoGridZoom.columns(zoom, width)
    val heading = with(density) { 18.dp + 20.sp.toDp() }
    val bottom = remember(periods, columns, endAnchor, maxWidth, maxHeight, heading, gap) {
        yearEndSpace(periods, endAnchor, columns, maxHeight.value,
            (maxWidth + gap).value / columns, (heading + gap).value, gap.value).dp
    }
    LazyVerticalGrid(GridCells.Fixed(columns), state = gridState, contentPadding = PaddingValues(bottom = bottom),
        modifier = Modifier.fillMaxSize().then(pinch).gridRangeSelection(gridState, selection?.identity,
        order,
        selection?.receipt?.items?.mapTo(mutableSetOf()) { it.path }, itemPaths = paths) { selection?.setGridSelection(it) }, horizontalArrangement = Arrangement.spacedBy(gap), verticalArrangement = Arrangement.spacedBy(gap)) {
        if (wall != null) {
            for (period in periods) {
                item(key = "period:$zoom:${period.offset}", span = { GridItemSpan(maxLineSpan) }) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 9.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        val label=period.date?.let { raw -> runCatching {
                            val date=java.time.LocalDate.parse(when(zoom) {
                                PhotoGridZoom.day -> raw
                                else -> "$raw-01"
                            })
                            formatter.format(date)
                        }.getOrDefault(raw) }
                        val count = stringResource(R.string.mobile_items_count, period.count)
                        Text(label ?: stringResource(R.string.mobile_unknown_date),
                            Modifier.weight(1f).semantics { stateDescription = count }, fontWeight = FontWeight.SemiBold)
                    }
                }
                if (rowSize > 1) {
                    fun rowAt(index: Int) = PhotoRow(rowSize, minOf(rowSize, period.count - index * rowSize))
                    items(count = 1 + (period.count - 1) / rowSize, key = { "@${period.offset + it * rowSize}" },
                        span = { GridItemSpan(maxLineSpan) }, contentType = { rowAt(it) }) { index ->
                        val first = period.offset + index * rowSize
                        DensePhotoRow(rowAt(index), first, cellHeight, wall, pages, s.activeSession, model, placeholder, yearViewport, yearOrder, !failed, false) { rank ->
                            val tile = gridState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "@$first" }
                            if (tile != null) switch(zoom + 1, "@$rank", tile.offset.y + tile.size.height / 2f)
                        }
                    }
                    continue
                }
                items(count = period.count, key = { "@${period.offset + it}" }, contentType = { "photo" }) { offset ->
                    val ordinal = period.offset + offset
                    val page = pages[ordinal / wall.windowSize] ?: wall.cachedWindow(ordinal / wall.windowSize)
                    val node = page?.getOrNull(ordinal % wall.windowSize)
                    val checked = selecting && node != null && selection?.selected(node.path.value) == true
                    Box(Modifier.aspectRatio(1f).background(MaterialTheme.colorScheme.surfaceContainer)
                        .semantics {
                            if (node != null) contentDescription = node.name
                            if (selecting) {role = Role.Checkbox; selected = checked}
                        }
                        .combinedClickable(onLongClick = if (selecting || node == null || zoom < PhotoGridZoom.photos) null
                            else selection?.let { owner -> { owner.begin(node) } }, onClick = {
                            if (selecting && node != null) selection?.toggle(node)
                            else if (zoom <= PhotoGridZoom.month) switch(zoom + 1, "@$ordinal", gridState.layoutInfo.visibleItemsInfo
                                .firstOrNull { it.key=="@$ordinal" }?.let { it.offset.y + it.size.height / 2f } ?: 0f)
                            else if (node != null) model.previewWindow(node, page, wall, ordinal)
                            else if (failed) windowRetry++
                        })) {
                        if (node != null) {
                            if (zoom <= PhotoGridZoom.month) TinyThumbnail(node, model, s.activeSession, s.localFileSource, s.refreshCompleted, ordinal)
                            else Thumbnail(node, model, Modifier.fillMaxSize())
                            if (selecting) SelectionMark(checked, Modifier.align(Alignment.TopEnd))
                            else if (zoom > PhotoGridZoom.month && node.favorite)
                                Icon(ImageVector.vectorResource(R.drawable.material_symbol_heart), stringResource(R.string.mobile_favorite),
                                    Modifier.align(Alignment.TopStart).padding(4.dp).size(16.dp), tint = androidx.compose.ui.graphics.Color.White)
                            if (zoom > PhotoGridZoom.month && node.mimeType?.startsWith("video/") == true)
                                Icon(ImageVector.vectorResource(R.drawable.material_symbol_play), null,
                                    Modifier.align(Alignment.BottomEnd).padding(4.dp).size(16.dp), tint = androidx.compose.ui.graphics.Color.White)
                        }
                    }
                }
            }
        }
        if (preparing && !s.mediaLoading || firstWindowFailed) {
            item(key = "timeline-status", span = { GridItemSpan(maxLineSpan) }) {
                Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
                    if (failed) {
                        Text(stringResource(R.string.mobile_page_failed), Modifier.weight(1f, fill = false))
                        TextButton(enabled = !s.busy, onClick = { retry++ }) { Text(stringResource(R.string.mobile_retry)) }
                    } else {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text(stringResource(R.string.mobile_loading_data))
                    }
                }
            }
        }
        if(wall?.total == 0 || (wall == null && !preparing && !failed && s.media.isEmpty() && !s.mediaLoading && !s.mediaLoadFailed))
            item(span = { GridItemSpan(maxLineSpan) }) {
            AlbumEmptyState(when(s.mediaFilter) {
                3 -> R.string.mobile_media_favorites_empty
                1, 2, 4 -> R.string.mobile_media_filter_empty
                else -> if(s.album != null) R.string.mobile_album_empty else R.string.mobile_no_photos
            }, if(s.mediaFilter != 0) ({ chooseFilter(0) }) else null, favorite = s.mediaFilter == 3)
        }
        sections.forEach { (date, nodes) ->
            item(key = "date:$zoom:$date", span = { GridItemSpan(maxLineSpan) }) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 9.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    val count = if (!s.mediaMore && !s.mediaLoading && !s.mediaLoadFailed)
                        stringResource(R.string.mobile_items_count, nodes.size) else null
                    Text(date?.format(formatter) ?: stringResource(R.string.mobile_unknown_date),
                        Modifier.weight(1f).semantics { if (count != null) stateDescription = count },
                        style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                }
            }
            items(nodes, key = { it.path.value }, contentType = { "photo" }) { node ->
                val checked = selecting && selection?.selected(node.path.value) == true
                Box(Modifier.aspectRatio(1f).semantics {
                    contentDescription = node.name
                    if (selecting) { role = Role.Checkbox; selected = checked }
                }.combinedClickable(onLongClick = if (selecting || zoom < PhotoGridZoom.photos) null
                    else selection?.let { { it.begin(node) } }, onClick = {
                    if (selecting) selection?.toggle(node)
                    else if (zoom <= PhotoGridZoom.month) switch(zoom + 1, node.path.value, gridState.layoutInfo.visibleItemsInfo
                        .firstOrNull { it.key == node.path.value }?.let { it.offset.y + it.size.height / 2f } ?: 0f)
                    else model.preview(node, PreviewOrigin.MEDIA)
                })) {
                    if (zoom <= PhotoGridZoom.month) TinyThumbnail(node, model, s.activeSession, s.localFileSource, s.refreshCompleted, ordinaryRanks[node.path.value] ?: Int.MAX_VALUE) else Thumbnail(node, model, Modifier.fillMaxSize())
                    if (selecting) SelectionMark(checked, Modifier.align(Alignment.TopEnd))
                    if(zoom > PhotoGridZoom.month && node.favorite) Icon(ImageVector.vectorResource(R.drawable.material_symbol_heart), stringResource(R.string.mobile_favorite),
                        Modifier.align(Alignment.TopStart).padding(4.dp).background(androidx.compose.ui.graphics.Color.Black.copy(alpha = .55f), androidx.compose.foundation.shape.CircleShape).padding(4.dp).size(14.dp), tint = androidx.compose.ui.graphics.Color.White)
                    if(zoom > PhotoGridZoom.month && node.mimeType?.startsWith("video/") == true) Row(Modifier.align(Alignment.BottomEnd).padding(4.dp).background(androidx.compose.ui.graphics.Color.Black.copy(alpha = .65f), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(ImageVector.vectorResource(R.drawable.material_symbol_play), stringResource(R.string.mobile_video), Modifier.size(14.dp), tint = androidx.compose.ui.graphics.Color.White)
                        node.durationMillis?.let { duration -> Text("${duration / 60000}:${((duration / 1000) % 60).toString().padStart(2, '0')}", style = MaterialTheme.typography.labelSmall, color = androidx.compose.ui.graphics.Color.White) }
                    }
                }
            }
        }
        if (wall == null && (!preparing || s.mediaLoading) && !(isFlashNas && awaitingTimeline && s.mediaLoading))
            item(key = if(s.media.isEmpty()) "media-empty-footer" else "media-paging-footer", span = { GridItemSpan(maxLineSpan) }) {
                GalleryPagingFooter(s, false, model)
            }
    }
    }
    }
}

    }
}

@Composable internal fun Thumbnail(node: FsNode, model: AppModel, modifier: Modifier) {
    val visual = node.mimeType?.let { it.startsWith("image/") || it.startsWith("video/") } == true
    val accountState by model.state.collectAsState()
    key(accountState.activeSession, node.id, node.path, node.revision, node.sizeBytes, node.modifiedAt, visual) {
        var retry by remember { mutableIntStateOf(0) }
        val initial = remember {
            (model.cachedThumbnail(node, session = accountState.activeSession)
                ?: model.cachedThumbnail(node, tiny = true, session = accountState.activeSession))
                ?.let(ThumbnailResult::Ready) ?: ThumbnailResult.Loading
        }
        val image by produceState<ThumbnailResult>(initial, retry, accountState.refreshCompleted, accountState.localFileSource) {
            if(visual) {
                value = model.cachedThumbnail(node, session = accountState.activeSession)?.let(ThumbnailResult::Ready) ?: (value as? ThumbnailResult.Ready) ?: ThumbnailResult.Loading
                val loaded = model.thumbnail(node, accountState.activeSession)
                if (loaded != ThumbnailResult.Failed || value !is ThumbnailResult.Ready) value = loaded
            }
        }
        Box(modifier.background(MaterialTheme.colorScheme.surfaceContainer).semantics { contentDescription = node.name }, contentAlignment = Alignment.Center) {
            when {
                !visual -> Icon(ImageVector.vectorResource(R.drawable.material_symbol_doc), node.name, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                image is ThumbnailResult.Ready -> Image((image as ThumbnailResult.Ready).bitmap.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                image == ThumbnailResult.Loading -> Unit // Neutral skeleton, never a missing-image/error icon.
                image == ThumbnailResult.Unavailable || accountState.localFileSource -> Icon(ImageVector.vectorResource(if(node.mimeType?.startsWith("video/") == true) R.drawable.material_symbol_video else R.drawable.material_symbol_photos),
                    stringResource(R.string.mobile_no_thumbnail), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                else -> IconButton(onClick = { retry++ }) {
                    Icon(ImageVector.vectorResource(R.drawable.material_symbol_refresh), stringResource(R.string.mobile_thumbnail_retry), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (node.motionPhoto) Icon(
                ImageVector.vectorResource(R.drawable.material_symbol_motion_photo), stringResource(R.string.mobile_motion_photo),
                Modifier.align(Alignment.BottomStart).padding(3.dp).background(androidx.compose.ui.graphics.Color.Black.copy(alpha = .65f), androidx.compose.foundation.shape.CircleShape)
                    .padding(2.dp).size(16.dp), tint = androidx.compose.ui.graphics.Color.White)
        }
    }
}

/** Share the native pull distance with the overlay at the top of the content pane. */
@OptIn(ExperimentalMaterial3Api::class)
internal class FilePull(private val material: PullToRefreshState) {
    // Material awaits the hide animation in onPreFling, even for an untouched pull.
    // Preserve its threshold, release, snap and every actual return animation.
    val state: PullToRefreshState = object : PullToRefreshState by material {
        override suspend fun animateToHidden() {
            if (distanceFraction == 0f && !isAnimating) return
            material.animateToHidden()
        }
    }

    var touching by mutableStateOf(false)
    var readers by mutableIntStateOf(0)
    var handingOff by mutableStateOf(false)
    var triggered by mutableStateOf(false)

    // Compose can synthesize a release for ACTION_CANCEL. Only a real final UP may refresh.
    var pointerUp = false
    var released = false
        private set

    fun observeTouch(pressed: Boolean) {
        if (touching && !pressed && !state.isAnimating) {
            released = pointerUp
            if (released && state.distanceFraction >= 1f) handingOff = true
        }
        touching = pressed
    }

    fun onPullRefresh(refresh: () -> Unit) {
        if (triggered) return
        handingOff = true
        triggered = true
        refresh()
    }

    fun finishPull() {
        handingOff = false
        triggered = false
    }

    @Composable fun Indicator(refreshing: Boolean, waitingForRead: Boolean = false) =
        PageRefreshLine(refreshing, this, waitingForRead)
}

internal val LocalPagePull = compositionLocalOf<FilePull?> { null }

/** Several reads may overlap. Only the current pane owns their single overlay. */
@Composable internal fun PageReading(loading: Boolean) {
    val pane = LocalPagePull.current ?: return
    if (loading) DisposableEffect(pane) {
        pane.readers++
        onDispose { pane.readers-- }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun PageRefreshLine(
    refreshing: Boolean, pull: FilePull? = null, waitingForRead: Boolean = false,
) {
    val held = pull?.handingOff == true
    val triggered = pull?.triggered == true
    var moving by remember(pull) { mutableStateOf(false) }
    var fromPull by remember(pull) { mutableStateOf(false) }
    // Time starts at page activity, never while the user is still pulling.
    LaunchedEffect(pull, refreshing) {
        if (refreshing) {
            fromPull = pull?.handingOff == true
            kotlinx.coroutines.delay(PAGE_READ_DELAY_MS)
            moving = true
        } else {
            moving = false
            if (fromPull) pull?.finishPull()
            fromPull = false
        }
    }
    if (held && !refreshing && !waitingForRead) LaunchedEffect(pull, triggered) {
        // Material settles an armed pull to its threshold *before* dispatching onRefresh.
        // Keep the line through that animation. A cancelled drag or no-op has no busy frame.
        withFrameNanos { }
        if (!triggered) snapshotFlow { pull?.state?.isAnimating == true }.first { !it }
        withFrameNanos { }
        if (pull?.triggered == triggered) pull.finishPull()
    }
    val fraction = when {
        moving -> null
        held -> 1f
        !refreshing && pull != null && pull.touching && !pull.state.isAnimating ->
            pull.state.distanceFraction.coerceIn(0f, 1f).takeIf { it > 0f }
        else -> null
    }
    var fading by remember(pull) { mutableStateOf(false) }
    LaunchedEffect(pull, moving, held, triggered) {
        if (moving || triggered) fading = true
        else if (!held) { kotlinx.coroutines.delay(120); fading = false }
    }
    if (fraction != null || moving || fading)
        FileRefreshLine(pull = fraction, running = moving || fraction != null, fromPull = held || fromPull)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun FileRefreshSurface(
    pull: FilePull?, refreshing: Boolean, refresh: () -> Unit, content: @Composable () -> Unit,
) {
    PagePullToRefreshBox(refreshing, refresh, Modifier.fillMaxSize(), pull, reading = false) { content() }
}

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable internal fun PagePullToRefreshBox(
    isRefreshing: Boolean, onRefresh: () -> Unit, modifier: Modifier = Modifier,
    pull: FilePull? = LocalPagePull.current, reading: Boolean = isRefreshing,
    content: @Composable BoxScope.() -> Unit,
) {
    if (pull == null) {
        PullToRefreshBox(isRefreshing = isRefreshing, onRefresh = onRefresh, modifier = modifier, content = content)
        return
    }
    PageReading(reading)
    val scope = rememberCoroutineScope()
    PullToRefreshBox(isRefreshing = isRefreshing, onRefresh = {
        // Material can still finish settling to the threshold after cancellation.
        if (pull.released) pull.onPullRefresh(onRefresh) else scope.launch { pull.state.snapTo(0f) }
    }, state = pull.state,
        modifier = modifier.clipToBounds().motionEventSpy {
            pull.pointerUp = it.actionMasked == android.view.MotionEvent.ACTION_UP
        }.pointerInput(pull) {
            // Observe only. Material owns consumption, the threshold and the release callback.
            try {
                awaitPointerEventScope {
                    while (true) pull.observeTouch(awaitPointerEvent(PointerEventPass.Initial).changes.any { it.pressed })
                }
            } finally { pull.touching = false; if (!pull.triggered) pull.finishPull() }
        }, indicator = {}, content = content)
}

/** Native gesture and indicator; both entry points delegate to the same refresh operation. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun RefreshContent(s: AppModel.State, refresh: () -> Unit, content: @Composable () -> Unit) {
    RefreshSurface(s.refreshing, { if (!s.busy) refresh() }, content)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun RefreshSurface(refreshing: Boolean, refresh: () -> Unit, content: @Composable () -> Unit) {
    PagePullToRefreshBox(refreshing, refresh, Modifier.fillMaxSize()) { content() }
}

private fun taskDisplayName(record: TaskRecord) = when(val p = record.request.payload) {
    is TaskPayload.Upload -> p.fileName
    is TaskPayload.Backup -> p.fileName
    is TaskPayload.AlbumMetadataBackup -> p.albumId
    is TaskPayload.Download -> if (p.albumItems != null) p.photos?.albumName.orEmpty() else when(val source = p.request.source) { is DownloadSource.File -> source.path.value.substringAfterLast('/'); is DownloadSource.Directory -> source.path.value.trimEnd('/').substringAfterLast('/')+".zip"; is DownloadSource.Album -> requireNotNull(p.request.archive?.fileName) }
    else -> record.checkpoint?.remotePath.orEmpty()
}
private fun taskActions(record: TaskRecord) = com.hea.cli.mobile.client.ClientTaskPresentation.actions(record.state.name)

internal fun tasksForAction(records: List<TaskRecord>, action: String) = records.filter { action in taskActions(it) }

internal fun historyForRemoval(records: List<TaskRecord>, requested: Set<TaskRef>): List<TaskRecord> =
    if (requested.isEmpty()) emptyList() else records.filter {
        it.ref in requested && com.hea.cli.mobile.client.ClientTaskPresentation.isHistory(it.state.name)
    }

internal fun taskActionLabel(action: String, count: Int = 1) = when (action) {
    "pause" -> R.string.mobile_pause
    "resume" -> R.string.mobile_resume
    "retry" -> R.string.mobile_retry
    "cancel" -> if (count == 1) R.string.mobile_task_cancel_action else R.string.mobile_tasks_cancel_action
    else -> error("Unknown task action")
}

@Composable private fun TaskCancelDialog(
    records: List<TaskRecord>, onDismiss: () -> Unit, onConfirm: (List<TaskRecord>) -> Unit,
) {
    val eligible = tasksForAction(records, "cancel")
    if (eligible.isEmpty()) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }
    val single = eligible.singleOrNull()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(if (single != null) stringResource(R.string.mobile_task_cancel_title)
                else pluralStringResource(R.plurals.mobile_tasks_cancel_title, eligible.size, eligible.size))
        },
        text = if (single == null) null else ({ Text(taskDisplayName(single)) }),
        confirmButton = {
            TextButton(onClick = { onConfirm(eligible) }) {
                Text(stringResource(taskActionLabel("cancel", eligible.size)))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.mobile_back)) } },
    )
}
private fun taskAmount(record:TaskRecord)=record.albumProgress() ?: if(record.sourceRemoved()) null else com.hea.cli.mobile.client.ClientTaskPresentation.amount(record.state.name,record.progress?.completedBytes,record.progress?.totalBytes,archive=(record.request.payload as? TaskPayload.Download)?.request?.archive != null)
@Composable internal fun TaskStatusFilters(filter: String, select: (String) -> Unit, modifier: Modifier = Modifier) {
    val labels = listOf("all" to R.string.mobile_all, "active" to R.string.mobile_task_active,
        "finished" to R.string.mobile_completed, "failed" to R.string.mobile_task_failed, "cancelled" to R.string.mobile_cancelled).map { (key, id) -> key to stringResource(id) }
    BoxWithConstraints(modifier.padding(horizontal=8.dp)) {
        val style = MaterialTheme.typography.labelMedium
        val measurer = androidx.compose.ui.text.rememberTextMeasurer()
        val density = androidx.compose.ui.platform.LocalDensity.current
        val widths = labels.map { (_, text) ->
            with(density) { measurer.measure(text, style=style, maxLines=1).size.width.toDp() + 10.dp }
        }
        if (widths.sumOf { it.value.toDouble() }.dp + 12.dp > maxWidth) {
            var menu by remember { mutableStateOf(false) }
            TextButton(onClick={menu=true}) {
                Text(labels.first { it.first == filter }.second)
                Icon(ImageVector.vectorResource(R.drawable.material_symbol_chevron),null,Modifier.size(16.dp).rotate(90f))
            }
            DropdownMenu(menu,{menu=false}) { labels.forEach { (key,text) ->
                DropdownMenuItem(text={Text(text)},onClick={menu=false;select(key)})
            } }
        } else Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(3.dp)) {
            labels.forEachIndexed { index,(key,text) ->
                val active = key == filter
                Box(Modifier.weight(widths[index].value).heightIn(min=44.dp)
                    .clickable(role=Role.Tab) { select(key) }.semantics { selected=active }, contentAlignment=Alignment.Center) {
                    Surface(shape=RoundedCornerShape(20.dp),color=if(active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer) {
                        Text(text,Modifier.padding(horizontal=5.dp,vertical=5.dp),maxLines=1,softWrap=false,style=style,
                            color=if(active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun TaskRecordControls(
    kindLabel: Int, picking: Boolean, hasRecords: Boolean, hasHistory: Boolean,
    onKind: () -> Unit, onClear: () -> Unit, onSelectAll: () -> Unit, onToggleSelection: () -> Unit,
    kindMenu: @Composable () -> Unit,
) {
    FlowRow(Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
        Box {
            TextButton(onClick = onKind) {
                Text(stringResource(kindLabel), Modifier.weight(1f, fill = false))
                Icon(ImageVector.vectorResource(R.drawable.material_symbol_chevron), null, Modifier.size(16.dp).rotate(90f))
            }
            kindMenu()
        }
        FlowRow(horizontalArrangement = Arrangement.End, itemVerticalAlignment = Alignment.CenterVertically) {
            if (!picking && hasHistory) {
                ActionIcon(ImageVector.vectorResource(R.drawable.material_symbol_trash), R.string.mobile_clear_download_history, onClear)
            }
            if (picking) TextButton(onClick = onSelectAll) { Text(stringResource(R.string.mobile_select_loaded)) }
            if (hasRecords || picking) TextButton(onClick = onToggleSelection) {
                Text(stringResource(if (picking) R.string.mobile_close else R.string.mobile_select_files))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun TaskPage(s: AppModel.State, model: AppModel, backupOnly: Boolean) {
    var kind by rememberSaveable(backupOnly) { mutableStateOf(if(backupOnly) "backup" else "all") }
    var filter by rememberSaveable(backupOnly) { mutableStateOf("all") }
    var kindMenu by remember { mutableStateOf(false) }
    var cancelBackup by remember(s.activeSession) {mutableStateOf(false)}
    var cancelTask by remember(s.activeSession) { mutableStateOf<TaskRef?>(null) }
    val kinds=listOf("all" to R.string.mobile_all_task_types,"backup" to R.string.mobile_album_backup,"upload" to R.string.mobile_upload,"download" to R.string.mobile_download)
    val records = com.hea.cli.mobile.client.ClientTaskPresentation.filtered(s.tasks.asReversed(), kind, filter)
    var picking by remember(kind, filter, s.activeSession) { mutableStateOf(false) }
    var picked by remember(kind, filter, s.activeSession) { mutableStateOf(emptySet<String>()) }
    var cancelling by remember(kind, filter, s.activeSession) { mutableStateOf(emptySet<TaskRef>()) }
    var removing by remember(kind, filter, s.activeSession) { mutableStateOf(emptySet<TaskRef>()) }
    fun isHistory(record: TaskRecord) = com.hea.cli.mobile.client.ClientTaskPresentation.isHistory(record.state.name)
    val remainingHistory = historyForRemoval(records, removing)
    val selectedRecords = records.filter { it.ref.id in picked }
    fun toggle(id: String) { picked = if (id in picked) picked - id else picked + id }
    fun finish() { picked = emptySet(); picking = false }
    LaunchedEffect(records.isEmpty()) { if (records.isEmpty()) finish() }
    if (remainingHistory.size < removing.size) SideEffect {
        removing = remainingHistory.mapTo(mutableSetOf()) { it.ref }
    }
    if (remainingHistory.isNotEmpty()) AlertDialog(onDismissRequest = { removing = emptySet() },
        title = { Text(stringResource(R.string.mobile_remove_download_history)) },
        text = { Text(pluralStringResource(R.plurals.mobile_keep_download_files, remainingHistory.size, remainingHistory.size)) },
        confirmButton = { TextButton(enabled = !s.busy, onClick = {
            val latest = model.state.value
            if (latest.activeSession == s.activeSession && !latest.busy) {
                val confirmed = remainingHistory.mapTo(mutableSetOf()) { it.ref }
                model.removeTaskHistory(latest, kind, filter, confirmed)
            }
            removing = emptySet()
            finish()
        }) { Text(stringResource(R.string.mobile_remove_download_history)) } },
        dismissButton = { TextButton(onClick = { removing = emptySet() }) { Text(stringResource(R.string.mobile_back)) } })
    if (cancelling.isNotEmpty()) {
        // A task can finish while the dialog is open. Never expand the original selection.
        TaskCancelDialog(s.tasks.asReversed().filter { it.ref in cancelling }, onDismiss = { cancelling = emptySet() }) { eligible ->
            model.controlSelectedTasks(eligible, "cancel")
            cancelling = emptySet()
            finish()
        }
    }
    if (cancelBackup) {
        val cancelAll = stringResource(com.hea.cli.mobile.shared.R.string.hea_cancel_all)
        AlertDialog(onDismissRequest = { cancelBackup = false },
            title = { Text(cancelAll) }, text = { Text(stringResource(R.string.mobile_backup_bulk_scope)) },
            confirmButton = { TextButton(onClick = { cancelBackup = false; model.backupTasks("cancel") }) { Text(cancelAll) } },
            dismissButton = { TextButton(onClick = { cancelBackup = false }) { Text(stringResource(R.string.mobile_back)) } })
    }
    Column(Modifier.fillMaxSize()) {
    if (!backupOnly) TaskRecordControls(
        kindLabel = kinds.first { it.first == kind }.second, picking = picking,
        hasRecords = records.isNotEmpty(), hasHistory = records.any(::isHistory),
        onKind = { kindMenu = true }, onClear = { removing = records.filter(::isHistory).mapTo(mutableSetOf()) { it.ref } },
        onSelectAll = { picked = if (selectedRecords.size == records.size) emptySet() else records.map { it.ref.id }.toSet() },
        onToggleSelection = { if (picking) finish() else picking = true },
    ) {
        DropdownMenu(kindMenu, { kindMenu = false }) {
            kinds.forEach { (key, label) ->
                DropdownMenuItem(text = { Text(stringResource(label)) }, onClick = { kind = key; kindMenu = false })
            }
        }
    }
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        TaskStatusFilters(filter, { filter = it }, Modifier.weight(1f))
    if(backupOnly && s.tasks.any {com.hea.cli.mobile.client.ClientTaskPresentation.kind(it)=="backup" && it.state !in setOf(TaskState.SUCCEEDED,TaskState.CANCELLED)}) Box {
        var bulkMenu by remember {mutableStateOf(false)}
        val all=s.tasks.filter {com.hea.cli.mobile.client.ClientTaskPresentation.kind(it)=="backup"}
        val presentation=backupPresentation(all,s.backupScanning)
        ActionIcon(ImageVector.vectorResource(R.drawable.material_symbol_more),R.string.mobile_more) {bulkMenu=true}
        DropdownMenu(bulkMenu,{bulkMenu=false}) {
            DropdownMenuItem(text={Text(stringResource(com.hea.cli.mobile.shared.R.string.hea_pause_all))},enabled=!s.busy && presentation.active,onClick={bulkMenu=false;model.backupTasks("pause")})
            DropdownMenuItem(text={Text(stringResource(com.hea.cli.mobile.shared.R.string.hea_resume_all))},enabled=!s.busy && presentation.paused,onClick={bulkMenu=false;model.backupTasks("resume")})
            DropdownMenuItem(text={Text(stringResource(com.hea.cli.mobile.shared.R.string.hea_retry_all))},enabled=!s.busy && presentation.failed,onClick={bulkMenu=false;model.backupTasks("retry")})
            DropdownMenuItem(text={Text(stringResource(com.hea.cli.mobile.shared.R.string.hea_cancel_all))},enabled=!s.busy,onClick={bulkMenu=false;cancelBackup=true})
        }
    }
    }
    if (picking) Row(Modifier.fillMaxWidth().padding(horizontal=12.dp),verticalAlignment=Alignment.CenterVertically) {
        Text(stringResource(R.string.mobile_selected_files,selectedRecords.size),Modifier.weight(1f),style=MaterialTheme.typography.labelLarge)
        if (selectedRecords.any(::isHistory)) {
            ActionIcon(ImageVector.vectorResource(R.drawable.material_symbol_trash), R.string.mobile_remove_download_history) {
                removing = selectedRecords.filter(::isHistory).mapTo(mutableSetOf()) { it.ref }
            }
        }
        for ((action, icon) in listOf(
            "pause" to R.drawable.material_symbol_pause,
            "resume" to R.drawable.material_symbol_play,
            "retry" to R.drawable.material_symbol_refresh,
            "cancel" to R.drawable.material_symbol_close)) {
            val eligible = tasksForAction(selectedRecords, action)
            if (eligible.isNotEmpty()) ActionIcon(ImageVector.vectorResource(icon), taskActionLabel(action, eligible.size)) {
                if (action == "cancel") cancelling = eligible.mapTo(mutableSetOf()) { it.ref }
                else { model.controlSelectedTasks(eligible, action); finish() }
            }
        }
    }
    PagePullToRefreshBox(isRefreshing = s.busy, onRefresh = model::refreshTaskRecords, modifier = Modifier.weight(1f), reading = false) {
    LazyColumn(Modifier.fillMaxSize()) {
        if(records.isEmpty()) item { Column(Modifier.fillParentMaxSize(),verticalArrangement=Arrangement.Center,horizontalAlignment=Alignment.CenterHorizontally) { Icon(ImageVector.vectorResource(R.drawable.material_symbol_transfer),null,Modifier.size(48.dp),tint=MaterialTheme.colorScheme.primary);Spacer(Modifier.height(16.dp));Text(stringResource(R.string.mobile_no_task_records),color=MaterialTheme.colorScheme.onSurfaceVariant) } }
        items(records, key = { it.ref.id }) { record ->
                Row(Modifier.fillMaxWidth().heightIn(min=48.dp).padding(horizontal=16.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                    if (picking) Checkbox(checked=record.ref.id in picked,onCheckedChange={toggle(record.ref.id)})
                    else Icon(ImageVector.vectorResource(when(com.hea.cli.mobile.client.ClientTaskPresentation.kind(record)){"backup"->R.drawable.material_symbol_photos;"upload"->R.drawable.material_symbol_upload;else->R.drawable.material_symbol_download}),null,Modifier.size(20.dp),tint=MaterialTheme.colorScheme.primary)
                    Box(Modifier.weight(1f).heightIn(min=48.dp).clickable { if (picking) toggle(record.ref.id) else model.showTaskDetail(record) }) {
                        Row(Modifier.fillMaxWidth().align(Alignment.CenterStart), verticalAlignment=Alignment.CenterVertically,
                            horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                            Text(taskDisplayName(record), Modifier.weight(1f), maxLines=1, overflow=TextOverflow.Ellipsis,
                                style=MaterialTheme.typography.bodyMedium)
                            Text(stringResource(taskRowStatus(record)), maxLines=1, style=MaterialTheme.typography.labelSmall,
                                color=if(record.state==TaskState.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                            taskAmount(record)?.let { Text(it, maxLines=1, style=MaterialTheme.typography.labelSmall,
                                color=MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                        val albumItems = (record.request.payload as? TaskPayload.Download)?.albumItems
                        if (record.state == TaskState.RUNNING && albumItems != null) {
                            LinearProgressIndicator(progress = { (record.checkpoint?.albumSaved ?: 0).toFloat() / albumItems },
                                modifier = Modifier.fillMaxWidth().align(Alignment.BottomCenter).height(2.dp))
                        } else if(record.state==TaskState.RUNNING) record.progress?.let { progress ->
                            progress.totalBytes?.takeIf { it>0 }?.let { total ->
                                LinearProgressIndicator(progress={ (progress.completedBytes.toDouble()/total).toFloat().coerceIn(0f,1f) },
                                    modifier=Modifier.fillMaxWidth().align(Alignment.BottomCenter).height(2.dp))
                            }
                        }
                    }
                    if (!picking) Row(horizontalArrangement=Arrangement.End,verticalAlignment=Alignment.CenterVertically) {
                    taskActions(record).forEach { action ->
                        ActionIcon(ImageVector.vectorResource(when(action){"pause"->R.drawable.material_symbol_pause;"resume"->R.drawable.material_symbol_play;"retry"->R.drawable.material_symbol_refresh;else->R.drawable.material_symbol_close}),taskActionLabel(action)) {
                            if(action=="cancel")cancelTask=record.ref else model.task(record,action)
                        }
                    }
                    if(record.state==TaskState.SUCCEEDED) ActionIcon(ImageVector.vectorResource(R.drawable.material_symbol_chevron),if(record.request.payload is TaskPayload.Download)R.string.mobile_view_result else R.string.mobile_task_details) {
                        if(record.request.payload is TaskPayload.Download)model.taskResult(record) else model.showTaskDetail(record)
                    }
                    }
                }
                HorizontalDivider(Modifier.padding(horizontal=16.dp),color=MaterialTheme.colorScheme.outlineVariant.copy(alpha=.5f))
        }
    }
    }
    }
    cancelTask?.let { ref ->
        TaskCancelDialog(s.tasks.filter { it.ref == ref }, onDismiss = { cancelTask = null }) { eligible ->
            cancelTask = null
            model.task(eligible.single(), "cancel")
        }
    }
}

@Composable private fun NameDialog(action: InputAction, busy: Boolean, close: () -> Unit) {
    var value by remember(action) { mutableStateOf(action.value) }
    var submitting by remember(action) { mutableStateOf(false) }
    var failure by remember(action) { mutableStateOf<String?>(null) }
    var active by remember(action) { mutableStateOf(true) }
    var request by remember(action) { mutableStateOf<Any?>(null) }
    DisposableEffect(action) { onDispose { active = false; request = null } }
    val dismiss = { active = false; request = null; close() }
    val uncertain = failure == "operation_uncertain"
    PaneDialog({ if(!submitting) dismiss() }) {
        Text(stringResource(action.title), style = MaterialTheme.typography.titleLarge)
        OutlinedTextField(value, { value = it; if(!uncertain) failure = null }, enabled = !submitting && !uncertain,
            isError = failure != null, label = { Text(stringResource(R.string.mobile_name)) }, modifier = Modifier.fillMaxWidth())
        failure?.let { Text(errorText(it), color = MaterialTheme.colorScheme.error) }
        TextButton(onClick = {
            if(!active || submitting || busy || uncertain) return@TextButton
            val checked = action.checkedSubmit
            if(checked == null) { dismiss(); action.submit(value) }
            else { val ticket = Any(); request = ticket; submitting = true; failure = null; checked(value) { error ->
                if(active && request === ticket) {
                    request = null; submitting = false
                    if(error == null) dismiss() else failure = error
                }
            } }
        }, enabled = value.isNotBlank() && !busy && !submitting && !uncertain) { Text(stringResource(R.string.mobile_confirm)) }
        TextButton(onClick = dismiss, enabled = !submitting) { Text(stringResource(R.string.mobile_cancel)) }
    }
}
@Composable private fun ActionIcon(icon: ImageVector, label: Int, action: () -> Unit) { IconButton(onClick = action) { Icon(icon, stringResource(label)) } }
@Composable private fun RowScope.FileQuickAction(icon: ImageVector, label: Int, enabled: Boolean, action: () -> Unit) {
    Surface(onClick = action, enabled = enabled, shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.weight(1f)) {
        Column(Modifier.padding(horizontal = 4.dp, vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(icon, null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.primary)
            Text(stringResource(label), style = MaterialTheme.typography.labelLarge, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
    }
}

@Composable private fun SheetAction(icon: ImageVector, label: Int, enabled: Boolean = true, destructive: Boolean = false, action: () -> Unit) { ListItem(headlineContent = { Text(stringResource(label), color=if(destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface) }, leadingContent = { Icon(icon, null, tint=if(destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant) }, modifier = Modifier.clickable(enabled = enabled, onClick = action)) }

@Composable private fun Empty() { Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { Text(stringResource(R.string.mobile_empty), color = MaterialTheme.colorScheme.onSurfaceVariant) } }
@Composable private fun SwitchRow(label: Int, value: Boolean, change: (Boolean) -> Unit) { Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { Text(stringResource(label), Modifier.weight(1f)); Switch(value, change) } }
private fun bytes(value: Long, locale: java.util.Locale): String = when {
    value < 1024 -> "$value B"
    value < 1024 * 1024 -> String.format(locale, "%.1f KB", value / 1024.0)
    value < 1024L * 1024 * 1024 -> String.format(locale, "%.1f MB", value / (1024.0 * 1024))
    else -> String.format(locale, "%.1f GB", value / (1024.0 * 1024 * 1024))
}
@Composable private fun FileDetailFields(node: FsNode, model: AppModel) {
    val locale = appLocale()
    val directory = node.kind == FsNodeKind.DIRECTORY
    val format = if(directory) stringResource(R.string.mobile_folder)
        else com.hea.cli.mobile.client.ClientFileFormat.label(node.name, node.mimeType) ?: stringResource(R.string.mobile_format_unknown)
    val modified = node.modifiedAt?.toLongOrNull()?.let {
        java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT, locale).format(java.util.Date(it))
    } ?: "—"
    buildList {
        add(R.string.mobile_name to node.name)
        add(R.string.mobile_file_type to format)
        if (!directory) add(R.string.mobile_size to (node.sizeBytes?.let {
            com.hea.cli.mobile.client.ClientStorageCapacity.format(it)
        } ?: "—"))
    }.forEach { (label, value) ->
        FileDetailProperty(label,value)
    }
    if(directory) DirectorySizeField(node, model)
    FileDetailProperty(R.string.mobile_modified,modified)
}

@Composable internal fun FileDetailProperty(label:Int,value:String) {
    Row(Modifier.fillMaxWidth().padding(vertical=8.dp),horizontalArrangement=Arrangement.spacedBy(16.dp)) {
        Text(stringResource(label),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value,Modifier.weight(1f),style=MaterialTheme.typography.bodySmall,textAlign=androidx.compose.ui.text.style.TextAlign.End)
    }
    HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant)
}

@Composable private fun DirectorySizeField(node: FsNode, model: AppModel) {
    val state by model.state.collectAsState()
    val session = state.activeSession
    var attempt by remember(node.path, session) { mutableIntStateOf(0) }
    var size by remember(node.path, session) { mutableStateOf<Long?>(null) }
    var busy by remember(node.path, session) { mutableStateOf(true) }
    var failed by remember(node.path, session) { mutableStateOf(false) }
    LaunchedEffect(node.path, session, attempt) {
        busy = true; failed = false
        try {
            if(session != null && !state.offlineBrowsing && !state.cachedSession)
                size = model.directorySize(node, attempt > 0, session)
        } catch(e: kotlinx.coroutines.CancellationException) { throw e }
        catch(e: Exception) { failed = true }
        finally { busy = false }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.mobile_size),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        Text(size?.let { com.hea.cli.mobile.client.ClientStorageCapacity.format(it) } ?: "—",Modifier.weight(1f),style=MaterialTheme.typography.bodySmall,textAlign=androidx.compose.ui.text.style.TextAlign.End)
        if(busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        IconButton(onClick = { attempt++ }, enabled = !busy && session != null && !state.offlineBrowsing && !state.cachedSession) {
            Icon(ImageVector.vectorResource(R.drawable.material_symbol_refresh), stringResource(R.string.mobile_refresh_size))
        }
    }
    HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant)
    if(failed) Text(stringResource(R.string.mobile_refresh_failed), color = MaterialTheme.colorScheme.error)
}

private fun date(value: String, locale: java.util.Locale): String = value.toLongOrNull()?.let {
    java.text.DateFormat.getDateInstance(java.text.DateFormat.DEFAULT, locale).format(java.util.Date(it))
} ?: value
private fun taskRowStatus(record: TaskRecord): Int {
    if (isFlashNas && record.state == TaskState.FAILED) {
        when (record.failureCode) {
            "entitlement_required" -> return R.string.mobile_task_read_only
            "entitlement_verification_required" -> return R.string.mobile_task_unverified
        }
    }
    return taskStatus(record)
}
private fun taskStatus(record: TaskRecord): Int = if(record.sourceRemoved()) R.string.mobile_backup_source_removed else if(record.state != TaskState.RUNNING) taskStatus(record.state) else when(record.checkpoint?.phase) {
    TaskPhase.READING -> com.hea.cli.mobile.shared.R.string.hea_phase_read
    TaskPhase.EXTRACTING -> com.hea.cli.mobile.shared.R.string.hea_phase_extract
    TaskPhase.SYNCING -> com.hea.cli.mobile.shared.R.string.hea_phase_sync
    else -> R.string.mobile_running
}
private fun taskStatus(state: TaskState): Int = when(state) {
    TaskState.SUCCEEDED -> R.string.mobile_completed; TaskState.RUNNING -> R.string.mobile_running
    TaskState.FAILED, TaskState.RECONCILIATION_REQUIRED, TaskState.ORPHANED -> R.string.mobile_failed
    TaskState.PAUSED -> R.string.mobile_paused; TaskState.CANCELLED -> R.string.mobile_cancelled
    TaskState.WAITING_NETWORK -> R.string.mobile_wait_network; TaskState.WAITING_AUTHENTICATION -> R.string.mobile_wait_auth
    TaskState.WAITING_PERMISSION -> R.string.mobile_wait_permission; else -> R.string.mobile_queued
}
@Composable internal fun errorText(code: String): String = stringResource(when(code.uppercase()) {
    "ALBUM_IMPORT_EMPTY" -> R.string.mobile_album_import_empty
    "ALBUM_IMPORT_SKIPPED" -> R.string.mobile_album_import_skipped
    "PHOTO_ALBUM_ACCESS_DENIED" -> R.string.mobile_album_import_permission
    "PHOTO_GROUP_FAILED", "PHOTO_RECEIPT_UNCONFIRMED" -> R.string.mobile_album_import_group
    "PHOTO_EXPORT_FAILED" -> R.string.mobile_album_import_failed
    "BACKUP_SOURCE_REMOVED" -> R.string.mobile_backup_source_removed
    "P2P_LOCAL_LOGIN_REQUIRED" -> R.string.mobile_p2p_local_login_required
    "NETWORK_UNAVAILABLE" -> R.string.mobile_network_unavailable
    "BACKUP_ROOT_PERMISSION_DENIED" -> R.string.mobile_error_permission
    "BACKUP_ROOT_NOT_FOUND", "BACKUP_ROOT_CHANGED" -> R.string.mobile_backup_root_missing
    "BACKUP_ROOT_UNVERIFIED", "BACKUP_ROOT_UNAVAILABLE", "BACKUP_ROOT_TIMEOUT", "BACKUP_ROOT_UNKNOWN", "CORE_TRANSPORT_FAILED" -> R.string.mobile_backup_connection_failed
    "ENTITLEMENT_REQUIRED" -> if (isFlashNas) R.string.mobile_trial_read_only else R.string.mobile_error_entitlement
    "ENTITLEMENT_VERIFICATION_REQUIRED" -> if (isFlashNas) R.string.mobile_license_unknown else R.string.mobile_error_entitlement_verification
    "ORIGINAL_MEDIA_PERMISSION_REQUIRED" -> R.string.mobile_original_media_permission
    "EXTERNAL_APP_MISSING" -> R.string.mobile_external_missing
    "DOWNLOAD_RESULT_UNAVAILABLE" -> R.string.mobile_result_unavailable
    "ALREADY_EXISTS" -> R.string.mobile_name_exists
    "OPERATION_UNCERTAIN" -> R.string.mobile_name_uncertain
    "NOTICE_TASK_MISSING" -> com.hea.cli.mobile.shared.R.string.hea_notice_missing
    "ACCOUNT_SESSION_STOPPED" -> com.hea.cli.mobile.shared.R.string.hea_session_stopped
    "PREVIEW_UNAVAILABLE" -> R.string.mobile_preview_unavailable
    "DIAGNOSTICS_EMPTY" -> R.string.mobile_diagnostics_empty
    "INVALID_PASSWORD" -> R.string.mobile_error_old_password
    "FILE_REMOVAL_UNCERTAIN" -> R.string.mobile_file_removal_uncertain
    "UNAUTHENTICATED", "AUTHENTICATION_REQUIRED", "HTTP_401", "1001" -> R.string.mobile_error_auth
    "REGISTRATION_DISABLED", "1013" -> R.string.mobile_error_registration
    "PASSWORD_CHANGED_LOGIN_REQUIRED" -> R.string.mobile_password_changed_login
    "INVALID_ADDRESS" -> R.string.mobile_error_address
    "CONNECTION_CLIPBOARD" -> R.string.mobile_connection_clipboard
    "INVALID_QR", "UNSUPPORTED_QR" -> if (isFlashNas) R.string.mobile_connection_invalid else R.string.mobile_qr_invalid
    "QR_NOT_FOUND" -> R.string.mobile_qr_not_found
    "INVALID_QR_IMAGE", "QR_IMAGE_TOO_LARGE" -> R.string.mobile_qr_image_error
    "MISSING_ACCESS" -> R.string.mobile_code_required
    "NO_CANDIDATES" -> R.string.mobile_no_addresses
    "NO_REACHABLE_CANDIDATES", "NETWORK_CHANGED" -> R.string.mobile_no_reachable_addresses
    "IDENTITY_MISMATCH" -> R.string.mobile_error_identity
    "SAVED_ACCOUNT_MISMATCH" -> R.string.mobile_error_saved_account
    "SAVED_COMPUTER_MISMATCH" -> R.string.mobile_error_saved_computer
    "PHOTO_PERMISSION_REQUIRED", "PERMISSIONDENIED", "PERMISSION_DENIED", "HTTP_403", "1002" -> R.string.mobile_error_permission
    "LEGAL_DOCUMENTS_UNAVAILABLE" -> R.string.mobile_error_legal
    "CONSENT_REQUIRED", "CONSENT_SAVE_FAILED" -> R.string.mobile_error_consent
    "PHOTO_SOURCE_REQUIRED" -> R.string.mobile_error_source
    "MISSING_CREDENTIALS", "INVALID_PARAMS", "INVALID_FILE_NAME", "INVALID_ALBUM_NAME", "-32602" -> R.string.mobile_error_input
    else -> R.string.mobile_error_generic
})

@Composable internal fun TrashEntryButton(state: AppModel.State, model: AppModel, origin: AppModel.State = state,
    enabled: Boolean = true, open: () -> Unit) {
    var checking by remember(state.activeSession, origin.fileNavigation?.identity, origin.directory) { mutableStateOf(false) }
    val allowed = !state.roleLoading && !state.navigationLoading && !state.roleFailed && !state.navigationFailed && state.trashEntryScope(origin)?.entryVisible == true
    IconButton(onClick = { if(allowed) open() else checking = true }, enabled = enabled) {
        Icon(ImageVector.vectorResource(R.drawable.material_symbol_trash), stringResource(R.string.mobile_recycle_bin))
    }
    if (checking) TrashEntryStatus(state, model, { checking = false }, origin, open)
}

@Composable private fun TrashEntryStatus(state: AppModel.State, model: AppModel, dismiss: () -> Unit,
    origin: AppModel.State = state, open: () -> Unit) {
    val loading = state.roleLoading || state.navigationLoading || state.currentRole == null && !state.roleFailed
    val failed = state.roleFailed || state.navigationFailed || state.trashEntryScope(origin) == null
    val allowed = state.trashEntryScope(origin)?.entryVisible == true
    PaneDialog(dismiss) {
        Text(stringResource(R.string.mobile_recycle_bin), style = MaterialTheme.typography.titleMedium)
        when {
            loading -> { LinearProgressIndicator(Modifier.fillMaxWidth()); Text(stringResource(R.string.mobile_loading_data)) }
            failed -> { Text(stringResource(R.string.mobile_page_failed)); TextButton(onClick = model::refreshTrashEntry) { Text(stringResource(R.string.mobile_retry)) } }
            allowed -> TextButton(onClick = { dismiss(); open() }) { Text(stringResource(R.string.mobile_recycle_bin)) }
            else -> Text(stringResource(R.string.mobile_error_permission))
        }
    }
}
