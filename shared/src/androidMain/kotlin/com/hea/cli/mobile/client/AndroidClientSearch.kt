package com.hea.cli.mobile.client

import android.util.AtomicFile
import java.io.File
import com.hea.cli.mobile.storage.atomicWrite
import com.hea.cli.mobile.app.AndroidClientRuntime
import com.hea.cli.mobile.client.*
import com.hea.cli.mobile.network.AuthRequiredException
import com.hea.cli.mobile.network.RemoteRpcException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import org.json.JSONObject

/** Search history belongs to the selected device/user; no token or page-owned URL is persisted. */
suspend fun androidClientSearch(runtime: AndroidClientRuntime, expectedSession: com.hea.cli.common.session.AccountSession? = null): ClientSearch {
    val account = runtime.currentAccount() ?: error("authentication_required")
    check(expectedSession == null || account.session == expectedSession) { "session_closed" }
    suspend fun checkSession() {
        check(runtime.currentAccount() === account) { "session_closed" }
        account.checkOpen()
    }
    val file = File(account.content.locations.metadata.value, "search-history.json")
    val history = object : SearchHistoryStore {
        override suspend fun read(): List<String> = withContext(Dispatchers.IO) {
            checkSession(); account.checkOpen()
            if (!file.isFile) return@withContext emptyList()
            val raw = AtomicFile(file).openRead().bufferedReader().use { it.readText() }
            Json.parseToJsonElement(raw).jsonArray.map { it.jsonPrimitive.content }.take(10)
        }
        override suspend fun write(values: List<String>) = withContext(Dispatchers.IO) {
            checkSession(); account.checkOpen(); file.parentFile?.mkdirs()
            atomicWrite(file, JsonArray(values.map(::JsonPrimitive)).toString())
        }
    }
    val local = LocalContentSearch(object : LocalSearchSource {
        override suspend fun files(page: Int, size: Int) = account.localFiles.cachedNodes(page, size)
        override suspend fun albums(visit: suspend (ClientAlbum) -> Unit) = account.querySnapshots.visitAlbums(visit)
    }, account::checkOpen)
    fun transport(policy: QueryReadPolicy) = ServerAccountTransport { method, params, replay ->
        checkSession()
        try { account.queryTransport(policy).call(method, params, replay).also { checkSession() } }
        catch(e: AuthRequiredException) { throw ClientException("authentication_required") }
        catch(e: RemoteRpcException) { if(e.code in setOf("1001", "UNAUTHENTICATED")) throw ClientException("authentication_required"); if(e.code in setOf("1002", "PERMISSION_DENIED")) throw ClientException("permission_denied"); throw e }
    }
    val search = ServerSearch(transport(QueryReadPolicy.CACHE_FIRST), refreshTransport = transport(QueryReadPolicy.REFRESH) , local = local, offline = {
        checkSession()
        val network = runtime.networks.current()
        account.session.mode == com.hea.cli.common.session.SessionMode.OFFLINE || !(network.localNetworkAvailable || network.internetAvailable)
    })
    return ClientSearch(search, history)
}
