package com.hea.cli.mobile.client

import com.hea.cli.mobile.miniapp.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.JsonObject

/** One session generation. Detach synchronously, then await close before constructing the next owner. */
internal class AppleSyncRuntime(wire: AccessWire, private val native: SyncNative, private val checkSession: () -> Unit,
    private val beforeOperation: suspend () -> Unit = {}) {
    private val job = SupervisorJob()
    private val scope = CoroutineScope(job + Dispatchers.Main.immediate)
    private var closed = false
    private val coordinator = SyncCoordinator(wire, native) { current() }

    private fun current() { check(!closed) { "session_closed" }; checkSession() }

    // Do not name this run: an anonymous SyncDevice receiver can resolve kotlin.run instead.
    private suspend fun <T> operate(block: suspend () -> T): T = withContext(Dispatchers.Main.immediate) {
        current()
        val operation = scope.async { beforeOperation(); current(); block().also { current() } }
        try { operation.await() }
        finally { withContext(NonCancellable) { operation.cancelAndJoin() } }
    }

    /** Cancels a pending system picker/RPC too, so close cannot wait forever behind the coordinator. */
    fun resetPicker() {
        when (native) {
            is AppleSharedSync -> native.resetPicker()
            is AppleSyncNative -> native.resetPicker()
        }
    }

    fun detach() { closed = true; job.cancel() }

    suspend fun close() = withContext(NonCancellable + Dispatchers.Main.immediate) {
        detach(); job.join(); coordinator.suspendEngine()
    }

    private var windows: Job? = null
    suspend fun resume() = operate {
        if (coordinator.supportsSharedFolder && windows == null) {
            windows = scope.launch {
                while (isActive) {
                    delay(30_000)
                    try { current(); coordinator.refreshSharedOnly() }
                    catch (cancel: CancellationException) { throw cancel }
                    catch (_: Exception) { current() } // Offline members are checked again next window.
                }
            }
        }
        coordinator.resume()
    }

    val device: SyncDevice = view(null)
    private fun view(folder: String?): SyncDevice {
        fun target() = folder?.let(coordinator::folder) ?: coordinator
        return object : SyncDevice {
            override val nativeFolderPicker get() = true
            override val supportsSharedFolder get() = folder == null && coordinator.supportsSharedFolder
            override suspend fun configureShared(ticket: String, request: JsonObject) =
                operate { target().configureShared(ticket, request) }
            override suspend fun reviewPhone(path: String) = operate { target().reviewPhone(path) }
            override suspend fun joinShared() = operate { target().joinShared() }
            override suspend fun localFolders() = operate { coordinator.localFolders() }
            override fun folder(folderId: String): SyncDevice {
                require(folderId.matches(Regex("[A-Za-z0-9_-]{1,128}"))) { "invalid_sync_folder" }
                return view(folderId)
            }
            override suspend fun status() = operate { target().status() }
            override suspend fun observedStatus(server: JsonObject) = operate { target().observedStatus(server) }
            override suspend fun observeServer(status: JsonObject) = operate { target().observeServer(status) }
            override suspend fun directories(path: String, page: Int, requestPermission: Boolean) = operate { target().directories(path, page, requestPermission) }
            override suspend fun creationParent(path: String, page: Int, requestPermission: Boolean) = operate { target().creationParent(path, page, requestPermission) }
            override suspend fun createDirectory(path: String, name: String) = operate { target().createDirectory(path, name) }
            override suspend fun setLocation(path: String, acceptExisting: Boolean, previousMarker:String?) = operate { target().setLocation(path, acceptExisting, previousMarker) }
            override suspend fun join() = operate { target().join() }
            override suspend fun pause(paused: Boolean) = operate { target().pause(paused) }
            override suspend fun scan() = operate { target().scan() }
            override suspend fun leave() = operate { target().leave() }
            override suspend fun files(path: String, page: Int) = operate { target().files(path, page) }
            override suspend fun importFile() = operate { target().importFile() }
            override suspend fun exportFile(path: String) = operate { target().exportFile(path) }
            override suspend fun removeFile(path: String) = operate { target().removeFile(path) }
        }
    }
}
