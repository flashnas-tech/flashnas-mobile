package com.hea.cli.mobile

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.Configuration
import androidx.work.WorkManager
import com.hea.cli.mobile.app.AndroidClientRuntime
import com.hea.cli.mobile.client.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.*

/** Exercises native transport only, in the isolated shared test APK; no UI automation. */
@RunWith(AndroidJUnit4::class)
class AndroidCloudHttpIntegrationTest {
    @Test fun localCloudRegistrationFeedbackAndRevocation(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val endpoint = args.getString("cloudEndpoint")
        assumeTrue("Explicit local fixture required", !endpoint.isNullOrEmpty())
        require(endpoint!!.matches(Regex("http://10\\.0\\.2\\.2:[0-9]+/flash/api/rpc")))
        val phase = args.getString("cloudPhase") ?: error("phase required")
        require(phase in setOf("active", "test", "paused", "main", "compatible", "revoked"))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        try { WorkManager.getInstance(context) } catch (_: IllegalStateException) {
            WorkManager.initialize(context, Configuration.Builder().build())
        }
        if (phase == "active") {
            val store = com.hea.cli.mobile.storage.AndroidAppStore(context)
            val before = (store.load() as com.hea.cli.protocol.common.Outcome.Success).value
            val saved = (store.save(before.copy(miniTestUpdates = true), before.revision) as com.hea.cli.protocol.common.Outcome.Success).value
            val reloaded = (com.hea.cli.mobile.storage.AndroidAppStore(context).load() as com.hea.cli.protocol.common.Outcome.Success).value
            assertTrue(reloaded.miniTestUpdates)
            assertEquals(before.appearance, reloaded.appearance)
            assertEquals(before.consent, reloaded.consent)
            assertTrue(store.save(reloaded.copy(miniTestUpdates = before.miniTestUpdates), saved.revision) is com.hea.cli.protocol.common.Outcome.Success)
        }
        val native = AndroidFeedbackPlatform(context, AndroidClientRuntime(context))
        val platform = object : FeedbackPlatform by native {
            override fun material() = fields("version" to "1.2.3", "keyId" to "android-http-key",
                "product" to "recalquera-flash", "platform" to "android", "architecture" to "arm64",
                "buildMaterial" to "ab".repeat(32)).toString()
            override suspend fun diagnosticLines() = listOf(fields("event" to "fixture.cloud.android", "fields" to fields("count" to 1)).toString())
            override suspend fun crashRecords() = emptyList<String>()
        }
        val id = native.installationId()
        assertEquals(id, AndroidFeedbackPlatform(context, AndroidClientRuntime(context)).installationId())
        val cloud = ClientCloud(platform, endpoint, platform.material())
        if (phase == "revoked") {
            assertFailsWith<ClientException> { cloud.register() }
            assertFailsWith<ClientException> { cloud.call("device.reportClient", fields("osVersion" to "forged", "reportedAt" to native.now())) }
        } else {
            cloud.register(); cloud.register()
            val device = cloud.call("device.self", fields())
            assertEquals(id, device.text("id")); assertEquals("mobileHost", device.text("clientKind"))
            assertEquals("", device.text("name"))
            val expectedPlan = if (phase in setOf("test", "paused")) "test" else "stable"
            assertEquals("stable", device.text("updatePlan"))
            val query = fields("kind" to "miniApp", "componentId" to "access",
                "currentPackageId" to if (phase in setOf("main", "compatible")) "android-test-mini" else null,
                "hostProtocol" to 1, "test" to (phase in setOf("test", "paused")))
            val update = cloud.call("catalog.checkUpdate", query)
            assertEquals(expectedPlan, update.text("assignment"))
            when (phase) {
                "paused", "main" -> {
                    assertEquals(JsonNull, update["recommendation"])
                    assertEquals(JsonNull, update["downloadUrl"])
                    assertEquals(if (phase == "paused") "paused" else "noCompatibleRelease", update.text("reason"))
                }
                else -> {
                    val recommendation = update.obj("recommendation")
                    assertEquals(if (phase == "test") "android-test-mini" else "android-main-mini", recommendation.text("id"))
                    assertEquals(if (phase == "test") "test" else "main", recommendation.text("label"))
                    assertEquals("android", recommendation.text("platform"))
                    assertNotNull(update["downloadUrl"])
                }
            }
            assertFailsWith<ClientException> { cloud.call("catalog.checkUpdate", JsonObject(query + ("label" to JsonPrimitive("test")))) }
            assertFailsWith<ClientException> { cloud.call("device.manage", fields("id" to id,
                "mutation" to fields("operationId" to native.uuid(), "expectedRevision" to device.number("revision")),
                "state" to "active", "updatePlan" to "test", "updatesPaused" to false, "note" to "", "reason" to "self assign")) }
            if (phase != "active") return@runBlocking
            val controller = ClientFeedbackController(platform, endpoint, null, "android-http-fixture", {})
            controller.prepare()
            val result = controller.submit("Android native Cloud HTTP fixture", true, false)
            assertEquals("sent", result.appState)
            assertNotNull(result.feedbackId)
            assertFailsWith<ClientException> { cloud.call("buildKey.list", fields()) }
            val bad = JsonObject(Json.parseToJsonElement(platform.material()).jsonObject +
                ("buildMaterial" to JsonPrimitive("00".repeat(32))))
            assertFailsWith<ClientException> { ClientCloud(platform, endpoint, bad.toString()).register() }
            var captured: Triple<String, String, ByteArray>? = null
            val recorder = object : FeedbackPlatform by platform {
                override suspend fun exchange(url: String, method: String, proof: String, body: ByteArray): String {
                    captured = Triple(method, proof, body)
                    return native.exchange(url, method, proof, body)
                }
            }
            ClientCloud(recorder, endpoint, recorder.material()).call("device.self", fields())
            val r = captured!!
            val replay = Json.parseToJsonElement(native.exchange(endpoint, r.first, r.second, r.third)).jsonObject
            assertEquals("UNAUTHORIZED", replay.obj("error").obj("data").text("reason"))
        }
    }
}
