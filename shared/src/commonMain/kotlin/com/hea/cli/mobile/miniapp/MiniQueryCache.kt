package com.hea.cli.mobile.miniapp

import com.hea.cli.mobile.client.AccountSnapshotStore
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

/** Per-account cache. Only the mini-app adapter can register a read and select its saved fields. */
class MiniQueryCache(
    private val store: AccountSnapshotStore,
    private val online: suspend () -> Boolean,
    private val checkSession: () -> Unit,
) {
    private val lock = Mutex()

    fun register(app: String, method: String, delegate: MiniHost, queryFields: Set<String> = emptySet(), project: (JsonObject) -> JsonObject) =
        MiniHost { operation, params ->
            if (operation != "rpc" || params["offlineSnapshot"] != JsonPrimitive(1)) {
                delegate.invoke(operation, params)
            } else {
                require(params["method"] == JsonPrimitive(method)) { "capability_denied" }
                val query = JsonObject(params - "offlineSnapshot")
                require((query.keys - "method").all { it in queryFields }) { "invalid_request" }
                val key = JsonArray(listOf(JsonPrimitive(app), JsonPrimitive(1), canonical(query))).toString()
                read(key, project) { delegate.invoke(operation, query).jsonObject }
            }
        }

    internal suspend fun offline(): Boolean { check(); return !online() }

    private var sequence = 0L
    private val latest = mutableMapOf<String, Long>()

    private suspend fun check() { currentCoroutineContext().ensureActive(); checkSession() }

    private suspend fun saved(key: String) = lock.withLock {
        check()
        val value = store.read(key)
        check()
        response(if (value == null) "missing" else "saved", value)
    }

    private suspend fun read(key: String, project: (JsonObject) -> JsonObject, fetch: suspend () -> JsonObject): JsonObject {
        check()
        if (!online()) return saved(key)
        val ticket = lock.withLock { (++sequence).also { latest[key] = it } }
        try {
            val live = try { fetch() }
            catch (cancel: CancellationException) { throw cancel }
            catch (e: Exception) {
                if (e.message in setOf("permission_denied", "authentication_required", "unauthenticated")) {
                    lock.withLock { if (latest[key] == ticket) store.remove(key) }
                    throw e
                }
                if (e.message == "online_required" || !online()) return saved(key)
                throw e
            }
            lock.withLock {
                check()
                check(latest[key] == ticket) { "operation_pending" }
                val snapshot = project(live)
                try { store.write(key, snapshot) }
                catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { /* The live read is still usable if the disk is full. */ }
                check()
            }
            return response("live", live)
        } finally {
            withContext(NonCancellable) { lock.withLock { if (latest[key] == ticket) latest.remove(key) } }
        }
    }

    private fun response(source: String, value: JsonObject?) = buildJsonObject {
        put("source", source)
        put("value", value ?: JsonNull)
    }

    private fun canonical(value: JsonElement): JsonElement = when (value) {
        is JsonObject -> JsonObject(value.entries.sortedBy { it.key }.associate { it.key to canonical(it.value) })
        is JsonArray -> JsonArray(value.map(::canonical))
        else -> value
    }
}
