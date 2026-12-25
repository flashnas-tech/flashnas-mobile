package com.hea.cli.mobile.ui

import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.hea.cli.fs.FsContentVariant
import com.hea.cli.fs.FsResult
import com.hea.cli.mobile.media.PlaybackPhase
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.client.currentAccountRoute
import com.hea.cli.mobile.client.valueOrThrow
import com.hea.cli.mobile.testhost.BuildConfig
import com.hea.cli.mobile.testhost.R
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.DataInputStream
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

@RunWith(AndroidJUnit4::class)
class DiscoveryMoveIntegrationTest {
    /** Emulator DNS-SD advertises a device-side TCP port. All HTTP bytes go to the moved NAS. */
    private suspend fun withAdvertisedNas(manager: NsdManager, host: String, port: Int, block: suspend (Int) -> Unit) = coroutineScope {
        val listener = ServerSocket(0)
        val peers = ConcurrentHashMap.newKeySet<Socket>()
        val forwarding = launch(Dispatchers.IO) {
            try {
                while (isActive) {
                    val phone = listener.accept()
                    peers.add(phone)
                    launch {
                        try {
                            phone.use {
                                Socket(host, port).use { nas ->
                                    peers.add(nas)
                                    try {
                                        coroutineScope {
                                            launch {
                                                try { phone.getInputStream().copyTo(nas.getOutputStream()); nas.shutdownOutput() }
                                                catch (_: IOException) { nas.close() }
                                            }
                                            nas.getInputStream().copyTo(phone.getOutputStream())
                                            phone.shutdownOutput()
                                        }
                                    } finally { peers.remove(nas) }
                                }
                            }
                        } catch (_: IOException) { /* clients close probes and pooled connections */ }
                        finally { peers.remove(phone) }
                    }
                }
            } catch (error: IOException) { if (!listener.isClosed) throw error }
        }
        val ready = CompletableDeferred<Unit>()
        val registration = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) { ready.complete(Unit) }
            override fun onRegistrationFailed(info: NsdServiceInfo, code: Int) {
                ready.completeExceptionally(IOException("NSD registration failed ($code)"))
            }
            override fun onServiceUnregistered(info: NsdServiceInfo) {}
            override fun onUnregistrationFailed(info: NsdServiceInfo, code: Int) {}
        }
        try {
            manager.registerService(NsdServiceInfo().apply {
                serviceType = "_${BuildConfig.DISCOVERY_BRAND_ID}._tcp"
                serviceName = "move-fixture"
                this.port = listener.localPort
                setAttribute("http_type", "http")
            }, NsdManager.PROTOCOL_DNS_SD, registration)
            withTimeout(10_000) { ready.await() }
            block(listener.localPort)
        } finally {
            try { manager.unregisterService(registration) } catch (_: IllegalArgumentException) {}
            listener.close()
            forwarding.cancel()
            peers.forEach { it.close() }
            forwarding.join()
        }
    }

    private enum class Page { FILES, ALBUMS, SYNC, OFFLINE_MINIS, OFFLINE_ALBUM }

    @Test fun onlineSnapshotCannotShowOfflineDirectoryLabel() {
        val cachedPage = com.hea.cli.fs.DirectoryPages().replace(1, emptyList(), false, complete = true)
        val online = AppModel.State(filePages = cachedPage, stale = true)
        assertFalse(online.showDirectoryCacheLabel)
        assertFalse(online.copy(stale = false).showDirectoryCacheLabel)
        assertTrue(online.copy(cachedSession = true).showDirectoryCacheLabel)
        assertTrue(online.copy(offlineBrowsing = true).showDirectoryCacheLabel)
        assertFalse(online.copy(cachedSession = true, filePages = com.hea.cli.fs.DirectoryPages()).showDirectoryCacheLabel)
    }

    @Test fun filesRefreshOnDiscoveredAddressWithoutRelogin() = verifyEndpointMove(Page.FILES)
    @Test fun albumsRefreshOnDiscoveredAddressWithoutRelogin() = verifyEndpointMove(Page.ALBUMS)

    @Test fun galleryPreviewsWhenNasStopsAndReturns() = verifyEndpointMove(Page.OFFLINE_ALBUM)

    @Test fun miniSummariesWhenNasStopsAndReturns() = verifyEndpointMove(Page.OFFLINE_MINIS)

    @Test fun syncRefreshOnDiscoveredAddressWithoutRelogin() = verifyEndpointMove(Page.SYNC)

    private fun verifyEndpointMove(page: Page): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue("Requires the isolated endpoint-move host", args.containsKey("moveControl"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val albumPage = page == Page.ALBUMS || page == Page.OFFLINE_ALBUM
        check(context.packageName == if(page == Page.OFFLINE_ALBUM) "tech.flashnas.test.albumoffline" else if(page == Page.OFFLINE_MINIS) "tech.flashnas.test.offlinecheck" else "tech.flashnas.test.syncacceptance") { "isolated product installation required" }
        val runtime = (context.applicationContext as AndroidClientApplication).client
        check(runtime.registry.selected().valueOrThrow() == null) { "isolated App must start without an account" }
        val device = UiDevice.getInstance(instrumentation)
        val host = "10.0.2.2"
        val old = requireNotNull(args.getString("moveOld"))
        val id = requireNotNull(args.getString("moveDevice"))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var model: AppModel
            scenario.onActivity { model = ViewModelProvider(it)[AppModel::class.java] }
            suspend fun until(stage: String, seconds: Int = 60, predicate: suspend () -> Boolean) {
                check(withTimeoutOrNull(seconds * 1000L) { while (!predicate()) delay(100); true } == true) {
                    device.dumpWindowHierarchy(java.io.File(context.getExternalFilesDir(null), "move-timeout.xml"))
                    "Timed out at $stage (app error=${model.state.value.error})"
                }
            }
            until("startup") { model.state.value.legalReady && !model.restoringAccount }
            if (!model.state.value.consentAccepted) {
                val agree = context.getString(R.string.mobile_agree_continue)
                requireNotNull(device.wait(Until.findObject(By.text(agree)), 15_000)).click()
            }
            until("consent") { model.state.value.consentAccepted && !model.state.value.busy }
            scenario.onActivity { model.prepareConnection(host, old, false, id) }
            until("bootstrap") { model.state.value.connectionSetup != null && !model.state.value.busy }
            scenario.onActivity { model.connectAddress(host, old, false, id, "MoveUser", "Final-pass-456!", null, null) }
            until("initial listing") { model.state.value.files.any { it.name == "before-move" } && !model.state.value.busy }
            fun requireVisible(label: String) {
                instrumentation.uiAutomation.clearCache()
                if (!device.wait(Until.hasObject(By.text(label)), 12_000)) {
                    device.dumpWindowHierarchy(java.io.File(context.getExternalFilesDir(null), "discovery-move-ui.xml"))
                    fail("Missing $label in the active window")
                }
            }
            fun clickText(label: String) {
                requireVisible(label)
                requireNotNull(device.findObject(By.text(label))).click()
            }
            fun syncItem(marker: String): Boolean {
                instrumentation.uiAutomation.clearCache()
                return device.findObject(By.clazz("android.webkit.WebView"))?.hasObject(By.textContains(marker)) == true
            }
            if (page == Page.OFFLINE_ALBUM) {
                // Hold each presentation frame long enough to inspect its actual Compose layout.
                val cached = By.text(context.getString(R.string.mobile_cached))
                requireVisible("before-move")
                fun rowTop() = requireNotNull(device.findObject(By.text("before-move"))).visibleBounds.top
                val onlineTop = rowTop()
                @Suppress("UNCHECKED_CAST")
                val state = AppModel::class.java.getDeclaredField("mutable").apply { isAccessible = true }.get(model)
                    as kotlinx.coroutines.flow.MutableStateFlow<AppModel.State>
                val original = state.value
                try {
                    for (offline in listOf(false, true, false)) {
                        scenario.onActivity { state.value = state.value.copy(stale = true, cachedSession = offline) }
                        instrumentation.waitForIdleSync()
                        device.waitForIdle()
                        instrumentation.uiAutomation.clearCache()
                        assertEquals("Cache label must follow connection state", offline, device.hasObject(cached))
                        assertEquals("Cache label must not move directory rows", onlineTop, rowTop())
                    }
                } finally {
                    scenario.onActivity { state.value = state.value.copy(stale = original.stale, cachedSession = original.cachedSession) }
                }
            }
            if (page == Page.SYNC) {
                clickText(context.getString(R.string.mobile_more))
                val sync = context.getString(R.string.mini_sync)
                if (!device.wait(Until.hasObject(By.text(sync)), 3000)) {
                    androidx.test.uiautomator.UiScrollable(androidx.test.uiautomator.UiSelector().scrollable(true))
                        .scrollTextIntoView(sync)
                }
                clickText(sync)
                until("initial sync folder") { syncItem("before-move") }
                assertFalse(syncItem("after-move"))
            } else {
                clickText(context.getString(if (albumPage) R.string.mobile_albums else R.string.mobile_files))
                if (albumPage) clickText(context.getString(R.string.mobile_album_list))
                requireVisible(if (albumPage) "before-move-album" else "before-move")
            }
            suspend fun verifyMiniSource(expected: String) {
                if (page != Page.OFFLINE_MINIS) return
                for ((method,mini) in listOf("network.sharing" to model.networkHost(), "management.overview" to model.managementHost())) {
                    val reply = mini.invoke("rpc", buildJsonObject { put("method",method); put("offlineSnapshot",1) }).jsonObject
                    assertEquals(method,expected,reply["source"]?.jsonPrimitive?.content)
                    val value = reply.getValue("value").jsonObject
                    if (method == "network.sharing") assertTrue(value.getValue("webdav").jsonObject.getValue("addresses") is JsonArray)
                    else if (expected == "saved") assertEquals("MoveUser",value["userName"]?.jsonPrimitive?.content)
                }
            }
            val cachedLabel = context.getString(R.string.mobile_gallery_offline_cache)
            if (page == Page.OFFLINE_ALBUM) {
                clickText("before-move-album")
                until("online album media") { model.state.value.media.size == 4 && !model.state.value.busy }
                assertFalse(device.hasObject(By.text(cachedLabel)))
                val account = requireNotNull(runtime.currentAccount())
                val fs = account.fileSystem()
                for (node in model.state.value.media) {
                    if (node.name == "tiny.mp4") continue
                    val variant = if (node.name == "saved.mp4") FsContentVariant.ORIGINAL else FsContentVariant.THUMBNAIL
                    val result = fs.resource(node.path, variant)
                    check(result is FsResult.Success) { "Missing fixture: ${node.name} $variant: $result" }
                    val lease = result.value
                    fs.releaseResource(lease)
                    if (variant == FsContentVariant.THUMBNAIL) assertNull(account.localFiles.content(node.path, FsContentVariant.ORIGINAL))
                }
            }
            verifyMiniSource("live")
            val before = model.state.value
            val session = requireNotNull(before.activeSession)
            assertEquals(id, session.account.scope.server.deviceId)
            val network = runtime.networks.current().generation
            assertTrue(before.files.none { it.name == "after-move" })
            assertTrue(before.albums.none { it.name == "after-move-album" })
            withContext(Dispatchers.IO) {
                Socket(host, requireNotNull(args.getString("moveControl")).toInt()).use { control ->
                    control.soTimeout = 30_000
                    control.getOutputStream().write(1)
                    val moved = DataInputStream(control.getInputStream()).readUnsignedShort()
                    assertNotEquals(old.toInt(), moved)
                    assertThrows(IOException::class.java) { Socket(host, old.toInt()).close() }
                    if (page == Page.OFFLINE_MINIS) {
                        scenario.onActivity { model.refreshContent(true) }
                        until("unreachable NAS with Wi-Fi still on",90) { model.state.value.cachedSession }
                        verifyMiniSource("saved")
                    }
                    if (page == Page.OFFLINE_ALBUM) {
                        scenario.onActivity { model.refreshContent(false) }
                        until("album cache mode", 90) { model.state.value.localFileSource && !model.state.value.busy }
                        requireVisible(cachedLabel)
                        fun open(name: String) {
                            val item = device.wait(Until.findObject(By.descContains(name)), 6000)
                            if (item == null) device.dumpWindowHierarchy(java.io.File(context.getExternalFilesDir(null), "album-grid.xml"))
                            requireNotNull(item) { "Missing grid item $name; album=${model.state.value.album?.name}, preview=${model.state.value.preview?.name}" }.click()
                        }
                        open("photo.jpg")
                        until("cached photo") { model.state.value.previewImage != null && !model.state.value.busy }
                        requireVisible(cachedLabel)
                        requireNotNull(device.findObject(By.desc("photo.jpg"))).click()
                        // Android can cover the first immersive window with its system tutorial.
                        device.wait(Until.findObject(By.res("com.android.systemui", "ok")), 1800)?.click()
                        requireVisible(context.getString(R.string.mobile_original_image))
                        requireVisible(cachedLabel)
                        requireNotNull(device.findObject(By.desc(context.getString(R.string.mobile_back)))).click()
                        until("exit fullscreen") { device.hasObject(By.desc(context.getString(R.string.mobile_zoom))) }
                        scenario.onActivity { model.closePreview() }
                        fun checkMissingVideoOnPlay() {
                            val notice = context.getString(R.string.mobile_offline_video_connect)
                            val play = context.getString(androidx.media3.ui.R.string.exo_controls_play_description)
                            val button = requireNotNull(device.wait(Until.findObject(By.desc(play)), 6000))
                            requireVisible(cachedLabel)
                            assertFalse(device.hasObject(By.text(notice)))
                            button.click()
                            requireVisible(notice)
                        }
                        open("poster.mp4")
                        checkMissingVideoOnPlay()
                        assertNotNull(model.state.value.previewImage)
                        assertNull(model.state.value.player)
                        assertNull(model.state.value.error)
                        scenario.onActivity { model.closePreview() }
                        open("tiny.mp4")
                        checkMissingVideoOnPlay()
                        assertNull(model.state.value.previewImage)
                        assertNull(model.state.value.player)
                        assertNull(model.state.value.error)
                        scenario.onActivity { model.closePreview() }
                        open("saved.mp4")
                        until("local video decoded") { model.state.value.player?.state?.value?.phase in setOf(PlaybackPhase.READY, PlaybackPhase.ENDED) }
                        requireVisible(cachedLabel)
                        scenario.onActivity { model.closePreview() }
                        requireVisible("before-move-album")
                        device.pressBack()
                        requireVisible(context.getString(R.string.mobile_my_albums))
                        requireVisible(cachedLabel)
                        clickText(context.getString(R.string.mobile_all))
                        requireVisible(cachedLabel)
                        clickText(context.getString(R.string.mobile_album_list))
                        requireVisible("before-move-album")
                        requireVisible(cachedLabel)
                    }
                    withAdvertisedNas(context.getSystemService(NsdManager::class.java), host, moved) { advertised ->
                        until("automatic discovery", 90) {
                            runtime.endpoints.list(session.account.scope.server).valueOrThrow().any {
                                it.id.startsWith("mdns:") && URI(it.entry.address).port == advertised
                            }
                        }
                        if (page == Page.SYNC) {
                            until("sync list polled the moved NAS") { syncItem("after-move") }
                            assertTrue(syncItem("before-move"))
                        } else {
                            val more = context.getString(R.string.mobile_more)
                            device.findObjects(By.desc(more)).minBy { it.visibleBounds.top }.click()
                            clickText(context.getString(R.string.mobile_refresh))
                            requireVisible(if (albumPage) "after-move-album" else "after-move")
                        }
                        assertEquals(before.directory, model.state.value.directory)
                        assertEquals(session, model.state.value.activeSession)
                        assertEquals(network, runtime.networks.current().generation)
                        until("verified active route") {
                            currentAccountRoute(session.account.scope, model.state.value.activeRoute, model.state.value.network)?.endpoint?.entry?.address?.let { URI(it).port == advertised } == true
                        }
                        if (page == Page.OFFLINE_ALBUM) assertFalse(device.hasObject(By.text(cachedLabel)))
                        verifyMiniSource("live")
                        control.getOutputStream().write(2)
                    }
                }
            }
        }
    }
}
