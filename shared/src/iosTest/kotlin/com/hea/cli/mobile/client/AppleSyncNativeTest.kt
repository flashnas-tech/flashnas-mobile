@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hea.cli.mobile.client

import com.hea.cli.common.scope.*
import com.hea.cli.mobile.app.IosPlatformStorage
import com.hea.cli.mobile.miniapp.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import platform.Foundation.*
import kotlin.test.*

class AppleSyncNativeTest {
    private val own = List(8) { "AAAAAAA" }.joinToString("-")
    private val peer = List(8) { "BBBBBBB" }.joinToString("-")
    private inner class Engine(private val whenClosed: () -> Unit) : AppleSyncEngine {
        override val deviceId = own
        var closed = false
        var config = buildJsonObject {
            put("defaults", buildJsonObject { put("folder", buildJsonObject {}); put("device", buildJsonObject {}) })
            put("folders", JsonArray(emptyList())); put("devices", JsonArray(emptyList()))
        }
        override suspend fun request(method: String, path: String, query: Map<String, String>, body: JsonObject?): JsonObject {
            check(!closed)
            return when (path) {
                "config" -> if (method == "GET") config else { config = body!!; buildJsonObject {} }
                "config/restart-required" -> buildJsonObject { put("requiresRestart", false) }
                "system/connections" -> buildJsonObject { put("connections", buildJsonObject {}) }
                "db/status" -> buildJsonObject { put("state", "idle"); put("needTotalItems", 3) }
                else -> buildJsonObject {}
            }
        }
        override suspend fun close() { if (!closed) { whenClosed(); closed = true } }
    }
    private inner class Fixture {
        val storage = IosPlatformStorage("sync-adapter-${uuid()}").also { it.prepare() }
        val log = IosDiagnosticLogs(storage, IosConsoleOutput { _, _ -> })
        val scope = AccountScope(ServerIdentity("nas"), "user")
        val shared = NSURL.fileURLWithPath(storage.temporary).URLByResolvingSymlinksInPath!!.path!! + "/directories"
        var permitted = true; var active = 0; var chosen: NSURL? = null
        val grants = AppleSyncDirectoryGrants(storage.durable, "nas/user", { active++; true }, { active-- })
        var engines = mutableListOf<Engine>()
        val interaction = object : AppleSyncInteraction {
            override suspend fun directory() = chosen
            override suspend fun importFile(root: String, checkCurrent: () -> Unit) = false
            override suspend fun exportFile(path: String, checkCurrent: () -> Unit) = false
        }
        fun native(factory: (suspend (String) -> AppleSyncEngine)? = null) = AppleSyncNative(scope, storage.durable,
            interaction, { check(permitted) { "session_closed" } }, log, grants = grants,
            engineFactory = factory ?: { Engine { assertTrue(active > 0, "grant outlives engine") }.also { engines += it } }, available = true)
        suspend fun bind(native: AppleSyncNative, id: String) {
            AppleIO.mkdir("$shared/$id"); chosen = NSURL.fileURLWithPath("$shared/$id")
            native.select(id)
            val result = native.directories("", 1, true)
            native.setLocation(result.getValue("path").jsonPrimitive.content, false)
        }
        fun enrollment(id: String) = buildJsonObject {
            put("folderId", id); put("serverDeviceId", peer); put("enrollmentId", "enrollment-$id")
            put("addresses", JsonArray(listOf(JsonPrimitive("tcp://192.0.2.1:22000"))))
        }
        suspend fun joined(native: AppleSyncNative, id: String) {
            bind(native, id); native.start(); native.save(buildJsonObject { put("enrollment", enrollment(id)); put("paused", false) }); native.apply(enrollment(id), false)
        }
        fun clean() { AppleIO.remove(storage.durable); AppleIO.remove(storage.temporary); AppleIO.remove(storage.cache) }
    }
    private suspend fun isolated(block: suspend (Fixture) -> Unit) {
        val fixture = Fixture()
        try { block(fixture) } finally { fixture.clean() }
    }

    @Test fun twoFoldersShareEnginePauseIndependentlyAndReleaseAfterStop() = runBlocking {
        isolated { f ->
            val native = f.native()
            try {
                f.joined(native, "a"); f.joined(native, "b")
                assertEquals(1, f.engines.size); assertEquals(2, f.active)
                native.select("a"); native.stop()
                assertFalse(f.engines.single().closed)
                assertTrue(f.engines.single().config.getValue("devices").jsonArray.any { it.jsonObject["deviceID"]?.jsonPrimitive?.content == peer })
                native.select("b"); assertEquals("waiting", native.status()["state"]?.jsonPrimitive?.content)
                native.stop(); assertTrue(f.engines.single().closed); assertEquals(0, f.active)
                assertTrue(AppleIO.regular("${f.shared}/a/.stfolder/flashnas-root"))
                assertTrue(AppleIO.regular("${f.shared}/b/.stfolder/flashnas-root"))
                assertEquals(setOf("a", "b"), native.folders().toSet())
            } finally { native.shutdown() }
        }
    }

    @Test fun creatingAChildRequiresASeparateChoiceAndNeverBindsTheParent() = runBlocking {
        isolated { f ->
            val native = f.native()
            try {
                native.select("first")
                AppleIO.mkdir(f.shared)
                f.chosen = NSURL.fileURLWithPath(f.shared)
                suspend fun pick() = native.creationParent("", 1, true).getValue("parentTicket").jsonPrimitive.content
                val first = pick()
                assertEquals(0, f.active)
                assertFails { native.setLocation(first, false) }
                val ticket = pick()
                assertFails { native.createDirectory(first, "Stale") }
                native.select("second")
                assertFails { native.createDirectory(ticket, "Wrong") }
                native.select("first")
                val child = native.createDirectory(ticket, "Work")
                assertEquals("Work", child.getValue("pathLabel").jsonPrimitive.content)
                assertEquals(0, f.active)
                assertNull(f.grants.boundPath("first"))
                assertFails { native.createDirectory(ticket, "Replay") }
                assertFails { native.setLocation(f.shared, true) }
                native.setLocation(child.getValue("path").jsonPrimitive.content, false)
                assertEquals(f.shared + "/Work", f.grants.boundPath("first"))
                assertFails { pick() }
                assertEquals(0, f.active)
            } finally { native.shutdown() }
        }
    }

    @Test fun cancelledChoiceAndArbitraryPathNeverBind() = runBlocking {
        isolated { f ->
            val native = f.native()
            try {
                native.select("a")
                assertTrue(native.directories("", 1, true).getValue("cancelled").jsonPrimitive.boolean)
                assertFailsWith<IllegalStateException> { native.setLocation("/arbitrary", true) }
                assertFalse(native.location().getValue("locationBound").jsonPrimitive.boolean)
                assertTrue(f.engines.isEmpty()); assertEquals(0, f.active)
            } finally { native.shutdown() }
        }
    }

    @Test fun recoveredMarkerRequiresTheActualPickerAndRecheck() = runBlocking {
        isolated { f ->
            val native = f.native()
            val path = "${f.shared}/notes"
            val marker = uuid()
            AppleIO.mkdir("$path/.stfolder")
            val file = "$path/.stfolder/flashnas-root"
            assertTrue(marker.encodeToByteArray().data().writeToFile(file, true))
            val url = NSURL.fileURLWithPath(path)
            try {
                native.select("notes")
                assertFails { native.directories(path, 1, false) }
                val lease = f.grants.selected(url)
                val identity = try { f.grants.inspect(lease).first } finally { lease.close() }
                native.rememberMarker(url, identity, marker)
                val result = native.directories(path, 1, false)
                assertEquals(JsonPrimitive(marker), result["previousMarker"])
                assertFalse("sharedTicket" in result)
                assertFails { native.setLocation(path, true) }
                assertFails { native.setLocation(path, true, uuid()) }
                native.resetPicker()
                assertFails { native.setLocation(path, false, marker) }
                f.chosen = url
                native.directories("", 1, true)
                native.setLocation(path, false, marker)
                native.start()
                assertEquals(marker, AppleSyncRoot.previousMarker(path))
                assertNull(f.grants.member("notes"))
            } finally { native.shutdown() }
            assertEquals(0, f.active)
        }
    }

    @Test fun cancellingReplacementRetainsPreviousAuthorizedCandidate() = runBlocking {
        isolated { f ->
            val native = f.native()
            try {
                val path = "${f.shared}/个人 笔记"; AppleIO.mkdir(path)
                native.select("a"); f.chosen = NSURL.fileURLWithPath(path)
                val choice = native.directories("", 1, true)
                assertEquals("个人 笔记", choice.getValue("pathLabel").jsonPrimitive.content)
                assertEquals(path, choice.getValue("path").jsonPrimitive.content)
                assertEquals(0, f.active)
                f.chosen = null
                assertTrue(native.directories("", 1, true).getValue("cancelled").jsonPrimitive.boolean)
                assertEquals(0, f.active)
                native.setLocation(path, false)
                assertTrue(native.location().getValue("locationBound").jsonPrimitive.boolean)
                assertEquals("个人 笔记", native.location().getValue("localPathLabel").jsonPrimitive.content)
                assertEquals(0, f.active)
            } finally { native.shutdown() }
            val restored = f.native()
            try {
                restored.select("a")
                assertEquals("个人 笔记", restored.location().getValue("localPathLabel").jsonPrimitive.content)
                assertEquals("${f.shared}/个人 笔记", restored.location().getValue("localPath").jsonPrimitive.content)
            } finally { restored.shutdown() }
        }
    }

    @Test fun lostMarkerStopsAllFoldersButKeepsStateAndFiles() = runBlocking {
        isolated { f ->
            val native = f.native()
            try {
                f.joined(native, "a"); f.joined(native, "b")
                val before = native.saved()
                AppleIO.remove("${f.shared}/b/.stfolder/flashnas-root")
                assertEquals("rootUnavailable", native.status()["state"]?.jsonPrimitive?.content)
                assertTrue(f.engines.single().closed); assertEquals(0, f.active)
                assertEquals(before, native.saved())
                assertFalse(AppleIO.fm.fileExistsAtPath("${f.shared}/b/.stfolder/flashnas-root"))
                assertTrue(AppleIO.regular("${f.shared}/a/.stfolder/flashnas-root"))
            } finally { native.shutdown() }
        }
    }

    @Test fun startupResultAfterSessionChangeClosesBeforeReleasingGrant() = runBlocking {
        isolated { f ->
            val engine = Engine { assertTrue(f.active > 0) }
            val native = f.native { f.permitted = false; engine }
            try {
                f.bind(native, "a")
                assertFailsWith<IllegalStateException> { native.start() }
                assertTrue(engine.closed); assertEquals(0, f.active)
            } finally { native.shutdown() }
        }
    }

    @Test fun restartPreservesPauseAndDoesNotRejoinOrInitializeRoots() = runBlocking {
        isolated { f ->
            val first = f.native()
            try {
                f.joined(first, "a"); first.save(buildJsonObject { put("enrollment", f.enrollment("a")); put("paused", true) })
                f.joined(first, "b")
            } finally { first.shutdown() }
            val next = f.native()
            val coordinator = SyncCoordinator(AccessWire { _, _, _ -> error("restore must not enroll") }, next) { check(f.permitted) }
            try {
                coordinator.resume()
                assertEquals(2, f.engines.size)
                val restored = f.engines.last().config.getValue("folders").jsonArray
                assertEquals(listOf("b"), restored.map { it.jsonObject.getValue("id").jsonPrimitive.content })
                assertEquals("paused", coordinator.folder("a").status().getValue("state").jsonPrimitive.content)
            } finally { coordinator.suspendEngine() }
            assertEquals(0, f.active)
        }
    }
}
