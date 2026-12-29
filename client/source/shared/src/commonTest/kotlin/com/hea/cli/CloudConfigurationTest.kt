package com.hea.cli

import com.hea.cli.mobile.client.*
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest

class CloudConfigurationTest {
    private fun setup(id: String, url: String? = "http://$id/api/rpc") = ClientConnectionSetup(
        ClientEndpoint("http://$id", true, id), ClientServerInfo(id, "NAS", "flashnas", "1", null, url), ClientConnectionStep.LOGIN)

    @Test fun lateBootstrapCannotReplaceNewerAcceptedCloud() = runTest {
        val state = RuntimeCloudEndpoint()
        state.accept(setup("initial").server)
        val started = CompletableDeferred<Unit>()
        val response = CompletableDeferred<ClientConnectionSetup>()
        val old = async { runCatching { state.connect { started.complete(Unit); response.await() } } }
        started.await()
        state.connect { setup("new") }
        response.complete(setup("old"))
        assertTrue(old.await().exceptionOrNull() is ClientException)
        assertEquals("http://new/api/rpc", state.resolve(""))
    }
    @Test fun cancelledOrRejectedBootstrapKeepsLastAcceptedAddress() = runTest {
        val state = RuntimeCloudEndpoint()
        state.accept(setup("initial").server)
        val response = CompletableDeferred<ClientConnectionSetup>()
        val started = CompletableDeferred<Unit>()
        val old = async { runCatching { state.connect { started.complete(Unit); response.await() } } }
        started.await(); state.cancelConnection(); response.complete(setup("cancelled"))
        assertTrue(old.await().exceptionOrNull() is ClientException)
        assertFailsWith<ClientException> { state.connect { throw ClientException("network_changed") } }
        assertFailsWith<ClientException> { state.connect { throw ClientException("identity_mismatch") } }
        assertEquals("http://initial/api/rpc", state.resolve(""))
        state.connect { setup("empty", null) }
        assertEquals("http://default/api/rpc", state.resolve("http://default/api/rpc"))
    }
    @Test fun cancelledCoroutineCannotAcceptLateTransportResponse() = runTest {
        val state = RuntimeCloudEndpoint()
        state.accept(setup("initial").server)
        val started = CompletableDeferred<Unit>()
        val response = CompletableDeferred<ClientConnectionSetup>()
        val job = launch {
            state.connect { withContext(NonCancellable) { started.complete(Unit); response.await() } }
        }
        started.await(); job.cancel(); response.complete(setup("cancelled")); job.join()
        assertEquals("http://initial/api/rpc", state.resolve(""))
    }

    @Test fun capturedTargetCannotResumeAfterSwitchingAwayAndBack() {
        val state = RuntimeCloudEndpoint()
        val server = ClientServerInfo("nas-a", "NAS", "flashnas", "1", null, "http://localhost:61880/flash/api/rpc")
        state.accept(server)
        val first = state.capture("")
        state.accept(server)
        first.checkCurrent()
        state.accept(server.copy(cloudRpcUrl = "http://localhost:61881/flash/api/rpc"))
        assertFailsWith<ClientException> { first.checkCurrent() }
        assertEquals("http://localhost:61881/flash/api/rpc", state.capture("").address)
        state.accept(server)
        assertFailsWith<ClientException> { first.checkCurrent() }
        state.capture("").checkCurrent()
        state.accept(server.copy(cloudRpcUrl = null))
        assertEquals("http://default/api/rpc", state.capture("http://default/api/rpc").address)
        assertEquals("", state.capture("").address)
    }

    @Test fun runtimeServerAddressWinsAndMissingAddressRestoresAppDefault() {
        val state = RuntimeCloudEndpoint()
        val server = ClientServerInfo("nas-a", "NAS", "flashnas", "1", null,
            "http://192.168.1.20:61880/flash/api/rpc")
        assertFailsWith<ClientException> { state.resolve("") }
        assertEquals("https://app/rpc", state.resolve("https://app/rpc"))
        state.accept(server)
        assertEquals(server.cloudRpcUrl, state.resolve("https://app/rpc"))
        // No NAS call is needed after learning the address; a new process has no override.
        assertEquals(server.cloudRpcUrl, state.resolve(""))
        assertFailsWith<ClientException> { RuntimeCloudEndpoint().resolve("") }
        state.accept(server.copy(deviceId = "nas-b", cloudRpcUrl = null))
        assertEquals("https://app/rpc", state.resolve("https://app/rpc"))
        assertFailsWith<ClientException> { state.resolve("") }
        assertTrue(ClientConfigurationRules.validBrand("flashnas", "_flashnas._tcp", null, null, false))
    }
    @Test fun facadeDecodesOptionalCloudAddressAfterIdentityCheck() {
        val context = fields("server" to fields("deviceId" to "nas-a", "cloudRpcUrl" to "http://192.168.1.20/rpc"),
            "setup" to fields("initialized" to true, "registrationAllowed" to false))
        assertEquals("http://192.168.1.20/rpc", decodeClientConnectionSetup(ClientEndpoint("http://nas", true, "nas-a"), context).server.cloudRpcUrl)
        assertFailsWith<ClientException> { decodeClientConnectionSetup(ClientEndpoint("http://nas", true, "nas-b"), context) }
        assertNull(decodeClientServerInfo(fields("deviceId" to "nas-a")).cloudRpcUrl)
    }

    @Test fun explicitCloudSupportsHttpWithoutChangingBrandIdentity() {
        for (scheme in listOf("http", "https")) {
            for (host in listOf("192.168.1.20", "localhost", "::1", "cloud.example.invalid")) {
                assertTrue(ClientConfigurationRules.validBrand("flashnas", "_flashnas._tcp", scheme, host, false))
            }
        }
        assertFalse(ClientConfigurationRules.validBrand("other", "_other._tcp", null, null, false))
        assertFalse(ClientConfigurationRules.validBrand("flashnas", "_other._tcp", "http", "192.168.1.20", false))
        assertFalse(ClientConfigurationRules.validBrand("flashnas", "_flashnas._tcp", "ftp", "192.168.1.20", false))
        assertFalse(ClientConfigurationRules.validBrand("flashnas", "_flashnas._tcp", "http", "", false))
        assertFalse(ClientConfigurationRules.validBrand("flashnas", "_flashnas._tcp", "http", "192.168.1.20", true))
    }
}
