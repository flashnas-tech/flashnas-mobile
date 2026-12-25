package com.hea.cli.mobile.ui

import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.client.*
import com.hea.cli.common.routing.NetworkTransport
import com.hea.cli.protocol.common.ConnectionPath
import com.hea.cli.protocol.common.PageRequest
import com.hea.cli.mobile.testhost.R
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileInputStream

/** Synthetic discovery only. All NAS identity, auth, session refresh and relay traffic are real. */
@RunWith(AndroidJUnit4::class)
class NatRouteSwitchingIntegrationTest {
    @Test fun discoveryLanCellularRelayAndBackWithoutRelogin(): Unit = runBlocking {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val context = instrument.targetContext
        val runtime = (context.applicationContext as AndroidClientApplication).client
        val device = UiDevice.getInstance(instrument)
        fun shell(command: String) = instrument.uiAutomation.executeShellCommand(command).use {
            FileInputStream(it.fileDescriptor).bufferedReader().readText().trim()
        }
        val fixture = JSONObject(shell("cat /data/local/tmp/acceptance-nat-route.json"))
        val credentials = JSONObject(shell("cat /data/local/tmp/acceptance-login.json"))
        val originalWifi = shell("settings get global wifi_on")
        val originalData = shell("settings get global mobile_data")
        require(originalWifi == "1" && originalData in setOf("0", "1"))
        val testStartedAt = java.time.Instant.now()
        val report = JSONObject().put("startedAt", testStartedAt.toString()).put("passed", false).put("syntheticDiscoveryOnly", true)
        val discoveryScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var model: AppModel
                var labels: android.content.Context = context
                scenario.onActivity { model = ViewModelProvider(it)[AppModel::class.java]; labels = it }
                suspend fun settled() = withTimeout(90000) {
                    while(model.state.value.busy || model.restoringAccount || model.state.value.account == null) delay(50)
                }
                settled()
                val selected = requireNotNull(runtime.registry.selected().valueOrThrow())
                assertEquals(fixture.getString("deviceId"), selected.server.deviceId)
                val client = AndroidServerClient(runtime)
                val discovery = DeviceConnection(discoveryScope,
                    { name, code -> client.resolve(fixture.getString("cloudUrl"), name, code) }, client::selectConnection)
                discovery.edit(fixture.getString("accessName"), "incorrect-fixture-code", true)
                try { discovery.ready(); fail("Incorrect access code must fail") }
                catch (error: ClientException) { assertEquals("1001", error.code) }
                discovery.edit(fixture.getString("accessName"), fixture.getString("accessCode"), true)
                val setup = discovery.ready()
                val candidates = discovery.state.value.candidates
                assertEquals(2, candidates.size)
                assertEquals(ConnectionPath.DIRECT, candidates.single { it.lan }.connectionPath)
                assertEquals(ConnectionPath.RELAY, candidates.single { !it.lan }.connectionPath)
                assertEquals(ConnectionPath.DIRECT, setup.candidate.connectionPath)
                assertEquals(fixture.getString("lanUrl"), setup.candidate.address)
                val existing = runtime.currentAccount()!!.session.account
                assertEquals(credentials.getString("userA"), existing.user.userName)
                val tasksBefore = runtime.currentAccount()!!.tasks.list(PageRequest(1, 5000)).valueOrThrow().items
                // One deliberate initial login saves the discovered dual entry set through production activation.
                client.login(setup.candidate.address, existing.user.userName, credentials.getString("passwordA"),
                    expectedDeviceId = selected.server.deviceId, candidates = candidates, connectionPath = setup.candidate.connectionPath)
                scenario.onActivity { model.restoreAccount() }
                settled()
                val saved = requireNotNull(runtime.sessions.load(selected).valueOrThrow())
                assertEquals(ConnectionPath.RELAY, runtime.endpoints.list(selected.server).valueOrThrow().single {
                    it.entry.address == fixture.getString("relayUrl").trimEnd('/') }.entry.connectionPath)
                report.put("resolverAndPersistedTypes", true).put("initialLoginCount", 1)
                suspend fun checkRoute(path: ConnectionPath, expectedAddress: String, stage: String) {
                    withTimeout(15000) {
                        while(currentAccountRoute(selected, model.state.value.activeRoute, model.state.value.network)?.endpoint?.entry?.connectionPath != path) delay(50)
                    }
                    val active = requireNotNull(currentAccountRoute(selected, model.state.value.activeRoute, model.state.value.network))
                    assertEquals(expectedAddress.trimEnd('/'), active.endpoint.entry.address)
                    assertEquals(saved.credential, runtime.sessions.load(selected).valueOrThrow()!!.credential)
                    assertEquals(tasksBefore, runtime.currentAccount()!!.tasks.list(PageRequest(1, 5000)).valueOrThrow().items)
                    val label = labels.getString(if(path == ConnectionPath.RELAY) com.hea.cli.mobile.shared.R.string.hea_route_relay else R.string.mobile_direct_connection)
                    device.waitForIdle(); instrument.uiAutomation.clearCache()
                    val indicator = requireNotNull(device.wait(Until.findObject(By.descContains(labels.getString(R.string.mobile_connection_details))), 5000))
                    assertTrue("Connection icon accessibility must describe actual route", indicator.contentDescription.contains(label))
                    indicator.click()
                    assertTrue(device.wait(Until.hasObject(By.textContains(label)), 5000))
                    val addressValue = requireNotNull(device.findObject(By.text(expectedAddress.trimEnd('/'))))
                    val addressLabel = requireNotNull(device.findObject(By.text(labels.getString(R.string.mobile_current_address))))
                    assertTrue("Address must use a full-width row below its label", addressValue.visibleBounds.top >= addressLabel.visibleBounds.bottom)
                    assertEquals(addressLabel.visibleBounds.left, addressValue.visibleBounds.left)
                    assertFalse(device.hasObject(By.text(labels.getString(R.string.mobile_connection_help_text))))
                    device.takeScreenshot(File(context.getExternalFilesDir(null), "nat-$stage.png"))
                    requireNotNull(device.findObject(By.text(labels.getString(R.string.mobile_close)))).click()
                    report.put(stage, JSONObject().put("path", path.name).put("addressMatches", true)
                        .put("transport", runtime.networks.current().transport.name).put("uiMatches", true).put("addressFullWidth", true))
                }
                checkRoute(ConnectionPath.DIRECT, fixture.getString("lanUrl"), "wifi-direct")
                val wifiGeneration = runtime.networks.current().generation
                shell("svc data enable")
                shell("svc wifi disable")
                withTimeout(60000) { while(runtime.networks.current().let { it.transport != NetworkTransport.CELLULAR || !it.internetAvailable }) delay(100) }
                assertNotEquals(wifiGeneration, runtime.networks.current().generation)
                assertNull(currentAccountRoute(selected, model.state.value.activeRoute, runtime.networks.current()))
                scenario.onActivity { model.restoreAccount() }
                settled()
                assertFalse("Real cellular relay must be reachable", model.state.value.cachedSession)
                checkRoute(ConnectionPath.RELAY, fixture.getString("relayUrl"), "cellular-relay")
                // Product callers run on Main. Probe setup AND TLS disposal must be safe there.
                val cellularSetup = withContext(Dispatchers.Main) { client.selectConnection(candidates) }
                assertEquals(ConnectionPath.RELAY, cellularSetup.candidate.connectionPath)
                shell("svc wifi enable")
                withTimeout(60000) { while(runtime.networks.current().let { it.transport != NetworkTransport.WIFI || !it.localNetworkAvailable }) delay(100) }
                scenario.onActivity { model.restoreAccount() }
                settled()
                checkRoute(ConnectionPath.DIRECT, fixture.getString("lanUrl"), "wifi-return")
                val mainThreadFailures = File(context.noBackupFilesDir, "mobile-client/app/diagnostics/logs/runtime.jsonl")
                    .readLines().mapNotNull { runCatching { JSONObject(it) }.getOrNull() }.count {
                        java.time.Instant.parse(it.getString("timestamp")) >= testStartedAt &&
                            it.optJSONObject("fields")?.optString("type") == "NetworkOnMainThreadException"
                    }
                assertEquals("Network lifecycle must not run on Main", 0, mainThreadFailures)
                report.put("mainThreadNetworkFailures", mainThreadFailures).put("mainCallerProbePassed", true)
                report.put("switchesWithoutRelogin", true).put("tasksUnchanged", true).put("passed", true)
            }
        } finally {
            discoveryScope.cancel()
            shell("svc wifi enable")
            if(originalData == "0") shell("svc data disable")
            report.put("networkSettingsRestored", shell("settings get global wifi_on") == originalWifi && shell("settings get global mobile_data") == originalData)
            File(context.getExternalFilesDir(null), "nat-route-switching.json").writeText(report.toString(2))
        }
    }
}
