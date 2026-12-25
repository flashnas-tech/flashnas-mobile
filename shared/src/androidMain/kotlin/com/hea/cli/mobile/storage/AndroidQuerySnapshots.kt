package com.hea.cli.mobile.storage

import android.util.AtomicFile
import com.hea.cli.common.storage.AccountStorage
import com.hea.cli.common.storage.CacheKind
import com.hea.cli.mobile.client.QuerySnapshotStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import java.io.File
import java.security.MessageDigest

/** Uses the existing cache manager's accounting/clear path, never tasks/offline files. */
class AndroidQuerySnapshots(private val locations: AccountStorage, private val caches: AndroidCacheManager, private val miniApps: Boolean = false) : QuerySnapshotStore {
    override val scope = locations.scope
    private fun directory() = File(caches.directory(File(locations.cache.value), if (miniApps) CacheKind.DIRECTORY_METADATA else CacheKind.ALBUM_METADATA), if (miniApps) "mini-queries" else "query-pages")
    private fun file(key: String) = File(directory(), MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) } + ".json")
    override suspend fun read(key: String): JsonObject? = withContext(Dispatchers.IO) {
        val file=file(key)
        if(!file.exists()) return@withContext null
        try { Json.parseToJsonElement(AtomicFile(file).openRead().bufferedReader().use { it.readText() }) as? JsonObject }
        catch(_: java.io.FileNotFoundException) { null }
        catch(_: kotlinx.serialization.SerializationException) { null }
        catch(_: IllegalArgumentException) { null }
    }
    override suspend fun write(key: String,value: JsonObject) = withContext(Dispatchers.IO) {
        val file=file(key);check(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs())
        atomicWrite(file,value.toString())
    }
    override suspend fun remove(key: String) = withContext(Dispatchers.IO) { AtomicFile(file(key)).delete() }
    override suspend fun visitPages(visit: suspend (JsonObject) -> Unit) = withContext(Dispatchers.IO) {
        directory().listFiles().orEmpty().filter { it.name.endsWith(".json") }.forEach { file ->
            val value = try { Json.parseToJsonElement(AtomicFile(file).openRead().bufferedReader().use { it.readText() }) as? JsonObject }
                catch (_: java.io.FileNotFoundException) { null }
                catch (_: kotlinx.serialization.SerializationException) { null }
                catch (_: IllegalArgumentException) { null }
            value?.let { visit(it) }
        }
    }
    override suspend fun clear() = withContext(Dispatchers.IO) {
        directory().listFiles().orEmpty().forEach { file -> check(!file.exists() || file.delete()) { "query_cache_clear_failed" } }
    }
}
