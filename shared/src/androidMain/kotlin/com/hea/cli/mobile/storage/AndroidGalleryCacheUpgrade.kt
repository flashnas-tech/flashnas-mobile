package com.hea.cli.mobile.storage

import androidx.room.withTransaction
import com.hea.cli.common.storage.CacheKind
import com.hea.cli.common.storage.StagedContent
import com.hea.cli.common.storage.StagedContentCodec
import com.hea.cli.fs.ContentRef
import com.hea.cli.fs.FsContentVariant
import java.io.File
import java.nio.file.Files
import java.util.UUID
import org.json.JSONObject

/** Called with the account publication mutex. Older content rows used the same flag for browse and pin. */
internal suspend fun migrateGalleryCache(db: AccountDatabase, access: AndroidContentAccess, caches: AndroidCacheManager,
                                        staging: AndroidStagedContent) {
    val locations = access.locations
    val offline = File(locations.offline.value).canonicalFile
    if (offline.list().isNullOrEmpty()) return
    val records = db.records()
    val connection = db.openHelper.readableDatabase
    val variants = mapOf(FsContentVariant.THUMBNAIL to CacheKind.THUMBNAILS, FsContentVariant.PREVIEW to CacheKind.MEDIA_PREVIEWS)
    val retired = mutableListOf<Pair<File, StagedContent>>()
    val leases = mutableListOf<AutoCloseable>()
    try {
        db.withTransaction {
            val candidates = mutableListOf<StoredRecord>()
            val refCounts = mutableMapOf<String, Int>()
            val originals = mutableSetOf<String>()
            connection.query("SELECT recordKey,json,savedAt FROM records WHERE kind='content'").use { rows ->
                while (rows.moveToNext()) {
                    val key = rows.getString(0)
                    val raw = rows.getString(1)
                    val json = JSONObject(raw)
                    val ref = json.optString("ref")
                    refCounts[ref] = 1 + (refCounts[ref] ?: 0)
                    if (!json.optBoolean("offline")) continue
                    val path = json.optString("path")
                    if (path.isEmpty()) continue
                    if (key == storageKey(path + "\u0000" + FsContentVariant.ORIGINAL.name)) originals.add(path)
                    else if (!json.has("explicit")) candidates.add(StoredRecord("content", key, raw, rows.getLong(2)))
                }
            }
            if (candidates.isEmpty()) return@withTransaction
            val taskRefs = mutableSetOf<String>()
            connection.query("SELECT json FROM tasks").use { rows ->
                while (rows.moveToNext()) taskRefs.addAll(StagedContentCodec.references(rows.getString(0)).filter { it.startsWith("hea-private:") })
            }
            for (row in candidates) {
                val json = JSONObject(row.json)
                val ref = ContentRef(json.getString("ref"))
                val path = json.getString("path")
                if (path in originals || ref.id in taskRefs || refCounts[ref.id] != 1) continue
                val kind = variants.entries.firstOrNull { row.recordKey == storageKey(path + "\u0000" + it.key.name) }?.value ?: continue
                val source = runCatching { access.privateFile(ref) }.getOrNull() ?: continue
                if (source.parentFile != offline || access.reference(source) != ref || !source.name.endsWith(".blob") ||
                    !StagedContentCodec.validId(source.name.removeSuffix(".blob")) || !source.isFile ||
                    source.length() != json.optLong("size", -1) || caches.isProtected(source)) continue
                val directory = caches.directory(File(locations.cache.value), kind)
                val dest = File(directory, UUID.randomUUID().toString() + ".blob")
                // A rolled-back transaction can only leave a rebuildable cache file. After commit the
                // old file belongs to its staging ticket, including if the process dies before retirement.
                caches.withCacheFileLock {
                    try { Files.createLink(dest.toPath(), source.toPath()) }
                    catch (_: java.io.IOException) { source.copyTo(dest) }
                    leases.add(caches.protect(dest))
                }
                val ticket = staging.register(source, listOf(source))
                records.put(row.copy(json = json.put("ref", access.reference(dest).id).put("offline", false).toString()))
                retired.add(source to ticket)
            }
        }
    } finally {
        leases.forEach { it.close() }
    }
    if (retired.isEmpty()) return
    caches.invalidateContent(locations.scope)
    db.withTransaction {
        for ((source, ticket) in retired) {
            caches.retire(source)
            if (!source.exists()) staging.forget(ticket.id)
        }
    }
}
