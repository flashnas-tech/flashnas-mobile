@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class, kotlinx.coroutines.DelicateCoroutinesApi::class)

package com.hea.cli.mobile.client

import com.hea.cli.mobile.miniapp.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import kotlin.test.*

class AppleSyncRuntimeTest {
    private class Native : SyncNative {
        override val available = true
        var closed = false
        val entered = CompletableDeferred<Unit>()
        var waitInPicker = false
        var enrollment: JsonObject? = null
        override suspend fun folders() = if (enrollment == null) emptyList() else listOf("notes")
        override suspend fun saved(): JsonObject? = enrollment
        override suspend fun save(value: JsonObject) {}
        override suspend fun start() = "unused"
        override suspend fun apply(enrollment: JsonObject, paused: Boolean) {}
        var progress = buildJsonObject {}
        override suspend fun status() = progress
        override suspend fun pause(paused: Boolean) {}
        override suspend fun scan() {}
        override suspend fun stop() { closed = true }
        override fun newOperationId() = "unused"
        override val deviceName = "test"
        override suspend fun directories(path: String, page: Int, requestPermission: Boolean): JsonObject {
            entered.complete(Unit)
            if (waitInPicker) awaitCancellation()
            return buildJsonObject { put("cancelled", true) }
        }
        override suspend fun files(path: String, page: Int) = buildJsonObject {}
        override suspend fun importFile() = buildJsonObject {}
        override suspend fun exportFile(path: String) = buildJsonObject {}
        override suspend fun removeFile(path: String) = buildJsonObject {}
    }
    private suspend fun main(block: suspend CoroutineScope.() -> Unit) {
        val dispatcher = newSingleThreadContext("sync-test-main")
        Dispatchers.setMain(dispatcher)
        try { withContext(Dispatchers.Main) { block() } }
        finally { Dispatchers.resetMain(); dispatcher.close() }
    }
    @Test fun offlinePageListsThePhonesExistingBindingWithoutEnrollment() = runTest { main {
        val native = Native().apply { enrollment = fields("enrollment" to fields("folderId" to "notes"), "paused" to true) }
        val runtime = AppleSyncRuntime(wire, native, {})
        try {
            val folder = runtime.device.localFolders().single().jsonObject
            assertEquals("notes", folder.getValue("folderId").jsonPrimitive.content)
            assertEquals("paused", folder.getValue("state").jsonPrimitive.content)
        } finally { runtime.close() }
    } }

    @Test fun callerCancellationDoesNotStopOtherOperations() = runTest { main {
        val native = Native().apply { waitInPicker = true }
        val runtime = AppleSyncRuntime(wire, native, {})
        try {
            val request = launch { runtime.device.folder("notes").directories("", 1, true) }
            native.entered.await()
            withTimeout(2000) { request.cancelAndJoin() }
            native.waitInPicker = false
            assertTrue(runtime.device.folder("notes").directories("", 1, true).getValue("cancelled").jsonPrimitive.boolean)
            assertFalse(native.closed)
        } finally { runtime.close() }
        assertTrue(native.closed)
    } }

    private val wire = AccessWire { _, _, _ -> error("unexpected enrollment") }

    @Test fun retainedFolderUsesMemberEvidenceAndDetachesDuringRead() = runTest { main {
        val enrollment = fields("folderId" to "notes", "enrollmentId" to "mine", "serverDeviceId" to "nas")
        val native = Native().apply {
            this.enrollment = fields("enrollment" to enrollment, "paused" to false)
            progress = fields("state" to "upToDate", "pendingFiles" to 0, "pendingBytes" to 0,
                "sendItems" to 0, "receiveItems" to 0)
        }
        val mine = fields("enrollmentId" to "mine", "connected" to true)
        val other = fields("enrollmentId" to "another", "connected" to false)
        val aggregate = fields("folderId" to "notes", "available" to true, "state" to "waiting",
            "revision" to 9, "pendingFiles" to 0, "pendingBytes" to 0, "devices" to JsonArray(listOf(mine, other)))
        val confirmed = JsonObject(aggregate + fields("state" to "upToDate", "devices" to JsonArray(listOf(mine))))
        var response: JsonObject? = JsonObject(confirmed + ("revision" to JsonPrimitive(7)))
        val entered = CompletableDeferred<Unit>()
        val runtime = AppleSyncRuntime(AccessWire { method, params, mutation ->
            assertEquals("sync.status", method); assertFalse(mutation); assertEquals(enrollment, params)
            response ?: run { entered.complete(Unit); awaitCancellation() }
        }, native, {})
        val page = AppleSyncDevice(owner = { runtime.device }).folder("notes")
        try {
            assertEquals(JsonPrimitive("waiting"), page.observedStatus(aggregate)["state"])
            response = confirmed
            assertEquals(JsonPrimitive("upToDate"), page.observedStatus(aggregate)["state"])
            assertEquals(JsonPrimitive("waiting"), page.status()["state"])
            response = null
            val reading = async { page.observedStatus(aggregate) }
            entered.await()
            runtime.detach()
            assertFailsWith<CancellationException> { reading.await() }
        } finally { withTimeout(2000) { runtime.close() } }
        assertTrue(native.closed)
    } }

    @Test fun detachCancelsPendingPickerAndCloseDoesNotDeadlock() = runTest { main {
        val native = Native().apply { waitInPicker = true }
        val runtime = AppleSyncRuntime(wire, native, {})
        val operation = async { runtime.device.folder("notes").directories("", 1, true) }
        native.entered.await()
        runtime.detach()
        withTimeout(2000) { runtime.close() }
        assertTrue(native.closed)
        assertFailsWith<CancellationException> { operation.await() }
        assertFailsWith<IllegalStateException> { runtime.device.status() }
    } }

    @Test fun nextOwnerWaitsForPredecessorAndRechecksSession() = runTest { main {
        val predecessor = CompletableDeferred<Unit>()
        var valid = true
        val native = Native()
        val runtime = AppleSyncRuntime(wire, native, { check(valid) { "session_closed" } }, { predecessor.await() })
        val request = async { runCatching { runtime.device.folder("notes").directories("", 1, true) } }
        yield(); assertFalse(native.entered.isCompleted)
        valid = false; predecessor.complete(Unit)
        assertTrue(request.await().isFailure)
        assertFalse(native.entered.isCompleted)
        runtime.close(); assertTrue(native.closed)
    } }

    @Test fun retainedPageUsesReplacementForegroundOwner() = runTest { main {
        val firstNative = Native(); var runtime = AppleSyncRuntime(wire, firstNative, {})
        val page = AppleSyncDevice(owner = { runtime.device }).folder("notes")
        assertFalse(page.status().getValue("joined").jsonPrimitive.boolean)
        runtime.close()
        val nextNative = Native(); runtime = AppleSyncRuntime(wire, nextNative, {})
        try {
            assertTrue(page.directories("", 1, true).getValue("cancelled").jsonPrimitive.boolean)
            assertTrue(nextNative.entered.isCompleted); assertTrue(firstNative.closed)
        } finally { runtime.close() }
    } }
}
