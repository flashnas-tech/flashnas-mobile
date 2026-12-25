package com.hea.cli.mobile.client

import com.hea.cli.common.session.AuthorizedRequests
import com.hea.cli.mobile.miniapp.syncMembers
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

/** A member can only confirm its own existing enrollment. It cannot browse or mutate another NAS. */
internal class AppleSyncMember(
    private val adapter: AppleFsRemote,
    private val requests: AuthorizedRequests?,
    private val validate: suspend () -> Unit,
) {
    private var bridge: AppleSyncBridge? = null

    suspend fun confirm(enrollment: JsonObject, allowPaused: Boolean = true): Boolean {
        validate()
        val params = JsonObject(enrollment.filterKeys { it in setOf("folderId", "enrollmentId", "serverDeviceId") })
        check(params.size == 3 && params.values.all { it is JsonPrimitive && it.isString && it.content.isNotBlank() })
        val status = adapter.authenticated("sync.status", params)
        validate()
        check(status["location"] is JsonObject &&
            status.syncMembers(enrollment)?.singleOrNull() == enrollment.getValue("enrollmentId") &&
            status["state"]?.jsonPrimitive?.content in setOf("scanning", "syncing", "waiting", "upToDate", "paused")) {
            "sync_foreign_root"
        }
        return allowPaused || status["state"] != JsonPrimitive("paused")
    }

    fun address(): String? {
        val transport = adapter.syncTransport() ?: return null
        if (bridge == null) bridge = AppleSyncBridge { block ->
            withContext(Dispatchers.Main.immediate) {
                validate()
                check(adapter.syncTransport() === transport) { "session_closed" }
                transport.useSync { stream -> withContext(Dispatchers.Default.limitedParallelism(1)) { block(stream) } }
            }
        }
        return bridge?.address
    }

    suspend fun close() = withContext(NonCancellable) {
        try { bridge?.close() } finally {
            if (requests != null) { requests.close(); adapter.close().join() }
        }
    }
}
