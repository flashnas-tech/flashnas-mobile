package com.hea.cli.mobile.client

import com.hea.cli.mobile.app.AndroidClientRuntime
import com.hea.cli.mobile.app.AndroidAccountResources
import com.hea.cli.common.session.SessionMode
import com.hea.cli.common.routing.ReplaySafety
import com.hea.cli.common.logging.Logger
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock

/** Shared by login/monitor and the miniapp host; never returns material to a WebView. */
internal suspend fun AndroidClientRuntime.acquireP2pConnection(
    owner: AndroidAccountResources, restore: Boolean = false, onlyMissing: Boolean = false,
) {
    fun current() {
        if (!isCurrentAccount(owner)) throw CancellationException("session_changed")
        owner.checkOpen()
    }
    current()
    if (owner.session.mode != SessionMode.ONLINE || !businessNetworkAllowed()) {
        if (restore) fail("authentication_required")
        return
    }
    if (!networks.current().localNetworkAvailable) {
        if (restore) fail("p2p_local_login_required")
        return
    }
    try {
        withTimeout(1_500) {
            owner.p2pEnrollmentMutex.withLock {
                current()
                val store = accountSessions.common
                val server = owner.session.account.scope.server
                if (onlyMissing && store.connectionState(server) != P2pConnectionState.MISSING) return@withLock
                val network = networks.currentGeneration()
                fun admitted() {
                    current()
                    if (networks.currentGeneration() != network) throw CancellationException("connection_changed")
                }
                if (restore) {
                    val route = owner.connectionStatus?.active?.value?.route
                    if (route == null || !permitsP2pEnrollment(route, networks.current())) fail("p2p_local_login_required")
                    admitted()
                    store.allowServerConnection(server, ::admitted)
                }
                val saved = store.find(owner.session.account.scope) ?: fail("authentication_required")
                refreshTailcatConnection(saved, store, ::admitted,
                    rpc = { method, params -> owner.queryTransport(QueryReadPolicy.REFRESH, beforeDispatch = { admitted() })
                        .call(method, params, ReplaySafety.READ_ONLY) }, now = System::currentTimeMillis,
                    activate = { admitted(); refreshNativeTransport(owner) })
                admitted()
                if (restore && store.connectionState(server) != P2pConnectionState.SAVED) fail("p2p_local_login_required")
            }
        }
    } catch (timeout: TimeoutCancellationException) {
        currentCoroutineContext().ensureActive(); current()
        if (restore) fail("timeout")
        Logger("mobile.connection", logs).debug("connection.p2p_enrollment_deferred", mapOf("code" to "timeout"))
    } catch (cancel: CancellationException) { throw cancel }
    catch (error: Exception) {
        current()
        if (restore) throw error
        Logger("mobile.connection", logs).debug("connection.p2p_enrollment_deferred", mapOf("type" to error.javaClass.simpleName))
    }
}
