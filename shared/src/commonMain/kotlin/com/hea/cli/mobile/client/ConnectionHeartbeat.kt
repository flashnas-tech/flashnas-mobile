package com.hea.cli.mobile.client

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/** Scoped to one authenticated account generation. Only its verifier may contact an
 * unreachable NAS; ordinary reads use the account cache until verification succeeds. */
class NasReachability {
    private class Verification(val owner: NasReachability) : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<Verification>
    }
    private val cached = MutableStateFlow(false)
    val cacheOnly = cached.asStateFlow()
    private val wake = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val requests = wake.asSharedFlow()

    fun requestCheck() { wake.tryEmit(Unit) }
    fun useCache(value: Boolean) { cached.value = value }
    suspend fun permitsRequest() = !cached.value || currentCoroutineContext()[Verification]?.owner === this
    suspend fun <T> verify(block: suspend () -> T): T = withContext(Verification(this)) { block() }
}

/** One foreground probe at a time. A new network generation cancels the stale probe;
 * the account owner cancels this entire monitor on session replacement. */
suspend fun monitorConnection(
    foreground: Flow<Boolean>, networkGenerations: Flow<String>,
    failures: Flow<Unit> = flow { awaitCancellation() },
    probe: suspend () -> Unit,
) {
    combine(foreground, networkGenerations) { visible, generation -> visible to generation }
        .distinctUntilChanged().collectLatest { (visible, _) ->
            if (visible) while (currentCoroutineContext().isActive) {
                try { withTimeout(15_000) { probe() } }
                catch (_: TimeoutCancellationException) { currentCoroutineContext().ensureActive() }
                catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { /* Transient failure: retain content and retry next period. */ }
                // A request failure wakes an idle monitor; it never cancels an in-flight refresh.
                val failed = withTimeoutOrNull(30_000) { failures.first(); true }
                if (failed == true) delay(1_000) // Coalesce bursts; no tight recovery loop.
            }
        }
}
