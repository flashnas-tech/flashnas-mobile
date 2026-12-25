package com.hea.cli.mobile.client

import com.hea.cli.common.scope.AccountScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.*
import kotlin.coroutines.CoroutineContext

/** IO only. The final atomic replacement, including rollback, must run inside commit.
 * Preparation may suspend but must not touch the published file or its shared staging files.
 * Call commit exactly once, synchronously, before returning; never retain it or swallow its errors.
 * A suspending account IO lock may surround replace, but close must never acquire it.
 * A synchronous cache-file lock may be acquired inside commit; cache cleanup must not enter
 * the owner while holding that lock. The synchronous write must never reenter the owner.
 */
internal interface SpaceCatalogStore {
    val scope: AccountScope
    suspend fun read(): String?
    suspend fun replace(value: String, commit: (() -> Unit) -> Unit)
}

internal enum class SpaceCatalogSource { ONLINE, LOCAL }
internal data class SpaceCatalogSnapshot(
    val catalog: ClientSpaceCatalog,
    val source: SpaceCatalogSource,
    /** True only for a confirmed disk snapshot; a valid online result may not be saved. */
    val persisted: Boolean,
)

/** One fixed account/session. Hosts must close the old owner before installing its successor.
 * No implicit offline fallback, memory cache, retry, pagination or permission inference.
 */
internal class SpaceCatalogSnapshots(
    val scope: AccountScope,
    val sessionId: String,
    private val store: SpaceCatalogStore,
    private val fetch: suspend () -> ClientSpaceCatalog,
) {
    private val gate = SpaceCatalogGate()
    private var closed = false
    private var revision = 0L

    init { require(scope == store.scope); require(sessionId.isNotBlank()) }

    fun close() = gate.locked { closed = true }

    private fun begin(context: CoroutineContext): Long = gate.locked {
        context.ensureActive()
        if (closed) fail("session_closed")
        ++revision
    }

    // Caller already holds the non-reentrant gate.
    private fun check(ticket: Long, context: CoroutineContext) {
        context.ensureActive()
        if (closed) fail("session_closed")
        if (ticket != revision) fail("stale_space_catalog")
    }

    suspend fun online(): SpaceCatalogSnapshot {
        val context = currentCoroutineContext()
        val ticket = begin(context)
        val catalog = fetch() // Online errors propagate, even when a valid local snapshot exists.
        gate.locked { check(ticket, context) }
        val value = encode(catalog)
        // Enforce the same structural contract for injected/platform fetchers as for the RPC.
        val validated = decodeSpaceCatalog(value.obj("value"))
        val text = value.toString()
        var accepting = true
        var calls = 0
        var persisted = false
        var storeFailed = false
        var invalidStore = false
        try {
            store.replace(text) { write ->
                gate.locked {
                    if (!accepting || calls != 0) {
                        invalidStore = true
                        fail("invalid_snapshot_store")
                    }
                    calls++
                    check(ticket, context)
                    write()
                    persisted = true
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            storeFailed = true
        } finally {
            gate.locked { accepting = false }
        }
        return gate.locked {
            check(ticket, context)
            if (invalidStore || (!storeFailed && (calls != 1 || !persisted)))
                fail("invalid_snapshot_store")
            SpaceCatalogSnapshot(validated, SpaceCatalogSource.ONLINE, persisted && !storeFailed)
        }
    }

    /** Null means no usable local fact, never a successful empty catalog. No network calls. */
    suspend fun offline(): SpaceCatalogSnapshot? {
        val context = currentCoroutineContext()
        val ticket = begin(context)
        val catalog = try {
            store.read()?.let(::decode)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        return gate.locked {
            check(ticket, context)
            catalog?.let { SpaceCatalogSnapshot(it, SpaceCatalogSource.LOCAL, true) }
        }
    }

    private fun encode(catalog: ClientSpaceCatalog): JsonObject = fields(
        "schema" to 1,
        "deviceId" to scope.server.deviceId,
        "userId" to scope.userId,
        "value" to fields("spaces" to JsonArray(catalog.spaces.map { space ->
            fields("spaceId" to space.spaceId, "name" to space.name,
                "kind" to when (space.kind) {
                    ClientSpaceKind.PERSONAL -> "personal"
                    ClientSpaceKind.PUBLIC -> "public"
                    ClientSpaceKind.DIRECT -> "direct"
                    null -> "unknown"
                }, "writable" to space.writable,
                "roots" to JsonArray(space.roots.map(::JsonPrimitive)))
        })),
    )

    private fun decode(text: String): ClientSpaceCatalog? {
        val value = Json.parseToJsonElement(text) as? JsonObject ?: return null
        if (value["schema"] != JsonPrimitive(1) ||
            value["deviceId"] != JsonPrimitive(scope.server.deviceId) ||
            value["userId"] != JsonPrimitive(scope.userId)) return null
        return decodeSpaceCatalog(value.obj("value"))
    }
}
