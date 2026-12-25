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
import java.io.File
import java.net.URL

/** Reinstalled product + real KMP/Keystore/HTTP, controlled NAS fixture across OS processes. */
@RunWith(AndroidJUnit4::class)
class SessionPersistenceIntegrationTest {
    @Test fun freshLoginColdRestoreTemporaryOutageAndLogout(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val phase = args.getString("sessionPhase")!!
        require(phase in setOf("fresh", "login", "restore", "logout", "signedOut"))
        val port = args.getString("fixturePort")!!.toInt()
        require(port in 1024..65535)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val runtime = (context.applicationContext as AndroidClientApplication).client
        suspend fun control(path: String) = withContext(Dispatchers.IO) {
            JSONObject(URL("http://127.0.0.1:$port/$path").readText())
        }
        val before = control("stats").getInt("protected")
        val report = JSONObject().put("phase", phase).put("pid", android.os.Process.myPid()).put("passed", false)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var model: AppModel
                scenario.onActivity { model = ViewModelProvider(it)[AppModel::class.java] }
                suspend fun awaitReady() = withTimeout(15_000) {
                    while (!model.state.value.legalReady || model.state.value.busy || model.restoringAccount) delay(20)
                }
                suspend fun assertSavedDirectory() {
                    // Do not open the drawer or call mineOverview: cold startup must load it itself.
                    withTimeout(5_000) {
                        while (!model.state.value.computersLoaded || model.state.value.computersLoading) delay(20)
                    }
                    assertFalse(model.state.value.computersFailed)
                    val servers = runtime.registry.servers().valueOrThrow()
                    val expected = servers.flatMap { runtime.registry.accounts(it.identity).valueOrThrow() }
                    assertEquals(servers.map { it.identity }.toSet(), model.state.value.knownComputers.map { it.server.identity }.toSet())
                    assertEquals(expected.map { it.scope }.toSet(), model.state.value.knownComputers.flatMap { it.accounts }.map { it.scope }.toSet())
                }
                awaitReady()
                if (phase == "fresh" || phase == "signedOut") {
                    assertNull(runtime.registry.selected().valueOrThrow())
                    assertNull(runtime.currentAccount())
                    assertNull(model.state.value.account)
                    assertEquals("", model.loginPassword)
                    if (phase == "fresh") {
                        assertFalse(model.state.value.consentAccepted)
                        assertTrue(runtime.registry.servers().valueOrThrow().isEmpty())
                        assertFalse(File(context.noBackupFilesDir, "mobile-client/app/session-registry/accounts-v2.json").exists())
                    } else assertTrue(model.state.value.consentAccepted)
                    delay(250)
                    assertEquals(before, control("stats").getInt("protected"))
                    assertSavedDirectory()
                } else {
                    if (phase == "login") {
                        assertNull(runtime.registry.selected().valueOrThrow())
                        if (!model.state.value.consentAccepted) scenario.onActivity { model.acceptConsent {} }
                        withTimeout(5_000) { while (!model.state.value.consentAccepted || model.state.value.busy) delay(20) }
                        // Match the product flow: show the checked identity before login.
                        scenario.onActivity { model.prepareConnection("127.0.0.1", port.toString(), false, null) }
                        withTimeout(5_000) { while (model.state.value.connectionSetup == null || model.state.value.busy) delay(20) }
                        scenario.onActivity { model.connectAddress("127.0.0.1", port.toString(), false, null,
                            "fixture-user", "fixture-password", null, null) }
                    }
                    withTimeout(15_000) { while (model.state.value.account == null || model.state.value.busy || model.restoringAccount || model.state.value.files.size != 30) delay(20) }
                    val scope = model.state.value.account!!.scope
                    assertTrue(scope.server.deviceId.startsWith("ios-auth-"))
                    val saved = runtime.sessions.load(scope).valueOrThrow()!!
                    assertNotNull(saved.credential)
                    assertTrue(saved.expiresAtEpochMillis!! > System.currentTimeMillis())
                    val index = File(context.noBackupFilesDir, "mobile-client/app/session-registry/accounts-v2.json").readText()
                    assertFalse(index.contains("fixture-only-token"))
                    assertFalse(index.contains("fixture-password"))
                    report.put("reference", saved.credential!!.value).put("scope", scope.server.deviceId).put("rows", 30)
                    assertSavedDirectory()
                    if (phase == "restore") {
                        val previous = JSONObject(File(context.getExternalFilesDir(null), "session-product-login.json").readText())
                        assertNotEquals(previous.getInt("pid"), android.os.Process.myPid())
                        assertEquals(previous.getString("reference"), saved.credential!!.value)
                        assertEquals("", model.loginPassword)
                        control("proof-offline")
                        try {
                            scenario.onActivity { model.restoreAccount(false) }
                            withTimeout(10_000) { while (!model.state.value.cachedSession || model.state.value.busy || model.restoringAccount) delay(20) }
                            assertEquals(scope, model.state.value.account!!.scope)
                            assertEquals(30, model.state.value.files.size)
                            assertEquals(saved.credential, runtime.sessions.load(scope).valueOrThrow()!!.credential)
                            assertSavedDirectory()
                            report.put("temporary503KeepsGrantAndRows", true)
                        } finally { control("proof-valid") }
                    }
                    if (phase == "logout") {
                        scenario.onActivity { model.logout() }
                        withTimeout(10_000) { while (model.state.value.account != null || model.state.value.busy) delay(20) }
                        assertNull(runtime.registry.selected().valueOrThrow())
                        assertNull(runtime.sessions.load(scope).valueOrThrow()!!.credential)
                        assertEquals(1, runtime.registry.accounts(scope.server).valueOrThrow().size)
                        assertSavedDirectory()
                    }
                }
            }
            report.put("passed", true)
        } finally {
            File(context.getExternalFilesDir(null), "session-product-$phase.json").writeText(report.toString(2))
        }
    }
}
