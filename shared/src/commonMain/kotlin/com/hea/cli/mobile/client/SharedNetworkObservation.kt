package com.hea.cli.mobile.client

import com.hea.cli.common.routing.NetworkState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.*

/** One OS observer per runtime, active only while there are consumers. Errors reach consumers. */
class SharedNetworkObservation(scope: CoroutineScope, source: Flow<NetworkState>, changed: (NetworkState) -> Unit) {
    private val states = source.distinctUntilChanged().onEach(changed).map { Result.success(it) }
        .catch { emit(Result.failure(it)) }
        .shareIn(scope, SharingStarted.WhileSubscribed(stopTimeoutMillis = 0, replayExpirationMillis = 0), replay = 1)
    val latest: NetworkState? get() = states.replayCache.lastOrNull()?.getOrNull()
    suspend fun observe(consumer: suspend (NetworkState) -> Unit): Unit = states.collect { consumer(it.getOrThrow()) }
}
