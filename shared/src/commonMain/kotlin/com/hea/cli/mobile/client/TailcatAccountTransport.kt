package com.hea.cli.mobile.client

import com.hea.cli.common.scope.AccountScope
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One captured account generation. Owns transport resources, never grants business access. */
internal class TailcatAccountTransport<T : Any>(
    private val scope: AccountScope,
    private val ensureCurrent: () -> Unit,
    private val load: suspend () -> TailcatConnection?,
    private val open: suspend (TailcatConnection) -> T,
    private val identity: suspend (T) -> String,
    private val dispose: suspend (T) -> Unit,
) {
    private val state = Mutex()
    private val initialization = Mutex()
    private val operations = mutableSetOf<Job>()
    private var resource: T? = null
    private var closing: CompletableDeferred<Unit>? = null

    suspend fun <R : Any> use(block: suspend (T) -> R): R? = coroutineScope {
        currentCoroutineContext().ensureActive()
        val operation = currentCoroutineContext().job
        state.withLock {
            checkCurrent()
            operations.add(operation)
        }
        try {
            val transport = initialization.withLock {
                state.withLock { checkCurrent() }
                resource ?: run {
                    val connection = load()
                    currentCoroutineContext().ensureActive()
                    state.withLock { checkCurrent() }
                    if (connection == null) return@withLock null
                    if (connection.scope != scope) fail("identity_mismatch")
                    val created = open(connection)
                    var published = false
                    try {
                        currentCoroutineContext().ensureActive()
                        state.withLock { checkCurrent() }
                        if (identity(created) != scope.server.deviceId) fail("identity_mismatch")
                        currentCoroutineContext().ensureActive()
                        state.withLock {
                            checkCurrent()
                            resource = created
                            published = true
                        }
                        created
                    } finally {
                        if (!published) withContext(NonCancellable) { dispose(created) }
                    }
                }
            } ?: return@coroutineScope null
            state.withLock { checkCurrent() }
            block(transport).also {
                currentCoroutineContext().ensureActive()
                state.withLock { checkCurrent() }
            }
        } finally { withContext(NonCancellable) { state.withLock { operations.remove(operation) } } }
    }

    private fun checkCurrent() {
        if (closing != null) fail("session_closed")
        ensureCurrent()
    }

    /** Called by the account owner, never from inside this object's use block. */
    suspend fun close() = withContext(NonCancellable) {
        var first = false
        var active = emptyList<Job>()
        val completion = state.withLock {
            closing ?: CompletableDeferred<Unit>().also {
                closing = it
                first = true
                active = operations.toList()
            }
        }
        if (first) {
            try {
                active.forEach { it.cancel(CancellationException("session_closed")) }
                active.joinAll()
                val old = initialization.withLock { resource.also { resource = null } }
                if (old != null) dispose(old)
                completion.complete(Unit)
            } catch (error: Throwable) { completion.completeExceptionally(error) }
        }
        completion.await()
    }
}
