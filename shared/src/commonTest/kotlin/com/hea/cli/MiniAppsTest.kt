package com.hea.cli
import com.hea.cli.mobile.miniapp.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class MiniAppsTest {
    @Test fun preparationNamesUseOnlyTheConnectedFlashNasAndSelectedScope() = runTest {
        var selected = "account-1"
        var info = com.hea.cli.mobile.client.ClientServerInfo("device-id", "Laptop", "flashnas", "4.5.2", null,
            accessName = " Kitchen ", accessEnabled = true)
        fun bridge(id: String, local: Boolean = true) = MiniBridge(id, "account-1", { selected },
            MiniHost { _, _ -> error("presentation must be local") }, localServerName = local, preparationServer = { info })
        val request = """{"id":"read","operation":"presentation"}"""
        suspend fun name(bridge: MiniBridge) = Json.parseToJsonElement(bridge.handle(request))
            .jsonObject.getValue("result").jsonObject["preparationDeviceName"]?.jsonPrimitive?.content
        for (id in listOf("access", "download", "nvr", "sync")) assertEquals("Kitchen", name(bridge(id)))
        assertNull(name(bridge("management")))
        assertNull(name(bridge("download", false)))
        info = info.copy(accessEnabled = false)
        val download = bridge("download")
        assertEquals("Laptop", name(download))
        info = info.copy(displayName = info.deviceId)
        assertNull(name(download))
        selected = "account-2"
        assertTrue(download.handle(request).contains("session_closed"))
    }

    @Test fun deferredDownloadOnlyReadsStatusUntilTheBackendPasses() = runTest {
        var ready = false
        var calls = 0
        val host = deferredMiniHost(MiniHost { _, _ ->
            calls++
            buildJsonObject { put("installed", true); put("available", ready); put("state", if (ready) "running" else "stopped") }
        }, allowDownloadStatus = true) { ready }
        fun method(name: String) = buildJsonObject { put("method", name) }
        host.invoke("rpc", method("download.capability"))
        assertFailsWith<IllegalStateException> { host.invoke("rpc", method("download.prepare")) }
        assertFailsWith<IllegalStateException> { host.invoke("fs.list", buildJsonObject {}) }
        assertEquals(1, calls)
        ready = true
        host.invoke("rpc", method("remoteDownloader.query"))
        assertEquals(2, calls)
    }

    @Test fun clipboardIsLocalScopedAndNeverLogged() = runTest {
        var reads = 0
        var scope = "a"
        val events = mutableListOf<com.hea.cli.common.logging.LogEvent>()
        val text = "Demo-AbC-token\nline2"
        val bridge = MiniBridge("access", "a", { scope }, MiniHost { _, _ -> error("must_not_call_server") },
            diagnosticSink = com.hea.cli.common.logging.LogSink { events += it },
            readClipboardText = { reads++; text })
        assertEquals(0, reads)
        val request = """{"id":"paste","operation":"clipboard.readText","params":{}}"""
        assertEquals(text, Json.parseToJsonElement(bridge.handle(request)).jsonObject.getValue("result").jsonPrimitive.content)
        assertEquals(1, reads)
        assertFalse(events.toString().contains(text))
        scope = "b"
        assertTrue(bridge.handle(request).contains("session_closed"))
        assertEquals(1, reads)
        val other = MiniBridge("management", "a", { "a" }, MiniHost { _, _ -> JsonNull },
            readClipboardText = { reads++; text })
        assertTrue(other.handle(request).contains("capability_denied"))
        assertEquals(1, reads)
    }
    @Test fun clipboardEmptyFailureAndLateReplyStaySafe() = runTest {
        val request = """{"id":"paste","operation":"clipboard.readText"}"""
        val empty = MiniBridge("access", "a", { "a" }, MiniHost { _, _ -> JsonNull }, readClipboardText = { null })
        assertEquals("", Json.parseToJsonElement(empty.handle(request)).jsonObject.getValue("result").jsonPrimitive.content)
        val failed = MiniBridge("access", "a", { "a" }, MiniHost { _, _ -> JsonNull }, readClipboardText = { error("private-clipboard-value") })
        assertFalse(failed.handle(request).contains("private-clipboard-value"))
        val waiting = CompletableDeferred<String>()
        val late = MiniBridge("access", "a", { "a" }, MiniHost { _, _ -> JsonNull }, readClipboardText = { waiting.await() })
        val reply = async(start = CoroutineStart.UNDISPATCHED) { late.handle(request) }
        late.close(); waiting.complete("private-late-value")
        assertTrue(reply.await().contains("session_closed"))
        assertFalse(reply.await().contains("private-late-value"))
    }
    @Test fun presentationSerializesRealNasPlatformBeforeAnyBusinessCall() = runTest {
        var calls = 0
        val events = mutableListOf<com.hea.cli.common.logging.LogEvent>()
        val bridge = MiniBridge("management", "fixture", { "fixture" }, MiniHost { _, _ -> calls++; JsonNull },
            locale = { "zh" }, serverPlatform = { com.hea.cli.mobile.client.ClientServerPlatform("macos", "arm64") },
            diagnosticSink = com.hea.cli.common.logging.LogSink { events += it })
        val reply = Json.parseToJsonElement(bridge.handle("""{"id":"platform","operation":"presentation"}""")).jsonObject
        assertNull(reply["error"], reply.toString())
        val platform = reply.getValue("result").jsonObject.getValue("serverPlatform").jsonObject
        assertEquals("macos", platform.getValue("os").jsonPrimitive.content)
        assertEquals("arm64", platform.getValue("architecture").jsonPrimitive.content)
        assertEquals(0, calls)
        assertEquals(listOf("miniapp.bridge_started", "miniapp.bridge_completed"), events.map { it.event })
        assertTrue(events.all { it.fields["requestId"] == "platform" })
    }
    @Test fun failedPresentationLogsSafeTypeAndKeepsBusinessContentOut() = runTest {
        val events = mutableListOf<com.hea.cli.common.logging.LogEvent>()
        val bridge = MiniBridge("management", "fixture", { "fixture" }, MiniHost { _, _ -> JsonNull },
            serverPlatform = { throw IllegalStateException("private-token-and-user-path") },
            diagnosticSink = com.hea.cli.common.logging.LogSink { events += it })
        val reply = bridge.handle("""{"id":"failure","operation":"presentation"}""")
        assertTrue(reply.contains("operation_failed"))
        assertEquals("IllegalStateException", events.last().fields["type"])
        assertEquals("miniapp.bridge_failed", events.last().event)
        assertFalse(events.toString().contains("private-token-and-user-path"))
    }
    @Test fun presentationUsesHostLanguageWithoutBusinessCallsAndHonorsScope() = runTest {
        var scope="a"; var calls=0
        val bridge=MiniBridge("access","a",{scope},MiniHost{_,_->calls++;JsonNull},locale={"de"},localServerName=true)
        val result=Json.parseToJsonElement(bridge.handle("""{"id":"locale","operation":"presentation"}""")).jsonObject
        assertEquals("de",result["result"]!!.jsonObject["locale"]!!.jsonPrimitive.content)
        assertTrue(result["result"]!!.jsonObject["localServerName"]!!.jsonPrimitive.boolean)
        assertEquals(0,calls)
        scope="b"
        assertTrue(bridge.handle("""{"id":"closed","operation":"presentation"}""").contains("session_closed"))
    }
    private val bundle = MiniBundle("access", "1.0.0", listOf(MiniResource("index.html", "a".repeat(64), 1)))
    private val release = InstalledMiniApp(MiniRelease(bundle, bundle.copy(id="shared-ui"), 1, true), "payload")
    @Test fun localOpenNeverWaitsForCloudAndStillChecksBackend() = runTest {
        val store=Store(release,release).apply { invalid=true }
        var checks=0
        repeat(2) { assertEquals(release,MiniAppLoader(store){checks++}.open("access")) }
        assertEquals(0,store.queries);assertEquals(2,checks);assertTrue(store.calls.isEmpty())
        assertFailsWith<IllegalStateException>{MiniAppLoader(store){error("mini_backend_required")}.open("access")}
        assertEquals(0,store.queries)
    }
    @Test fun localSeedInstallsWithoutCloudButMissingResourcesQueryCloud() = runTest {
        val store=Store(null,release).apply { seed=release;invalid=true }
        assertEquals(release,MiniAppLoader(store).open("access"));assertEquals(0,store.queries)
        assertEquals(listOf("shared-ui","access","activate"),store.calls)
        val missing=Store(null,release)
        assertEquals(release,MiniAppLoader(missing).open("access"));assertEquals(1,missing.queries)
    }
    @Test fun newerSeedChecksBackendBeforeActivationWithoutRemoteQuery() = runTest {
        val seed=release.copy(release=release.release.copy(app=bundle.copy(version="1.1.0")))
        val store=Store(release,release).apply {this.seed=seed}
        assertFailsWith<IllegalStateException>{MiniAppLoader(store){error("mini_backend_required")}.open("access")}
        assertEquals(release,store.old);assertEquals(0,store.queries)
    }
    private class Store(var old: InstalledMiniApp?, var next: InstalledMiniApp): MiniPackagePlatform {
        val calls = mutableListOf<String>(); var offline = false; var failStage = false; var invalid = false; var seed: InstalledMiniApp? = null
        val sources = mutableListOf<MiniPackageSource>()
        var queries = 0
        override suspend fun bundled(id: String) = seed
        override suspend fun installed(id: String) = old
        override suspend fun latest(id: String): InstalledMiniApp { queries++; if(offline) throw MiniRepositoryUnavailable(); if(invalid) error("invalid_digest"); return next }
        override suspend fun stage(bundle: MiniBundle, source: MiniPackageSource) { sources += source; calls += bundle.id; if(failStage && bundle.id != "shared-ui") throw MiniRepositoryUnavailable() }
        override suspend fun activate(app: InstalledMiniApp) { calls += "activate"; old = app }
        override suspend fun stageFresh(app: InstalledMiniApp): InstalledMiniApp {
            calls += "fresh"
            if(failStage) throw MiniRepositoryUnavailable()
            return app.copy(storageRevision="fresh-generation")
        }
        override suspend fun discardFresh(app: InstalledMiniApp) { calls += "discard" }

    }
    @Test fun explicitRepairReplacesSameVersionConflictWithoutInstallingSeed() = runTest {
        val changed=release.copy(release=release.release.copy(app=bundle.copy(files=listOf(MiniResource("index.html","b".repeat(64),1)))))
        val store=Store(release,changed).apply {seed=release}
        val repaired=MiniAppLoader(store).redownload("access")
        assertEquals(changed.release,repaired.release)
        assertEquals("fresh-generation",repaired.storageRevision)
        assertEquals(listOf("fresh","activate"),store.calls)
        assertEquals(release,store.seed)
    }
    @Test fun repairOfflineDoesNotFallbackToBundledOrDeleteInstalled() = runTest {
        val store=Store(release,release).apply {seed=release;offline=true}
        assertFailsWith<MiniRepositoryUnavailable>{MiniAppLoader(store).redownload("access")}
        assertEquals(release,store.old);assertEquals(release,store.seed);assertTrue(store.calls.isEmpty())
    }
    @Test fun repairCannotDowngradeTestToOlderMain() = runTest {
        val newer=release.copy(release=release.release.copy(app=bundle.copy(version="1.1.0")))
        val store=Store(newer,release)
        assertFailsWith<IllegalArgumentException>{MiniAppLoader(store).redownload("access")}
        assertEquals(newer,store.old);assertTrue(store.calls.isEmpty())
    }
    @Test fun repairBackendFailureDiscardsOnlyUnpublishedGeneration() = runTest {
        val store=Store(release,release)
        assertFailsWith<IllegalStateException>{MiniAppLoader(store){error("mini_backend_required")}.redownload("access")}
        assertEquals(release,store.old);assertEquals(listOf("fresh","discard"),store.calls)
    }
    @Test fun repairStageFailureLeavesCurrentPointer() = runTest {
        val store=Store(release,release).apply {failStage=true}
        assertFailsWith<MiniRepositoryUnavailable>{MiniAppLoader(store).redownload("access")}
        assertEquals(release,store.old);assertFalse("activate" in store.calls)
    }
    @Test fun sameVersionKeepsResourcesAndReferenceAcrossTagAndIdChanges() = runTest {
        for (from in listOf(null, "main", "test")) {
            for (to in listOf("main", "test")) {
                val current = release.copy(
                    cloud = from?.let { MiniCloudReference("old-release", "a".repeat(64), it) },
                    storageRevision = "existing-generation")
                val remote = release.copy(cloud = MiniCloudReference("new-release", "b".repeat(64), to))
                val store = Store(current, remote)
                var checks = 0
                assertEquals(current, MiniAppLoader(store) { checks++ }.update("access"))
                assertEquals(current, store.old)
                assertEquals(1, checks)
                assertEquals(1, store.queries)
                assertTrue(store.calls.isEmpty())
                assertTrue(store.sources.isEmpty())
            }
        }
    }
    @Test fun backendFailureNeverActivatesPreparedFrontendAndRetryReusesOwnBackendCheck() = runTest {
        val next=release.copy(release=release.release.copy(app=bundle.copy(version="1.0.1")))
        val store=Store(release,next)
        assertFailsWith<IllegalStateException>{MiniAppLoader(store){error("mini_backend_required")}.update("access")}
        assertEquals(release,store.old);assertFalse("activate" in store.calls)
        var checks=0
        assertEquals(next,MiniAppLoader(store){checks++}.update("access"));assertEquals(1,checks)
    }
    @Test fun installsDependenciesBeforeAtomicActivation() = runTest {
        val store=Store(null,release); assertEquals(release,MiniAppLoader(store).update("access")); assertEquals(listOf("shared-ui","access","activate"),store.calls)
    }
    @Test fun offlineReturnsVerifiedInstalledVersionAndFirstUseFails() = runTest {
        val store=Store(release,release).apply{offline=true}; assertEquals(release,MiniAppLoader(store).update("access")); store.old=null
        assertFailsWith<MiniRepositoryUnavailable>{MiniAppLoader(store).update("access")}
    }
    @Test fun missingChannelCandidateStillChecksCurrentBackendWithoutDowngrading() = runTest {
        val installed=release.copy(cloud=MiniCloudReference("test-release","a".repeat(64),"test"))
        val store=Store(installed,release).apply{offline=true}
        var checks=0
        assertEquals(installed,MiniAppLoader(store){checks++}.update("access"))
        assertEquals(1,checks);assertEquals("test",store.old?.cloud?.label);assertTrue(store.calls.isEmpty())
        assertFailsWith<IllegalStateException>{MiniAppLoader(store){error("mini_backend_required")}.update("access")}
    }
    @Test fun interruptedUpdateKeepsPreviousVersion() = runTest {
        val next=release.copy(release=release.release.copy(app=bundle.copy(version="1.0.1")))
        val store=Store(release,next).apply{failStage=true}; assertEquals(release,MiniAppLoader(store).update("access")); assertFalse("activate" in store.calls)
    }
    @Test fun invalidSignaturesNeverActivate() = runTest {
        val store=Store(release,release).apply{invalid=true}; assertFailsWith<IllegalStateException>{MiniAppLoader(store).update("access")}; assertTrue(store.calls.isEmpty())
    }
    @Test fun bundledFirstUseWorksWithoutRepositoryAndUsesSameActivation() = runTest {
        val store = Store(null, release).apply { seed = release; offline = true }
        assertEquals(release, MiniAppLoader(store).update("access"))
        assertEquals(listOf("shared-ui", "access", "activate"), store.calls)
        assertEquals(listOf(MiniPackageSource.BUNDLED, MiniPackageSource.BUNDLED), store.sources)
    }
    @Test fun newerOnlineReleaseUsesSameStoreAndOlderSeedCannotDowngradeIt() = runTest {
        val newer = release.copy(release = release.release.copy(app = bundle.copy(version = "1.1.0")))
        val store = Store(null, newer).apply { seed = release }
        assertEquals(newer, MiniAppLoader(store).update("access"))
        assertEquals(listOf(MiniPackageSource.BUNDLED, MiniPackageSource.BUNDLED,
            MiniPackageSource.REPOSITORY, MiniPackageSource.REPOSITORY), store.sources)
        store.calls.clear(); store.next = release
        assertEquals(newer, MiniAppLoader(store).update("access"))
        assertTrue(store.calls.isEmpty())
    }
    @Test fun newerHostSeedUpgradesInstalledCopyAndFailedOnlineStageKeepsSeed() = runTest {
        val seed = release.copy(release = release.release.copy(app = bundle.copy(version = "1.0.2")))
        val remote = release.copy(release = release.release.copy(app = bundle.copy(version = "1.0.3")))
        val store = Store(release, seed).apply { this.seed = seed; offline = true }
        assertEquals(seed, MiniAppLoader(store).update("access"))
        store.offline = false; store.next = remote; store.failStage = true; store.calls.clear()
        assertEquals(seed, MiniAppLoader(store).update("access"))
        assertFalse("activate" in store.calls)
    }
    @Test fun conflictingSameVersionSeedDoesNotBlockNewerCloudRelease() = runTest {
        val seed = release.copy(release = release.release.copy(ui = release.release.ui.copy(
            files = listOf(MiniResource("theme.css", "b".repeat(64), 1)))))
        val newer = release.copy(release = release.release.copy(app = bundle.copy(version = "1.1.0")))
        val store = Store(release, newer).apply { this.seed = seed }
        assertEquals(newer, MiniAppLoader(store).update("access"))
        assertEquals(listOf(MiniPackageSource.REPOSITORY, MiniPackageSource.REPOSITORY), store.sources)
        assertEquals(listOf("shared-ui", "access", "activate"), store.calls)
        assertEquals(newer, store.old)
        assertEquals(1, store.queries)
    }
    @Test fun conflictingSameVersionSeedOfflineKeepsVerifiedCopyAndChecksBackend() = runTest {
        val seed = release.copy(release = release.release.copy(app = bundle.copy(
            files = listOf(MiniResource("index.html", "b".repeat(64), 1)))))
        val store = Store(release, release).apply { this.seed = seed; offline = true }
        var checks = 0
        assertEquals(release, MiniAppLoader(store) { checks++ }.update("access"))
        assertEquals(1, checks)
        assertEquals(1, store.queries)
        assertTrue(store.calls.isEmpty())
        assertFailsWith<IllegalStateException> {
            MiniAppLoader(store) { error("mini_backend_required") }.update("access")
        }
        assertEquals(release, store.old)
    }
    @Test fun ignoringSameVersionSeedDoesNotPermitConflictingCloudContents() = runTest {
        val changed = release.copy(release = release.release.copy(app = bundle.copy(
            files = listOf(MiniResource("index.html", "b".repeat(64), 1)))))
        val store = Store(release, changed).apply { seed = changed }
        val failure = assertFailsWith<IllegalArgumentException> { MiniAppLoader(store).update("access") }
        assertEquals("version_conflict", failure.message)
        assertEquals(1, store.queries)
        assertEquals(release, store.old)
        assertTrue(store.calls.isEmpty())
    }
    @Test fun sameVersionCannotSilentlyReplacePublishedContents() = runTest {
        val changed = release.copy(release = release.release.copy(app = bundle.copy(files = listOf(MiniResource("index.html", "b".repeat(64), 1)))))
        val store = Store(release, changed)
        assertFailsWith<IllegalArgumentException> { MiniAppLoader(store).update("access") }
        assertTrue(store.calls.isEmpty())
    }
    @Test fun repeatedSameVersionChecksDoNotRequireCloudReference() = runTest {
        val remote = release.copy(cloud = MiniCloudReference("published-a", "a".repeat(64)))
        val store = Store(release, remote)
        repeat(2) { assertEquals(release, MiniAppLoader(store).update("access")) }
        assertEquals(release, store.old)
        assertEquals(2, store.queries)
        assertTrue(store.calls.isEmpty())
    }
    @Test fun olderCloudReleaseDoesNotReplaceActiveReference() = runTest {
        val current = release.copy(release = release.release.copy(app = bundle.copy(version = "1.1.0")),
            cloud = MiniCloudReference("current", "a".repeat(64)))
        val store = Store(current, release.copy(cloud = MiniCloudReference("older", "b".repeat(64))))
        assertEquals(current, MiniAppLoader(store).update("access"))
        assertTrue(store.calls.isEmpty())
    }
    @Test fun pathsRejectTraversalAndEncodedPaths() {
        for(path in listOf("../x","/x","x/../../y","x//y","%2e%2e/x","x\\y")) assertFalse(safeMiniPath(path))
        assertTrue(safeMiniPath("icons/folder.svg"))
    }
    @Test fun bridgeRejectsUnlistedMethodsAndOldSessions() = runTest {
        var scope="a";var calls=0
        val bridge=MiniBridge("access","a",{scope},MiniHost{_,_->calls++;JsonNull})
        assertTrue(bridge.handle("""{"id":"a","operation":"rpc","params":{"method":"downloads.add"}}""").contains("capability_denied"))
        scope="b";assertTrue(bridge.handle("""{"id":"b","operation":"context"}""").contains("session_closed"));assertEquals(0,calls)
    }
    @Test fun duplicateRequestCannotRemoveOriginalReservation() = runTest {
        val wait=CompletableDeferred<Unit>();val started=CompletableDeferred<Unit>()
        val bridge=MiniBridge("access","a",{"a"},MiniHost{_,_->started.complete(Unit);wait.await();JsonNull})
        val raw="""{"id":"same","operation":"context"}"""
        val first=async{bridge.handle(raw)};started.await()
        repeat(2){assertTrue(bridge.handle(raw).contains("request_busy"))};wait.complete(Unit);assertTrue(first.await().contains("result"))
    }
}
