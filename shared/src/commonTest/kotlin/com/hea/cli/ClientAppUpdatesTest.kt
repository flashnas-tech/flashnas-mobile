package com.hea.cli

import com.hea.cli.mobile.client.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class ClientAppUpdatesTest {
    private class Platform : FeedbackPlatform {
        var counter = 0
        var result = response()
        var after: (String) -> Unit = {}
        val requests = mutableListOf<JsonObject>()
        override fun material() = materialJson.toString()
        override fun installationId() = "app-install"
        override fun uuid() = "request-${++counter}"
        override fun now() = 1000L
        override fun sha256(bytes: ByteArray) = "cd".repeat(32)
        override fun hmac(key: ByteArray, bytes: ByteArray) = "ef".repeat(32)
        override suspend fun exchange(url: String, method: String, proof: String, body: ByteArray): String {
            assertEquals(rpc, url)
            assertEquals("POST", method)
            val auth = Json.parseToJsonElement(proof).jsonObject
            assertEquals("app-install", auth.text("deviceId"))
            assertEquals("app-key", auth.text("keyId"))
            val q = Json.parseToJsonElement(body.decodeToString()).jsonObject
            requests += q
            val reply = when (q.text("method")) {
                "device.register" -> fields("id" to "app-install", "clientKind" to "mobileHost", "product" to "recalquera-flash")
                "device.reportClient" -> fields()
                "catalog.checkUpdate" -> result
                else -> error("unexpected method")
            }
            after(q.text("method"))
            return fields("id" to q.text("id"), "result" to reply).toString()
        }
        override suspend fun diagnosticLines() = emptyList<String>()
        override suspend fun load(key: String): String? = null
        override suspend fun save(key: String, value: String) = error("must not persist download URLs")
    }
    @Test fun signedHostQueryUsesVersionAndLocalTestWithoutPublicationId() = runTest {
        for (test in listOf(false, true)) {
            val p = Platform().also { it.result = response(test = test) }
            val client = ClientAppUpdates(p, RuntimeCloudEndpoint().capture(rpc), test) {}
            val update = assertNotNull(client.query("1.0.0"))
            assertEquals("1.0.1", update.version)
            assertEquals(test, update.test)
            assertEquals(listOf("device.register", "device.reportClient", "catalog.checkUpdate"), p.requests.map { it.text("method") })
            assertEquals(fields("kind" to "mobileHost", "componentId" to "android-client", "currentVersion" to "1.0.0", "test" to test, "hostProtocol" to 1), p.requests.last().obj("params"))
        }
    }
    @Test fun noDowngradeOrSameVersionAcrossChannels() {
        for (test in listOf(false, true)) {
            assertNull(decodeAppRelease(response(test = test), materialJson, "1.0.1", test, rpc))
            assertNull(decodeAppRelease(response(test = test), materialJson, "1.1.0", test, rpc))
        }
        assertEquals(109L, appVersionCode("1.0.9"))
        assertEquals(110L, appVersionCode("1.1.0"))
        assertEquals(1000L, appVersionCode("10.0.0"))
        for (invalid in listOf("1.10.0", "1.0.10", "01.0.0", "1.0.0-test", "0.0.0", "21000000.0.1", "../1")) {
            assertFailsWith<ClientException>(invalid) { appVersionCode(invalid) }
        }
    }
    @Test fun validatesProductPlatformArchitectureChannelStateAndProtocol() {
        for ((key, value) in listOf("product" to JsonPrimitive("other"), "platform" to JsonPrimitive("ios"),
            "architecture" to JsonPrimitive("x64"), "kind" to JsonPrimitive("miniApp"), "componentId" to JsonPrimitive("other"),
            "label" to JsonPrimitive("test"), "state" to JsonPrimitive("withdrawn"),
            "minHostProtocol" to JsonPrimitive(2), "maxHostProtocol" to JsonPrimitive(0))) {
            val bad = response().change("recommendation", response().obj("recommendation").change(key, value))
            assertFailsWith<ClientException>(key) { decodeAppRelease(bad, materialJson, "1.0.0", false, rpc) }
        }
        assertFailsWith<ClientException> { decodeAppRelease(response(test = true), materialJson, "1.0.0", false, rpc) }
    }
    @Test fun onlyExactPublicApkAndBoundedIntegrityFactsAreAccepted() {
        val original = response().rows("objects").single()
        for ((key, value) in listOf("url" to JsonPrimitive("http://other/flash/pub/app-version-app-release"),
            "url" to JsonPrimitive("http://localhost:61880/flash/pub/mobile-client-app"),
            "url" to JsonPrimitive("http://localhost:61880/flash/pub/app-version-app-release?x=1"),
            "name" to JsonPrimitive("package.zip"), "sizeBytes" to JsonPrimitive(0), "sha256" to JsonPrimitive("bad"))) {
            assertFailsWith<ClientException>(key) {
                decodeAppRelease(response().change("objects", JsonArray(listOf(original.change(key, value)))), materialJson, "1.0.0", false, rpc)
            }
        }
        for (objects in listOf(emptyList(), listOf(original, original))) {
            assertFailsWith<ClientException> { decodeAppRelease(response().change("objects", JsonArray(objects)), materialJson, "1.0.0", false, rpc) }
        }
    }
    @Test fun noReleaseAndPausedAreDistinctAndCannotSmuggleObjects() {
        val empty = fields("assignment" to "stable", "recommendation" to null, "objects" to JsonArray(emptyList()), "downloadUrl" to null, "reason" to "noCompatibleRelease")
        assertNull(decodeAppRelease(empty, materialJson, "1.0.0", false, rpc))
        assertFailsWith<ClientException> { decodeAppRelease(empty.change("reason", JsonPrimitive("unexpected")), materialJson, "1.0.0", false, rpc) }
        val error = assertFailsWith<ClientException> { decodeAppRelease(empty.change("reason", JsonPrimitive("paused")), materialJson, "1.0.0", false, rpc) }
        assertEquals("updates_paused", error.code)
        assertFailsWith<ClientException> { decodeAppRelease(empty.change("objects", response().getValue("objects")), materialJson, "1.0.0", false, rpc) }
    }
    @Test fun changedCloudPreferenceOrConsentRejectsLateResultAndInstallationContext() = runTest {
        val p = Platform()
        val endpoint = RuntimeCloudEndpoint()
        val selected = ClientAppUpdates(p, endpoint.capture(rpc), false) {}
        p.after = { if (it == "catalog.checkUpdate") endpoint.accept(ClientServerInfo("nas-b", "", "recalquera", "1", null, "http://localhost:61881/flash/api/rpc")) }
        assertFailsWith<ClientException> { selected.query("1.0.0") }
        assertFailsWith<ClientException> { selected.checkCurrent() }
        for (changed in listOf("test", "consent")) {
            val other = Platform()
            var valid = true
            val client = ClientAppUpdates(other, RuntimeCloudEndpoint().capture(rpc), false) { if (!valid) throw ClientException("operation_cancelled") }
            assertNotNull(client.query("1.0.0"))
            valid = false
            assertFailsWith<ClientException>(changed) { client.checkCurrent() }
            val count = other.requests.size
            assertFailsWith<ClientException>(changed) { client.query("1.0.0") }
            assertEquals(count, other.requests.size)
        }
    }
    companion object {
        private const val rpc = "http://localhost:61880/flash/api/rpc"
        private val materialJson = fields("version" to "1.0.0", "keyId" to "app-key", "product" to "recalquera-flash", "platform" to "android", "architecture" to "arm64", "buildMaterial" to "ab".repeat(32))
        private fun JsonObject.change(key: String, value: JsonElement) = JsonObject(this + (key to value))
        private fun response(test: Boolean = false) = fields("assignment" to if(test) "test" else "stable",
            "recommendation" to fields("id" to "app-release", "kind" to "mobileHost", "componentId" to "android-client", "product" to "recalquera-flash",
                "platform" to "android", "architecture" to "arm64", "version" to "1.0.1", "description" to "Release notes", "label" to if(test) "test" else "main",
                "state" to "published", "minHostProtocol" to 1, "maxHostProtocol" to 1),
            "objects" to JsonArray(listOf(fields("name" to "App-1.0.1.apk", "url" to "http://localhost:61880/flash/pub/app-version-app-release", "sizeBytes" to 1024, "sha256" to "cd".repeat(32)))))
    }
}
