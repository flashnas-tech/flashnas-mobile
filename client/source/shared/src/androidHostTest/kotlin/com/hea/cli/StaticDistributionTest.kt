package com.hea.cli

import com.hea.cli.mobile.app.AppState
import com.hea.cli.mobile.client.*
import com.hea.cli.mobile.miniapp.MiniRelease
import com.hea.cli.mobile.miniapp.MiniRepositoryUnavailable
import java.io.File
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.encoding.Base64
import kotlin.test.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assume.assumeTrue

/** Offline, using the production verifier. No installed credentials, NAS, or live release server. */
class StaticDistributionTest {
    private val r2 = "https://download.flashnas.tech/"
    private val vps = "https://cloud.flashnas.tech/"
    private val github = "https://raw.githubusercontent.com/flashnas-tech/flashnas-releases/main/"
    private val testPath = "manifests/test/android-arm64-v5.json"
    private val signer = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
    private val key = signer.public.encoded.takeLast(32).toByteArray()
    private val io = Memory()
    private val group = UpdateGroup(io.sha256(key), Base64.encode(key),
        listOf(UpdateSite("r2", true, r2), UpdateSite("vps", true, vps)))
    private val off = UpdateGroup(null, null, emptyList())
    private val policy = UpdatePolicy(1, "flashnas", 8000, off, group)
    private fun client(site: String = "auto", config: UpdatePolicy = policy, test: Boolean = true,
        current: suspend () -> Unit = {}) = ClientAppUpdates(NoCloud, null, test,
        StaticDistribution(config, io, test, site, current)) {}

    private class Memory : DistributionIO {
        val accepted = mutableMapOf<String, String>()
        val requests = mutableListOf<String>()
        var serve: (String) -> ByteArray = { error("Unexpected request") }
        override fun sha256(value: ByteArray) = MessageDigest.getInstance("SHA-256").digest(value).toHexString()
        override fun verify(key: ByteArray, message: ByteArray, signature: ByteArray) =
            verifyDistributionSignature(key, message, signature)
        override suspend fun read(key: String) = accepted[key]
        override suspend fun write(key: String, value: String) { accepted[key] = value }
        override suspend fun get(url: String, limit: Int, timeoutMs: Long, githubAsset: Boolean): ByteArray {
            requests += url
            if (url.contains("/manifests/")) {
                assertFalse(githubAsset)
                assertEquals(8000L, timeoutMs)
                assertEquals(MANIFEST_LIMIT, limit)
            }
            return serve(url)
        }
    }

    private object NoCloud : FeedbackPlatform {
        override fun material() = error("No Cloud material")
        override fun installationId() = error("No identity")
        override fun uuid() = error("No session")
        override fun now() = error("No RPC clock")
        override fun sha256(bytes: ByteArray) = error("No Cloud hash")
        override fun hmac(key: ByteArray, bytes: ByteArray) = error("No proof")
        override suspend fun exchange(url: String, method: String, proof: String, body: ByteArray) = error("No RPC")
        override suspend fun diagnosticLines() = error("No logs")
        override suspend fun load(key: String) = error("No feedback state")
        override suspend fun save(key: String, value: String) = error("No feedback state")
    }

    private fun signed(payload: String, pair: java.security.KeyPair = signer): ByteArray {
        val signature = Signature.getInstance("Ed25519").apply {
            initSign(pair.private)
            update("flashnas.distribution.v1\n$payload".encodeToByteArray())
        }.sign()
        return fields("payload" to payload, "algorithm" to "Ed25519", "keyId" to io.sha256(pair.public.encoded.takeLast(32).toByteArray()),
            "signature" to Base64.encode(signature)).toString().encodeToByteArray()
    }

    private fun payload(revision: Int = 1, label: String = "test"): String {
        val sha = "ab".repeat(32)
        // Whitespace and escape sequences must survive the outer envelope unchanged.
        return """{
            "productId":"flashnas", "schemaVersion":1, "kind":"manifest", "label":"$label",
            "revision":$revision,"scope":"android-arm64","target":"android-arm64","group":"app",
            "members":[{
               "productId":"flashnas","schemaVersion":1,"kind":"release","scope":"android-arm64",
               "target":"android-arm64","group":"app","unitKey":"application:android-client",
               "version":"4.4.8","tag":"android-v4.4.8","buildNumber":448,
               "nativeApplicationId":"tech.flashnas.client","embedded":{"access":"$sha"},
               "notes":"离线 \"FlashNAS\"\n更新","builtAt":"2026-12-15T00:00:00Z","requires":[],
               "minHostProtocol":1,"maxHostProtocol":1,"files":[{"name":"app.apk","sha256":"$sha","size":9}]
            }]
        }"""
    }

    @Test fun automaticStopsOnLatestAndFallsBackOnlyWhenUnavailable() = runTest {
        val original = signed(payload())
        io.serve = { original }
        assertNull(client().query("4.4.8"))
        assertEquals(listOf(r2 + testPath), io.requests)
        io.requests.clear()
        io.serve = { if (it.startsWith(r2)) throw SourceUnavailable() else original }
        val auto = client()
        val release = assertNotNull(auto.query("4.4.7"))
        assertEquals(listOf(r2 + testPath, vps + testPath), io.requests)
        assertEquals("vps", auto.resolvedSource)
        assertEquals("r2", auto.sourceAt(1))
        assertEquals(vps + "releases/app.apk", release.url)
        assertEquals(listOf(r2 + "releases/app.apk"), release.alternateUrls)
        assertEquals("离线 \"FlashNAS\"\n更新", release.description)
        io.requests.clear()
        assertTrue(assertNotNull(client("vps").query("4.4.7")).alternateUrls.isEmpty())
        assertEquals(listOf(vps + testPath), io.requests)
        io.requests.clear()
        assertEquals("source_unavailable", assertFailsWith<ClientException> { client("r2").query("4.4.7") }.code)
        assertEquals(listOf(r2 + testPath), io.requests)
    }

    @Test fun sharedReleaseRootAndSeparateSelections() {
        val site = group.sources.first()
        site.validate(false)
        site.validate(true)
        assertEquals(r2 + "releases/app.apk", site.asset("tag", "app.apk"))
        group.sources.forEach {
            assertFails { it.copy(root = it.root + "testing/v1/").validate(true) }
        }
        assertFails { UpdateSite("vps", true, r2).validate(true) }
    }

    @Test fun miniAppObjectsAreDistinctAcrossReleases() {
        val git = UpdateSite("github", true, github)
        for (tag in listOf("miniapp-access-v4.5.1", "miniapp-sync-v4.5.1")) {
            for (name in listOf("descriptor.json", "app.zip", "shared-ui.zip")) {
                for (site in group.sources) {
                    assertEquals("${site.root}releases/$tag-$name", site.asset(tag, name))
                }
                assertEquals("https://github.com/flashnas-tech/flashnas-releases/releases/download/$tag/$name",
                    git.asset(tag, name))
            }
        }
        for (site in group.sources + git) {
            assertFails { site.asset("bad/tag", "app.apk") }
            assertFails { site.asset("miniapp-access-v4.5.1", "../app.zip") }
        }
    }

    @Test fun sameArtifactUsesIndependentSignedLabelsOnOneRoot() = runTest {
        val mainSigner = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        val mainKey = mainSigner.public.encoded.takeLast(32).toByteArray()
        val main = UpdateGroup(io.sha256(mainKey), Base64.encode(mainKey), listOf(group.sources.first()))
        val config = policy.copy(main = main)
        val mainPath = r2 + "manifests/main/android-arm64.json"
        val testRelease = signed(payload(revision = 7))
        io.serve = { url -> when (url) {
            r2 + testPath -> testRelease
            mainPath -> signed(payload(label = "main"), mainSigner)
            else -> error("Unexpected URL $url")
        } }
        val testApk = assertNotNull(client(config = config).query("4.4.7"))
        val mainApk = assertNotNull(client(config = config, test = false).query("4.4.7"))
        assertEquals(testApk.url, mainApk.url)
        assertEquals(listOf(r2 + testPath, mainPath), io.requests)
        io.serve = { testRelease }
        assertFailsWith<ClientException> { client(config = config, test = false).query("4.4.7") }
        assertEquals(listOf(r2 + testPath, mainPath, mainPath), io.requests)
    }

    @Test fun labelAndManualChoiceCannotBorrowAnotherSource() = runTest {
        val main = group.copy(sources = listOf(UpdateSite("r2", true, "https://download.flashnas.tech/"),
            UpdateSite("github", true, github)))
        val config = policy.copy(main = main, test = off)
        val release = signed(payload(label = "main"))
        io.serve = { release }
        for (unavailable in listOf(client(test = false), client("github"), client("unknown"),
            client("vps", config, false))) {
            assertEquals("source_disabled", assertFailsWith<ClientException> { unavailable.query("4.4.7") }.code)
        }
        assertTrue(io.requests.isEmpty())
        val manual = client("github", config, false)
        val apk = assertNotNull(manual.query("4.4.7"))
        assertEquals(listOf(github + "manifests/main/android-arm64.json"), io.requests)
        assertEquals("https://github.com/flashnas-tech/flashnas-releases/releases/download/android-v4.4.8/app.apk", apk.url)
        assertTrue(apk.alternateUrls.isEmpty())
        io.serve = { throw SourceUnavailable() }
        assertEquals("source_unavailable", assertFailsWith<ClientException> { manual.query("4.4.7") }.code)
        assertEquals(2, io.requests.size)
        assertEquals(io.requests.first(), io.requests.last())
    }

    @Test fun malformedOrUntrustedManifestStopsImmediately() = runTest {
        val valid = payload()
        val original = signed(valid).decodeToString()
        val invalid = listOf(
            original.replace("离线", "改写").encodeToByteArray(),
            original.replace(group.keyId!!, "03".repeat(32)).encodeToByteArray(),
            signed(valid.replaceFirst("\"revision\":1", "\"revision\":2,\"revi\\u0073ion\":1")),
            signed(valid.replace("tech.flashnas.client", "other.invalid.client")),
            signed(valid.replace("android-arm64", "windows-x64")),
            signed(valid.replace("2026-12-15T00:00:00Z", "2026-12-15")),
            signed(valid.replace("app.apk", "../app.apk")),
            signed(valid.replace("\"requires\":[]", "\"requires\":[{}]")),
            signed(payload(label = "main")), signed(payload(0)), ByteArray(MANIFEST_LIMIT + 1)
        )
        for (bad in invalid) {
            io.serve = { bad }
            assertEquals("update_integrity", assertFailsWith<ClientException> { client().query("4.4.7") }.code)
        }
        assertEquals(List(invalid.size) { r2 + testPath }, io.requests)
        assertTrue(io.accepted.isEmpty())
    }

    @Test fun revisionSurvivesReopeningAndLateResponsesDoNotInstall() = runTest {
        val first = client()
        io.serve = { signed(payload()) }
        first.query("4.4.7")
        io.serve = { signed(payload().replace("离线", "同修订不同内容")) }
        assertEquals("update_integrity", assertFailsWith<ClientException> { client("vps").query("4.4.7") }.code)
        io.serve = { signed(payload(2)) }
        client("vps").query("4.4.7")
        assertEquals("operation_cancelled", assertFailsWith<ClientException> { first.checkCurrent() }.code)
        io.serve = { signed(payload()) }
        assertEquals("update_integrity", assertFailsWith<ClientException> { client().query("4.4.7") }.code)
        var current = true
        io.serve = { current = false; signed(payload(3)) }
        val pending = client { if (!current) throw ClientException("operation_cancelled") }
        assertEquals("operation_cancelled", assertFailsWith<ClientException> { pending.query("4.4.7") }.code)
        assertTrue(io.accepted.values.single().startsWith("2:"))
    }

    @Test fun leavingTestKeepsTheBundledMainSourcesWithoutCloudMaterial() {
        val policy = assertNotNull(UpdateOrigins.policy)
        assertNotNull(policy.main.publicKey)
        assertEquals(listOf("r2", "github"), UpdateOrigins.available(false))
        assertEquals(listOf("r2", "vps"), UpdateOrigins.available(true))
        val enabled = AppState(miniTestUpdates = false).selectingSource("github")
            .copy(miniTestUpdates = true).selectingSource("vps")
        assertEquals("vps", enabled.updateSource)
        assertEquals("github", enabled.copy(miniTestUpdates = false).updateSource)
        assertEquals("auto", UpdateOrigins.selected(false, "vps"))
    }

    @Test fun policyAndPerLabelPreferences() {
        assertEquals(policy, UpdatePolicy.parse(Json.encodeToString(policy)))
        for (bad in listOf(policy.copy(main = group), policy.copy(test = group.copy(sources = group.sources.reversed() + group.sources)),
            policy.copy(test = group.copy(sources = listOf(UpdateSite("github", true, github)))),
            policy.copy(test = group.copy(sources = listOf(UpdateSite("vps", true, null)))),
            policy.copy(test = group.copy(sources = listOf(UpdateSite("r2", true, "https://invalid.test/")))))) {
            assertFails { UpdatePolicy.parse(Json.encodeToString(bad)) }
        }
        if (UpdateOrigins.policy != null) {
            for (test in listOf(true, false)) {
                val sites = UpdateOrigins.available(test)
                assertTrue(sites.all { it == "r2" || it == if (test) "vps" else "github" })
                val initial = AppState(miniTestUpdates = test)
                assertFails { initial.selectingSource(if (test) "github" else "vps") }
                for (site in sites) {
                    val next = initial.selectingSource(site)
                    assertEquals(site, next.updateSource)
                    assertEquals("auto", next.copy(miniTestUpdates = !test).updateSource)
                    assertEquals(1L, next.sourceGeneration)
                    assertEquals("auto", next.selectingSource("auto").updateSource)
                }
            }
        }
    }

    @Test fun onlyExactResumeAndGithubRedirectAreAccepted() {
        val suffix = "bytes 4-8/9"
        assertEquals(0L, resumeOffset(4, 9, 200, emptyList(), 9))
        assertEquals(4L, resumeOffset(4, 9, 206, listOf(suffix), 5))
        assertFails { resumeOffset(4, 9, 206, emptyList(), 5) }
        assertFails { resumeOffset(4, 9, 206, listOf("bytes 0-8/9"), 9) }
        assertFails { resumeOffset(4, 9, 206, listOf("bytes 0-8/9", suffix), 5) }
        assertFails { resumeOffset(4, 9, 206, listOf(suffix), 4) }
        assertFails { resumeOffset(4, 9, 200, listOf(suffix), 5) }
        assertFails { resumeOffset(0, 9, 206, listOf("bytes 0-8/9"), 9) }
        val redirect = "https://release-assets.githubusercontent.com/object?temporary=1"
        assertEquals(redirect, githubAssetRedirect(redirect))
        for (bad in listOf(null, "http://release-assets.githubusercontent.com/object", redirect + "#unsafe",
            "https://release-assets.githubusercontent.com.other.example/object", "https://github.com/object"))
            assertFails { githubAssetRedirect(bad) }
    }

    /** Optional interop with independently signed, read-only CI samples. Never ship this pin. */
    @Test fun independentSignedSamplesIncludeAllThreeMiniObjects() = runTest {
        val directory = System.getenv("ORIGIN_FIXTURES")
        assumeTrue("Set ORIGIN_FIXTURES to a local CI fixture tree", !directory.isNullOrBlank())
        val root = File(requireNotNull(directory))
        val pin = uniqueObject(root.resolve("fixture-pin.json").readText())
        val config = policy.copy(test = group.copy(keyId = pin.text("keyId"), publicKey = pin.text("publicKey")))
        // Older offline samples use the original filename for the same signed scope.
        fun bytes(path: String): ByteArray {
            val file = root.resolve(path)
            if (path == testPath && !file.exists()) return root.resolve("manifests/test/android-arm64.json").readBytes()
            return file.readBytes()
        }
        io.serve = { bytes(it.removePrefix(r2)) }
        val app = client(config = config)
        val release = assertNotNull(app.query("4.4.7"))
        assertEquals("4.4.8", release.version)
        for (variant in listOf("conflict-1", "tampered")) {
            io.serve = { bytes("variants/android-$variant.json") }
            assertEquals("update_integrity", assertFailsWith<ClientException> { client(config = config).query("4.4.7") }.code)
        }
        io.serve = { bytes("variants/android-revision-2.json") }
        client(config = config).query("4.4.7")
        assertEquals("operation_cancelled", assertFailsWith<ClientException> { app.checkCurrent() }.code)
        io.serve = { bytes(it.removePrefix(r2)) }
        assertEquals("update_integrity", assertFailsWith<ClientException> { client(config = config).query("4.4.7") }.code)

        val directoryClient = ClientMiniUpdates(NoCloud, StaticDistribution(config, io, true, "auto") {})
        val entry = directoryClient.search("快捷访问").items.single()
        assertEquals("access", entry.id)
        assertEquals(entry, directoryClient.detail(entry.id))
        assertEquals(0L, directoryClient.search("not-a-result").total)
        assertNull(directoryClient.query(entry.id, null, entry.version))
        val plan = assertNotNull(directoryClient.query(entry.id, null))
        val noProof = MiniObjectTransport { _, _, _ -> error("No legacy download") }
        val descriptor = plan.read("access/descriptor.json", noProof)
        val mini = MiniRelease.parse(uniqueObject(descriptor.decodeToString()).text("payload"), entry.id)
        plan.validateRelease(mini)
        assertFails { plan.validateRelease(mini.copy(preview = true)) }
        val appPath = "access/1.0.0/bundle.zip"
        val uiPath = "shared-ui/1.0.0/bundle.zip"
        val prefix = "releases/miniapp-access-v1.0.0-"
        assertContentEquals(bytes(prefix + "app.zip"), plan.read(appPath, noProof))
        io.serve = { if (it.startsWith(r2)) throw SourceUnavailable() else bytes(it.removePrefix(vps)) }
        assertContentEquals(bytes(prefix + "shared-ui.zip"), plan.read(uiPath, noProof))
        assertEquals(listOf(r2, vps).map { it + prefix + "shared-ui.zip" }, io.requests.takeLast(2))
        io.serve = { throw SourceUnavailable() }
        assertFailsWith<MiniRepositoryUnavailable> { plan.read(uiPath, noProof) }
        val before = io.requests.size
        io.serve = { bytes(prefix + "app.zip").apply { this[0]++ } }
        assertEquals("update_integrity", assertFailsWith<ClientException> { plan.read(appPath, noProof) }.code)
        assertEquals(before + 1, io.requests.size)
        assertEquals(2, io.accepted.size)
        val archive = kotlin.io.path.createTempFile("mini-inventory", ".apk").toFile()
        try {
            ZipOutputStream(archive.outputStream()).use {
                it.putNextEntry(ZipEntry("assets/mini-apps/access/latest.json"))
                it.write(descriptor)
                it.closeEntry()
            }
            validateEmbeddedApk(archive, release.embedded)
            assertFails { validateEmbeddedApk(archive, mapOf("access" to "ab".repeat(32))) }
            assertFails { validateEmbeddedApk(archive, release.embedded + ("extra" to "cd".repeat(32))) }
        } finally { archive.delete() }
    }
}
