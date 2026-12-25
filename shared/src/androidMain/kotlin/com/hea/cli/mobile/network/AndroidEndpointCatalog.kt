package com.hea.cli.mobile.network

import android.content.Context
import android.util.AtomicFile
import com.hea.cli.common.routing.*
import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.mobile.storage.androidIo
import com.hea.cli.mobile.storage.atomicWrite
import com.hea.cli.mobile.storage.storageKey
import com.hea.cli.protocol.common.ConnectionPath
import com.hea.cli.protocol.common.AccessKind
import com.hea.cli.protocol.common.ServiceEntry
import com.hea.cli.protocol.common.EndpointTransport
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI

class AndroidEndpointCatalog(context: Context) : EndpointCatalog {
    private val root = File(context.noBackupFilesDir, "mobile-client/app/endpoints")
    private val mutex = Mutex()
    internal suspend fun forget(server: ServerIdentity, unlist: suspend () -> Unit) = mutex.withLock {
        androidIo {
            val file = File(root, storageKey(server.deviceId) + ".json")
            readEntries(server) // Verify the persisted device before deleting this file.
            AtomicFile(file).delete()
            check(listOf(file, File(file.path + ".new"), File(file.path + ".bak")).all {
                java.nio.file.Files.notExists(it.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)
            })
            // No discovery merge can interleave between the final deletion and unlisting.
            unlist()
        }
    }
    suspend fun mergeDiscovered(endpoint: Endpoint, checkCurrent: suspend () -> Unit = {}) = mutex.withLock { androidIo {
        checkCurrent()
        require(endpoint.entry.transport == EndpointTransport.HTTP)
        require(endpoint.entry.kind == AccessKind.LOCAL_NETWORK && endpoint.id.startsWith("mdns:"))
        val uri = URI(endpoint.entry.address)
        require(uri.host != null && uri.userInfo == null && uri.rawQuery == null && uri.fragment == null && uri.scheme in setOf("http", "https"))
        root.mkdirs()
        val file = File(root, storageKey(endpoint.server.deviceId) + ".json")
        val previous = if (file.isFile) JSONObject(AtomicFile(file).openRead().bufferedReader().use { it.readText() }).also {
            require(it.getString("device") == endpoint.server.deviceId)
        }.getJSONArray("entries") else JSONArray()
        val retained = (0 until previous.length()).map(previous::getJSONObject).filterNot { it.getString("id") == endpoint.id }
        val explicit = retained.filterNot { it.getString("id").startsWith("mdns:") }
        val discovered = retained.filter { it.getString("id").startsWith("mdns:") }.takeLast(15)
        val added = JSONObject().put("id", endpoint.id).put("address", endpoint.entry.address).put("kind", endpoint.entry.kind.name).put("connectionPath", endpoint.entry.connectionPath.name)
        checkCurrent()
        atomicWrite(file, JSONObject().put("device", endpoint.server.deviceId).put("entries", JSONArray(explicit + discovered + added)).toString())
    } }
    private fun readEntries(server: ServerIdentity): List<Endpoint> {
        val file = File(root, storageKey(server.deviceId) + ".json")
        return if (!file.isFile) emptyList() else {
            val json = JSONObject(AtomicFile(file).openRead().bufferedReader().use { it.readText() }); require(json.getString("device") == server.deviceId)
            val entries = json.getJSONArray("entries")
            (0 until entries.length()).map { entries.getJSONObject(it).let { item -> Endpoint(item.getString("id"), server, ServiceEntry(item.getString("address"), AccessKind.valueOf(item.getString("kind")), ConnectionPath.valueOf(item.optString("connectionPath", "DIRECT")))) } }
        }
    }
    override suspend fun list(server: ServerIdentity) = mutex.withLock { androidIo { readEntries(server) } }
    suspend fun mergeCloud(server: ServerIdentity, fresh: List<Endpoint>, checkCurrent: suspend () -> Unit = {}, fromNas: Boolean = false) = mutex.withLock {
        checkCurrent()
        androidIo {
        checkCurrent()
        require(fresh.all { it.entry.transport == EndpointTransport.HTTP })
        val previous = readEntries(server)
        val entries = if (fromNas) mergeNasEndpoints(server, previous, fresh) else mergeCloudEndpoints(server, previous, fresh)
        if (previous == entries) return@androidIo
        // Validate again at the persistence boundary; never accept credential-bearing URLs.
        entries.forEach { val uri=URI(it.entry.address); require(uri.host!=null && uri.userInfo==null && uri.fragment==null && uri.rawQuery==null && uri.scheme in setOf("http","https")); require(it.entry.kind!=AccessKind.PUBLIC_NETWORK || uri.scheme=="https") }
        root.mkdirs()
        checkCurrent()
        atomicWrite(File(root,storageKey(server.deviceId)+".json"),JSONObject().put("device",server.deviceId).put("entries",JSONArray(entries.map {
            JSONObject().put("id",it.id).put("address",it.entry.address).put("kind",it.entry.kind.name).put("connectionPath",it.entry.connectionPath.name)
        })).toString())
    } }
    override suspend fun replace(server: ServerIdentity, entries: List<Endpoint>) = mutex.withLock { androidIo {
        require(entries.map { it.id }.distinct().size == entries.size)
        entries.forEach {
            require(it.server == server && it.id.isNotBlank() && it.entry.transport == EndpointTransport.HTTP)
            val uri = URI(it.entry.address); require(uri.host != null && uri.userInfo == null && uri.fragment == null && uri.rawQuery == null && uri.scheme in setOf("http", "https"))
            require(it.entry.kind != AccessKind.PUBLIC_NETWORK || uri.scheme == "https")
        }
        root.mkdirs()
        atomicWrite(File(root, storageKey(server.deviceId) + ".json"), JSONObject().put("device", server.deviceId).put("entries", JSONArray(entries.map {
            JSONObject().put("id", it.id).put("address", it.entry.address).put("kind", it.entry.kind.name).put("connectionPath", it.entry.connectionPath.name)
        })).toString())
    } }
}
