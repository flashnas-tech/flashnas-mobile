package com.hea.cli

import com.hea.cli.common.logging.LogEvent
import com.hea.cli.common.logging.Logger
import com.hea.cli.mobile.miniapp.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class AndroidSyncWindowTest {
    private val enrollment = buildJsonObject {
        put("folderId", "f"); put("enrollmentId", "new"); put("serverDeviceId", "nas"); put("revision", 7)
    }
    private val joined = buildJsonObject { put("enrollment", enrollment); put("paused", false) }
    private val ready = buildJsonObject {
        put("folderId", "f"); put("available", true); put("revision", 7); put("state", "upToDate")
        put("pendingFiles", 0); put("pendingBytes", 0)
        put("devices", buildJsonArray { add(buildJsonObject { put("enrollmentId", "new"); put("connected", true) }) })
    }
    private fun folder(state: String = "idle", errors: Int = 0, need: Int = 0) = buildJsonObject {
        put("state", state); put("errors", errors); put("sequence", 9)
        put("needTotalItems", need); put("needDeletes", 0); put("needBytes", need * 80)
    }
    private fun peer(need: Int = 0) = buildJsonObject {
        put("remoteState", "valid"); put("sequence", 8); put("completion", if (need == 0) 100 else 50)
        put("needItems", need); put("needDeletes", 0); put("needBytes", need * 78)
    }

    @Test fun markerOnlyAfterRemovalRequiresNewConsentThenKeepsOneRunningEngineAcrossErrors() = runTest {
        val marker = "1d64dae9-5a61-4f33-a982-18b9503fcccb"
        val native = object : SyncCoordinatorTest.Native() {
            var bound = false
            var launches = 0
            var sample = folder()
            var outgoing = 0
            override suspend fun folders() = if (record != null) listOf("f") else emptyList()
            override suspend fun setLocation(path: String, acceptExisting: Boolean, previousMarker: String?): JsonObject {
                require(path == "/synthetic" && !acceptExisting && previousMarker == marker)
                bound = true
                return buildJsonObject { put("locationBound", true) }
            }
            override suspend fun start(): String {
                check(bound)
                if (!running) launches++
                return super.start()
            }
            override suspend fun status(): JsonObject {
                check(running)
                return syncProgress(sample, peer(outgoing), true, false)
            }
        }
        val mutations = mutableListOf<String>()
        val wire = AccessWire { method, params, mutation ->
            if (mutation) mutations += method
            check(!params.toString().contains(marker))
            when (method) {
                "sync.status" -> buildJsonObject {
                    put("folderId", "f"); put("revision", 6); put("available", true); put("location", buildJsonObject {})
                }
                "sync.enroll" -> enrollment
                "sync.list" -> buildJsonObject { put("folders", JsonArray(listOf(ready))) }
                else -> error(method)
            }
        }
        val sync = SyncCoordinator(wire, native) {}
        val device = sync.folder("f")
        assertEquals("disabled", sync.runAndroidSyncWindow(false, { true }))
        assertFailsWith<IllegalArgumentException> { device.setLocation("/synthetic", true, null) }
        assertFalse(sync.hasEnabledFolders())
        assertEquals(0, native.launches)
        device.setLocation("/synthetic", false, marker)
        device.join()
        val states = mutableListOf<String>()
        val reason = sync.runAndroidSyncWindow(false, { true }, { true }) { sample ->
            val value = sample.status
            val state = value.getValue("state").jsonPrimitive.content
            states += state
            if (state == "error") assertNull(value["pendingFiles"])
            assertEquals(1, native.launches)
            when (states.size) {
                1 -> native.sample = folder(errors = 1)
                2 -> native.sample = folder("error")
                3 -> native.sample = folder("scanning")
                4, 6 -> { native.sample = folder(need = 1); native.outgoing = 1 }
                5, 7 -> { native.sample = folder(); native.outgoing = 0 }
                8 -> device.pause(true)
                9 -> assertFalse(native.running)
                else -> fail("a paused window must stop")
            }
        }
        assertEquals(listOf("upToDate","error","error","scanning","syncing","upToDate","syncing","upToDate","paused"), states)
        assertEquals("paused", reason)
        assertEquals("paused", sync.runAndroidSyncWindow(false, { true }))
        assertEquals(1, native.launches)
        assertEquals(2, native.starts) // explicit join, then service attachment only
        assertEquals(0, native.scans)
        assertEquals(listOf("sync.enroll"), mutations)
    }

    @Test fun oneFailingFolderCannotStopItsSiblingOrOverrideAnExplicitPause() = runTest {
        val native = object : SyncCoordinatorTest.Native() {
            var selected = ""
            val active = mutableSetOf<String>()
            val saved = listOf("a", "b").associateWith { id ->
                buildJsonObject {
                    put("enrollment", JsonObject(enrollment + ("folderId" to JsonPrimitive(id))))
                    put("paused", false)
                }
            }.toMutableMap()
            var otherReads = 0
            override suspend fun folders() = saved.keys.toList()
            override suspend fun select(folderId: String?) { selected = requireNotNull(folderId) }
            override suspend fun saved() = saved.getValue(selected)
            override suspend fun save(value: JsonObject) { saved[selected] = value }
            override suspend fun apply(enrollment: JsonObject, paused: Boolean) { active += selected }
            override suspend fun status(): JsonObject {
                check(selected in active)
                if (selected == "a") return syncProgress(folder(errors = 1), peer(), true, false)
                otherReads++
                return syncProgress(folder(need = 1), peer(), true, false)
            }
            override suspend fun stop() { active -= selected }
        }
        val sync = SyncCoordinator(AccessWire { _, _, _ -> error("no network") }, native) {}
        var reads = 0
        val reason = sync.runAndroidSyncWindow(false, { true }, { true }) { sample ->
            val status = sample.status
            when (++reads) {
                in 1..41 -> {
                    assertEquals(JsonPrimitive("error"), status["state"])
                    assertEquals(setOf("a", "b"), native.active)
                }
                42 -> sync.folder("a").pause(true)
                43 -> {
                    assertEquals(JsonPrimitive("syncing"), status["state"])
                    assertEquals(setOf("b"), native.active)
                    sync.folder("b").pause(true)
                }
                44 -> assertEquals(JsonPrimitive("paused"), status["state"])
                else -> fail("both folders are paused")
            }
        }
        assertEquals("paused", reason)
        assertEquals(43, native.otherReads)
        assertEquals(2, native.starts)
        assertTrue(native.active.isEmpty())
        assertFalse(sync.hasEnabledFolders())
    }

    @Test fun backgroundErrorWindowIsBoundedAndCanFinishOnVerifiedRecovery() = runTest {
        for (recover in listOf(false, true)) {
            var reads = 0
            val native = object : SyncCoordinatorTest.Native() {
                override suspend fun status() = syncProgress(
                    folder(errors = if (++reads > 1 && recover) 0 else 1), peer(), true, false
                )
            }.apply { record = joined }
            val sync = SyncCoordinator(AccessWire { method, _, _ ->
                check(method == "sync.list")
                buildJsonObject { put("folders", JsonArray(listOf(ready))) }
            }, native) {}
            assertEquals(if (recover) "upToDate" else "window_limit", sync.runAndroidSyncWindow(true, { true }))
            assertEquals(if (recover) 2 else 20, reads)
            assertEquals(1, native.starts)
            assertEquals(1, native.applies)
            assertEquals(joined, native.record)
        }
    }

    @Test fun staleOwnerCannotPublishOrResumeAndChildExitIsTerminal() = runTest {
        var current = false
        var exit = false
        val native = object : SyncCoordinatorTest.Native() {
            override suspend fun status(): JsonObject {
                if (exit) running = false else current = false
                return super.status()
            }
        }.apply { record = joined }
        val sync = SyncCoordinator(AccessWire { _, _, _ -> error("no network") }, native) {}
        suspend fun monitor() = sync.runAndroidSyncWindow(false, { current }) { fail("stale notice") }
        assertEquals("session_changed", monitor())
        assertEquals(0, native.starts)
        current = true
        assertEquals("session_changed", monitor())
        assertEquals(1, native.starts)
        current = true
        exit = true
        assertEquals("engineUnavailable", sync.runAndroidSyncWindow(false, { current }))
        assertEquals(2, native.starts)
        assertFalse(native.running)
        assertEquals(joined, native.record)
    }

    @Test fun cancellationAndPendingRevocationDoNotRestart() = runTest {
        val native = object : SyncCoordinatorTest.Native() {
            override suspend fun status(): JsonObject = throw CancellationException()
        }.apply { record = joined }
        val sync = SyncCoordinator(AccessWire { _, _, _ -> error("no network") }, native) {}
        assertFailsWith<CancellationException> { sync.runAndroidSyncWindow(false, { true }) }
        sync.suspendEngine()
        for (key in listOf("leaving", "pendingRevoke")) {
            native.record = JsonObject(joined + (key to JsonPrimitive(true)))
            assertEquals("paused", sync.runAndroidSyncWindow(true, { true }))
        }
        assertEquals(1, native.starts)
        assertFalse(native.running)
    }

    @Test fun healthLogsOnlyDistinctProblemsAndObservedClearWithoutIdentities() {
        val events = mutableListOf<LogEvent>()
        val health = AndroidSyncFolderHealth(Logger("mobile.sync") { events += it })
        repeat(3) { health.observe("secret", folder(errors = 1)) }
        health.observe("other", folder("error"))
        health.observe("secret", folder("scanning"))
        health.observe("secret", buildJsonObject { put("state", "idle") })
        health.observe("secret", folder())
        health.forget("other")
        health.observe("other", folder())
        health.observe("secret", folder("error"))
        health.clear()
        health.observe("secret", folder())
        assertEquals(listOf("item_errors", "folder_error", "clear", "folder_error"),
            events.map { it.fields["reason"] })
        assertTrue(events.all { it.event == "sync.folder_health" && it.fields.keys == setOf("reason") && it.cause == null })
    }
}
