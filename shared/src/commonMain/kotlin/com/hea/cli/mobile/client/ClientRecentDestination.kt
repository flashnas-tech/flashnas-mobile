package com.hea.cli.mobile.client

import com.hea.cli.common.scope.AccountScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import kotlin.coroutines.CoroutineContext

/** Account durable preference, not a catalog cache. The adapter must obey the same atomic
 * commit/rollback boundary as SpaceCatalogStore: no published/staging file mutation outside
 * commit, invoke it exactly once before returning, and never retain it or swallow its errors.
 */
internal interface RecentDestinationStore {
    val scope: AccountScope
    /** Atomic-file reads may recover interrupted files. Acquire any suspending account lock
     * first, then perform all synchronous read/recovery IO within access, exactly once.
     * Never retain access or turn its errors into absence. Reads must be bounded and strict UTF-8.
     */
    suspend fun read(access: (() -> String?) -> String?): String?
    suspend fun replace(value: String, commit: (() -> Unit) -> Unit)
}

internal enum class RecentDestinationReadState { ABSENT, FOUND, UNAVAILABLE }
internal data class RecentDestinationRead(val state: RecentDestinationReadState, val path: String? = null)
internal enum class RecentDestinationSave { SAVED, UNAVAILABLE }

/** Fixed account/session. Hosts close this owner before replacing/deleting its account resources.
 * UI publication and online permission checks remain separate. Never called for browsing,
 * mkdir, download enqueue, accepted or uncertain transfer results.
 */
internal class ClientRecentDestination(
    val scope: AccountScope,
    val sessionId: String,
    private val store: RecentDestinationStore,
) {
    // Reuse the existing short synchronous lifecycle/atomic-commit primitive.
    private val gate = SpaceCatalogGate()
    private val io = Mutex()
    private var closed = false

    init { require(scope == store.scope); require(sessionId.isNotBlank()) }
    fun close() = gate.locked { closed = true }
    private fun check(context: CoroutineContext) {
        context.ensureActive()
        if (closed) fail("session_closed")
    }

    suspend fun read(): RecentDestinationRead = io.withLock {
        val context = currentCoroutineContext()
        gate.locked { check(context) }
        var accepting = true
        var calls = 0
        var failed = false
        var invalidStore = false
        val result = try {
            val text = store.read { read ->
                gate.locked {
                    if (!accepting || calls != 0) {
                        invalidStore = true
                        fail("invalid_destination_store")
                    }
                    calls++
                    check(context)
                    read()
                }
            }
            if (text == null) RecentDestinationRead(RecentDestinationReadState.ABSENT)
            else RecentDestinationRead(RecentDestinationReadState.FOUND, decode(text))
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) { failed = true; RecentDestinationRead(RecentDestinationReadState.UNAVAILABLE) }
        finally { gate.locked { accepting = false } }
        gate.locked {
            check(context)
            if (invalidStore || (!failed && calls != 1)) fail("invalid_destination_store")
            result
        }
    }

    /** Call immediately after a transfer's validated completedPath, not after the whole batch.
     * Returns persistence status separately; an IO failure never changes the remote outcome.
     * Cancellation/closed ownership is not a retry instruction. Native adapters must keep this
     * result/error separate from the already confirmed transfer when wiring this primitive.
     */
    suspend fun rememberCompleted(destination: String, actual: String): RecentDestinationSave = io.withLock {
        val context = currentCoroutineContext()
        gate.locked { check(context) }
        val target = ServerContract.target(destination)
        val completed = ServerContract.target(actual)
        if (!target.containsKey("path") || !completed.containsKey("path") ||
            SpacePaths.parentFile(actual) != destination) fail("invalid_response")
        val text = fields("schema" to 1, "deviceId" to scope.server.deviceId,
            "userId" to scope.userId, "destination" to target).toString()
        var accepting = true
        var calls = 0
        var persisted = false
        var failed = false
        var invalidStore = false
        try {
            store.replace(text) { write ->
                gate.locked {
                    if (!accepting || calls != 0) {
                        invalidStore = true
                        fail("invalid_destination_store")
                    }
                    calls++
                    check(context)
                    write()
                    persisted = true
                }
            }
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) { failed = true }
        finally { gate.locked { accepting = false } }
        gate.locked {
            check(context)
            if (invalidStore || (!failed && (calls != 1 || !persisted))) fail("invalid_destination_store")
            if (persisted && !failed) RecentDestinationSave.SAVED else RecentDestinationSave.UNAVAILABLE
        }
    }

    private fun decode(text: String): String {
        val value = Json.parseToJsonElement(text) as? JsonObject ?: fail("invalid_response")
        if (value["schema"] != JsonPrimitive(1) ||
            value["deviceId"] != JsonPrimitive(scope.server.deviceId) ||
            value["userId"] != JsonPrimitive(scope.userId)) fail("invalid_response")
        val target = value["destination"] as? JsonObject ?: fail("invalid_response")
        if (target.keys != setOf("spaceId", "path") ||
            target.values.any { it !is JsonPrimitive || !it.isString }) fail("invalid_response")
        val path = ServerContract.path(target)
        if (ServerContract.target(path) != target) fail("invalid_response")
        return path
    }
}

/** A proposed browsing stack from current catalog facts, NOT online existence/permission proof. */
data class ClientDestinationPath(val boundary: ClientAuthorizedPath, val stack: List<ClientSpaceRoot>)

object ClientDestinationPaths {
    /** No device-list destination, inferred root, URL decoding or platform host-path conversion. */
    fun resolve(path: String, catalog: ClientSpaceCatalog, sources: List<String>, moving: Boolean): ClientDestinationPath? {
        if (sources.isEmpty()) return null
        val boundary = SpacePaths.authorizedPath(path, catalog) ?: return null
        val roots = runCatching { catalog.roots() }.getOrNull() ?: return null
        val root = roots.singleOrNull { it.path == boundary.authorizedRoot && it.writable } ?: return null
        if (!sources.all { source -> runCatching {
                FileTransferRules.destinationAllowed(source, path, moving)
            }.getOrDefault(false) }) return null
        val stack = mutableListOf(root)
        if (path != root.path) {
            var parent = root.path
            path.removePrefix(root.path + "/").split('/').forEach { name ->
                parent += "/$name"
                stack += ClientSpaceRoot(parent, name, true, root.direct)
            }
        }
        return ClientDestinationPath(boundary, stack.toList())
    }
}
