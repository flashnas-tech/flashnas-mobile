package com.hea.cli.mobile.miniapp

import kotlinx.coroutines.launch
import com.hea.cli.mobile.client.acquireP2pConnection
import com.hea.cli.mobile.app.AndroidClientRuntime
import com.hea.cli.common.routing.ReplaySafety
import kotlinx.serialization.json.*
import org.json.JSONObject
import com.hea.cli.mobile.network.AuthRequiredException
import com.hea.cli.mobile.network.RemoteRpcException

suspend fun androidAccessHost(runtime: AndroidClientRuntime): MiniHost {
    val account=runtime.currentAccount() ?: error("authentication_required")
    val wire=androidAccessWire(runtime)
    check(runtime.currentAccount() === account) { "session_closed" }
    val scope = account.session.account.scope
    return AccessHost(wire, androidComponentUpdates(scope.server.deviceId, wire), scope.server.deviceId,
        AndroidCloudflareTokenSealer(scope)).withOfflineName(account.miniQueryCache)
}
internal fun androidComponentUpdates(deviceId:String,wire:AccessWire):com.hea.cli.mobile.client.ServerUpdatesApi {
    return com.hea.cli.mobile.client.ServerUpdatesApi(deviceId) { method,params,replay ->
        try { wire.call(method,params,replay==ReplaySafety.NON_REPLAYABLE) }
        catch(e:RemoteRpcException) {
            throw com.hea.cli.mobile.client.ClientException(when(e.code) {
                "-32602" -> "invalid_params"; "1005" -> "conflict"; else -> "unavailable"
            })
        }
        catch(e:kotlinx.coroutines.CancellationException) { throw e }
        catch(e:IllegalStateException) {
            if(e.message in setOf("session_closed","authentication_required","permission_denied"))
                throw com.hea.cli.mobile.client.ClientException(requireNotNull(e.message))
            throw e
        }
    }
}

suspend fun androidDownloadHost(runtime: AndroidClientRuntime): MiniHost {
    val account = runtime.currentAccount() ?: error("authentication_required")
    val wire = androidAccessWire(runtime)
    check(runtime.currentAccount() === account) { "session_closed" }
    return DownloadHost(NvrWire { method, params, mutation -> wire.call(method, params, mutation) },
        androidComponentUpdates(account.session.account.scope.server.deviceId, wire))
}

suspend fun androidNetworkHost(runtime: AndroidClientRuntime): MiniHost {
    val account = runtime.currentAccount() ?: error("authentication_required")
    val wire = androidAccessWire(runtime)
    check(runtime.currentAccount() === account) { "session_closed" }
    return NetworkHost(wire).withOfflineSharing(account.miniQueryCache)
}
suspend fun androidSyncHost(runtime: AndroidClientRuntime): MiniHost {
    val account=runtime.currentAccount() ?: error("authentication_required")
    // A picker ticket belongs to one WebView host, even when the coordinator survives it.
    val issued = java.util.concurrent.atomic.AtomicReference<String?>(null)
    fun wrap(sync: SyncDevice): SyncDevice = object: SyncDevice {
        override val supportsSharedFolder get() = sync.supportsSharedFolder
        override suspend fun configureShared(ticket:String,request:kotlinx.serialization.json.JsonObject) =
            try {
                check(issued.get() == ticket) { "sync_foreign_root" }
                sync.configureShared(ticket,request).also { issued.set(null) }
            } catch (_: SyncRevisionConflict) {
                error("revision_conflict")
            } finally { account.resumeSync() }
        override suspend fun localFolders() = sync.localFolders()
        override fun folder(folderId:String)=wrap(sync.folder(folderId))
        override suspend fun observeServer(status:kotlinx.serialization.json.JsonObject)=sync.observeServer(status)
        override suspend fun reviewPhone(path:String)=sync.reviewPhone(path)
        override suspend fun status()=sync.status()
        override suspend fun observedStatus(server:kotlinx.serialization.json.JsonObject)=sync.observedStatus(server)
        override suspend fun directories(path:String,page:Int,requestPermission:Boolean):kotlinx.serialization.json.JsonObject {
            issued.set(null)
            return sync.directories(path,page,requestPermission).also {
                issued.set((it["sharedTicket"] as? kotlinx.serialization.json.JsonPrimitive)?.content)
            }
        }
        override suspend fun creationParent(path:String,page:Int,requestPermission:Boolean)=sync.creationParent(path,page,requestPermission).also { issued.set(null) }
        override suspend fun createDirectory(path:String,name:String)=sync.createDirectory(path,name)
        override suspend fun setLocation(path:String,acceptExisting:Boolean, previousMarker:String?)=sync.setLocation(path,acceptExisting,previousMarker)
        override suspend fun join()=sync.join().also { account.resumeSync() }
        override suspend fun joinShared()=try { sync.joinShared() } finally { account.resumeSync() }
        override suspend fun pause(paused:Boolean)=sync.pause(paused).also { if(!paused)account.resumeSync() }
        override suspend fun scan()=sync.scan().also { account.resumeSync() }
        override suspend fun leave()=sync.leave()
        override suspend fun files(path:String,page:Int)=sync.files(path,page)
        override suspend fun importFile()=sync.importFile().also { account.resumeSync() }
        override suspend fun exportFile(path:String)=sync.exportFile(path)
        override suspend fun removeFile(path:String)=sync.removeFile(path).also { account.resumeSync() }
    }
    val wire=androidAccessWire(runtime)
    check(runtime.currentAccount()===account){"session_closed"}
    val host = SyncHost(wire,wrap(account.syncCoordinator),androidComponentUpdates(account.session.account.scope.server.deviceId,wire))
        .withOfflineFolders(account.miniQueryCache) {
            val records = (runtime.registry.servers() as? com.hea.cli.protocol.common.Outcome.Success)?.value
            records?.firstOrNull { it.identity == account.session.account.scope.server }?.accessName?.takeIf { it.isNotBlank() }
                ?: account.miniComputerName
        }
    return host.tracePhoneSelection(com.hea.cli.common.logging.Logger("mobile.sync", runtime.logs)) { account.resumeSync() }
}
internal suspend fun androidAccessWire(runtime: AndroidClientRuntime): AccessWire {
    val account = runtime.currentAccount() ?: error("authentication_required")
    val generation = account.session.generation
    suspend fun requireSession() {
        val current = runtime.currentAccount()
        check(current === account && current.session.generation == generation) { "session_closed" }
    }
    return AccessWire { method, params, mutation ->
        requireSession()
        val result = try {
            account.serverWire().call(method, JSONObject(params.toString()),
                if (mutation) ReplaySafety.NON_REPLAYABLE else ReplaySafety.READ_ONLY,
                beforeDispatch = { requireSession() })
        } catch (e: AuthRequiredException) { error("authentication_required") }
        catch (e: RemoteRpcException) {
            if (method == "cloudDiscovery.configure" && e.code in setOf("-32602", "1001", "1002", "1005")) throw AccessWriteRejected(e.code)
            if (method in setOf("remoteAccessor.configure", "remoteAccessor.disable") && e.code !in setOf("1001", "1002")) throw RemoteAccessRejected()
            when (e.code) { "1001" -> error("authentication_required"); "1002" -> error("permission_denied"); else -> throw e }
        }
        requireSession()
        val row = Json.parseToJsonElement(result.toString()).jsonObject
        // Safe metadata only. Material stays in the native owner, never in this bridge.
        val tailcat = result.optJSONObject("channels")?.optJSONObject("tailcat")
        if (method in setOf("remoteAccessor.configure", "remoteAccessor.view") &&
            tailcat?.optBoolean("enabled") == true && tailcat.optJSONObject("active")?.optString("provider") == "tailcat") {
            account.lifetime.launch { runtime.acquireP2pConnection(account, onlyMissing = true) }
        }
        row
    }
}
