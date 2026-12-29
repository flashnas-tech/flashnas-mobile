package com.hea.cli.mobile.task

import com.hea.cli.common.routing.ActiveRoute
import com.hea.cli.common.routing.RouteStatus
import com.hea.cli.common.routing.VerifiedRoute
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/** Executors publish the route actually used by this task, including each resume attempt. */
class AndroidTaskRoutes {
    // Distinguish real HTTP body writes from claiming a row, recovering an offset or scanning.
    internal val photoWork = PhotoBackupWork()
    private val writers = MutableStateFlow<Map<Any, TaskRef>>(emptyMap())
    internal val photoWriters = writers.asStateFlow()
    internal fun beginPhotoWrite(ref: TaskRef): () -> Unit {
        val token = Any()
        writers.update { it + (token to ref) }
        return { writers.update { it - token } }
    }

    private val routes = ConcurrentHashMap<TaskRef, MutableStateFlow<ActiveRoute>>()
    fun status(ref: TaskRef): RouteStatus = object : RouteStatus {
        override val active = routes.getOrPut(ref) { MutableStateFlow(ActiveRoute(null)) }.asStateFlow()
    }
    fun route(ref: TaskRef): VerifiedRoute? = routes[ref]?.value?.route
    fun publish(ref: TaskRef, route: VerifiedRoute?) {
        require(route == null || route.endpoint.server == ref.scope.server)
        routes.getOrPut(ref) { MutableStateFlow(ActiveRoute(null)) }.value = ActiveRoute(route)
    }
    fun clear(ref: TaskRef) { routes.remove(ref)?.value = ActiveRoute(null) }
    internal fun clearAccount(scope: com.hea.cli.common.scope.AccountScope) {
        photoWork.clear(scope)
        writers.update { active -> active.filterValues { it.scope != scope } }
        routes.keys.filter { it.scope == scope }.forEach(::clear)
    }
}
