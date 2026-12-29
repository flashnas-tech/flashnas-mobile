package com.hea.cli

import com.hea.cli.common.scope.*
import com.hea.cli.mobile.client.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class NativeDiscoveryTest {
    private class Platform : FeedbackPlatform {
        var counter = 0
        var afterExchange: (String) -> Unit = {}
        var envelope: (JsonObject) -> JsonObject = { it }
        var httpEndpoints = JsonArray(emptyList())
        var httpResponse: (JsonObject) -> JsonObject = { it }
        val requests = mutableListOf<JsonObject>()
        val diagnostics = mutableListOf<String>()
        override fun material() = fields("version" to "3.0.0", "keyId" to "key", "product" to "recalquera-flash",
            "platform" to "ios", "architecture" to "arm64", "buildMaterial" to "01".repeat(32)).toString()
        override fun installationId() = "fixture-installation"
        override fun uuid() = "request-${++counter}"
        override fun now() = 1000L
        override fun sha256(bytes: ByteArray) = "00".repeat(32)
        override fun hmac(key: ByteArray, bytes: ByteArray): String { assertEquals(32, key.size); return "11".repeat(32) }
        override suspend fun exchange(url: String, method: String, proof: String, body: ByteArray): String {
            assertEquals("https://fixture.invalid/flash/api/rpc", url)
            assertEquals("POST", method)
            val signed = Json.parseToJsonElement(proof).jsonObject
            assertEquals("fixture-installation", signed.text("deviceId"))
            val request = Json.parseToJsonElement(body.decodeToString()).jsonObject
            requests += request
            val operation = request.text("method")
            val result = when (operation) {
                "device.register" -> fields("id" to "fixture-installation", "clientKind" to "mobileHost", "product" to "recalquera-flash")
                "device.reportClient" -> fields()
                "discovery.resolve" -> httpResponse(fields("deviceId" to "nas-a", "resolvedAt" to 900, "endpoints" to httpEndpoints))
                DISCOVER_NATIVE_CONNECTION -> response()
                else -> error("unexpected operation")
            }
            afterExchange(operation)
            val raw = fields("jsonrpc" to "2.0", "id" to request.text("id"), "result" to result)
            return (if (operation == DISCOVER_NATIVE_CONNECTION) envelope(raw) else raw).toString()
        }
        override fun recordDiagnostic(event: com.hea.cli.common.logging.LogEvent) { diagnostics += event.toString() }
        override fun recordFailure(method: String, code: String) { diagnostics += "$method:$code" }
        override suspend fun diagnosticLines() = emptyList<String>()
        override suspend fun load(key: String): String? = error("discovery must not read an account")
        override suspend fun save(key: String, value: String) = error("discovery must not persist secrets")
        fun cloud(check: suspend () -> Unit = {}) = ClientCloud(this, "https://fixture.invalid/flash/api/rpc", material(), check)
    }
    @Test fun retiredNativeDiscoveryDoesNotMakeAnyCloudRequest() = runTest {
        val p = Platform()
        assertNull(p.cloud().discoverNative("home", "nas-a"))
        assertTrue(p.requests.isEmpty())
    }
    @Test fun serviceNameAloneCannotSupplyP2pMaterials() = runTest {
        val p = Platform()
        assertEquals("no_candidates", assertFailsWith<ClientException> { p.cloud().discoverServer("home") { value, _ -> value } }.code)
        assertEquals(listOf("device.register", "device.reportClient", "discovery.resolve"), p.requests.map { it.text("method") })
    }
    @Test fun cloudOnlyResolvesIdentityAndLocalServerAuthorizationProvidesNativeCandidate() = runTest {
        val p = Platform()
        val found = p.cloud().discoverServer("home", { value, _ -> value }) { device ->
            assertEquals("nas-a", device)
            DiscoveredTailcatConnection(device, false, TailcatMaterial(443, SECRET))
        }
        assertEquals(1, found.candidates.size)
        assertEquals(SECRET, found.native!!.capabilityForTransport())
        val member = AccountScope(ServerIdentity("nas-a"), "another-user")
        assertEquals(member, found.native!!.bindAuthenticatedAccount(member).scope)
        assertFailsWith<ClientException> { found.native!!.bindAuthenticatedAccount(AccountScope(ServerIdentity("other"), "another-user")) }
        assertFalse(p.requests.toString().contains(SECRET)); assertFalse(p.diagnostics.toString().contains(SECRET))
    }
    @Test fun substitutedCloudDeviceCannotBorrowAnotherNasLocalAuthorization() = runTest {
        val p = Platform()
        assertEquals("identity_mismatch", assertFailsWith<ClientException> {
            p.cloud().discoverServer("home", { value, _ -> value }) { DiscoveredTailcatConnection("other", false, TailcatMaterial(443, SECRET)) }
        }.code)
    }
    @Test fun lateCloudOrLocalReadCannotPublishCandidateAfterTargetChanges() = runTest {
        val p = Platform(); var current = true
        val cloud = p.cloud { if (!current) fail("session_closed") }
        assertEquals("session_closed", assertFailsWith<ClientException> {
            cloud.discoverServer("home", { value, _ -> value }) { current = false; DiscoveredTailcatConnection(it, false, TailcatMaterial(443, SECRET)) }
        }.code)
    }
    @Test fun invalidCloudEnvelopeOrCandidateShapeFailsWithoutNativeRequest() = runTest {
        for (bad in listOf(fields("deviceId" to 42), fields("endpoints" to "invalid"))) {
            val p = Platform().apply { httpResponse = { JsonObject(it + bad) } }
            assertFailsWith<ClientException> { p.cloud().discoverServer("home") { value, _ -> value } }
            assertTrue(p.requests.none { it.text("method") == DISCOVER_NATIVE_CONNECTION })
        }
    }
    companion object {
        private const val SECRET = "fixture-native-material-private"
        private fun response() = fields("deviceId" to "nas-a", "resolvedAt" to 900, "validUntil" to 2000,
            "stale" to false, "connection" to fields("schemaVersion" to 1, "provider" to "tailcat", "port" to 443, "capability" to SECRET))
    }
}
