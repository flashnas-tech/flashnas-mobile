package com.hea.cli.mobile.miniapp

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/** Local presentation only. Resource integrity remains the responsibility of MiniAppLoader. */
data class MiniDirectorySnapshot(val order: List<String>, val versions: Map<String, MiniLocalVersion>)
data class MiniDirectoryState(val session: String? = null, val snapshot: MiniDirectorySnapshot? = null,
    val loading: Boolean = true, val failed: Boolean = false)

class LocalMiniDirectory(private val scope: CoroutineScope,
    private val read: suspend (String?) -> MiniDirectorySnapshot) {
    private val mutable = MutableStateFlow(MiniDirectoryState())
    val state: StateFlow<MiniDirectoryState> = mutable.asStateFlow()
    private var initialized = false
    private var revision = 0L
    private var job: Job? = null
    fun select(session: String?) {
        if (initialized && mutable.value.session == session) return
        initialized = true
        mutable.value = MiniDirectoryState(session)
        refresh()
    }
    fun refresh() {
        val ticket = ++revision
        val session = mutable.value.session
        job?.cancel()
        mutable.value = mutable.value.copy(loading = true, failed = false)
        job = scope.launch {
            try {
                val result = read(session)
                ensureActive()
                if (ticket == revision) mutable.value = MiniDirectoryState(session, result, loading = false)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                if (ticket == revision) mutable.value = mutable.value.copy(loading = false, failed = true)
            }
        }
    }
}
