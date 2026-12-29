package com.hea.cli

import com.hea.cli.mobile.client.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class FlashNasDistributionTest {
    private val endpoint = "https://distribution.invalid/flash/api/rpc"

    private class Platform(val os: String, val test: Boolean) : FeedbackPlatform {
        val methods = mutableListOf<String>()
        var counter = 0
        var signed = byteArrayOf()
        override fun material() = fields("version" to "4.4.5", "keyId" to "distribution", "product" to "flashnas",
            "platform" to os, "architecture" to "arm64", "buildMaterial" to "01".repeat(32)).toString()
        override fun installationId(): String = error("Must never access the installation")
        override fun uuid() = "request-${++counter}"
        override fun now() = 12345L
        override fun sha256(bytes: ByteArray) = "aa".repeat(32)
        override fun hmac(key: ByteArray, bytes: ByteArray): String {
            assertContentEquals(ByteArray(32) { 1 }, key)
            signed = bytes
            return "ff".repeat(32)
        }
        fun verify(proof: String, method: String, path: String) {
            val json = Json.parseToJsonElement(proof).jsonObject
            assertEquals("anonymous", json.text("deviceId"))
            assertEquals("ff".repeat(32), json.text("signature"))
            assertContentEquals(buildProofInput(listOf("flash.material.request.v1", "distribution", "flashnas",
                "4.4.5", os, "arm64", "anonymous", now().toString(), json.text("nonce"), method, path, "aa".repeat(32))), signed)
        }
        override suspend fun exchange(url: String, method: String, proof: String, body: ByteArray): String {
            assertEquals("https://distribution.invalid/flash/api/rpc", url)
            verify(proof, "POST", "/flash/api/rpc")
            val request = Json.parseToJsonElement(body.decodeToString()).jsonObject
            val name = request.text("method")
            methods += name
            assertEquals(test, request.obj("params").flag("test"))
            assertFalse("deviceId" in request.obj("params"))
            val result = when (name) {
                "catalog.checkUpdate" -> fields("assignment" to if (test) "test" else "stable", "recommendation" to null,
                    "objects" to JsonArray(emptyList()), "downloadUrl" to null, "reason" to "noCompatibleRelease")
                "catalog.searchMiniApps" -> fields("items" to JsonArray(emptyList()), "total" to 0)
                "catalog.getMiniApp" -> return fields("id" to request.text("id"),
                    "error" to fields("code" to -32000, "data" to fields("reason" to "NOT_FOUND"))).toString()
                else -> error(name)
            }
            return fields("id" to request.text("id"), "result" to result).toString()
        }
        override suspend fun diagnosticLines(): List<String> = error("local export only")
        override suspend fun load(key: String): String? = error("must not revive a feedback draft")
        override suspend fun save(key: String, value: String) = error("must not create a feedback draft")
    }

    @Test fun onlyAnonymousSignedDistributionForEitherChannelAndHost() = runTest {
        for (os in listOf("android", "ios")) for (test in listOf(false, true)) {
            val platform = Platform(os, test)
            val target = RuntimeCloudEndpoint().capture(endpoint)
            if (os == "android") assertNull(ClientAppUpdates(platform, target, test) {}.query("4.4.5"))
            val mini = ClientMiniUpdates(platform, target, test)
            assertNull(mini.query("access", null))
            mini.search("")
            assertEquals("NOT_FOUND", assertFailsWith<ClientException> { mini.detail("access") }.detail)
            assertEquals(List(if (os == "android") 2 else 1) { "catalog.checkUpdate" } +
                listOf("catalog.searchMiniApps", "catalog.getMiniApp"), platform.methods)
            val cloud = ClientCloud(platform, endpoint, platform.material())
            val path = "/flash/api/packages/mini-1/objects/0"
            platform.verify(cloud.downloadProof("https://distribution.invalid$path"), "GET", path)
            assertFailsWith<ClientException> { cloud.downloadProof("https://elsewhere.invalid$path") }
            assertFailsWith<ClientException> { ClientCloud(platform, endpoint, platform.material().replace("01".repeat(32), "bad")) }
        }
    }

    @Test fun retiredFlowsFailBeforeStorageDiagnosticsOrNetwork() = runTest {
        val p = Platform("android", false)
        val cloud = ClientCloud(p, endpoint, p.material())
        for (name in listOf("device.register", "device.reportClient", "discovery.resolve", "feedback.create",
            "feedback.prepareAttachment", "licensing.activate", "licensing.startTrial", "catalog.updateResult")) {
            assertEquals("unavailable", assertFailsWith<ClientException> { cloud.call(name, fields()) }.code)
        }
        assertFailsWith<ClientException> { cloud.register() }
        assertFailsWith<ClientException> { cloud.resolve("home") { address, _ -> address } }
        assertFailsWith<ClientException> { cloud.uploadFeedback("old-id", byteArrayOf()) }
        assertFailsWith<ClientException> { cloud.feedback("device.register", fields()) }
        assertTrue(p.methods.isEmpty())
        assertEquals(0, p.counter)
    }
}
