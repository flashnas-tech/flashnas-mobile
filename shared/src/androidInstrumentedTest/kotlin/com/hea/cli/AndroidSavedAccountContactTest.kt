package com.hea.cli

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.Configuration
import androidx.work.WorkManager
import com.hea.cli.common.routing.ReplaySafety
import com.hea.cli.common.scope.*
import com.hea.cli.common.session.AuthorizationState
import com.hea.cli.mobile.app.AndroidClientRuntime
import com.hea.cli.mobile.client.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.io.File
import java.util.UUID
import kotlin.test.*

/** Uses product AndroidServerClient/runtime/storage with an isolated native protocol peer. */
class AndroidSavedAccountContactTest {
    private val base get() = InstrumentationRegistry.getInstrumentation().context

    private suspend fun fixture(name: String, restricted: Boolean, block: suspend (AndroidClientRuntime, AndroidServerClient, StoredAccount) -> Unit) {
        try { WorkManager.getInstance(base) } catch (_: IllegalStateException) {
            WorkManager.initialize(base, Configuration.Builder().build())
        }
        val root = File(base.cacheDir, "native-recovery-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir() = File(root, "no-backup").apply { mkdirs() }
            override fun getCacheDir() = File(root, "cache").apply { mkdirs() }
            override fun getFilesDir() = File(root, "files").apply { mkdirs() }
        }
        val runtime = AndroidClientRuntime(context)
        val scope = AccountScope(ServerIdentity("nas"), name)
        val candidate = ClientEndpoint("https://tailcat-recovery-fixture.invalid", false, "nas", ConnectionPath.UNKNOWN, EndpointTransport.TAILCAT)
        val data = Json.parseToJsonElement(File(base.cacheDir, "tailcat-peer.json").readText()).jsonObject
        val material = TailcatConnection(scope, data.getValue("httpPort").jsonPrimitive.int, data.getValue("address").jsonPrimitive.content)
        val token = if (restricted) "fixture-recovery-token-0" else "expired-fixture-token"
        val auth = AuthenticatedClient(ClientSession("nas", name, name, candidate, "fixture-generation", false, restricted), token,
            System.currentTimeMillis() + 60_000, ClientServerInfo("nas", "Fixture NAS", "flashnas", "3.0.0", null))
        try {
            // Fixture seeds LAN-authorized transport before exercising revoked/restricted accounts.
            val provisioned = runtime.accountSessions.common.remember(auth.copy(session = auth.session.copy(passwordChangeRequired = false)))
            runtime.accountSessions.common.rememberTailcatConnection(scope, provisioned.session.credential!!, material, System.currentTimeMillis()) {}
            val saved = runtime.accountSessions.remember(auth, { true }, material).valueOrThrow()
            val captured = runtime.accountSessions.common.find(scope)!!
            if (restricted) runtime.activate(saved).valueOrThrow()
            block(runtime, AndroidServerClient(runtime), captured)
        } finally {
            runtime.currentAccount()?.let { runtime.close(it.session).valueOrThrow() }
            runtime.accountSessions.common.clearServerConnection(scope.server)
            runtime.accountSessions.common.removeAccount(scope)
            runtime.credentials.remove(scope)
            root.deleteRecursively()
        }
    }

    @Test fun revokedNativeAccountRelogsThroughProductClientWithoutCloudOrHttpCatalog() = runBlocking<Unit> {
        withTimeout(60_000) {
            fixture("first-user", false) { runtime, client, captured ->
                runtime.accountSessions.common.invalidateGrant(captured.scope, captured.session.credential!!)
                assertTrue(runtime.endpoints.list(captured.scope.server).valueOrThrow().isEmpty())
                val setup = client.bootstrapSavedAccount(captured.scope)
                assertEquals(ClientConnectionStep.LOGIN, setup.step)
                assertEquals(EndpointTransport.TAILCAT, setup.candidate.transport)
                // Unknown user now reaches normal NAS authentication, never the old client-side account-name gate.
                val other = assertFailsWith<ClientException> { client.loginSavedAccount(captured.scope, "someone-else", "wrong") }
                assertNotEquals("identity_mismatch", other.code)
                assertEquals("1001", assertFailsWith<ClientException> {
                    client.loginSavedAccount(captured.scope, "first-user", "wrong")
                }.code)
                assertNull(runtime.accountSessions.common.find(captured.scope)!!.session.credential)
                assertFalse(client.loginSavedAccount(captured.scope, "first-user", "fixture-password"))
                val restored = runtime.accountSessions.common.find(captured.scope)!!
                assertNotEquals(captured.session.credential, restored.session.credential)
                assertEquals(captured.tailcatCredential, restored.tailcatCredential)
                assertEquals(EndpointTransport.TAILCAT, restored.endpoint!!.transport)
                assertEquals(captured.scope, runtime.currentAccount()!!.session.account.scope)
                assertTrue(runtime.endpoints.list(captured.scope.server).valueOrThrow().isEmpty())
                val result = runtime.currentAccount()!!.queryTransport().call("fixture.read", fields(), ReplaySafety.READ_ONLY)
                assertEquals("nas", result.obj("server").text("deviceId"))
            }
        }
    }

    @Test fun restrictedNativePasswordChangeDoesNotReplayAndReauthenticatesSameAccount() = runBlocking<Unit> {
        withTimeout(60_000) {
            fixture("recovery-user", true) { runtime, client, captured ->
                assertNull(runtime.currentAccount())
                assertTrue(client.prepareRequiredPasswordChange(captured.scope))
                assertEquals("invalid_password", assertFailsWith<ClientException> {
                    client.changePassword("wrong", "replacement-password")
                }.code)
                assertEquals(AuthorizationState.PASSWORD_CHANGE_REQUIRED, runtime.sessions.load(captured.scope).valueOrThrow()!!.authorizationState)
                assertEquals(captured.session.credential, runtime.sessions.load(captured.scope).valueOrThrow()!!.credential)
                assertNull(runtime.currentAccount())
                client.changePassword("fixture-password", "replacement-password")
                val updated = runtime.accountSessions.common.find(captured.scope)!!
                assertEquals(AuthorizationState.ALLOWED, updated.session.authorizationState)
                assertNotEquals(captured.session.credential, updated.session.credential)
                assertEquals(captured.tailcatCredential, updated.tailcatCredential)
                assertEquals(captured.scope, runtime.currentAccount()!!.session.account.scope)
                val stats = runtime.currentAccount()!!.queryTransport().call("fixture.stats", fields(), ReplaySafety.READ_ONLY)
                assertEquals(2, stats.getValue("passwordWrites").jsonPrimitive.int)
                assertEquals("fixture-recovery-token-1", runtime.credentials.read(captured.scope, updated.session.credential!!).valueOrThrow())
            }
        }
    }
}
