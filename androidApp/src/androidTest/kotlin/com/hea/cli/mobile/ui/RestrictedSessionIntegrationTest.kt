package com.hea.cli.mobile.ui

import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.common.session.AuthorizationState
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.backup.BackupTrigger
import com.hea.cli.mobile.client.valueOrThrow
import com.hea.cli.protocol.common.Outcome
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.URL

/** Each invocation is a different OS process. No real NAS or account data. */
@RunWith(AndroidJUnit4::class)
class RestrictedSessionIntegrationTest {
    @Test fun restrictedLoginRestartAndSuccessfulPasswordChange(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val phase = args.getString("restrictedPhase")!!
        require(phase in setOf("login", "restore", "change", "runtime", "restoreRuntime", "expire", "expired"))
        val port = args.getString("fixturePort")!!.toInt()
        require(port in 1024..65535)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val runtime = (context.applicationContext as AndroidClientApplication).client
        suspend fun control(path: String) = withContext(Dispatchers.IO) {
            JSONObject(URL("http://127.0.0.1:$port/$path").openConnection().apply {
                connectTimeout = 2_000; readTimeout = 2_000
            }.getInputStream().bufferedReader().use { it.readText() })
        }
        val identity = control("stats").getString("deviceId")
        val report = JSONObject().put("passed", false).put("phase", phase).put("pid", android.os.Process.myPid())
        val before = control("stats").getInt("protected")
        var stage = "launch"
        try {
            if (phase == "login") runtime.registry.selected().valueOrThrow()?.let { old ->
                check(old.server.deviceId == identity && runtime.sessions.load(old).valueOrThrow()?.credential == null)
                runtime.registry.select(null).valueOrThrow()
            }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var model: AppModel
                scenario.onActivity { model = ViewModelProvider(it)[AppModel::class.java] }
                withTimeout(15_000) { while (!model.state.value.legalReady || model.state.value.busy || model.restoringAccount) delay(20) }
                if (phase == "login") {
                    assertNull(runtime.registry.selected().valueOrThrow())
                    control("restrict")
                    scenario.onActivity { model.acceptConsent {} }
                    withTimeout(5_000) { while (!model.state.value.consentAccepted || model.state.value.busy) delay(20) }
                    scenario.onActivity { model.connectAddress("127.0.0.1", port.toString(), false, null,
                        "fixture-user", "fixture-password", null, null) }
                }
                if (phase == "expired") {
                    stage = "expired_gate"
                    withTimeout(5_000) { while (runtime.registry.selected().valueOrThrow()?.let {
                        runtime.sessions.load(it).valueOrThrow()?.credential } != null) delay(20) }
                    assertFalse(model.state.value.needsPassword)
                    assertNull(runtime.currentAccount())
                    assertEquals(before, control("stats").getInt("protected"))
                } else {
                    if (phase == "runtime") {
                        stage = "runtime_restriction"
                        withTimeout(5_000) { while (runtime.currentAccount() == null) delay(20) }
                        control("restrict")
                        // Formal refresh maps a context's needChangePassword to the same 1012 gate.
                        assertTrue(runCatching { com.hea.cli.mobile.client.AndroidServerClient(runtime).refreshContext() }.isFailure)
                    }
                    stage = "restricted_form"
                    withTimeout(10_000) { while (!model.state.value.needsPassword || runtime.currentAccount() != null) delay(20) }
                    val scope = runtime.registry.selected().valueOrThrow()!!
                    assertEquals(identity, scope.server.deviceId)
                    val saved = runtime.sessions.load(scope).valueOrThrow()!!
                    assertEquals(AuthorizationState.PASSWORD_CHANGE_REQUIRED, saved.authorizationState)
                    assertTrue(saved.expiresAtEpochMillis!! > System.currentTimeMillis())
                    assertNotNull(saved.credential)
                    assertEquals("", model.loginPassword)
                    assertTrue(runtime.runBackup(scope, BackupTrigger.MANUAL) is Outcome.Failure)
                    assertNull(runtime.currentAccount())
                    if (phase in setOf("restore", "restoreRuntime")) {
                        assertEquals(before, control("stats").getInt("protected"))
                        val old = JSONObject(File(context.getExternalFilesDir(null), "restricted-${if (phase == "restore") "login" else "runtime"}.json").readText())
                        assertNotEquals(old.getInt("pid"), android.os.Process.myPid())
                        assertEquals(old.getString("reference"), saved.credential!!.value)
                    }
                    report.put("reference", saved.credential!!.value).put("expiresAt", saved.expiresAtEpochMillis)
                    if (phase == "change") {
                        stage = "change_success"
                        control("password-success")
                        scenario.onActivity { model.changePassword("fixture-password", "fixture-new-password") }
                        withTimeout(10_000) { while (model.state.value.account == null || model.state.value.busy) delay(20) }
                        assertFalse(model.state.value.needsPassword)
                        val next = runtime.sessions.load(scope).valueOrThrow()!!
                        assertEquals(AuthorizationState.ALLOWED, next.authorizationState)
                        assertNotEquals(saved.credential, next.credential)
                    } else if (phase == "expire") {
                        runtime.sessions.save(saved.copy(expiresAtEpochMillis = System.currentTimeMillis() - 1)).valueOrThrow()
                    }
                }
                report.put("passed", true)
            }
        } finally {
            report.put("lastStage", stage)
            File(context.getExternalFilesDir(null), "restricted-$phase.json").writeText(report.toString(2))
        }
    }
}
