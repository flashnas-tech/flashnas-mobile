package com.hea.cli.mobile.ui

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.hea.cli.common.scope.*
import com.hea.cli.common.session.*
import com.hea.cli.fs.AccessPath
import com.hea.cli.fs.DirectoryPages
import com.hea.cli.fs.FsNode
import com.hea.cli.fs.FsNodeKind
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.client.valueOrThrow
import com.hea.cli.mobile.testhost.R
import com.hea.cli.protocol.common.PageRequest
import com.hea.cli.protocol.common.UserIdentity
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Existing real-phone account; no login, logout, uploads or source-media writes.
 * Empty endpoint catalog injects a deterministic outage, not a claim of real Wi-Fi/cellular switching. */
@RunWith(AndroidJUnit4::class)
class SessionRecoveryIntegrationTest {
    /** Production viewport and list with synthetic snapshots. Exercise both the
     * zero offset and partially clipped rows without changing the NAS catalog. */
    @Test fun reconnectKeepsTheFirstPathAndPixelOffsetWhenEarlierRowsArrive(): Unit = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        val session = AccountSession(AccountRecord(AccountScope(ServerIdentity("fixture"), "111111"),
            UserIdentity("111111", "test")), "first", SessionMode.ONLINE)
        val directory = "docs-recovery"
        fun name(index: Int) = "file-" + index.toString().padStart(2,'0')
        fun rows(first: Int) = DirectoryPages().replace(1, (first..99).map { index ->
            FsNode(name(index), directory, name(index), AccessPath("$directory/${name(index)}"), FsNodeKind.DIRECTORY)
        }, hasMore = false, complete = true)
        val cached = AppModel.State(account = session.account, activeSession = session, cachedSession = true,
            fileNavigation = AppModel.FileNavigation(session, true, null), directory = directory, filePages = rows(8))
        val online = cached.copy(cachedSession = false, fileNavigation = AppModel.FileNavigation(session, false, null))
        val presented = mutableStateOf(cached)
        var viewport: LazyListState? = null
        suspend fun expect(path: Int, offset: Int, count: Int) = withContext(Dispatchers.Main) {
            withTimeout(5_000) {
                while (true) {
                    val layout = viewport?.layoutInfo
                    val row = layout?.visibleItemsInfo?.firstOrNull()
                    if (layout?.totalItemsCount == count + 1 && row?.key == "$directory/${name(path)}" &&
                        row.offset == -offset) break
                    delay(16)
                }
            }
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val model = ViewModelProvider(activity)[AppModel::class.java]
                activity.setContent {
                    MaterialTheme {
                        Box(Modifier.safeDrawingPadding()) {
                            val current = presented.value
                            FileViewport(current, grid = false) {
                                val state = rememberLazyListState()
                                SideEffect { viewport = state }
                                DirectoryList(current, model, state, null, {}, {}) { Modifier }
                            }
                        }
                    }
                }
            }
            for ((path, offset) in listOf(8 to 0,21 to 61,58 to 41)) {
                scenario.onActivity { presented.value = cached }
                expect(8,0,92)
                if (path != 8) scenario.onActivity { requireNotNull(viewport).requestScrollToItem(path - 8, offset) }
                expect(path,offset,92)
                scenario.onActivity { presented.value = cached.copy(reconnecting = true) }
                instrumentation.waitForIdleSync()
                scenario.onActivity { presented.value = online.copy(filesLoading = true) }
                if (path == 58) delay(3_200)
                expect(path,offset,92)
                scenario.onActivity { presented.value = online.copy(filePages = rows(0)) }
                expect(path,offset,100)
                delay(3_250)
                expect(path,offset,100)
                if (path == 8) {
                    instrumentation.uiAutomation.clearCache()
                    assertFalse(device.hasObject(By.text(name(0))))
                    val x = device.displayWidth / 2
                    repeat(8) {
                        if (!device.hasObject(By.text(name(0)))) {
                            assertTrue(device.swipe(x, device.displayHeight / 4, x, device.displayHeight * 3 / 4, 24))
                            device.waitForIdle(); instrumentation.uiAutomation.clearCache()
                        }
                    }
                    assertTrue(device.hasObject(By.text(name(0))))
                    expect(0,0,100)
                }
                // Move to the old first path before removing the synthetic prefix.
                scenario.onActivity { requireNotNull(viewport).requestScrollToItem(8) }
                expect(8,0,100)
            }
            val reopened = session.copy(generation = "second")
            scenario.onActivity { presented.value = online.copy(activeSession = reopened,
                fileNavigation = AppModel.FileNavigation(reopened, false, null), filePages = rows(0)) }
            expect(0,0,100)
        }
    }

    @Test fun onlyAnUncachedFirstPageDuringRecoveryDefersRetryToConnectionRow() {
        val session = AccountSession(AccountRecord(AccountScope(ServerIdentity("fixture"), "111111"),
            UserIdentity("111111", "test")), "fixture", SessionMode.ONLINE)
        val missing = AppModel.State(account = session.account, activeSession = session,
            directory = "docs", cachedSession = true, fileReadIssue = AppModel.FileReadIssue.NO_SNAPSHOT)
        for (attempting in listOf(true, false)) {
            val state = missing.copy(reconnecting = attempting)
            assertEquals(attempting, state.recoveryInProgress)
            assertEquals(!attempting, state.acceptsConnectionRetry(missing))
            assertTrue(state.missingOfflinePage)
            assertFalse(state.fileLoadFailed)
            assertFalse(state.showDirectoryCacheLabel)
        }
        assertTrue(missing.copy(checkingConnection = true).recoveryInProgress)
        assertFalse(missing.copy(checkingConnection = true).acceptsConnectionRetry(missing))
        assertFalse(missing.copy(needsPassword = true).missingOfflinePage)
        assertFalse(missing.copy(activeSession = session.copy(mode = SessionMode.OFFLINE)).missingOfflinePage)
        val empty = missing.copy(fileReadIssue = null, stale = true,
            filePages = DirectoryPages().replace(1, emptyList(), hasMore = false, complete = true))
        assertTrue(empty.showDirectoryCacheLabel)
        assertFalse(empty.missingOfflinePage)
        assertFalse(empty.fileLoadFailed)
        val firstPage = DirectoryPages().replace(1, emptyList(), hasMore = true, complete = true)
        for (state in listOf(missing.copy(fileReadIssue = AppModel.FileReadIssue.FAILED),
            missing.copy(offlineBrowsing = true), missing.copy(fileAppending = true, filePages = firstPage))) {
            assertFalse(state.missingOfflinePage)
            assertTrue(state.fileLoadFailed)
        }
        val noCatalog = missing.copy(directory = "", fileReadIssue = null,
            navigationCatalog = AppModel.NavigationCatalog(session, true, null))
        assertTrue(noCatalog.missingOfflinePage)
        assertFalse(noCatalog.copy(activeSession = session.copy(generation = "new")).missingOfflinePage)
        assertFalse(noCatalog.copy(navigationFailed = true).missingOfflinePage)
        assertFalse(missing.copy(cachedSession = false, fileReadIssue = null).missingOfflinePage)
    }

    @Test fun retryAndPagingAreOwnedByThePresentedAccountDirectoryAndQuery() {
        fun account(device: String, user: String) = AccountRecord(AccountScope(ServerIdentity(device), user),
            UserIdentity(user, "same-name"))
        val session = AccountSession(account("nas-a", "111111"), "one", SessionMode.ONLINE)
        val missing = AppModel.State(account = session.account, activeSession = session, cachedSession = true,
            fileNavigation = AppModel.FileNavigation(session, true, null), directory = "docs",
            fileReadIssue = AppModel.FileReadIssue.NO_SNAPSHOT)
        val first = DirectoryPages().replace(1, emptyList(), hasMore = true, complete = true)
        val next = missing.copy(fileReadIssue = null, filePages = first)
        val failed = next.copy(fileAppending = true, fileReadIssue = AppModel.FileReadIssue.FAILED)
        val disk = missing.copy(fileReadIssue = AppModel.FileReadIssue.FAILED)
        val offline = missing.copy(offlineBrowsing = true)
        assertTrue(missing.acceptsConnectionRetry(missing))
        assertFalse(missing.acceptsFilePage(missing, retry = true))
        assertTrue(disk.acceptsFilePage(disk, retry = true))
        assertTrue(offline.acceptsFilePage(offline, retry = true))
        assertTrue(next.acceptsFilePage(next, retry = false))
        assertTrue(failed.acceptsFilePage(failed, retry = true))
        assertFalse(failed.acceptsFilePage(next, retry = false))
        assertFalse(failed.copy(filePages = first.copy()).acceptsFilePage(failed, retry = true))
        assertFalse(next.copy(filePages = first.copy()).acceptsFilePage(next, retry = false))
        val replacements = listOf(session.copy(generation = "two"), session.copy(account = account("nas-b", "111111")),
            session.copy(account = account("nas-a", "222222")))
        fun changed(state: AppModel.State) = replacements.map { state.copy(activeSession = it, account = it.account,
            fileNavigation = AppModel.FileNavigation(it, true, null)) } + listOf(
            state.copy(fileNavigation = AppModel.FileNavigation(session, true, null)), state.copy(directory = "other"),
            state.copy(documentsOnly = true), state.copy(descending = !state.descending),
            state.copy(needsPassword = true), state.copy(cachedSession = false))
        changed(missing).forEach { assertFalse(it.acceptsConnectionRetry(missing)) }
        changed(failed).forEach { assertFalse(it.acceptsFilePage(failed, retry = true)) }
        changed(next).forEach { assertFalse(it.acceptsFilePage(next, retry = false)) }
    }

    /** A-RESTORE-19. Isolated app with a saved test account, populated directory and
     * an already stopped NAS. Leave addresses, credentials and connectivity untouched. */
    @Test fun unreachableNasShowsOwnFilesBeforeVerification(): Unit = runBlocking {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val context = instrument.targetContext
        val runtime = (context.applicationContext as AndroidClientApplication).client
        val selected = requireNotNull(runtime.registry.selected().valueOrThrow())
        val saved = requireNotNull(runtime.sessions.load(selected).valueOrThrow())
        val device = UiDevice.getInstance(instrument)
        val manager = context.getSystemService(android.app.NotificationManager::class.java)
        require(manager.areNotificationsEnabled()) { "Use the isolated test app with notifications enabled" }
        val start = android.os.SystemClock.elapsedRealtime()
        val report = JSONObject().put("passed", false)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var model: AppModel
                lateinit var labels: android.content.Context
                scenario.onActivity { model = ViewModelProvider(it)[AppModel::class.java]; labels = it }
                withTimeout(8_000) {
                    while (model.restoringAccount || !model.state.value.showDirectoryCacheLabel ||
                        model.state.value.files.isEmpty() || model.state.value.busy) delay(30)
                }
                val elapsed = android.os.SystemClock.elapsedRealtime() - start
                report.put("rowsReadyMs", elapsed)
                assertTrue("Directory waited for network timeout", elapsed < 8_000)
                val first = model.state.value
                assertEquals(selected, first.account?.scope)
                assertTrue(first.cachedSession)
                assertFalse(first.offlineBrowsing)
                assertFalse(model.restoreFailed)
                val owner = requireNotNull(runtime.currentAccount())
                assertTrue(owner.reachability.cacheOnly.value)
                assertFalse(owner.reachability.permitsRequest())
                val tasks = owner.tasks.list(PageRequest(1, 5000)).valueOrThrow().items
                fun label(id: Int) = By.text(labels.getString(id))
                val cache = requireNotNull(device.wait(Until.findObject(label(R.string.mobile_cached)), 5_000))
                val title = requireNotNull(device.findObject(label(R.string.mobile_personal_space)))
                val category = requireNotNull(device.findObject(label(R.string.mobile_all)))
                val row = cache.visibleBounds
                assertTrue(title.visibleBounds.bottom <= row.top && row.bottom <= category.visibleBounds.top)
                report.put("rows", first.files.size).put("statusUnderTitle", true)
                fun noTaskNotice() {
                    assertFalse(manager.activeNotifications.any {
                        it.notification.channelId == com.hea.cli.mobile.task.AndroidTaskNotifications.CHANNEL
                    })
                }
                noTaskNotice()
                val retry = requireNotNull(device.wait(Until.findObject(label(R.string.mobile_retry)), 60_000))
                assertTrue(device.hasObject(label(R.string.mobile_offline_status)))
                retry.click()
                assertTrue(device.wait(Until.hasObject(label(R.string.mobile_reconnecting)), 5_000))
                assertTrue(device.hasObject(label(R.string.mobile_cached)))
                assertSame(owner, runtime.currentAccount())
                assertEquals(first.directory, model.state.value.directory)
                assertEquals(first.files.map { it.id }, model.state.value.files.map { it.id })
                assertEquals(selected, runtime.registry.selected().valueOrThrow())
                assertEquals(saved, runtime.sessions.load(selected).valueOrThrow())
                assertEquals(tasks, owner.tasks.list(PageRequest(1, 5000)).valueOrThrow().items)
                noTaskNotice()
                // The documents query has no offline snapshot. Exercise the real category
                // transition without clearing the account's saved first page or addresses.
                requireNotNull(device.findObject(label(R.string.mobile_documents))).click()
                val missingLabel = label(R.string.mobile_no_offline_content)
                assertTrue(device.wait(Until.hasObject(missingLabel), 5_000))
                fun checkMissing() {
                    assertEquals(1, device.findObjects(missingLabel).size)
                    assertFalse(device.hasObject(label(R.string.mobile_cached)))
                    assertFalse(device.hasObject(label(R.string.mobile_empty)))
                    assertFalse(device.hasObject(label(R.string.mobile_page_failed)))
                    assertTrue(device.hasObject(label(R.string.mobile_all)))
                    assertTrue(device.hasObject(label(R.string.mobile_documents)))
                    assertTrue(model.state.value.missingOfflinePage)
                    assertEquals(first.directory, model.state.value.directory)
                    assertSame(owner.session, model.state.value.activeSession)
                }
                val attempts = java.util.concurrent.atomic.AtomicInteger()
                val fileLoads = java.util.concurrent.atomic.AtomicInteger()
                val wakes = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                    owner.reachability.requests.collect { attempts.incrementAndGet() }
                }
                val reads = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                    model.state.collect { if (it.filesLoading) fileLoads.incrementAndGet() }
                }
                try {
                    repeat(2) { index ->
                        val button = requireNotNull(device.wait(Until.findObject(label(R.string.mobile_retry)), 60_000))
                        checkMissing()
                        assertEquals(1, device.findObjects(label(R.string.mobile_retry)).size)
                        assertTrue(button.visibleBounds.bottom <= device.findObject(label(R.string.mobile_all)).visibleBounds.top)
                        val shown = model.state.value
                        val before = attempts.get()
                        if (index == 0) button.click()
                        else scenario.onActivity { repeat(8) { model.retryCurrentConnection(shown) } }
                        assertTrue(device.wait(Until.hasObject(label(R.string.mobile_reconnecting)), 5_000))
                        checkMissing()
                        assertFalse(device.hasObject(label(R.string.mobile_retry)))
                        assertSame(shown.filePages, model.state.value.filePages)
                        assertEquals(before + 1, attempts.get())
                        assertEquals(0, fileLoads.get())
                    }
                } finally {
                    reads.cancelAndJoin()
                    wakes.cancelAndJoin()
                }
                requireNotNull(device.findObject(label(R.string.mobile_all))).click()
                assertTrue(device.wait(Until.hasObject(label(R.string.mobile_cached)), 5_000))
                assertEquals(first.files.map { it.id }, model.state.value.files.map { it.id })
                noTaskNotice()
                report.put("missingPageSingleRetry", true).put("manualChecksPerBurst", 1)
                    .put("fileLoadsOnRetry", fileLoads.get()).put("retryAfterFailure", true)
                report.put("sameGrantAndTasks", true).put("retryKeepsFiles", true)
                    .put("taskNotifications", 0).put("passed", true)
            }
        } finally {
            File(context.getExternalFilesDir(null), "session-unreachable.json").writeText(report.toString(2))
        }
    }

    @Test fun realWifiLossAndReturnKeepsSessionAndCachedContent(): Unit = runBlocking {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val context = instrument.targetContext
        val runtime = (context.applicationContext as AndroidClientApplication).client
        fun shell(command: String): String = instrument.uiAutomation.executeShellCommand(command).use {
            java.io.FileInputStream(it.fileDescriptor).bufferedReader().readText().trim()
        }
        val wifi = shell("settings get global wifi_on")
        val mobile = shell("settings get global mobile_data")
        require(wifi == "1") { "Real Wi-Fi acceptance requires initially connected Wi-Fi" }
        require(mobile in setOf("0", "1")) { "Cannot safely restore an unknown cellular setting" }
        val report = JSONObject().put("passed", false).put("fault", "real_wifi_disable_enable")
        try {
            // USB ADB remains available. Never fall back to metered cellular during this test.
            shell("svc data disable")
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var model: AppModel
                scenario.onActivity { model = ViewModelProvider(it)[AppModel::class.java] }
                suspend fun settled() = withTimeout(60000) { while(model.state.value.busy || model.restoringAccount || model.state.value.account == null) delay(50) }
                settled()
                val selected = requireNotNull(runtime.registry.selected().valueOrThrow())
                val saved = requireNotNull(runtime.sessions.load(selected).valueOrThrow())
                // Restoring the account launches the initial directory read asynchronously.
                withTimeout(30_000) { while (model.state.value.files.isEmpty() || model.state.value.filesLoading) delay(100) }
                val taskSnapshot = runtime.currentAccount()!!.tasks.list(PageRequest(1, 5000)).valueOrThrow().items
                val directory = model.state.value.directory
                val ids = model.state.value.files.map { it.id }
                assertTrue(ids.isNotEmpty())
                val beforeNetwork = runtime.networks.current().generation
                shell("svc wifi disable")
                withTimeout(30000) { while(runtime.networks.current().localNetworkAvailable || runtime.networks.current().internetAvailable) delay(100) }
                withTimeout(5_000) { while (!model.state.value.cachedSession) delay(50) }
                assertTrue(model.state.value.cachedSession)
                assertEquals(ids, model.state.value.files.map { it.id })
                assertEquals(saved, runtime.sessions.load(selected).valueOrThrow())
                assertNull(com.hea.cli.mobile.client.currentAccountRoute(selected, model.state.value.activeRoute, model.state.value.network))
                assertNotEquals(beforeNetwork, runtime.networks.current().generation)
                shell("svc wifi enable")
                withTimeout(60000) { while(!runtime.networks.current().localNetworkAvailable) delay(100) }
                withTimeout(40_000) { while (model.state.value.cachedSession) delay(50) }
                assertFalse(model.state.value.cachedSession)
                assertEquals(directory, model.state.value.directory)
                assertEquals(selected, model.state.value.account!!.scope)
                assertEquals(saved.credential, runtime.sessions.load(selected).valueOrThrow()!!.credential)
                assertEquals(taskSnapshot, runtime.currentAccount()!!.tasks.list(PageRequest(1, 5000)).valueOrThrow().items)
                report.put("noCellularFallback", true).put("cachedRows", ids.size)
                    .put("generationChanged", true).put("tasksUnchanged", true).put("reconnectedWithoutPassword", true).put("passed", true)
            }
        } finally {
            shell("svc wifi enable")
            if(mobile == "1") shell("svc data enable")
            report.put("networkSettingsRestored", shell("settings get global wifi_on") == wifi && shell("settings get global mobile_data") == mobile)
            File(context.getExternalFilesDir(null), "session-real-wifi.json").writeText(report.toString(2))
        }
    }
    @Test fun wrongPasswordAndDeviceIdentityDoNotDiscardExistingAccount(): Unit = runBlocking {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val context = instrument.targetContext
        val runtime = (context.applicationContext as AndroidClientApplication).client
        val device = UiDevice.getInstance(instrument)
        val report = JSONObject().put("passed", false)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var model: AppModel
                var labelContext: android.content.Context = context
                scenario.onActivity { model = ViewModelProvider(it)[AppModel::class.java]; labelContext = it }
                suspend fun ready() = withTimeout(60000) {
                    while(model.state.value.busy || model.state.value.account == null || model.restoringAccount) delay(50)
                }
                ready()
                val selected = requireNotNull(runtime.registry.selected().valueOrThrow())
                val saved = requireNotNull(runtime.sessions.load(selected).valueOrThrow())
                val generation = runtime.currentAccount()!!.session.generation
                val uri = java.net.URI(runtime.endpoints.list(selected.server).valueOrThrow().first().entry.address)
                fun attempt(expected: String) = scenario.onActivity {
                    model.connectAddress(uri.host, uri.port.toString(), uri.scheme == "https", expected,
                        saved.account.user.userName, "invalid-test-" + java.util.UUID.randomUUID(), null, null)
                }
                attempt(selected.server.deviceId)
                ready()
                report.put("passwordFailureCode", model.state.value.error)
                assertTrue("Authentication failure must have a structured code: ${model.state.value.error}", model.state.value.error?.lowercase() in setOf("1001", "http_401", "unauthenticated"))
                assertTrue(device.wait(Until.hasObject(By.text(labelContext.getString(R.string.mobile_error_auth))), 5000))
                assertEquals(saved, runtime.sessions.load(selected).valueOrThrow())
                assertEquals(generation, runtime.currentAccount()!!.session.generation)
                scenario.onActivity { model.dismissError(); model.clearConnectionSetup() }
                attempt("different-device")
                ready()
                assertEquals("identity_mismatch", model.state.value.error)
                assertTrue(device.wait(Until.hasObject(By.text(labelContext.getString(R.string.mobile_error_identity))), 5000))
                assertEquals(saved, runtime.sessions.load(selected).valueOrThrow())
                assertEquals(selected, runtime.registry.selected().valueOrThrow())
                assertEquals(generation, runtime.currentAccount()!!.session.generation)
                scenario.onActivity { model.dismissError(); model.clearConnectionSetup(); model.clearLoginPassword() }
                report.put("wrongPasswordDisplayed", true).put("identityMismatchDisplayed", true)
                    .put("existingGrantPreserved", true).put("passed", true)
            }
        } finally { File(context.getExternalFilesDir(null), "session-login-failures.json").writeText(report.toString(2)) }
    }
    @Test fun coldRestoreCachedDirectoryThenReconnectWithoutCredentialsOrTaskChanges(): Unit = runBlocking {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val context = instrument.targetContext
        val runtime = (context.applicationContext as AndroidClientApplication).client
        val device = UiDevice.getInstance(instrument)
        val report = JSONObject().put("passed", false).put("fault", "empty_endpoint_catalog")
        var model: AppModel? = null
        suspend fun ready() {
            withTimeout(60000) {
                while(model == null || model!!.state.value.account == null || model!!.state.value.busy || model!!.restoringAccount) delay(50)
            }
        }
        val selected = requireNotNull(runtime.registry.selected().valueOrThrow())
        val endpoints = runtime.endpoints.list(selected.server).valueOrThrow()
        require(endpoints.isNotEmpty())
        try {
            var directory = ""
            var ids = emptyList<String>()
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { model = ViewModelProvider(it)[AppModel::class.java] }
                ready()
                withTimeout(60_000) {
                    while (model!!.state.value.cachedSession || model!!.state.value.filesLoading ||
                        model!!.state.value.files.isEmpty()) delay(50)
                }
                assertFalse(model!!.state.value.cachedSession)
                assertFalse(model!!.restoreFailed)
                directory = model!!.state.value.directory
                ids = model!!.state.value.files.map { it.id }
                assertTrue("Existing live directory must be cached before testing an outage", ids.isNotEmpty())
                report.put("initialVerified", true)
            }
            val saved = requireNotNull(runtime.sessions.load(selected).valueOrThrow())
            val resources = requireNotNull(runtime.currentAccount())
            val taskSnapshot = resources.tasks.list(PageRequest(1, 5000)).valueOrThrow().items
            runtime.close(resources.session).valueOrThrow()
            runtime.endpoints.replace(selected.server, emptyList()).valueOrThrow()
            model = null
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { model = ViewModelProvider(it)[AppModel::class.java] }
                // The local page must beat even the first 12 s network deadline.
                withTimeout(8_000) {
                    ready()
                    while (model!!.state.value.files.isEmpty()) delay(50)
                }
                assertTrue("Outage must open cached content", model!!.state.value.cachedSession)
                assertFalse(model!!.restoreFailed)
                assertEquals(directory, model!!.state.value.directory)
                assertEquals(ids, model!!.state.value.files.map { it.id })
                assertEquals(selected, runtime.registry.selected().valueOrThrow())
                assertEquals(saved, runtime.sessions.load(selected).valueOrThrow())
                assertEquals(taskSnapshot, runtime.currentAccount()!!.tasks.list(PageRequest(1, 5000)).valueOrThrow().items)
                assertNull(model!!.state.value.activeRoute)
                report.put("cachedDirectoryRows", ids.size).put("credentialsPreserved", true).put("tasksUnchanged", true)

                val restored = requireNotNull(model)
                val generation = withContext(Dispatchers.Main) { restored.directoryRefreshGeneration }
                val previousPages = restored.state.value.filePages
                val loadingStarts = java.util.concurrent.atomic.AtomicInteger()
                val replacements = java.util.concurrent.atomic.AtomicInteger()
                val observer = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                    var loading = restored.state.value.filesLoading
                    var window = previousPages
                    restored.state.collect { state ->
                        if (state.filesLoading && !loading) loadingStarts.incrementAndGet()
                        if (window !== state.filePages) replacements.incrementAndGet()
                        window = state.filePages
                        loading = state.filesLoading
                    }
                }
                try {
                runtime.endpoints.replace(selected.server, endpoints).valueOrThrow()
                var retryContext: android.content.Context = context
                scenario.onActivity { retryContext = it }
                device.waitForIdle(); instrument.uiAutomation.clearCache()
                requireNotNull(device.wait(Until.findObject(By.descContains(retryContext.getString(R.string.mobile_connection_details))), 5000)).click()
                assertTrue(device.wait(Until.hasObject(By.text(retryContext.getString(R.string.mobile_saved_content_available))), 5000))
                requireNotNull(device.wait(Until.findObject(By.text(retryContext.getString(R.string.mobile_retry))), 5000)).click()
                withTimeout(60000) {
                    while (restored.state.value.let { it.cachedSession || it.busy || it.filesLoading || it.stale ||
                            it.filePages === previousPages }) delay(30)
                }
                delay(3_500)
                val refreshes = withContext(Dispatchers.Main) { restored.directoryRefreshGeneration - generation }
                report.put("onlineWindowRequests", refreshes).put("loadingStarts", loadingStarts.get())
                    .put("windowReplacements", replacements.get()).put("postRecoveryWatchMs", 3500)
                assertEquals(1L, refreshes)
                assertEquals(1, loadingStarts.get())
                assertEquals(1, replacements.get())
                assertFalse(restored.state.value.fileLoadFailed)
                } finally {
                    observer.cancelAndJoin()
                }
                assertFalse(model!!.state.value.cachedSession)
                assertFalse(model!!.restoreFailed)
                assertEquals(directory, model!!.state.value.directory)
                assertEquals(selected, model!!.state.value.account!!.scope)
                assertEquals(saved.credential, runtime.sessions.load(selected).valueOrThrow()!!.credential)
                assertEquals(taskSnapshot, runtime.currentAccount()!!.tasks.list(PageRequest(1, 5000)).valueOrThrow().items)
                report.put("retryWithoutLogin", true)

                // Product top-level navigation and actual accessibility tree, not a test replacement screen.
                device.waitForIdle(); instrument.uiAutomation.clearCache()
                var labelContext: android.content.Context = context
                scenario.onActivity { labelContext = it }
                val mine = device.wait(Until.findObject(By.text(labelContext.getString(R.string.mobile_mine))), 5000)
                requireNotNull(mine).click()
                device.waitForIdle(); instrument.uiAutomation.clearCache()
                val detailLabel = labelContext.getString(R.string.mobile_connection_details)
                assertEquals("Only the header connection entry", 1, device.findObjects(By.descContains(detailLabel)).size)
                device.findObject(By.descContains(detailLabel)).click()
                device.waitForIdle(); instrument.uiAutomation.clearCache()
                assertFalse(device.hasObject(By.text(labelContext.getString(R.string.mobile_connection_help_text))))
                assertFalse(device.hasObject(By.text(labelContext.getString(R.string.mobile_account))))
                report.put("singleConnectionEntry", true).put("normalDetailsCompact", true).put("passed", true)
            }
        } finally {
            withContext(NonCancellable) { runtime.endpoints.replace(selected.server, endpoints).valueOrThrow() }
            File(context.getExternalFilesDir(null), "session-recovery.json").writeText(report.toString(2))
        }
    }
}
