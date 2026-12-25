package com.hea.cli.mobile

import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.Configuration
import androidx.work.WorkManager
import com.hea.cli.mobile.app.AndroidClientRuntime
import com.hea.cli.mobile.client.*
import com.hea.cli.mobile.miniapp.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.test.*

/** Real installer across separate instrumentation launches; no UI or resource execution. */
@RunWith(AndroidJUnit4::class)
class AndroidMiniCloudUpgradeTest {
    @Test fun publishedVersionsUpgradeOneInstallation(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val endpoint = args.getString("cloudEndpoint")
        assumeTrue("Explicit local fixture required", !endpoint.isNullOrEmpty())
        require(endpoint!!.matches(Regex("http://127\\.0\\.0\\.1:[0-9]+/flash/api/rpc")))
        val runId = requireNotNull(args.getString("runId"))
        require(runId.matches(Regex("[a-zA-Z0-9_-]+")))
        val phase = requireNotNull(args.getString("phase"))
        val expectedVersion = requireNotNull(args.getString("expectedVersion"))
        val expectedPackage = requireNotNull(args.getString("expectedPackage"))
        val test = args.getString("test") == "true"
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        try { WorkManager.getInstance(context) } catch (_: IllegalStateException) {
            WorkManager.initialize(context, Configuration.Builder().build())
        }
        val runtime = AndroidClientRuntime(context)
        val native = AndroidFeedbackPlatform(context, runtime)
        var query: JsonObject? = null
        val platform = object : FeedbackPlatform by native {
            override fun material() = fields("version" to "1.0.0", "keyId" to "app-mini-key", "product" to "recalquera-flash",
                "platform" to "android", "architecture" to "arm64", "buildMaterial" to "ab".repeat(32)).toString()
            override suspend fun exchange(url: String, method: String, proof: String, body: ByteArray): String {
                val request = Json.parseToJsonElement(body.decodeToString()).jsonObject
                if (request.text("method") == "catalog.checkUpdate") query = request.obj("params")
                return native.exchange(url, method, proof, body)
            }
        }
        val installRoot = File(context.filesDir, runId).apply { mkdirs() }
        val scopedContext = object : ContextWrapper(context) { override fun getFilesDir() = installRoot }
        val endpointState = RuntimeCloudEndpoint()
        fun installer() = AndroidMiniPackages(scopedContext, runtime.networks,
            cloudUpdates = { ClientMiniUpdates(platform, endpointState.capture(endpoint), testUpdates = test) })
        val packages = installer()
        val pointer = File(installRoot, "mini-apps/access-active.json")
        val previous = if (pointer.exists()) pointer.readBytes() else null
        val old = packages.installed("access")
        if (phase == "first") assertNull(old) else assertNotNull(old)
        val installed = try {
            if (phase == "revoked") {
                assertFailsWith<ClientException> { MiniAppLoader(packages).update("access") }
                assertContentEquals(previous, pointer.readBytes())
                assertNotNull(packages.installed("access"))
            } else MiniAppLoader(packages).update("access")
        } finally { packages.close() }
        assertEquals(expectedVersion, installed.release.app.version)
        assertEquals(expectedVersion, installed.release.ui.version)
        assertEquals(expectedPackage, installed.cloud?.packageId)
        assertEquals(if(test) "test" else "main", installed.cloud?.label)
        if (phase != "revoked") {
            assertEquals(JsonPrimitive(test), query?.get("test"))
            assertEquals(old?.cloud?.packageId?.let(::JsonPrimitive) ?: JsonNull, query?.get("currentPackageId"))
        }
        val committed = pointer.readBytes()
        if (phase in setOf("stay-main", "no-downgrade", "paused", "withdrawn", "revoked")) assertContentEquals(previous, committed)
        else if (previous != null) assertFalse(previous.contentEquals(committed))
        val reopened = installer()
        try {
            assertEquals(installed, reopened.installed("access"))
            for (bundle in listOf(installed.release.app, installed.release.ui)) {
                for (file in bundle.files) {
                    val bytes = File(reopened.directory(bundle), file.path).readBytes()
                    assertEquals(file.size, bytes.size)
                    assertEquals(file.sha256, native.sha256(bytes))
                }
            }
            if (old != null) {
                for (bundle in listOf(old.release.app, old.release.ui)) for (file in bundle.files) {
                    assertEquals(file.sha256, native.sha256(File(reopened.directory(bundle), file.path).readBytes()))
                }
            }
        } finally { reopened.close() }
        assertFalse(committed.decodeToString().contains(endpoint))
        assertFalse(committed.decodeToString().contains("buildMaterial"))
        File(installRoot, "$phase.json").writeText(fields("phase" to phase, "installationId" to native.installationId(),
            "version" to installed.release.app.version, "packageId" to installed.cloud?.packageId, "test" to test,
            "previousPackageId" to old?.cloud?.packageId, "pointerSha256" to native.sha256(committed),
            "passed" to true).toString())
    }
}
