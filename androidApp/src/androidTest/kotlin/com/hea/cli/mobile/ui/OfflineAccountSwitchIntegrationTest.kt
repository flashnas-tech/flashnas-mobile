package com.hea.cli.mobile.ui

import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.client.valueOrThrow
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.net.URL

/** Two independent loopback NAS servers, production account switching and persistent caches. */
@RunWith(AndroidJUnit4::class)
class OfflineAccountSwitchIntegrationTest {
    @Test fun offlineRoundTripRetainsSelectionContentAndCredentials() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val ports = listOf(args.getString("fixturePortA")!!.toInt(), args.getString("fixturePortB")!!.toInt())
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val runtime = (context.applicationContext as AndroidClientApplication).client
        val previous = runtime.registry.selected().valueOrThrow()
        suspend fun control(port: Int, action: String) = withContext(Dispatchers.IO) {
            JSONObject(URL("http://127.0.0.1:$port/$action").readText())
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var model: AppModel
            scenario.onActivity { model = ViewModelProvider(it)[AppModel::class.java] }
            var stage = "startup"
            suspend fun idle() {
                val ready = withTimeoutOrNull(20_000) {
                    while(!model.state.value.legalReady || model.state.value.busy || model.restoringAccount) delay(20)
                    true
                } ?: false
                check(ready) { "$stage: legal=${model.state.value.legalReady}, busy=${model.state.value.busy}, restoring=${model.restoringAccount}, error=${model.state.value.error}" }
            }
            idle()
            if(!model.state.value.consentAccepted) {
                stage = "consent"
                scenario.onActivity { model.acceptConsent {} }
                withTimeout(10_000) { while(!model.state.value.consentAccepted || model.state.value.busy) delay(20) }
                idle()
            }
            val records = mutableListOf<com.hea.cli.common.scope.AccountRecord>()
            try {
                for(port in ports) {
                    stage = "login-$port"
                    control(port, "proof-valid")
                    scenario.onActivity { model.prepareConnection("127.0.0.1", port.toString(), false, null) }
                    idle()
                    check(model.state.value.connectionSetup != null) { "fixture connection not prepared: ${model.state.value.error}" }
                    scenario.onActivity { model.connectAddress("127.0.0.1", port.toString(), false, null,
                        "fixture-user", "fixture-password", null, null) }
                    idle()
                    val loaded = withTimeoutOrNull(20_000) { while(model.state.value.files.size != 30 || model.state.value.filesLoading) delay(20); true } ?: false
                    check(loaded) { "$stage rows=${model.state.value.files.size}, account=${model.state.value.account?.scope}, directory=${model.state.value.directory}, error=${model.state.value.error}, navigationFailed=${model.state.value.navigationFailed}" }
                    val record = model.state.value.account!!
                    assertTrue(record.scope.server.deviceId.startsWith("ios-auth-"))
                    assertTrue(records.none { it.scope == record.scope })
                    records.add(record)
                }
                val credentials = records.associate { it.scope to runtime.sessions.load(it.scope).valueOrThrow()!!.credential }
                // Persist distinct contents through the real local store, so crossed caches cannot pass by row count.
                for((index, record) in records.withIndex()) {
                    scenario.onActivity { model.selectSavedAccount(record) {} }; idle()
                    withTimeout(10_000) { while(model.state.value.filesLoading || model.state.value.navigationLoading || model.state.value.files.size != 30) delay(20) }
                    val state = model.state.value
                    val entries = state.files.map { it.copy(name = "NAS-$index-${it.name}") }
                    val saved = runtime.currentAccount()!!.localFiles.saveDirectory(
                        com.hea.cli.fs.FsRead(com.hea.cli.fs.FsDirectory(com.hea.cli.fs.AccessPath(state.directory), entries),
                            com.hea.cli.fs.FsSource.REMOTE, System.currentTimeMillis(), false, true), state.fileListOptions())
                    assertTrue(saved is com.hea.cli.fs.FsResult.Success)
                }
                ports.forEach { control(it, "proof-offline") }
                // Starting at B, cover A -> B -> A and repeated current-account selection.
                for(record in listOf(records[0], records[1], records[0], records[0])) {
                    var loginRequested = false
                    scenario.onActivity { model.selectSavedAccount(record) { loginRequested = true } }
                    idle()
                    assertFalse("Outage must not navigate to login", loginRequested)
                    assertEquals(record.scope, model.state.value.account?.scope)
                    assertEquals(record.scope, runtime.registry.selected().valueOrThrow())
                    assertTrue(model.state.value.cachedSession)
                    withTimeout(10_000) { while(model.state.value.files.size != 30 || model.state.value.filesLoading || model.state.value.navigationLoading) delay(20) }
                    assertTrue(model.state.value.files.all { it.name.startsWith("NAS-${records.indexOf(record)}-") })
                    assertNull(model.state.value.error)
                    assertFalse(model.state.value.navigationFailed)
                    assertEquals(record.scope, model.state.value.activeSession?.account?.scope)
                    for(saved in records) assertEquals(credentials[saved.scope], runtime.sessions.load(saved.scope).valueOrThrow()!!.credential)
                }
                ports.forEach { control(it, "proof-valid") }
                scenario.onActivity { model.restoreAccount(false) }
                idle()
                assertFalse(model.state.value.cachedSession)
                assertEquals(records[0].scope, model.state.value.account?.scope)
                withTimeout(10_000) { while(model.state.value.files.size != 30 || model.state.value.filesLoading) delay(20) }
            } finally {
                ports.forEach { control(it, "proof-valid") }
                // Restore existing user selection; never delete its data or credentials.
                if(previous != null) {
                    val record = runtime.sessions.load(previous).valueOrThrow()?.account
                    if(record != null) { scenario.onActivity { model.selectSavedAccount(record) {} }; idle() }
                }
            }
        }
    }
}
