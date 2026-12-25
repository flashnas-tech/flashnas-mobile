@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hea.cli.mobile.client

import com.hea.cli.native.tailcat.*
import kotlinx.cinterop.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

internal actual fun appleSyncEngineAvailable() = fn_sync_abi_version() == 1u
internal actual fun appleSyncEnginePhase() = fn_sync_phase().toInt()
internal actual fun appleSyncEngineLogs(): JsonObject = syncOutput(byteArrayOf(1)) { _, _, output -> fn_sync_logs(output) }

private fun checkSyncCode(code: Int) {
    check(code == 0) { when (code) {
        1 -> "sync_invalid_request"
        2 -> "sync_engine_in_use"
        3 -> "sync_engine_closed"
        5 -> "sync_engine_request_failed"
        6 -> "sync_response_too_large"
        7 -> "sync_environment_invalid"
        else -> "sync_engine_unavailable"
    } }
}

private fun syncOutput(input: ByteArray, call: (CPointer<ByteVar>, ULong, CPointer<CPointerVar<ByteVar>>) -> Int): JsonObject = memScoped {
    require(input.isNotEmpty() && input.size <= 4 * 1024 * 1024) { "sync_invalid_request" }
    val output = alloc<CPointerVar<ByteVar>>(); output.value = null
    try {
        input.usePinned { checkSyncCode(call(it.addressOf(0), input.size.toULong(), output.ptr)) }
        val ptr = output.value ?: error("sync_invalid_response")
        var count = 0
        while (count <= 4 * 1024 * 1024 && ptr[count] != 0.toByte()) count++
        check(count in 1..4 * 1024 * 1024) { "sync_response_too_large" }
        Json.parseToJsonElement(ptr.readBytes(count).decodeToString(throwOnInvalidSequence = true)).jsonObject
    } finally { tc_free(output.value); input.fill(0) }
}

internal actual suspend fun startAppleSyncEngine(root: String): AppleSyncEngine {
    check(appleSyncEngineAvailable()) { "sync_engine_unavailable" }
    require(root.startsWith('/') && '\u0000' !in root && root.encodeToByteArray().size <= 4096) { "sync_invalid_root" }
    val caller = currentCoroutineContext()
    caller.ensureActive()
    // A cancellation after native success must not strand the process-global owner.
    return withContext(NonCancellable) {
        val engine = withContext(Dispatchers.IO) {
            val result = syncOutput(root.encodeToByteArray()) { input, size, output -> fn_sync_start(input, size, output) }
            val handle = result.getValue("handle").jsonPrimitive.content.toULong()
            check(handle != 0uL) { "sync_invalid_response" }
            try {
                val identity = result.getValue("deviceId").jsonPrimitive.content
                check(identity.matches(Regex("[A-Z2-7]{7}(-[A-Z2-7]{7}){7}"))) { "sync_invalid_response" }
                NativeAppleSyncEngine(handle, identity)
            } catch (error: Exception) {
                checkSyncCode(fn_sync_stop(handle))
                throw error
            }
        }
        if (!caller.isActive) { engine.close(); caller.ensureActive() }
        engine
    }
}

private class NativeAppleSyncEngine(private var handle: ULong, override val deviceId: String) : AppleSyncEngine {
    private val gate = Mutex()
    override suspend fun request(method: String, path: String, query: Map<String, String>, body: JsonObject?): JsonObject = gate.withLock {
        check(handle != 0uL) { "sync_engine_closed" }
        val request = buildJsonObject {
            put("method", method); put("path", path)
            if (query.isNotEmpty()) put("query", buildJsonObject { query.forEach { (k, v) -> put(k, v) } })
            body?.let { put("body", it) }
        }.toString().encodeToByteArray()
        val owner = handle
        withContext(Dispatchers.IO) { syncOutput(request) { input, size, output -> fn_sync_request(owner, input, size, output) } }
    }
    override suspend fun close() = withContext(NonCancellable) {
        gate.withLock {
            val old = handle
            if (old != 0uL) {
                withContext(Dispatchers.IO) { checkSyncCode(fn_sync_stop(old)) }
                handle = 0uL
            }
        }
    }
    override fun toString() = "AppleSyncEngine([private])"
}
