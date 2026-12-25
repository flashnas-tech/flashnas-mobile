package com.hea.cli.mobile.client

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.routing.ReplaySafety
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

/** Platform stores complete pages atomically in this account's existing metadata cache bucket. */
interface AccountSnapshotStore {
    val scope: AccountScope
    suspend fun read(key: String): JsonObject?
    suspend fun write(key: String, value: JsonObject)
    suspend fun remove(key: String)
}

interface QuerySnapshotStore : AccountSnapshotStore {
    suspend fun visitPages(visit: suspend (JsonObject) -> Unit) {}
    suspend fun clear()
}
enum class QueryReadPolicy { CACHE_FIRST, REFRESH }

/** Shared account-bound list cache. No credentials, endpoints or implicit refresh loop. */
class QuerySnapshotState {
    internal val lock = Mutex()
    internal var revision = 0L
    internal var contentRevision = 0L
    internal var contentDirty = false
    internal val latest = mutableMapOf<String, Long>()
    internal var sequence = 0L
    internal val families = mutableMapOf<String, Long>()
}
class QuerySnapshots(private val store: QuerySnapshotStore, private val state: QuerySnapshotState = QuerySnapshotState(), private val checkSession: () -> Unit) {
    private val lock get() = state.lock

    suspend fun visitAlbums(visit: suspend (ClientAlbum) -> Unit) {
        checkSession()
        store.visitPages { saved ->
            checkSession()
            if(saved.number("schema") == 1L && saved.text("device") == store.scope.server.deviceId && saved.text("user") == store.scope.userId &&
                saved.text("method") in setOf(ServerContract.ALBUMS, ServerContract.LIBRARY) && saved.text("generation") == store.read(saved.text("family"))?.text("generation")) {
                saved.obj("value").rows("albums").forEach { row -> visit(decodeClientAlbum(row)) }
            }
        }
        checkSession()
    }
    suspend fun invalidate() = lock.withLock {
        state.revision++; state.latest.clear(); state.families.clear(); store.clear()
    }
    /** Ordinary uploads expire cached pages but do not fail an in-flight foreground read.
     * Clear at most once until a fresh response is saved; no per-file full-cache deletion. */
    suspend fun contentChanged() = lock.withLock {
        state.contentRevision++
        if (!state.contentDirty) {
            state.contentDirty = true
            try { store.clear() }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { /* Disable cache reads until clearing succeeds; never replay an upload. */ }
        }
    }
    suspend fun <T> contentMutation(block: suspend () -> T): T {
        checkSession()
        try { return block() }
        finally { kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { contentChanged() } }
    }
    suspend fun <T> mutation(block: suspend () -> T): T {
        checkSession()
        invalidate()
        try { return block() }
        finally { kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { invalidate() } }
    }
    fun transport(remote: ServerAccountTransport, online: suspend () -> Boolean, policy: QueryReadPolicy = QueryReadPolicy.CACHE_FIRST) =
        ServerAccountTransport { method, params, replay ->
            if (replay != ReplaySafety.READ_ONLY) {
                checkSession()
                if (!online()) fail("online_required")
                mutation { remote.call(method, params, replay) }
            } else if (method in setOf(ServerContract.ALBUMS, ServerContract.LIBRARY, ServerContract.MEDIA, ServerContract.SEARCH)) {
                read(method, params, policy, online) { remote.call(method, params, replay) }
            } else remote.call(method, params, replay)
        }
    suspend fun read(method: String, params: JsonObject, policy: QueryReadPolicy, online: suspend () -> Boolean,
        fetch: suspend () -> JsonObject): JsonObject {
        checkSession()
        val page = params.obj("pagination").number("page")?.toInt() ?: 1
        require(page > 0)
        val familyParams = JsonObject(params + ("pagination" to JsonObject(params.obj("pagination").filterKeys { it != "page" })))
        val family = canonical(fields("method" to method, "params" to familyParams)).toString()
        val key = "$family:$page"
        data class Ticket(val revision: Long, val contentRevision: Long, val family: Long, val sequence: Long)
        val ticket = lock.withLock {
            checkSession()
            if (policy == QueryReadPolicy.CACHE_FIRST && !state.contentDirty) cached(key, family)?.let { value ->
                try { validate(method, value); return value } catch (_: Exception) { /* Corrupt cache is a miss, not empty success. */ }
            }
            Ticket(state.revision, state.contentRevision, state.families[family] ?: 0, ++state.sequence).also { state.latest[key] = it.sequence }
        }
        try {
        if (!online()) fail("not_cached")
        val result = fetch()
        currentCoroutineContext().ensureActive(); checkSession()
        validate(method, result)
        lock.withLock {
            checkSession()
            if (state.revision != ticket.revision || state.latest[key] != ticket.sequence || (state.families[family] ?: 0) != ticket.family)
                fail("content_invalidated")
            // A successful response can be displayed even if an upload finished during it.
            // Do not persist it as the latest cache. A first page still fences older later pages.
            if (state.contentRevision != ticket.contentRevision) {
                if (page == 1) state.families[family] = ticket.family + 1
                return@withLock
            }
            // A refreshed first page starts a new persisted generation. Old later pages cannot mix in.
            val previousFamily = store.read(family)?.text("generation")?.takeIf { it.isNotBlank() }
            val familyId = if (page == 1 || previousFamily == null) kotlin.random.Random.nextBytes(16).joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') } else previousFamily
            if (page == 1) state.families[family] = ticket.family + 1
            val envelope = fields("schema" to 1, "device" to store.scope.server.deviceId, "user" to store.scope.userId,
                "generation" to familyId, "family" to family, "method" to method, "value" to result)
            try {
                // A failed post-upload clear must not make old families readable again.
                if (state.contentDirty) store.clear()
                store.write(key, envelope)
                if (page == 1 || store.read(family) == null) store.write(family, fields("generation" to familyId))
                state.contentDirty = false
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { /* A cache write failure must not turn a valid online response into a replay. */ }
        }
        return result
        } finally {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                lock.withLock {
                    if (state.latest[key] == ticket.sequence) state.latest.remove(key)
                    if (state.latest.keys.none { it.startsWith("$family:") }) state.families.remove(family)
                }
            }
        }
    }
    private suspend fun cached(key: String, family: String): JsonObject? {
        val saved = store.read(key) ?: return null
        if (saved.number("schema") != 1L || saved.text("device") != store.scope.server.deviceId || saved.text("user") != store.scope.userId) return null
        if (saved.text("generation") != store.read(family)?.text("generation")) return null
        return saved["value"] as? JsonObject
    }
    private fun canonical(value: JsonElement): JsonElement = when(value) {
        is JsonObject -> JsonObject(value.entries.sortedBy { it.key }.associate { it.key to canonical(it.value) })
        is JsonArray -> JsonArray(value.map(::canonical))
        else -> value
    }
    private fun validate(method: String, value: JsonObject) {
        val rows = value[if (method == ServerContract.ALBUMS || method == ServerContract.LIBRARY) "albums" else "items"] as? JsonArray ?: fail("invalid_response")
        val more = value.obj("pagination")["hasMore"] as? JsonPrimitive ?: fail("invalid_response")
        if (more.booleanOrNull == null || (rows.isEmpty() && more.boolean)) fail("invalid_response")
        when(method) {
            ServerContract.LIBRARY -> decodeLibrary(value, 1)
            ServerContract.ALBUMS -> rows.forEach { val row=it.jsonObject; if(row.text("albumId").isBlank()) fail("invalid_response"); row["coverFile"]?.takeIf { it is JsonObject }?.let { cover -> decodeServerNode(cover.jsonObject) } }
            ServerContract.MEDIA -> rows.forEach { decodeServerNode(it.jsonObject) }
            ServerContract.SEARCH -> rows.forEach { row -> when(row.jsonObject.text("kind")) {
                "file", "document" -> decodeServerNode(row.jsonObject)
                "album" -> if(row.jsonObject.obj("album").text("albumId").isBlank()) fail("invalid_response")
                else -> fail("invalid_response")
            } }
        }
    }
}
