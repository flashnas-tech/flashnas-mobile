package com.hea.cli.mobile

import android.content.ContextWrapper
import java.io.File
import java.util.UUID
import com.hea.cli.mobile.miniapp.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.Configuration
import androidx.work.WorkManager
import com.hea.cli.mobile.app.AndroidClientRuntime
import com.hea.cli.mobile.client.*
import com.hea.cli.mobile.miniapp.MiniRelease
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.HttpURLConnection
import java.net.URL
import kotlin.test.*

/** Separate test APK, native HTTP and crypto only; does not drive UI or execute resources. */
@RunWith(AndroidJUnit4::class)
class AndroidMiniCloudDownloadTest {
    @Test fun downloadsAndValidatesPublishedObjects(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val endpoint = args.getString("cloudEndpoint")
        assumeTrue("Explicit local fixture required", !endpoint.isNullOrEmpty())
        require(endpoint!!.matches(Regex("http://127\\.0\\.0\\.1:[0-9]+/flash/api/rpc")))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        try { WorkManager.getInstance(context) } catch (_: IllegalStateException) {
            WorkManager.initialize(context, Configuration.Builder().build())
        }
        val runtime = AndroidClientRuntime(context)
        val native = AndroidFeedbackPlatform(context, runtime)
        val platform = object : FeedbackPlatform by native {
            override fun material() = fields("version" to "1.0.0", "keyId" to "app-mini-key", "product" to "recalquera-flash",
                "platform" to "android", "architecture" to "arm64", "buildMaterial" to "ab".repeat(32)).toString()
        }
        val plan = assertNotNull(ClientMiniUpdates(platform, RuntimeCloudEndpoint().capture(endpoint)).query("access", null))
        assertEquals(3, plan.objects.size)
        val transport = MiniObjectTransport { address, limit, proof -> withContext(Dispatchers.IO) {
            val connection = URL(address).openConnection() as HttpURLConnection
            connection.connectTimeout = 10_000; connection.readTimeout = 10_000
            connection.instanceFollowRedirects = false
            // Cloud proof belongs to this request only; no NAS session is sent.
            connection.setRequestProperty("x-flash-build-proof", proof)
            assertEquals(proof, connection.getRequestProperty("x-flash-build-proof"))
            assertNull(connection.getRequestProperty("Cookie"))
            try {
                assertEquals(200, connection.responseCode)
                connection.inputStream.use { stream ->
                    val out = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(16_384)
                    while (true) {
                        val count = stream.read(buffer)
                        if (count < 0) break
                        require(out.size() + count <= limit)
                        out.write(buffer, 0, count)
                    }
                    out.toByteArray()
                }
            } finally { connection.disconnect() }
        } }
        val downloaded = plan.objects.associate { it.name to plan.read(it.name, transport) }
        val descriptor = Json.parseToJsonElement(downloaded.getValue("access/descriptor.json").decodeToString()).jsonObject
        val payload = descriptor.getValue("payload").jsonPrimitive.content
        plan.validateRelease(MiniRelease.parse(payload, "access"))
        assertEquals("1.0.0", plan.version)

        // Exercise the production installer, in a fresh directory of this separate test APK.
        val installationRoot = File(context.filesDir, "cloud-mini-install-${UUID.randomUUID()}").apply { mkdirs() }
        val scopedContext = object : ContextWrapper(context) { override fun getFilesDir(): File = installationRoot }
        var query: JsonObject? = null
        val observed = object : FeedbackPlatform by platform {
            override suspend fun exchange(url: String, method: String, proof: String, body: ByteArray): String {
                val request = Json.parseToJsonElement(body.decodeToString()).jsonObject
                if (request.text("method") == "catalog.checkUpdate") query = request.obj("params")
                return platform.exchange(url, method, proof, body)
            }
        }
        val state = RuntimeCloudEndpoint()
        var available = true
        fun installer() = AndroidMiniPackages(scopedContext, runtime.networks,
            cloudUpdates = { if (available) ClientMiniUpdates(observed, state.capture(endpoint)) else null })
        val first = installer()
        val installed = try { MiniAppLoader(first).update("access") } finally { first.close() }
        assertEquals(plan.packageId, installed.cloud?.packageId)
        assertEquals(JsonNull, query?.get("currentPackageId"))
        val pointer = File(installationRoot, "mini-apps/access-active.json")
        val committed = pointer.readBytes()
        assertFalse(committed.decodeToString().contains(endpoint))
        assertFalse(committed.decodeToString().contains("http://"))
        assertFalse(committed.decodeToString().contains("buildMaterial"))
        val reopened = installer()
        try {
            assertEquals(installed, MiniAppLoader(reopened).open("access"))
            assertEquals(JsonNull, query?.get("currentPackageId"), "Local reopen must not issue another Cloud request")
            assertContentEquals(committed, pointer.readBytes())
            for (bundle in listOf(installed.release.ui, installed.release.app)) {
                for (resource in bundle.files) {
                    val bytes = File(reopened.directory(bundle), resource.path).readBytes()
                    assertEquals(resource.size, bytes.size)
                    assertEquals(resource.sha256, native.sha256(bytes))
                }
            }
            available = false
            assertEquals(installed, MiniAppLoader(reopened).open("access"))
            assertContentEquals(committed, pointer.readBytes())
        } finally { reopened.close() }

        // A different runtime Cloud address must not inherit the first Cloud record ID.
        val otherState = RuntimeCloudEndpoint()
        val alternate = endpoint.replace("127.0.0.1", "10.0.2.2")
        var networkAllowed = true
        val switching = AndroidMiniPackages(scopedContext, runtime.networks,
            cloudUpdates = { ClientMiniUpdates(observed, otherState.capture(alternate)) { if (!networkAllowed) throw ClientException("consent_required") } })
        try {
            val candidate = switching.latest("access")
            assertEquals(JsonNull, query?.get("currentPackageId"))
            assertNotEquals(installed.cloud?.originHash, candidate.cloud?.originHash)
            switching.stage(candidate.release.ui, MiniPackageSource.REPOSITORY)
            switching.stage(candidate.release.app, MiniPackageSource.REPOSITORY)
            networkAllowed = false
            assertFailsWith<ClientException> { switching.activate(candidate) }
            networkAllowed = true
            otherState.accept(ClientServerInfo("other-nas", "", "recalquera", "1", null, "http://localhost:1/flash/api/rpc"))
            assertFailsWith<ClientException> { switching.activate(candidate) }
            assertContentEquals(committed, pointer.readBytes())
        } finally { switching.close() }
        // Deliberately corrupt only the declared descriptor digest in a test response.
        // Actual bytes still come from Cloud storage; the committed active pointer must survive.
        val corrupted = object : FeedbackPlatform by observed {
            override suspend fun exchange(url: String, method: String, proof: String, body: ByteArray): String {
                val raw = observed.exchange(url, method, proof, body)
                val request = Json.parseToJsonElement(body.decodeToString()).jsonObject
                if (request.text("method") != "catalog.checkUpdate") return raw
                val envelope = Json.parseToJsonElement(raw).jsonObject
                val result = envelope.obj("result")
                val objects = result.rows("objects").map { row ->
                    if (row.text("name") == "access/descriptor.json") JsonObject(row + ("sha256" to JsonPrimitive("00".repeat(32)))) else row
                }
                return JsonObject(envelope + ("result" to JsonObject(result + ("objects" to JsonArray(objects))))).toString()
            }
        }
        val corruptInstaller = AndroidMiniPackages(scopedContext, runtime.networks,
            cloudUpdates = { ClientMiniUpdates(corrupted, RuntimeCloudEndpoint().capture(alternate)) })
        try {
            assertFailsWith<ClientException> { MiniAppLoader(corruptInstaller).open("access") }
            assertContentEquals(committed, pointer.readBytes())
            assertEquals(installed, corruptInstaller.installed("access"))
        } finally { corruptInstaller.close() }
        File(installationRoot, "evidence.json").writeText(fields("packageId" to plan.packageId, "version" to installed.release.app.version,
            "originHash" to installed.cloud?.originHash, "activeSha256" to native.sha256(committed), "passed" to true).toString())

    }
}
