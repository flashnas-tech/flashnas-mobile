package com.hea.cli.mobile.storage

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.AtomicFile
import com.hea.cli.protocol.common.Outcome
import org.json.JSONObject
import java.util.UUID

/** Grant IDs are account-scoped; raw provider URI never enters a backup policy. */
class AndroidDocumentGrants(context: Context, private val database: AccountDatabase, private val checkOpen: () -> Unit) {
    private val application = context.applicationContext
    private val resolver = application.contentResolver
    private val registry = FileGrantRegistry(application)
    suspend fun retain(uri: Uri, write: Boolean = false): Outcome<String> = androidIo {
        checkOpen(); require(uri.scheme == "content")
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or if (write) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0
        val existing = resolver.persistedUriPermissions.firstOrNull { it.uri == uri }
        if (existing == null || (write && !existing.isWritePermission)) resolver.takePersistableUriPermission(uri, flags)
        val persisted = resolver.persistedUriPermissions.firstOrNull { it.uri == uri }
        require(persisted?.isReadPermission == true && (!write || persisted.isWritePermission)) {
            "provider did not grant the requested persistable permission"
        }
        val id = UUID.randomUUID().toString()
        database.records().put(StoredRecord("provider_grant", id, JSONObject().put("uri", uri.toString()).put("flags", flags).toString(), System.currentTimeMillis()))
        registry.retain(uri)
        id
    }
    suspend fun resolve(id: String): Uri? {
        checkOpen()
        val record = database.records().get("provider_grant", id) ?: return null
        val uri = Uri.parse(JSONObject(record.json).getString("uri"))
        return uri.takeIf { resolver.persistedUriPermissions.any { grant -> grant.uri == uri && grant.isReadPermission } }
    }
    suspend fun forget(id: String): Outcome<Unit> = androidIo {
        checkOpen()
        val record = database.records().get("provider_grant", id) ?: return@androidIo Unit
        val uri = Uri.parse(JSONObject(record.json).getString("uri"))
        database.records().delete("provider_grant", id)
        if (registry.release(uri)) {
            try {
                resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            } catch (_: SecurityException) {
                // The provider may have revoked the grant already; the account
                // reference is still gone and the next resolve will fail closed.
            }
        }
    }

    /** App-wide reference counts prevent one account from revoking another account's grant. */
    private class FileGrantRegistry(context: Context) {
        private val file = AtomicFile(java.io.File(context.noBackupFilesDir, "mobile-client/app/provider-grants.json"))

        init {
            file.baseFile.parentFile?.mkdirs()
        }

        fun retain(uri: Uri) = synchronized(lock) {
            val values = read()
            values.put(uri.toString(), values.optInt(uri.toString(), 0) + 1)
            write(values)
        }

        fun release(uri: Uri): Boolean = synchronized(lock) {
            val values = read()
            val key = uri.toString()
            val count = values.optInt(key, 0)
            if (count <= 1) {
                values.remove(key)
                write(values)
                true
            } else {
                values.put(key, count - 1)
                write(values)
                false
            }
        }

        private fun read(): JSONObject = try {
            if (!file.baseFile.exists()) JSONObject()
            else file.openRead().bufferedReader().use { JSONObject(it.readText()) }
        } catch (_: Exception) { JSONObject() }

        private fun write(values: JSONObject) {
            val output = file.startWrite()
            try {
                output.write(values.toString().toByteArray(Charsets.UTF_8))
                file.finishWrite(output)
            } catch (error: Exception) {
                file.failWrite(output)
                throw error
            }
        }

        private companion object { val lock = Any() }
    }
}
