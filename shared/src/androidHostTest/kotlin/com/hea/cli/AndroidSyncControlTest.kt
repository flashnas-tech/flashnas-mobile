package com.hea.cli

import com.hea.cli.common.logging.LogEvent
import com.hea.cli.common.logging.LogLevel
import com.hea.cli.common.logging.Logger
import com.hea.cli.mobile.miniapp.AndroidSyncControl
import com.hea.cli.mobile.miniapp.AndroidSyncDirect
import com.hea.cli.mobile.miniapp.AndroidSyncRoot
import com.hea.cli.mobile.miniapp.SyncEngineConfiguration
import com.hea.cli.mobile.miniapp.SyncEngineSecurity
import java.io.InterruptedIOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class AndroidSyncControlTest {
    private val self = List(8) { "AAAAAAA" }.joinToString("-")
    private val remote = List(8) { "BBBBBBB" }.joinToString("-")
    private val lan = "tcp://192.168.12.4:22001"
    private val bridge = "tcp://127.0.0.1:23456"
    private val shared = AndroidSyncRoot("/storage/emulated/10/Pictures/Album", "photos")
    private fun enrollment(vararg addresses: String, id: String = "photos", server: String = remote) = buildJsonObject {
        put("folderId", id)
        put("serverDeviceId", server)
        put("addresses", JsonArray(addresses.map(::JsonPrimitive)))
    }

    private inner class Engine {
        var ms = 0L
        var current = true
        var config = buildJsonObject {
            put("devices", buildJsonArray {})
            put("folders", buildJsonArray {})
            put("options", buildJsonObject { put("globalAnnounceEnabled", true); put("relaysEnabled", true) })
            put("defaults", buildJsonObject { put("folder", buildJsonObject {}); put("device", buildJsonObject {}) })
        }
        var restart = buildJsonObject { put("requiresRestart", false) }
        var readFolder: (JsonObject) -> JsonObject = { it }
        var failAt: String? = null
        val events = mutableListOf<LogEvent>()
        val requests = mutableListOf<String>()
        val control = AndroidSyncControl(Logger("mobile.sync") { events.add(it) }, { method, path, body ->
            val key = "$method $path"
            requests += key
            if (failAt == key) {
                ms += 10_000
                throw InterruptedIOException("sensitive-marker $lan /storage/private")
            }
            ms += 7
            when (key) {
                "GET config" -> config
                "PUT config" -> { config = requireNotNull(body); buildJsonObject {} }
                "GET config/restart-required" -> restart
                "GET config/folders/photos" -> readFolder(folder())
                else -> error("unexpected request")
            }
        }, { check(current) }, { ms * 1_000_000 })

        fun folder(id: String = "photos") = config.getValue("folders").jsonArray.single {
            it.jsonObject["id"] == JsonPrimitive(id)
        }.jsonObject
        suspend fun apply(bound: JsonObject, root: AndroidSyncRoot = AndroidSyncRoot("/storage/private", null)) = control.update(root) {
            val updated = SyncEngineConfiguration.apply(it, bound, self, root.path, false, bridge)
            SyncEngineSecurity.harden(updated, "127.0.0.1:20333", "sensitive-marker")
        }
        fun addresses(server: String = remote) = config.getValue("devices").jsonArray.single {
            it.jsonObject["deviceID"] == JsonPrimitive(server)
        }.jsonObject.getValue("addresses").jsonArray.map { it.jsonPrimitive.content }
    }

    @Test fun restoredSharedFolderChangesOnlyPermissionsAndVerifiesOncePerWrite() = runTest {
        val engine = Engine()
        val defaults = buildJsonObject {
            put("folder", buildJsonObject {
                put("ignorePerms", false)
                put("modTimeWindowS", 0)
                put("maxConflicts", 10)
                put("fsWatcherEnabled", true)
            })
            put("device", buildJsonObject {})
        }
        engine.config = JsonObject(engine.config + ("defaults" to defaults))
        engine.apply(enrollment(lan, id = "notes"))
        val other = engine.folder("notes")
        // A prior client installed the same enrollment without a shared-storage policy.
        val bound = enrollment(lan)
        engine.apply(bound, AndroidSyncRoot(shared.path, null))
        val before = engine.folder()
        assertEquals(JsonPrimitive(false), before["ignorePerms"])
        assertTrue(engine.events.none { it.event == "sync.config_shared_verified" })
        engine.requests.clear()
        engine.apply(bound, shared)
        assertEquals(listOf("GET config", "PUT config", "GET config/restart-required", "GET config/folders/photos"), engine.requests)
        assertEquals(JsonObject(before + ("ignorePerms" to JsonPrimitive(true))), engine.folder())
        assertEquals(other, engine.folder("notes"))
        assertEquals(defaults, engine.config["defaults"])
        assertEquals(listOf(lan, bridge), engine.addresses())
        assertEquals(listOf("sync.config_verify", "sync.config_shared_verified"), engine.events.takeLast(2).map { it.event })
        assertTrue(engine.events.last().fields.isEmpty())
        for (privateValue in listOf(shared.path, "photos", remote, lan, "sensitive-marker")) {
            assertFalse(privateValue in engine.events.toString())
        }
        engine.requests.clear()
        engine.apply(bound, shared)
        assertEquals(listOf("GET config", "GET config/restart-required"), engine.requests)
        assertEquals(2, engine.events.count { it.event == "sync.config_shared_verified" })
        engine.apply(enrollment(lan, id = "private"))
        assertEquals(JsonPrimitive(false), engine.folder("private")["ignorePerms"])
        assertEquals(JsonPrimitive(true), engine.folder()["ignorePerms"])
        assertEquals(2, engine.events.count { it.event == "sync.config_shared_verified" })
    }

    @Test fun coldStartRebuildsPolicyWithoutChangingPauseOrReusingOldTrust() = runTest {
        val engine = Engine()
        // Startup restores only indexed paths, paused and with no authorized remote.
        val indexed = buildJsonObject {
            put("id", "photos"); put("path", shared.path); put("paused", true)
            put("devices", buildJsonArray {})
        }
        engine.config = JsonObject(engine.config + ("folders" to JsonArray(listOf(indexed))))
        engine.apply(enrollment(lan), shared)
        assertEquals(JsonPrimitive(true), engine.folder()["ignorePerms"])
        assertEquals(JsonPrimitive(false), engine.folder()["paused"])
        engine.control.pause("photos", self)
        assertEquals(JsonPrimitive(true), engine.folder()["paused"])
        assertEquals(JsonPrimitive(true), engine.folder()["ignorePerms"])
        assertEquals(JsonPrimitive(self), engine.folder().getValue("devices").jsonArray.single().jsonObject["deviceID"])
        assertFalse(remote in engine.config.toString())
        engine.apply(enrollment(lan), shared)
        assertEquals(JsonPrimitive(true), engine.folder()["ignorePerms"])
        assertEquals(2, engine.events.count { it.event == "sync.config_shared_verified" })
    }

    @Test fun memberChangesAndAddressRefreshRetainOnlyTheSelectedSharedPolicy() = runTest {
        val engine = Engine()
        val first = SyncEngineConfiguration.Member(enrollment(lan), bridge)
        val secondId = List(8) { "CCCCCCC" }.joinToString("-")
        val second = SyncEngineConfiguration.Member(enrollment("dynamic", server = secondId), null)
        for (members in listOf(listOf(first, second), listOf(second), listOf(first, second))) {
            engine.control.update(shared) {
                SyncEngineConfiguration.replaceMembers(it, "photos", self, shared.path, members)
            }
            val folder = engine.folder()
            assertEquals(JsonPrimitive(true), folder["ignorePerms"])
            val ids = folder.getValue("devices").jsonArray.map { it.jsonObject.getValue("deviceID") }
            assertEquals(listOf(JsonPrimitive(self)) + members.map { it.enrollment.getValue("serverDeviceId") }, ids)
            assertEquals("GET config/folders/photos", engine.requests.last())
            val refreshed = members.map { it.copy(bridge = bridge) }
            engine.control.update { SyncEngineConfiguration.refreshMemberAddresses(it, refreshed) }
            assertEquals(listOf("dynamic", bridge), engine.addresses(secondId))
            assertEquals(folder, engine.folder())
        }
        assertEquals(3, engine.events.count { it.event == "sync.config_shared_verified" })
    }

    @Test fun missingDuplicateOrMisdirectedProjectionCannotWriteThePolicy() = runTest {
        val target = buildJsonObject { put("id", "photos"); put("path", shared.path) }
        val wrong = JsonObject(target + ("path" to JsonPrimitive("/storage/private")))
        for (folders in listOf(emptyList(), listOf(wrong), listOf(target, target), listOf(target, wrong))) {
            val engine = Engine()
            assertFailsWith<IllegalStateException> {
                engine.control.update(shared) { JsonObject(it + ("folders" to JsonArray(folders))) }
            }
            assertEquals(listOf("GET config"), engine.requests)
            assertEquals("sync.config_project", engine.events.last().event)
            assertEquals("rejected", engine.events.last().fields["code"])
        }
    }

    @Test fun requireExactFolderAndBooleanPolicyFromTheLiveEngine() = runTest {
        for ((key, value) in listOf("id" to JsonPrimitive("notes"), "path" to JsonPrimitive("/elsewhere"),
            "ignorePerms" to JsonPrimitive("true"), "ignorePerms" to JsonPrimitive(false), "ignorePerms" to null)) {
            val engine = Engine()
            engine.readFolder = { if (value == null) JsonObject(it - key) else JsonObject(it + (key to value)) }
            assertFailsWith<IllegalStateException> { engine.apply(enrollment(lan), shared) }
            assertEquals("sync.config_verify", engine.events.last().event)
            assertEquals("rejected", engine.events.last().fields["code"])
            assertTrue(engine.events.none { it.event == "sync.config_shared_verified" })
            engine.control.pause("photos", self)
            assertEquals(JsonPrimitive(true), engine.folder()["paused"])
            assertFalse(remote in engine.config.toString())
        }
    }

    @Test fun lateOrInterruptedReadbackNeverConfirmsOrDisclosesASharedRoot() = runTest {
        val timeout = Engine()
        timeout.failAt = "GET config/folders/photos"
        assertFailsWith<InterruptedIOException> { timeout.apply(enrollment(lan), shared) }
        assertEquals("sync.config_verify", timeout.events.last().event)
        assertEquals("interrupted_io", timeout.events.last().fields["code"])
        val stale = Engine()
        stale.readFolder = { stale.current = false; it }
        assertFailsWith<IllegalStateException> { stale.apply(enrollment(lan), shared) }
        for (engine in listOf(timeout, stale)) {
            assertTrue(engine.events.none { it.event == "sync.config_shared_verified" })
            assertFalse(shared.path in engine.events.toString())
            assertFalse("sensitive-marker" in engine.events.toString())
        }
    }

    @Test fun applyAndFallbackKeepAuthenticatedHintsAndTransportPolicy() = runTest {
        val engine = Engine()
        val received = enrollment("dynamic", lan)
        val original = received.toString()
        val direct = assertNotNull(AndroidSyncDirect.from(received) { engine.ms * 1_000_000 })
        engine.apply(direct.project(received))
        assertEquals(listOf(lan, bridge), engine.addresses())
        assertEquals(listOf("GET config", "PUT config", "GET config/restart-required"), engine.requests)
        assertEquals(listOf("sync.config_read", "sync.config_project", "sync.config_write", "sync.config_verify"),
            engine.events.map { it.event })
        assertTrue(engine.events.all { it.level == LogLevel.INFO && it.fields["code"] == "ok" })
        assertEquals(JsonPrimitive(false), engine.config.getValue("gui").jsonObject["insecureAdminAccess"])
        val options = engine.config["options"]
        val folders = engine.config["folders"]
        direct.observe(false) { fail("premature fallback") }
        engine.ms += 7_999
        assertSame(direct, AndroidSyncDirect.from(enrollment("dynamic", lan, id = "notes"), direct))
        direct.observe(false) { fail("premature fallback") }
        engine.ms++
        direct.observe(false) {
            engine.control.update { SyncEngineConfiguration.refreshAddresses(it, listOf(received), bridge) }
        }
        assertEquals(listOf("dynamic", lan, bridge), engine.addresses())
        assertEquals(folders, engine.config["folders"])
        assertEquals(options, engine.config["options"])
        assertEquals(JsonPrimitive(true), options!!.jsonObject["globalAnnounceEnabled"])
        assertEquals(JsonPrimitive(true), options.jsonObject["relaysEnabled"])
        direct.observe(false) { fail("duplicate write") }
        assertEquals(2, engine.requests.count { it == "PUT config" })
        assertEquals(original, received.toString())
        assertSame(received, direct.project(received))
    }

    @Test fun onlyARecordedPrivateTcpHintDefersDiscovery() {
        for (address in listOf("tcp://10.0.0.4:1", "tcp://172.16.1.2:65535", "tcp://172.31.0.4:8", lan)) {
            val recorded = enrollment(address, "dynamic", "quic://example.invalid:22000")
            val direct = assertNotNull(AndroidSyncDirect.from(recorded))
            assertEquals(enrollment(address, "quic://example.invalid:22000"), direct.project(recorded))
        }
        for (invalid in listOf(bridge, "tcp://192.0.2.4:123", "tcp://172.32.0.2:2222", "tcp://172.15.2.3:4",
            "tcp://192.168.256.1:1", "tcp://10.02.3.4:1", "tcp://10.0.0.1:0", "tcp://10.0.0.1:65536",
            "tcp://10.0.0.1:01", "tcp://10.0.0.1", "$lan/", "$lan?x", "tcp://host:22000",
            "quic://10.0.0.1:22000", "tcp://10.0.0.1@host:1", "tcp://[::1]:22000")) {
            assertNull(AndroidSyncDirect.from(enrollment("dynamic", invalid)), invalid)
        }
        for (input in listOf(enrollment("dynamic"), enrollment(lan), enrollment(), buildJsonObject {})) {
            assertNull(AndroidSyncDirect.from(input))
        }
    }

    @Test fun reconnectionResetsTheWaitAndUnconfirmedFallbackIsRetried() = runTest {
        var now = 0L
        val received = enrollment("dynamic", lan)
        val direct = assertNotNull(AndroidSyncDirect.from(received) { now })
        direct.observe(false) { fail() }
        now += 9_000_000_000
        direct.observe(true) { fail() }
        direct.observe(false) { fail() }
        now += 7_999_000_000
        direct.observe(false) { fail() }
        now += 1_000_000
        assertFailsWith<InterruptedIOException> { direct.observe(false) { throw InterruptedIOException() } }
        assertEquals(enrollment(lan), direct.project(received))
        var writes = 0
        direct.observe(false) { writes++ }
        direct.observe(false) { writes++ }
        assertEquals(1, writes)
        val other = enrollment("dynamic", lan, server = List(8) { "CCCCCCC" }.joinToString("-"))
        assertNotSame(direct, AndroidSyncDirect.from(other, direct))
        assertFailsWith<IllegalStateException> { direct.project(other) }
        assertNotSame(direct, AndroidSyncDirect.from(enrollment("dynamic", "tcp://10.1.2.3:9"), direct))
        assertNotSame(direct, AndroidSyncDirect.from(received))
    }

    @Test fun timeoutsNameOnlyTheFailingStageAndNeverCarryParamsOrExceptionDetails() = runTest {
        for ((request, stage) in listOf("GET config" to "read", "PUT config" to "write",
            "GET config/restart-required" to "verify")) {
            val engine = Engine()
            engine.failAt = request
            assertFailsWith<InterruptedIOException> { engine.apply(enrollment(lan)) }
            assertEquals(request, engine.requests.last())
            val event = engine.events.single { it.level == LogLevel.WARN }
            assertEquals("sync.config_$stage", event.event)
            assertEquals(mapOf("code" to "interrupted_io", "elapsedMs" to "10000"), event.fields)
            assertTrue(engine.events.all { it.cause == null && it.fields.keys == setOf("code", "elapsedMs") })
            for (privateValue in listOf(remote, lan, "sensitive-marker", "/storage/private")) {
                assertFalse(privateValue in engine.events.toString())
            }
        }
    }

    @Test fun restartAndUnverifiedResponsesNeverCountAsAppliedEvenForAnIdenticalProjection() = runTest {
        for (value in listOf(JsonPrimitive(true), JsonPrimitive("false"), JsonNull, null)) {
            val engine = Engine()
            engine.restart = buildJsonObject { if (value != null) put("requiresRestart", value) }
            assertFailsWith<IllegalStateException> { engine.control.update { it } }
            assertEquals(listOf("GET config", "GET config/restart-required"), engine.requests)
            assertEquals("rejected", engine.events.last().fields["code"])
        }
    }

    @Test fun staleSessionAndCancellationCannotInstallPeerButRevocationStillRuns() = runTest {
        val engine = Engine()
        engine.apply(enrollment(lan))
        assertFailsWith<CancellationException> { engine.control.update { throw CancellationException("private") } }
        assertEquals("cancelled", engine.events.last().fields["code"])
        assertFailsWith<IllegalStateException> { engine.control.update { engine.current = false; buildJsonObject {} } }
        assertEquals(1, engine.requests.count { it == "PUT config" })
        engine.control.pause("photos", self)
        assertEquals(JsonPrimitive(true), engine.config["folders"]!!.jsonArray.single().jsonObject["paused"])
        assertEquals(JsonPrimitive(self), engine.config["devices"]!!.jsonArray.single().jsonObject["deviceID"])
        assertEquals(listOf("sync.config_pause_read", "sync.config_pause_write"), engine.events.takeLast(2).map { it.event })
        engine.failAt = "PUT config"
        assertFailsWith<InterruptedIOException> { engine.control.pause("photos", self) }
        assertEquals("sync.config_pause_write", engine.events.last().event)
        assertEquals("interrupted_io", engine.events.last().fields["code"])
    }
}
