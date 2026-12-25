package com.hea.cli.mobile.storage

import android.content.Context
import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.common.scope.ServerRecord
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Display/discovery directory only. Account selection and grants live in the KMP index. */
internal class AndroidServerRegistry(context: Context) {
    private val file = File(context.noBackupFilesDir, "mobile-client/app/servers.json")
    private val mutex = Mutex()
    private fun read(): List<JSONObject> {
        val json = openAtomicReadOrNull(file)?.bufferedReader()?.use { JSONObject(it.readText()) }
            ?: return emptyList()
        val array = json.getJSONArray("servers")
        return (0 until array.length()).map(array::getJSONObject)
    }
    suspend fun servers() = mutex.withLock { androidIo { read().map {
        ServerRecord(ServerIdentity(it.getString("device")), it.stringOrNull("access"), it.stringOrNull("display"))
    } } }
    suspend fun remove(server: ServerRecord) = mutex.withLock { androidIo {
        val rows = read()
        val old = rows.single { it.getString("device") == server.identity.deviceId }
        check(old.stringOrNull("access") == server.accessName && old.stringOrNull("display") == server.displayName)
        atomicWrite(file, JSONObject().put("servers", JSONArray(rows - old)).toString())
    } }
    suspend fun saveServer(server: ServerRecord, current: () -> Boolean = { true }) = mutex.withLock { androidIo {
        check(current())
        val rows = read().filterNot { it.getString("device") == server.identity.deviceId } +
            JSONObject().put("device", server.identity.deviceId).put("access", server.accessName).put("display", server.displayName)
        file.parentFile!!.mkdirs()
        check(current())
        atomicWrite(file, JSONObject().put("servers", JSONArray(rows)).toString())
    } }
}
