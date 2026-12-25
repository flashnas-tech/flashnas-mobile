@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
package com.hea.cli.mobile.client

import com.hea.cli.common.scope.*
import com.hea.cli.mobile.app.IosPlatformStorage
import com.hea.cli.protocol.common.EndpointTransport
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import kotlin.test.*

/** Opt-in RA-54: three separate processes, real Darwin Cloud + NAS Gateway, no response substitution. */
class AppleTailcatLiveChainTest {
    private fun input(): JsonObject {
        val file = AppleIO.openRead("/var/mobile/tailcat-chain.json")
        return try { Json.parseToJsonElement(AppleIO.read(file, 16_384).decodeToString()).jsonObject }
        finally { AppleIO.close(file) }
    }
    private suspend fun runPhase(block: suspend (JsonObject, IosPlatformStorage, PersistentAccountSessions, IosRemoteClient, FeedbackPlatform) -> Unit) {
        Dispatchers.setMain(Dispatchers.Default)
        try { withTimeout(90_000) {
            val config = input()
            val storage = IosPlatformStorage(config.text("namespace")); storage.prepare(); storage.legalNetwork.update(true)
            val logs = IosDiagnosticLogs(storage, IosConsoleOutput { _, _ -> })
            val sessions = PersistentAccountSessions(AppleSessionIndex(storage), AppleCredentialStore(), ::uuid)
            val client = IosRemoteClient(storage, logs)
            val real = IosFeedbackPlatform(storage, logs)
            val platform = object : FeedbackPlatform by real {
                // Only ephemeral CI material is supplied; all signing, HTTP and response parsing are production code.
                override fun material(): String = config.obj("material").toString()
            }
            try { block(config, storage, sessions, client, platform) }
            finally { client.close() }
        } } finally { Dispatchers.resetMain() }
    }
    private fun scope(c: JsonObject) = AccountScope(ServerIdentity(c.text("deviceId")), c.text("userId"))
    private suspend fun readProof(c: JsonObject, client: IosRemoteClient) {
        client.currentRole() // Must reach the actual NAS; a cached file alone cannot pass this phase.
        val path = client.download(c.text("file"), refresh = true)
        val input = AppleIO.openRead(path)
        try { assertEquals(c.text("proof"), AppleIO.read(input, 4096).decodeToString()) }
        finally { AppleIO.close(input); AppleIO.remove(path) }
    }

    @Test fun firstProcessDiscoversLogsInAndReadsNas() = runBlocking { runPhase { c, storage, sessions, client, platform ->
        assertTrue(sessions.accounts().isEmpty(), "first phase must use a fresh test namespace")
        assertFailsWith<ClientException> { client.resolveWithPlatform(c.text("cloudRpc"), c.text("name"), platform) }
        val setup = client.bootstrap(ClientEndpoint(c.text("lanUrl"), true, c.text("deviceId")))
        assertEquals(EndpointTransport.HTTP, setup.candidate.transport)
        assertEquals(c.text("deviceId"), setup.server.deviceId)
        assertFailsWith<ClientException> { client.login(setup.candidate, c.text("userName"), "wrong-password") }
        assertTrue(sessions.accounts().isEmpty())
        val logged = client.login(setup.candidate, c.text("userName"), c.text("password"))
        assertEquals(c.text("userId"), logged.userId); assertFalse(logged.offline)
        // Product login must enroll automatically, without opening the access miniapp.
        withTimeout(10_000) {
            while (sessions.serverConnection(scope(c).server) == null) delay(50)
        }
        readProof(c, client)
        val saved = sessions.find(scope(c))!!
        assertNotNull(saved.tailcatCredential)
        val raw = AppleSessionIndex(storage).read()!!
        assertFalse(raw.contains(sessions.token(saved, nowMillis())))
        val material = sessions.tailcatConnection(scope(c), saved.session.credential) {}!!
        assertFalse(raw.contains(material.capabilityForTransport()))
        val diagnostic = platform.diagnosticLines().joinToString("\n")
        assertFalse(diagnostic.contains(material.capabilityForTransport()))
        assertFalse(diagnostic.contains(sessions.token(saved, nowMillis())))
    } }

    @Test fun secondProcessRestoresAndRelogsInWhileCloudStopped() = runBlocking { runPhase { c, _, sessions, client, platform ->
        // While Cloud is stopped the saved account remains usable, never by display name.
        assertEquals("invalid_qr", assertFailsWith<ClientException> {
            client.resolveWithPlatform(c.text("cloudRpc"), c.text("name"), platform)
        }.code)
        val restored = client.restore(c.text("deviceId"), c.text("userId"))!!
        assertFalse(restored.offline)
        readProof(c, client)
        val saved = sessions.find(scope(c))!!
        client.disconnect()
        sessions.forgetGrant(scope(c))
        assertFailsWith<ClientException> { client.loginSavedAccount(c.text("deviceId"), c.text("userId"), saved.endpoint!!, "wrong-password") }
        assertNull(sessions.find(scope(c))!!.session.credential)
        assertEquals(saved.tailcatCredential, sessions.find(scope(c))!!.tailcatCredential)
        val logged = client.loginSavedAccount(c.text("deviceId"), c.text("userId"), saved.endpoint!!, c.text("password"))
        assertFalse(logged.offline)
        readProof(c, client)
    } }

    @Test fun thirdProcessSeesRemovalAndPreservesAccountAfterTunnelStops() = runBlocking { runPhase { c, storage, sessions, client, platform ->
        try {
            assertEquals("invalid_qr", assertFailsWith<ClientException> {
                client.resolveWithPlatform(c.text("cloudRpc"), c.text("name"), platform)
            }.code)
            val known = assertNotNull(sessions.serverConnection(scope(c).server))
            assertEquals(c.text("deviceId"), known.deviceId)
            val saved = sessions.find(scope(c))!!
            assertNotNull(sessions.tailcatConnection(scope(c), saved.session.credential) {})
            assertNotNull(saved.session.credential); assertNotNull(saved.tailcatCredential)
            val restored = client.restore(c.text("deviceId"), c.text("userId"))!!
            assertEquals(c.text("deviceId"), restored.deviceId)
            assertEquals(SessionRecoveryState.CACHED, client.recoveryState)
            assertFails { client.currentRole() }
            assertEquals(saved.session.credential, sessions.find(scope(c))!!.session.credential)
            assertEquals(saved.tailcatCredential, sessions.find(scope(c))!!.tailcatCredential)
        } finally {
            client.close(); sessions.clearServerConnection(scope(c).server); sessions.removeAccount(scope(c))
            listOf(storage.durable, storage.cache, storage.temporary).forEach(AppleIO::remove)
        }
    } }
}
