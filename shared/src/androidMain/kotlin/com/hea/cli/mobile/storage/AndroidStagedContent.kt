package com.hea.cli.mobile.storage

import com.hea.cli.common.storage.*
import com.hea.cli.fs.ContentRef
import kotlinx.coroutines.*
import java.io.File
import java.io.IOException
import java.util.UUID

/** Uses the existing account DB; no schema migration or global directory scavenging. */
internal class AndroidStagedContent(
    private val database: AccountDatabase,
    private val content: AndroidContentAccess,
    private val caches: AndroidCacheManager,
) : StagingRecoveryStore {
    private val scope = content.locations.scope
    private val records get() = database.records()
    companion object {
        const val KIND = "content-staging"
        val processOwner: String = UUID.randomUUID().toString()
        private const val PAGE_SIZE = 200
    }
    suspend fun register(final: File, files: List<File>): StagedContent {
        val record = StagedContent(UUID.randomUUID().toString(), processOwner, scope, content.reference(final).id,
            files.map { content.reference(it).id })
        validatedFiles(record)
        records.put(StoredRecord(KIND, record.id, StagedContentCodec.encode(record), System.currentTimeMillis()))
        return record
    }
    override suspend fun entries(): Map<String, String> = buildMap {
        var offset = 0L
        while (true) {
            val page = records.page(KIND, PAGE_SIZE, offset)
            if (page.isEmpty()) break
            page.forEach { put(it.recordKey, it.json) }; offset += page.size
        }
    }
    override suspend fun references(): Set<String> = database.readOnlySnapshot {
        buildSet {
            val db = database.openHelper.readableDatabase
            // Read all refs in one SQLite snapshot; corrupted JSON aborts the entire recovery.
            db.query("SELECT json FROM records WHERE kind='content'").use { rows ->
                while (rows.moveToNext()) {
                    val json = rows.getString(0)
                    require(org.json.JSONObject(json).getString("ref").isNotBlank())
                    addAll(StagedContentCodec.references(json))
                }
            }
            db.query("SELECT json FROM tasks").use { rows ->
                while (rows.moveToNext()) {
                    val json = rows.getString(0)
                    com.hea.cli.mobile.task.TaskJson.decode(json, scope)
                    addAll(StagedContentCodec.references(json))
                }
            }
        }
    }
    internal fun validatedFiles(record: StagedContent): List<File> {
        require(record.scope == scope)
        val locations = content.locations
        val roots = listOf(File(locations.offline.value), File(locations.downloadWork.value)) +
            listOf(CacheKind.THUMBNAILS, CacheKind.MEDIA_PREVIEWS, CacheKind.FILE_CONTENT).map {
                caches.directory(File(locations.cache.value), it)
            }
        val allowed = roots.map { it.canonicalFile }
        return record.files.map { encoded ->
            val file = requireNotNull(content.privateFile(ContentRef(encoded)))
            // Canonical re-encoding rejects symlink aliases, traversal and noncanonical journal paths.
            require(content.reference(file).id == encoded && file.parentFile in allowed)
            val stem = file.name.removeSuffix(".part").removeSuffix(".blob")
            require(StagedContentCodec.validId(stem) && (file.name.endsWith(".part") || file.name.endsWith(".blob")))
            require(!file.exists() || file.isFile)
            file
        }.also { require(record.ref in record.files) }
    }
    override suspend fun deleteFiles(record: StagedContent) {
        validatedFiles(record).forEach { file -> if (file.exists() && !file.delete()) throw IOException("staging_cleanup_failed") }
    }
    override suspend fun forget(id: String) { records.delete(KIND, id) }
    suspend fun recover() = recoverStagedContent(scope, processOwner, this)
    /** Published content is safe even when journal removal fails. Retry on a later process start. */
    suspend fun published(record: StagedContent) = withContext(NonCancellable) {
        try { forget(record.id) } catch (_: Exception) { /* preserve ownership for recovery */ }
    }
    suspend fun discard(record: StagedContent) = withContext(NonCancellable + Dispatchers.IO) {
        try { deleteFiles(record); forget(record.id) } catch (_: Exception) { /* retry only this record on restart */ }
    }
}
