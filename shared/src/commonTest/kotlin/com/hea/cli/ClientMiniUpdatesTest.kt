package com.hea.cli

import com.hea.cli.mobile.client.*
import com.hea.cli.mobile.miniapp.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class ClientMiniUpdatesTest {
    private class Platform(private val os: String = "android") : FeedbackPlatform {
        var counter = 0
        var result = response()
        var directory = fields()
        var remoteError: String? = null
        val diagnosticEvents=mutableListOf<com.hea.cli.common.logging.LogEvent>()
        override fun recordDiagnostic(event:com.hea.cli.common.logging.LogEvent) {diagnosticEvents+=event}
        val failureCodes = mutableListOf<String>()
        override fun recordFailure(method: String, code: String) { failureCodes += code }
        var after: (String) -> Unit = {}
        val requests = mutableListOf<JsonObject>()
        override fun material() = fields("version" to "1.0.0", "keyId" to "app-key", "product" to "recalquera-flash",
            "platform" to os, "architecture" to "arm64", "buildMaterial" to "ab".repeat(32)).toString()
        override fun installationId() = "app-install"
        override fun uuid() = "request-${++counter}"
        override fun now() = 1000L
        override fun sha256(bytes: ByteArray) = if (bytes.contentEquals(byteArrayOf(1))) "cd".repeat(32) else "00".repeat(32)
        override fun hmac(key: ByteArray, bytes: ByteArray) = "ef".repeat(32)
        override suspend fun exchange(url: String, method: String, proof: String, body: ByteArray): String {
            assertEquals("http://localhost:61880/flash/api/rpc", url)
            assertEquals("POST", method)
            assertEquals("app-install", Json.parseToJsonElement(proof).jsonObject.text("deviceId"))
            val q = Json.parseToJsonElement(body.decodeToString()).jsonObject
            requests += q
            val reply = when(q.text("method")) {
                "device.register" -> fields("id" to "app-install", "clientKind" to "mobileHost", "product" to "recalquera-flash")
                "device.reportClient" -> fields()
                "catalog.checkUpdate" -> result
                "catalog.searchMiniApps", "catalog.getMiniApp" -> directory
                else -> error("unexpected method")
            }
            if(q.text("method")=="catalog.getMiniApp" && remoteError!=null)
                return fields("id" to q.text("id"),"error" to fields("code" to -32000,"data" to fields("reason" to remoteError))).toString()
            after(q.text("method"))
            return fields("id" to q.text("id"), "result" to reply).toString()
        }
        override suspend fun diagnosticLines() = emptyList<String>()
        override suspend fun load(key: String): String? = null
        override suspend fun save(key: String, value: String) = error("must not persist plan or URL")
    }
    @Test fun onlyUnavailableCandidatesPermitLocalReuse() {
        assertTrue(ClientException("feedback_cloud_failed", "NOT_FOUND").miniCandidateUnavailable())
        assertTrue(ClientException("feedback_cloud_failed", "UNAVAILABLE").miniCandidateUnavailable())
        for(reason in listOf("FORBIDDEN","UNAUTHORIZED","INVALID_PARAMS","CONFLICT","INTERNAL","-32000"))
            assertFalse(ClientException("feedback_cloud_failed",reason).miniCandidateUnavailable())
        assertFalse(ClientException("feedback_cloud_rejected", "NOT_FOUND").miniCandidateUnavailable())
    }
    @Test fun cloudBusinessReasonSurvivesGenericRpcCode() = runTest {
        val p=Platform()
        for(reason in listOf("NOT_FOUND","UNAVAILABLE","FORBIDDEN","UNAUTHORIZED","INVALID_PARAMS")) {
            p.remoteError=reason
            val error=assertFailsWith<ClientException>{client(p).detail("access")}
            assertEquals(reason,error.detail)
            assertEquals(reason,p.failureCodes.last())
            val failure=p.diagnosticEvents.last {it.event=="request.failed"}
            assertEquals("main",failure.fields["channel"])
            assertEquals(reason,failure.fields["code"])
            assertTrue(p.diagnosticEvents.any {it.event=="request.started" && it.fields["requestId"]==failure.fields["requestId"]})
            assertEquals(reason in setOf("NOT_FOUND","UNAVAILABLE"),error.miniCandidateUnavailable())
        }
    }
    private fun target() = RuntimeCloudEndpoint()
    private fun client(p: Platform, state: RuntimeCloudEndpoint = target()) = ClientMiniUpdates(p, state.capture("http://localhost:61880/flash/api/rpc"))
    private fun switch(state: RuntimeCloudEndpoint) = state.accept(ClientServerInfo("nas-b", "", "recalquera", "1", null, "http://localhost:61881/flash/api/rpc"))

    private fun directoryEntry() = Json.parseToJsonElement("""{"id":"download","releaseId":"release-download","version":"1.0.0","label":"main","metadata":{"name":"Downloads","names":{"zh":"远程下载"},"icon":"download","description":"Downloads","descriptions":{"en":"Downloads","zh":"下载到NAS","zh-Hant":"下載到NAS"},"keywords":["download"],"discoverable":true,"serverApiVersion":1,"modules":[{"moduleId":"remote-downloader","minVersion":"1.0.0","apiVersion":1}]}}""").jsonObject
    @Test fun directoryUsesAppIdentityLocalPreferenceAndPaging() = runTest {
        val p = Platform()
        val entry = directoryEntry()
        p.directory = fields("items" to JsonArray(listOf(entry)), "total" to 2)
        val page = client(p).search("下载", 2, 1)
        assertEquals(2, page.total)
        assertEquals("远程下载", page.items.single().metadata.displayName("zh-Hans"))
        assertEquals("下载到NAS", page.items.single().metadata.displayDescription("zh-Hans"))
        assertEquals("下載到NAS", page.items.single().metadata.displayDescription("zh-TW"))
        assertEquals("remote-downloader", page.items.single().metadata.modules.single().moduleId)
        assertEquals(fields("query" to "下载", "page" to 2, "perPage" to 1, "test" to false, "hostProtocol" to 1),p.requests.last().obj("params"))
        p.directory = entry
        assertEquals("release-download", client(p).detail("download").releaseId)
        assertFailsWith<ClientException> { client(p).detail("nvr") }
        assertFailsWith<ClientException> { client(p).search("", 0) }
    }
    @Test fun directoryRejectsWrongLabelHiddenEntryAndCrossCloudReply() = runTest {
        val p = Platform()
        p.directory = fields("items" to JsonArray(listOf(directoryEntry().change("label", JsonPrimitive("test")))), "total" to 1)
        assertFailsWith<ClientException> { client(p).search("") }
        val hidden = directoryEntry().change("metadata",directoryEntry().obj("metadata").change("discoverable",JsonPrimitive(false)))
        p.directory = hidden
        assertFailsWith<ClientException> { client(p).detail("download") }
        p.directory = directoryEntry()
        val state = target()
        p.after = { if(it == "catalog.getMiniApp") switch(state) }
        assertFailsWith<ClientException> { client(p,state).detail("download") }
    }
    @Test fun verifiedBackendMetadataUsesDeclarationsAndRejectsExtraUrls() {
        val metadata = directoryEntry().obj("metadata")
        assertEquals(1, MiniCatalogMetadata.parse("download",metadata).modules.single().apiVersion)
        assertEquals("remote-downloader", MiniCatalogMetadata.parse("future-app",metadata).modules.single().moduleId)
        assertFailsWith<IllegalArgumentException> { MiniCatalogMetadata.parse("download",metadata.change("url",JsonPrimitive("https://example.invalid/package.zip"))) }
    }

    @Test fun nonDefaultAppsAreHiddenAndCannotBeRequestedDirectly() = runTest {
        val p = Platform()
        val entry = directoryEntry().change("id", JsonPrimitive("future-app"))
        p.directory = fields("items" to JsonArray(listOf(entry, directoryEntry())), "total" to 2)
        val page = client(p).search("Downloads")
        assertEquals(listOf("download"), page.items.map { it.id })
        assertEquals(1L, page.total)
        val requests = p.requests.size
        assertFailsWith<ClientException> { client(p).detail("future-app") }
        assertFailsWith<ClientException> { client(p).query("future-app", null) }
        assertEquals(requests, p.requests.size)
    }

    @Test fun signedQueryUsesOwnInstallationAndExactCurrentPackage() = runTest {
        val p = Platform()
        val plan = assertNotNull(client(p).query("access", "previous-package"))
        assertEquals(listOf("device.register", "device.reportClient", "catalog.checkUpdate"), p.requests.map { it.text("method") })
        assertEquals(fields("kind" to "miniApp", "componentId" to "access", "currentPackageId" to "previous-package", "currentVersion" to null, "hostProtocol" to 1, "test" to false), p.requests.last().obj("params"))
        assertEquals("release-main", plan.packageId)
        assertEquals(3, plan.objects.size)
        val bytes = plan.read("access/1.0.0/bundle.zip") { url, limit, proof ->
            assertEquals("http://localhost:61880/flash/packages/release-main/objects/0", url)
            assertEquals(1, limit)
            assertEquals("app-key", Json.parseToJsonElement(proof).jsonObject.text("keyId"))
            byteArrayOf(1)
        }
        assertContentEquals(byteArrayOf(1), bytes)
        val r = MiniRelease(MiniBundle("access", "1.0.0", emptyList()), MiniBundle("shared-ui", "2.0.0", emptyList()), 1, false)
        assertFailsWith<ClientException> { plan.validateRelease(r) }
        val catalog=MiniCatalogMetadata("Access",emptyMap(),"access","",emptyList(),true,1,emptyList())
        plan.validateRelease(r.copy(catalog=catalog))
        assertFailsWith<ClientException> { plan.validateRelease(r.copy(ui = r.ui.copy(version = "2.0.1"))) }
        assertFailsWith<ClientException> { plan.validateRelease(r.copy(app = r.app.copy(id = "download"))) }
    }
    @Test fun installedMiniVersionIsIndependentOfAppMaterialAndHistoricalId() = runTest {
        for (os in listOf("android", "ios")) {
            val p = Platform(os)
            val updates = client(p)
            assertNotNull(updates.query("access", null, currentVersion = "2.0.0"))
            assertEquals(JsonPrimitive("2.0.0"), p.requests.last().obj("params")["currentVersion"])
            assertEquals(JsonNull, p.requests.last().obj("params")["currentPackageId"])
            // Repair deliberately requests the selected candidate without version filtering.
            assertNotNull(updates.query("access", null))
            assertEquals(JsonNull, p.requests.last().obj("params")["currentVersion"])
            val count = p.requests.size
            assertFailsWith<ClientException> { updates.query("access", null, currentVersion = "invalid") }
            assertEquals(count, p.requests.size)
        }
    }
    @Test fun noCandidateKeepsActualVersionAndSelectedTagInQuery() = runTest {
        for (os in listOf("android", "ios")) {
            for (test in listOf(false, true)) {
                val p = Platform(os)
                p.result = fields("assignment" to if (test) "test" else "stable",
                    "recommendation" to JsonNull, "downloadUrl" to JsonNull, "objects" to JsonArray(emptyList()))
                val updates = ClientMiniUpdates(p, target().capture("http://localhost:61880/flash/api/rpc"), testUpdates = test)
                assertNull(updates.query("access", null, currentVersion = "3.0.7"))
                val queries = p.requests.filter { it.text("method") == "catalog.checkUpdate" }
                assertEquals(1, queries.size)
                val params = queries.single().obj("params")
                assertEquals(JsonPrimitive("3.0.7"), params["currentVersion"])
                assertEquals(JsonNull, params["currentPackageId"])
                assertEquals(JsonPrimitive(test), params["test"])
            }
        }
    }
    @Test fun localTestPreferenceIsSignedAndWrongAssignmentRejected() = runTest {
        val p = Platform()
        p.result = p.result.change("assignment", JsonPrimitive("test")).change("recommendation", p.result.obj("recommendation").change("label", JsonPrimitive("test")))
        assertFailsWith<ClientException> { client(p).query("access", null) }
        assertNotNull(ClientMiniUpdates(p, target().capture("http://localhost:61880/flash/api/rpc"), testUpdates = true).query("access", null))
        assertEquals(JsonPrimitive(true), p.requests.last().obj("params")["test"])
    }
    @Test fun changedPreferenceInvalidatesInFlightPlan() = runTest {
        val p = Platform()
        var test = false
        val updates = ClientMiniUpdates(p, target().capture("http://localhost:61880/flash/api/rpc"), testUpdates = false) {
            if (test) throw ClientException("operation_cancelled")
        }
        val plan = assertNotNull(updates.query("access", null))
        test = true
        assertFailsWith<ClientException> { plan.checkCurrent() }
        assertFailsWith<ClientException> { updates.query("access", null) }
    }
    @Test fun signedDownloadRejectsForeignOriginAndUsesFreshNonce() = runTest {
        val p = Platform()
        val plan = assertNotNull(client(p).query("access", null))
        val nonces = mutableSetOf<String>()
        repeat(2) { plan.read("access/descriptor.json") { _, _, proof ->
            assertTrue(nonces.add(Json.parseToJsonElement(proof).jsonObject.text("nonce")))
            byteArrayOf(1)
        } }
        p.result = p.result.change("objects", JsonArray(p.result.rows("objects").map {
            it.change("url", JsonPrimitive("http://elsewhere/flash/packages/release-main/objects/0"))
        }))
        val foreign = assertNotNull(client(p).query("access", null))
        assertFailsWith<ClientException> { foreign.read("access/descriptor.json") { _, _, _ -> error("credentials must not leave Cloud") } }
    }
    @Test fun noRecommendationMustNotSmuggleObjects() = runTest {
        val p = Platform()
        p.result = fields("assignment" to "stable", "recommendation" to null, "downloadUrl" to null, "objects" to JsonArray(emptyList()), "reason" to "paused")
        assertNull(client(p).query("access", null))
        p.result = p.result.change("objects", response().getValue("objects"))
        assertFailsWith<ClientException> { client(p).query("access", null) }
    }
    @Test fun wrongIdentityStateVersionAndPrimaryFactsAreRejected() = runTest {
        for ((key, value) in listOf("product" to "other", "platform" to "ios", "architecture" to "x64", "componentId" to "nvr",
            "kind" to "component", "label" to "test", "state" to "withdrawn", "version" to "../x", "sha256" to "00".repeat(32))) {
            val p = Platform()
            p.result = p.result.change("recommendation", p.result.obj("recommendation").change(key, JsonPrimitive(value)))
            assertFailsWith<ClientException>(key) { client(p).query("access", null) }
        }
        for ((key, value) in listOf("sizeBytes" to 2, "minHostProtocol" to 2, "maxHostProtocol" to 0)) {
            val p = Platform()
            p.result = p.result.change("recommendation", p.result.obj("recommendation").change(key, JsonPrimitive(value)))
            assertFailsWith<ClientException>(key) { client(p).query("access", null) }
        }
    }
    @Test fun missingDuplicateUnsafeOrUnboundedObjectsAreRejected() = runTest {
        val original = response().rows("objects")
        val badSets = listOf(original.dropLast(1), original + original.last(), listOf(original[0],original[0],original[2])) +
            listOf("file:///etc/passwd", "https://user:password@host/a", "https://host/a#fragment", "https://host/has space", "https://host\\evil/a", "https://%40host/a").map { url -> original.mapIndexed { i, o -> if (i == 0) o.change("url", JsonPrimitive(url)) else o } } +
            listOf("sizeBytes" to JsonPrimitive(0), "sizeBytes" to JsonPrimitive(16_777_217), "sizeBytes" to JsonPrimitive(131_073), "name" to JsonPrimitive("../descriptor.json"), "sha256" to JsonPrimitive("bad")).map { (key, value) -> original.mapIndexed { i, o -> if (i == 0) o.change(key, value) else o } }
        for (rows in badSets) {
            val p = Platform(); p.result = p.result.change("objects", JsonArray(rows))
            assertFailsWith<ClientException> { client(p).query("access", null) }
        }
    }
    @Test fun wrongDownloadBytesOrLengthAreRejected() = runTest {
        val plan = assertNotNull(client(Platform()).query("access", null))
        for (objectInfo in plan.objects) {
            assertFailsWith<ClientException> { plan.read(objectInfo.name) { _, _, _ -> byteArrayOf(2) } }
            assertFailsWith<ClientException> { plan.read(objectInfo.name) { _, _, _ -> byteArrayOf(1, 1) } }
        }
        assertFailsWith<ClientException> { plan.read("other") { _, _, _ -> error("must not download") } }
    }
    @Test fun cancelledDownloadCannotReturnVerifiedBytes() = runTest {
        val plan = assertNotNull(client(Platform()).query("access", null))
        val job = kotlinx.coroutines.Job()
        assertFailsWith<kotlinx.coroutines.CancellationException> {
            kotlinx.coroutines.withContext(job) {
                plan.read("access/descriptor.json") { _, _, _ -> job.cancel(); byteArrayOf(1) }
            }
        }
    }
    @Test fun cloudSwitchRejectsLateQueryAndDownloads() = runTest {
        val state = target(); val p = Platform()
        p.after = { if (it == "catalog.checkUpdate") switch(state) }
        assertFailsWith<ClientException> { client(p, state).query("access", null) }
        val other = target(); val plan = assertNotNull(client(Platform(), other).query("access", null))
        assertFailsWith<ClientException> { plan.read("access/descriptor.json") { _, _, _ -> switch(other); byteArrayOf(1) } }
        assertFailsWith<ClientException> { plan.read("access/descriptor.json") { _, _, _ -> error("must not download after switch") } }
    }
    @Test fun oneMiniPackageWorksWithAndroidAndIosMaterials() = runTest {
        val android = assertNotNull(client(Platform("android")).query("access", null))
        val ios = assertNotNull(client(Platform("ios")).query("access", null))
        assertEquals(android.packageId, ios.packageId)
        assertEquals(android.objects, ios.objects)
    }

    companion object {
        private fun JsonObject.change(key: String, value: JsonElement) = JsonObject(this + (key to value))
        private fun response(): JsonObject {
            val names = listOf("access/descriptor.json", "access/1.0.0/bundle.zip", "shared-ui/2.0.0/bundle.zip")
            return fields("assignment" to "stable", "recommendation" to fields("id" to "release-main", "kind" to "miniApp",
                "componentId" to "access", "product" to "recalquera-flash", "platform" to "any", "architecture" to "any",
                "version" to "1.0.0", "label" to "main", "state" to "published", "sha256" to "cd".repeat(32), "sizeBytes" to 1,
                "minHostProtocol" to 1, "maxHostProtocol" to 1), "downloadUrl" to "http://localhost:61880/flash/packages/release-main",
                "objects" to JsonArray(names.map { fields("name" to it, "url" to "http://localhost:61880/flash/packages/release-main/objects/0", "sha256" to "cd".repeat(32), "sizeBytes" to 1) }))
        }
    }
}
