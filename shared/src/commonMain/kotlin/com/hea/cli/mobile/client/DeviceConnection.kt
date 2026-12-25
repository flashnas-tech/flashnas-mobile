package com.hea.cli.mobile.client

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Shared device-name flow. Native UI never resolves URLs or chooses a route. */
class DeviceConnection(
    private val scope: CoroutineScope,
    private val resolve: suspend (String, String) -> List<ClientEndpoint>,
    private val select: suspend (List<ClientEndpoint>) -> ClientConnectionSetup,
) {
    data class State(
        val resolving: Boolean = false,
        val candidates: List<ClientEndpoint> = emptyList(),
        val setup: ClientConnectionSetup? = null,
        val error: String? = null,
    )
    private val mutable = MutableStateFlow(State())
    val state = mutable.asStateFlow()
    private var name = ""
    private var code = ""
    private var generation = 0L
    private var pending: Deferred<Result<ClientConnectionSetup>>? = null

    fun edit(accessName: String, accessCode: String, networkAllowed: Boolean) {
        cancel()
        name = accessName.trim(); code = accessCode
        if (networkAllowed && name.isNotEmpty()) start(debounce = true)
    }
    fun cancel() {
        generation++; pending?.cancel(); pending = null
        mutable.value = State()
    }
    fun clear() { cancel(); name = ""; code = "" }
    suspend fun refresh(): ClientConnectionSetup {
        cancel()
        return ready()
    }
    suspend fun ready(): ClientConnectionSetup {
        mutable.value.setup?.let { return it }
        if (name.isEmpty()) fail("missing_access")
        return (pending ?: start(debounce = false)).await().getOrThrow()
    }
    private fun start(debounce: Boolean): Deferred<Result<ClientConnectionSetup>> {
        val epoch = generation; val currentName = name; val currentCode = code
        val work = scope.async(start = CoroutineStart.LAZY) {
            try {
                if (debounce) delay(400)
                mutable.value = State(resolving = true)
                val candidates = resolve(currentName, currentCode)
                ensureActive()
                if (epoch != generation) throw CancellationException()
                mutable.value = State(resolving = true, candidates = candidates)
                val setup = select(candidates)
                ensureActive()
                if (epoch != generation) throw CancellationException()
                mutable.value = State(candidates = candidates, setup = setup)
                Result.success(setup)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (epoch == generation) mutable.value = mutable.value.copy(resolving = false,
                    error = (e as? ClientException)?.code ?: "connection_failed")
                Result.failure(e)
            } finally { if (epoch == generation) pending = null }
        }
        pending = work; work.start(); return work
    }
}
