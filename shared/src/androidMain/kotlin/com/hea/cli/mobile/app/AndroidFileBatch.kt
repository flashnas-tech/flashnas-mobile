package com.hea.cli.mobile.app

import com.hea.cli.common.session.SessionMode
import com.hea.cli.fs.*
import com.hea.cli.mobile.client.*
import com.hea.cli.mobile.network.AuthRequiredException
import com.hea.cli.mobile.network.RemoteRpcException
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import com.hea.cli.protocol.filecenter.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.UUID

/** One native invocation owns this fixed resource/receipt pair. No active-account lookup here.
 * The host checks its current resource after any runtime mutex wait in [ownsResources], and
 * supplies a synchronous presentation guard as well. Selection algorithms stay in common.
 */
class AndroidFileBatch(
    private val resources: AndroidAccountResources,
    private val receipt: ClientFileSelectionSnapshot,
    private val isPresented: () -> Boolean,
    private val ownsResources: suspend () -> Boolean,
) {
    private fun presented(): Boolean = isPresented() && !receipt.owner.source.local &&
        resources.session.mode == SessionMode.ONLINE &&
        resources.session.account.scope == receipt.owner.source.scope &&
        resources.session.generation == receipt.owner.source.generation

    private suspend fun checkCurrent(notStarted: Boolean = false) {
        currentCoroutineContext().ensureActive()
        val current = presented() && ownsResources()
        currentCoroutineContext().ensureActive()
        val open = try { resources.checkOpen(); true } catch (_: IllegalStateException) { false }
        if (!current || !presented() || !open) {
            if (notStarted) throw FileBatchNotStarted("session_closed")
            throw ClientException("session_closed")
        }
    }

    suspend fun execute(action: String, destination: String = "", keepBoth: Boolean = false): FileBatchResult {
        if (action !in setOf("recycle", "delete", "copy", "move", "download")) throw ClientException("invalid_params")
        // No shared busy/error fields: the caller owns publication with its invocation token.
        return FileBatchOperations.execute(receipt.items.map { it.path }, ::presented,
            skipConflicts = action in setOf("copy", "move") && !keepBoth,
        ) { path ->
            checkCurrent(notStarted = true)
            if (action == "download") enqueue(receipt.items.first { it.path == path })
            else mutate(path, action, destination, keepBoth)
        }
    }

    private suspend fun mutate(path: String, action: String, destination: String, keepBoth: Boolean): String {
        checkCurrent(notStarted = true)
        if (action in setOf("copy", "move")) FileTransferRules.params(path, destination, action == "move", keepBoth)
        val fs = resources.fileSystem() as? DefaultFileSystem ?: throw FileBatchNotStarted("online_required")
        val paths = listOf(path) + if (action in setOf("copy", "move")) listOf(destination) else emptyList()
        val subtrees = paths.map(::AccessPath).toMutableSet()
        val directories = paths.map { AccessPath(it.substringBeforeLast('/')) }.toMutableSet()
        if (destination.isNotEmpty()) directories.add(AccessPath(destination))
        var entered = false
        val transport = resources.queryTransport(beforeDispatch = {
            checkCurrent(notStarted = !entered)
            entered = true
        })
        val api = ServerAccountApi { method, params, replay ->
            // The FS lock/network check may have suspended since the outer admission.
            checkCurrent(notStarted = !entered)
            try {
                transport.call(method, params, replay).also { checkCurrent() }
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) {
                checkCurrent(notStarted = !entered)
                throw when (error) {
                    is RemoteRpcException -> clientRpcFailure(error.code, error.reason)
                    is AuthRequiredException -> ClientException("unauthenticated")
                    else -> error
                }
            }
        }
        var actual = ""
        val outcome = fs.mutateMetadata(FsInvalidation(subtrees, directories)) {
            checkCurrent(notStarted = true)
            if (action == "recycle" || action == "delete") api.removeFile(path, action == "delete")
            else {
                actual = api.transferFile(path, destination, action == "move", keepBoth)
                // Keep-both may choose a different final name. The same fence invalidates it.
                subtrees.add(AccessPath(actual))
                directories.add(AccessPath(actual.substringBeforeLast('/')))
            }
        }
        if (outcome is FsResult.Failure) {
            checkCurrent(notStarted = !entered)
            if (!entered && outcome.error == FsError.OnlineRequired) throw FileBatchNotStarted("online_required")
            throw ClientException("operation_uncertain")
        }
        checkCurrent()
        return actual
    }

    private suspend fun enqueue(item: ClientFileSelectionItem): String {
        checkCurrent(notStarted = true)
        val source = if (item.directory) DownloadSource.Directory(RemotePath(item.path))
            else DownloadSource.File(RemotePath(item.path))
        // The observed ID is evidence from selection, never re-resolved to a replacement at path.
        val request = TaskRequest(resources.session.account.scope,
            TaskPayload.Download(DownloadRequest(source, if (item.directory) ArchiveOptions() else null),
                item.observedId, expectedRevision = null), UUID.randomUUID().toString(),
            limits = TransferLimits(allowMeteredNetwork = true))
        val result = resources.taskCenter.enqueue(request, userInitiated = true)
        checkCurrent()
        return when (result) {
            is Outcome.Success -> result.value.ref.id
            // enqueue can fail after persisting or scheduling. It is not proof of no task.
            is Outcome.Failure -> throw ClientException("operation_uncertain")
        }
    }
}
