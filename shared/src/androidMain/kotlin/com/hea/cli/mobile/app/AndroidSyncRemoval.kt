package com.hea.cli.mobile.app

import com.hea.cli.common.routing.ReplaySafety
import com.hea.cli.common.session.SessionMode
import com.hea.cli.fs.*
import com.hea.cli.mobile.client.*
import com.hea.cli.mobile.network.AuthRequiredException
import com.hea.cli.mobile.network.RemoteRpcException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

/** Pin both the NAS wire and the cache fence to the resource that owned the original selection. */
class AndroidSyncRemoval(
    private val runtime: AndroidClientRuntime,
    private val resources: AndroidAccountResources,
    selection: ClientFileSelectionSnapshot,
    permanent: Boolean,
    private val presented: () -> Boolean,
) {
    private val source = selection.owner.source
    private val paths = selection.items.map { it.path }
    private val change = FsInvalidation(paths.mapTo(mutableSetOf(), ::AccessPath),
        paths.mapTo(mutableSetOf()) { AccessPath(it.substringBeforeLast('/')) })
    private val transport = resources.queryTransport(QueryReadPolicy.REFRESH, beforeDispatch = { checkOwner() })
    private val fs get() = resources.fileSystem() as? DefaultFileSystem ?: throw ClientException("online_required")
    val operation = SyncRemoval(selection, permanent, ServerAccountTransport { method, params, replay ->
        checkOwner()
        try {
            if (replay == ReplaySafety.READ_ONLY) transport.call(method, params, replay)
            else {
                var result: JsonObject? = null
                val outcome = fs.mutateMetadata(change) {
                    checkOwner()
                    result = transport.call(method, params, replay)
                }
                if (outcome is FsResult.Failure) throw ClientException("online_required")
                result ?: throw ClientException("invalid_response")
            }
        } catch (error: RemoteRpcException) { throw clientRpcFailure(error.code, error.reason) }
        catch (_: AuthRequiredException) { throw ClientException("unauthenticated") }
    }, ::current)

    private fun current() = runtime.isCurrentAccount(resources) &&
        resources.session.account.scope == source.scope && resources.session.generation == source.generation &&
        resources.session.mode == SessionMode.ONLINE && !source.local && presented()

    private suspend fun checkOwner() = withContext(Dispatchers.Main.immediate) {
        currentCoroutineContext().ensureActive()
        if (!current()) throw CancellationException("removal_source_changed")
        resources.checkOpen()
    }

    // A read between submission and completion may have populated the old directory again.
    suspend fun invalidateResult() {
        checkOwner()
        fs.mutateMetadata(change) { checkOwner() }
    }
}
