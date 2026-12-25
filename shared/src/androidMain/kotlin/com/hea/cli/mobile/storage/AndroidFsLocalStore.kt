package com.hea.cli.mobile.storage

import androidx.room.withTransaction
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.storage.AccountStorage
import com.hea.cli.common.storage.CacheKind
import com.hea.cli.fs.*
import com.hea.cli.mobile.client.MicroThumbnailKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID

class AndroidFsLocalStore(
    private val locations: AccountStorage,
    private val database: AccountDatabase,
    private val contentAccess: AndroidContentAccess,
    private val caches: AndroidCacheManager,
    private val checkOpen: () -> Unit,
    private val invalidateQueries: suspend () -> Unit = {},
) : FsLocalStore, PreviewCacheIndex, com.hea.cli.mobile.client.AccountMetadataCache {
    override val scope: AccountScope = locations.scope
    override val retainOrdinaryReads = false
    private val mutex = caches.accountLock(scope)
    private val records get() = database.records()
    private val micro by lazy {
        MicroThumbnailStore(caches.bucketPath(File(locations.cache.value), CacheKind.THUMBNAILS), scope)
    }

    // No open file or lease is held between batches. Recheck both epochs before
    // opening a previously matched blob, and before handing off its pixels.
    internal inner class LocalThumbnail(private val ref: ContentRef, private val bytes: Long,
                                        private val version: Long, private val epoch: Long) {
        private fun current() = caches.currentMicroVersion(scope, epoch) && caches.contentVersion(scope) == version
        private fun requireOpen() {
            try { checkOpen() }
            catch (e: CancellationException) { throw e }
            catch (_: IllegalStateException) { throw CancellationException("thumbnail_account_closed") }
        }
        fun <T : Any> read(decode: (File) -> T?): T? {
            requireOpen()
            if (!current()) return null
            return try {
                val file = contentAccess.privateFile(ref) ?: return null
                caches.protect(file).use {
                    if (file.length() != bytes) return null
                    decode(file)?.takeIf { requireOpen(); current() }
                }
            } catch (_: SecurityException) {
                null
            } catch (_: IOException) {
                null // A concurrent trim or corrupt file falls back to the ordinary Fs lookup.
            } catch (_: IllegalArgumentException) {
                null // A malformed reference or unsupported file cannot discard other hits.
            }
        }
    }

    /** Match a whole visible row once. Only candidates with a proven version can be decoded. */
    internal suspend fun localThumbnails(
        keys: List<MicroThumbnailKey>, epoch: Long,
    ): Map<MicroThumbnailKey, LocalThumbnail> {
        if (keys.isEmpty() || keys.size > 90) return emptyMap()
        val ids = keys.filter { it.versioned }.associateBy { key(AccessPath(it.path), FsContentVariant.THUMBNAIL) }
        val version = caches.contentVersion(scope)
        if (ids.isEmpty()) return emptyMap()
        checkOpen()
        val rows = records.getMany("content", ids.keys.toList()).mapNotNull { record ->
            try { record.recordKey to JSONObject(record.json) }
            catch (_: org.json.JSONException) { null }
        }.toMap()
        val unstamped = ids.mapNotNull { (id, key) ->
            val row = rows[id] ?: return@mapNotNull null
            if (row.stringOrNull("thumbnailSource") == null) storageKey(key.path) else null
        }
        val known = if (unstamped.isEmpty()) emptyMap() else records.getMany("node", unstamped).associateBy { it.recordKey }
        val result = mutableMapOf<MicroThumbnailKey, LocalThumbnail>()
        for ((id, source) in ids) {
            val row = rows[id] ?: continue
            currentCoroutineContext().ensureActive()
            checkOpen()
            if (!caches.currentMicroVersion(scope, epoch)) break
            try {
                if (row.optBoolean("invalidated", false)) continue
                val stamp = row.stringOrNull("thumbnailSource")
                if (stamp == null) {
                    val cached = known[storageKey(source.path)] ?: continue
                    if (MicroThumbnailKey.from(decodeNode(JSONObject(cached.json))) != source) continue
                } else if (stamp != source.identity(scope)) continue
                result[source] = LocalThumbnail(ContentRef(row.getString("ref")), row.getLong("size"), version, epoch)
            } catch (_: org.json.JSONException) {
                // Ignore just this record.
            } catch (_: IllegalArgumentException) {
                // Invalid retained ref or unsupported image. Other leases are independent.
            }
        }
        checkOpen()
        return if (version == caches.contentVersion(scope) && caches.currentMicroVersion(scope, epoch)) result else emptyMap()
    }

    internal fun readMicro(keys: List<MicroThumbnailStore.Digest>) =
        caches.withCacheFileLock { checkOpen(); micro.readIds(keys) }

    internal fun rawMicroAllowance() = caches.withCacheFileLock {
        checkOpen()
        micro.rawAllowance()
    }

    internal fun writeMicro(tiles: List<Pair<MicroThumbnailKey, ByteArray>>,
                            version: Long, valid: () -> Boolean) = caches.withCacheFileLock {
        if (valid() && caches.currentMicroVersion(scope, version)) {
            checkOpen()
            micro.writeBatch(tiles)
        } else 0
    }

    private fun removeMicro(path: AccessPath) = caches.withCacheFileLock {
        caches.invalidateMicro(scope)
        if (!micro.remove(path.normalized().value)) micro.clear()
    }
    internal val staging = AndroidStagedContent(database, contentAccess, caches)
    private var recoveredStaging = false
    private suspend fun recoverStagingLocked() {
        if (!recoveredStaging) {
            val result = staging.recover()
            if (result.deferred > 0) android.util.Log.w("MobileCache", "staging recovery deferred: ${result.deferred}")
            recoveredStaging = true
        }
    }
    suspend fun recoverStaging() = withContext(Dispatchers.IO) { mutex.withLock { checkOpen(); recoverStagingLocked() } }
    internal suspend fun stageContent(final: File, files: List<File>) = withContext(Dispatchers.IO) {
        mutex.withLock { checkOpen(); recoverStagingLocked(); staging.register(final, files) }
    }
    fun nativeContent(remote: FsRemoteSource, checkPublication: suspend () -> Unit = {}): FsNativeContentAccess =
        AndroidFsNativeContent(this, remote, contentAccess, caches, checkOpen, checkPublication)
    internal suspend fun nativeDestination(path: AccessPath, variant: FsContentVariant) = mutex.withLock {
        checkOpen()
        val row = records.get("content", key(path, variant))
        val saved = row != null && JSONObject(row.json).optBoolean("offline")
        val directory = if (saved) File(locations.offline.value) else cacheDirectory(variant)
        caches.contentVersion(scope) to directory
    }

    internal suspend fun retainNative(path: AccessPath, variant: FsContentVariant, value: FsNativeContent, version: Long): FsResult<Unit> =
        withContext(Dispatchers.IO) { mutex.withLock {
            checkOpen()
            if (caches.contentVersion(scope) != version) return@withLock FsResult.Failure(FsError.RemoteFailure("content_invalidated"))
            try {
                val old = records.get("content", key(path, variant))?.let { JSONObject(it.json) }
                records.put(StoredRecord("content", key(path, variant), JSONObject().put("ref", value.ref.id)
                    .put("path", path.normalized().value).put("size", value.sizeBytes).put("revision", value.revision)
                    .put("variant",variant.name).put("modified",value.previewVersion?.modified).put("previewName",value.previewVersion?.name)
                    .put("thumbnailSource", value.thumbnailSource?.let { MicroThumbnailKey.from(it).identity(scope) })
                    .put("offline", old?.optBoolean("offline") == true)
                    .also { if (old?.optBoolean("explicit") == true) it.put("explicit", true) }.toString(), System.currentTimeMillis()))
                // The new index is committed. Failure to reclaim an old blob must not delete the new one.
                old?.let { previous ->
                    runCatching {
                        val ref = ContentRef(previous.getString("ref"))
                        if (ref != value.ref) contentAccess.privateFile(ref)?.let(caches::retire)
                    }
                }
                FsResult.Success(Unit)
            } catch (_: IOException) { FsResult.Failure(FsError.LocalContentMissing) }
            catch (_: android.database.sqlite.SQLiteException) { FsResult.Failure(FsError.LocalContentMissing) }
        } }

    override suspend fun originalVersion(path: AccessPath): PreviewVersion? = withContext(Dispatchers.IO) {
        checkOpen()
        val row = records.get("content",key(path,FsContentVariant.ORIGINAL)) ?: return@withContext null
        val value = JSONObject(row.json)
        val name = value.stringOrNull("previewName") ?: return@withContext null
        PreviewVersion(name,value.getLong("size"),value.stringOrNull("modified"))
    }

    private fun previewPart(record: StoredRecord): PreviewPart? {
        val value = JSONObject(record.json)
        if (value.optBoolean("offline") || value.optBoolean("explicit")) return null
        val path=AccessPath(value.getString("path"))
        val name = value.stringOrNull("variant")
        val variant = FsContentVariant.entries.firstOrNull {
            if (name == null) key(path, it) == record.recordKey else it.name == name
        } ?: return null
        val ref=ContentRef(value.getString("ref"))
        val file=contentAccess.privateFile(ref) ?: return null
        if (!file.isFile || file.length()!=value.getLong("size") ||
            !file.canonicalFile.toPath().startsWith(caches.bucketPath(File(locations.cache.value), bucket(variant)).canonicalFile.toPath())) return null
        return PreviewPart(scope,path,variant,ref,file.length(),record.savedAt,value.stringOrNull("modified"))
    }
    override suspend fun previewParts(path: AccessPath?): List<PreviewPart> = withContext(Dispatchers.IO) {
        checkOpen()
        if (path!=null) return@withContext FsContentVariant.entries.mapNotNull {
            records.get("content",key(path,it))?.let(::previewPart)
        }
        val parts=mutableListOf<PreviewPart>()
        var offset=0L
        do {
            currentCoroutineContext().ensureActive()
            val page=records.page("content",200,offset)
            page.mapNotNullTo(parts,::previewPart)
            offset+=page.size
        } while (page.size==200)
        parts
    }
    override suspend fun removePreviewPart(part: PreviewPart): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            checkOpen()
            if (part.scope!=scope) return@withLock false
            val id=key(part.path,part.variant)
            val record=records.get("content",id) ?: return@withLock false
            if (previewPart(record)!=part) return@withLock false
            val file=contentAccess.privateFile(part.ref) ?: return@withLock false
            val deleted=caches.withCacheFileLock { !caches.isProtected(file) && file.delete() }
            if (deleted) {
                removeMicro(part.path)
                records.delete("content",id)
            }
            deleted
        }
    }

    override suspend fun retainedThumbnail(node: FsNode, localOnly: Boolean) =
        retained(node.path, FsContentVariant.THUMBNAIL, MicroThumbnailKey.from(node), localOnly)

    override suspend fun retainedContent(path: AccessPath, variant: FsContentVariant) = retained(path, variant)

    private suspend fun retained(path: AccessPath, variant: FsContentVariant, source: MicroThumbnailKey? = null,
                                 localOnly: Boolean = false): FsResult<FsRead<ContentRef>>? = withContext(Dispatchers.IO) {
        // Already retained blobs need neither promotion nor a second index lookup.
        checkOpen()
        val row = records.get("content", key(path, variant)) ?: return@withContext null
        val json = JSONObject(row.json)
        if (json.optBoolean("invalidated", false)) return@withContext null
        if (source != null && source.versioned) {
            val previous = json.stringOrNull("thumbnailSource")
            if (previous != null) {
                if (previous != source.identity(scope)) return@withContext null
            } else {
                // Old rows may predate source stamps. Only reuse a proven match to build a durable tile.
                val known = stat(path)?.value?.let { MicroThumbnailKey.from(it) }
                if (known != null && known != source || known == null && !localOnly) return@withContext null
            }
        }
        val ref = ContentRef(json.getString("ref"))
        val file = contentAccess.privateFile(ref)
        if (file == null || !file.isFile || file.length() != json.getLong("size")) null
        else FsResult.Success(FsRead(ref, FsSource.LOCAL, row.savedAt, stale = true))
    }
    override suspend fun entryCount(): Long = withContext(Dispatchers.IO) { checkOpen(); records.count("node") }
    override suspend fun clearRebuildable() = withContext(Dispatchers.IO) {
        mutex.withLock {
            checkOpen()
            caches.withCacheFileLock { caches.invalidateMicro(scope); micro.clear() }
            database.withTransaction {
                val offlinePaths = mutableSetOf<String>()
                var offset = 0L
                while(true) {
                    val page = records.page("content", 200, offset)
                    if(page.isEmpty()) break
                    for(record in page) {
                        val json = JSONObject(record.json)
                        if(json.optBoolean("offline", false)) json.stringOrNull("path")?.let(offlinePaths::add)
                    }
                    offset += page.size
                }
                for(kind in listOf("directory", "node", "content")) {
                    offset = 0
                    while(true) {
                        val page = records.page(kind, 200, offset)
                        if(page.isEmpty()) break
                        var retained = 0L
                        for(record in page) {
                            val json = JSONObject(record.json)
                            val keep = kind == "content" && json.optBoolean("offline", false) ||
                                kind == "node" && json.stringOrNull("path") in offlinePaths
                            if(keep) retained++ else records.delete(kind, record.recordKey)
                        }
                        offset += retained
                    }
                }
            }
        }
    }
    private fun key(path: AccessPath, variant: FsContentVariant) = storageKey(path.normalized().value + "\u0000" + variant.name)
    private fun directoryKey(path: AccessPath, options: FsListOptions) = storageKey(
        path.normalized().value + "\u0000" + options.cacheKeyParts().joinToString("|"))
    override suspend fun directory(path: AccessPath, options: FsListOptions): FsRead<FsDirectory>? = withContext(Dispatchers.IO) {
        checkOpen()
        records.get("directory", directoryKey(path, options))?.let {
            val json = JSONObject(it.json)
            val entries = json.getJSONArray("entries")
            FsRead(FsDirectory(path.normalized(), (0 until entries.length()).map { index -> decodeNode(entries.getJSONObject(index)) },
                json.getInt("page"), json.getBoolean("more")), FsSource.LOCAL, it.savedAt, stale = true)
        }
    }
    override suspend fun stat(path: AccessPath): FsRead<FsNode>? = withContext(Dispatchers.IO) {
        checkOpen()
        records.get("node", storageKey(path.normalized().value))?.let { FsRead(decodeNode(JSONObject(it.json)), FsSource.LOCAL, it.savedAt, stale = true) }
    }
    override suspend fun content(path: AccessPath, variant: FsContentVariant): FsRead<ContentRef>? = withContext(Dispatchers.IO) {
        checkOpen()
        records.get("content", key(path, variant))?.let {
            val json = JSONObject(it.json)
            if (json.optBoolean("invalidated", false)) return@let null
            val ref = ContentRef(json.getString("ref"))
            val file = contentAccess.privateFile(ref)
            if (file == null || !file.isFile || file.length() != json.getLong("size")) null
            else { file.setLastModified(System.currentTimeMillis()); FsRead(ref, FsSource.LOCAL, it.savedAt, stale = true) }
        }
    }
    override suspend fun saveDirectory(value: FsRead<FsDirectory>, options: FsListOptions): FsResult<Unit> = operation {
        require(value.complete && value.value.page == options.page)
        database.withTransaction {
            records.put(StoredRecord("directory", directoryKey(value.value.path, options), JSONObject().put("path", value.value.path.normalized().value)
                .put("entries", JSONArray(value.value.entries.map(::encodeNode))).put("page", value.value.page)
                .put("more", value.value.hasMore).toString(), value.cachedAtEpochMillis))
            // A cached directory is also the source of offline stat results for
            // its children; commit both indexes atomically with the page.
            value.value.entries.forEach { node ->
                putNode(node, value.cachedAtEpochMillis)
            }
        }
    }
    override suspend fun saveStat(value: FsRead<FsNode>): FsResult<Unit> = operation {
        require(value.complete)
        database.withTransaction { putNode(value.value, value.cachedAtEpochMillis) }
    }
    /** Gallery pages also refresh file facts; batch one page in one transaction. */
    suspend fun cachedNodes(page: Int, size: Int): List<FsNode> = withContext(Dispatchers.IO) {
        checkOpen()
        records.page("node", size, (page-1).toLong()*size).map { decodeNode(JSONObject(it.json)) }
    }
    suspend fun saveNodes(nodes: List<FsNode>, observedAt: Long): FsResult<Unit> = operation {
        database.withTransaction { nodes.forEach { putNode(it, observedAt) } }
    }
    private suspend fun putNode(node: FsNode, observedAt: Long) {
        val nodeKey = storageKey(node.path.normalized().value)
        val previous = records.get("node", nodeKey)?.let { decodeNode(JSONObject(it.json)) }
        if (previous != null && (!PreviewFiles.version(previous).matches(PreviewFiles.version(node)) ||
                previous.id != node.id || previous.revision != node.revision)) {
            caches.invalidateContent(scope)
            removeMicro(node.path)
            for (variant in FsContentVariant.entries) {
                val saved = records.get("content", key(node.path, variant)) ?: continue
                // Keep the retained file, but never advertise an old blob as the known new version.
                val json = JSONObject(saved.json)
                if (json.optBoolean("offline", false)) records.put(saved.copy(json = json.put("invalidated", true).toString()))
                else records.delete("content", key(node.path, variant))
            }
        }
        records.put(StoredRecord("node", nodeKey, encodeNode(node).toString(), observedAt))
    }
    override suspend fun saveContent(path: AccessPath, variant: FsContentVariant, value: RemoteContent, offline: Boolean): FsResult<FsRead<ContentRef>> =
        operation {
            require(value.sizeBytes >= 0 && value.source.sizeBytes == value.sizeBytes)
            val oldRecord = records.get("content", key(path, variant))
            val oldJson = oldRecord?.let { JSONObject(it.json) }
            val keepOffline = offline || oldJson?.optBoolean("offline", false) == true
            val bucket = if (keepOffline) File(locations.offline.value) else cacheDirectory(variant)
            bucket.mkdirs()
            // Temporary file stays in protected work, never visible as complete or cache-clearable.
            val temporary = File(locations.downloadWork.value, UUID.randomUUID().toString() + ".part")
            val final = File(bucket, UUID.randomUUID().toString() + ".blob")
            val ticket = staging.register(final, listOf(temporary, final, File(final.parentFile, final.name + ".part")))
            var committed = false
            try {
                val reader = value.source.open()
                try {
                    FileOutputStream(temporary).use { output ->
                        var count = 0L
                        while (true) {
                            currentCoroutineContext().ensureActive(); checkOpen()
                            val bytes = reader.read(64 * 1024) ?: break
                            if (bytes.isEmpty() || bytes.size > 64 * 1024 || count + bytes.size > value.sizeBytes) throw IOException("invalid streamed content size")
                            output.write(bytes); count += bytes.size
                        }
                        if (count != value.sizeBytes) throw IOException("incomplete content")
                        output.fd.sync()
                    }
                } finally { withContext(kotlinx.coroutines.NonCancellable) { reader.close() } }
                publish(temporary, final)
                val ref = contentAccess.reference(final)
                val now = System.currentTimeMillis()
                withContext(kotlinx.coroutines.NonCancellable) {
                    records.put(StoredRecord("content", key(path, variant), JSONObject().put("ref", ref.id).put("path", path.normalized().value)
                        .put("size", value.sizeBytes).put("revision", value.revision).put("variant", variant.name).put("offline", keepOffline)
                        .also { if (offline || oldJson?.optBoolean("explicit") == true) it.put("explicit", true) }.toString(), now))
                    committed = true
                    staging.published(ticket)
                }
                oldJson?.let { runCatching { contentAccess.privateFile(ContentRef(it.getString("ref")))?.let(caches::retire) } }
                FsRead(ref, FsSource.LOCAL, now, stale = false)
            } finally { temporary.delete(); if (!committed) staging.discard(ticket) }
        }
    override suspend fun retainOffline(path: AccessPath, variant: FsContentVariant): FsResult<Unit> = operation {
        val saved = records.get("content", key(path, variant)) ?: throw java.io.FileNotFoundException()
        val json = JSONObject(saved.json)
        caches.invalidateContent(scope)
        json.put("explicit", true)
        if (!json.getBoolean("offline")) {
            val old = requireNotNull(contentAccess.privateFile(ContentRef(json.getString("ref"))))
            val destination = File(locations.offline.value, UUID.randomUUID().toString() + ".blob")
            val temporary = File(locations.downloadWork.value, UUID.randomUUID().toString() + ".part")
            val ticket = staging.register(destination, listOf(temporary, destination, File(destination.parentFile, destination.name + ".part")))
            var committed = false
            caches.protect(old).use {
                try {
                    copy(old, temporary)
                    publish(temporary, destination)
                    json.put("ref", contentAccess.reference(destination).id).put("offline", true)
                    withContext(kotlinx.coroutines.NonCancellable) {
                        records.put(saved.copy(json = json.toString()))
                        committed = true
                        staging.published(ticket)
                    }
                    runCatching { caches.retire(old) }
                } finally { temporary.delete(); if (!committed) staging.discard(ticket) }
            }
        } else {
            val existing = contentAccess.privateFile(ContentRef(json.getString("ref")))
            if (existing == null || !existing.isFile || existing.length() != json.getLong("size")) throw java.io.FileNotFoundException()
            records.put(saved.copy(json = json.toString()))
        }
    }
    override suspend fun removeOffline(path: AccessPath): FsResult<Unit> = operation {
        caches.invalidateContent(scope)
        removeMicro(path)
        for (variant in FsContentVariant.entries) {
            val saved = records.get("content", key(path, variant)) ?: continue
            val json = JSONObject(saved.json)
            if (json.getBoolean("offline")) {
                val file = requireNotNull(contentAccess.privateFile(ContentRef(json.getString("ref"))))
                records.delete("content", key(path, variant))
                caches.retire(file)
            }
        }
    }

    /** Invalidate only affected subtrees and directory pages; keep offline snapshots. */
    override suspend fun invalidate(change: FsInvalidation): FsResult<Unit> = operation {
        invalidateQueries()
        caches.invalidateContent(scope)
        val subtrees = change.subtrees.map { it.normalized().value }
        if (subtrees.isNotEmpty()) caches.withCacheFileLock {
            caches.invalidateMicro(scope)
            if (!micro.removeSubtrees(subtrees)) micro.clear()
        }
        val directories = change.directories.map { it.normalized().value }.toSet()
        if (subtrees.isNotEmpty() || directories.isNotEmpty()) {
            fun affected(path: String) = subtrees.any { root -> path == root || path.startsWith(root.trimEnd('/') + "/") }
            database.withTransaction {
                for (kind in listOf("directory", "node", "content")) {
                    var offset = 0L
                    while (true) {
                        val page = records.page(kind, 200, offset)
                        if (page.isEmpty()) break
                        var retained = 0L
                        for (record in page) {
                            val json = JSONObject(record.json)
                            val path = json.stringOrNull("path")
                            // Older development caches lack their logical path. Evict those
                            // unprotected entries once; never guess a path from the SHA key.
                            val remove = path == null || affected(path) || (kind == "directory" && path in directories)
                            if (remove && kind == "content" && json.optBoolean("offline", false)) {
                                records.put(record.copy(json = json.put("invalidated", true).toString()))
                            }
                            if (!remove || (kind == "content" && json.optBoolean("offline", false))) {
                                retained++
                                continue
                            }
                            records.delete(kind, record.recordKey)
                        }
                        offset += retained
                    }
                }
            }
        }
        // Unreferenced ordinary blobs stay under the bounded cache manager. Do not
        // unlink while a player holds a lease, or while the DB could still roll back.
    }
    private fun cacheDirectory(variant: FsContentVariant) = caches.directory(File(locations.cache.value), bucket(variant))
    private fun bucket(variant: FsContentVariant) = when (variant) {
        FsContentVariant.THUMBNAIL -> CacheKind.THUMBNAILS
        FsContentVariant.PREVIEW -> CacheKind.MEDIA_PREVIEWS
        FsContentVariant.ORIGINAL -> CacheKind.FILE_CONTENT
    }
    private suspend fun publish(temporary: File, destination: File) {
        if (temporary.renameTo(destination)) return
        // Work and cache can be on different filesystems. Stage on the final filesystem
        // before the atomic rename; readers never see a partially copied blob.
        val staging = File(destination.parentFile, destination.name + ".part")
        try {
            copy(temporary, staging)
            if (!staging.renameTo(destination)) throw IOException("content publication failed")
            if (temporary.exists() && !temporary.delete()) throw IOException("staging_cleanup_failed")
        } finally { staging.delete() }
    }
    private suspend fun copy(source: File, destination: File) {
        source.inputStream().use { input -> FileOutputStream(destination).use { output ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive(); checkOpen()
                val count = input.read(buffer); if (count < 0) break
                output.write(buffer, 0, count)
            }
            output.fd.sync()
        } }
    }
    private suspend fun <T> operation(block: suspend () -> T): FsResult<T> = withContext(Dispatchers.IO) {
        mutex.withLock {
            try { checkOpen(); recoverStagingLocked(); FsResult.Success(block()) }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: IOException) { FsResult.Failure(FsError.LocalContentMissing) }
            catch (_: android.database.sqlite.SQLiteException) { FsResult.Failure(FsError.LocalContentMissing) }
            catch (_: SecurityException) { FsResult.Failure(FsError.InvalidPath("permission_denied")) }
            catch (_: IllegalArgumentException) { FsResult.Failure(FsError.InvalidPath("invalid_local_input")) }
            catch (_: org.json.JSONException) { FsResult.Failure(FsError.LocalContentMissing) }
        }
    }
    private fun encodeNode(node: FsNode): JSONObject = with(node) {
        JSONObject().put("id", id).put("parent", parentId).put("name", name).put("path", path.value)
            .put("childCount", childCount).put("kind", kind.name).put("size", sizeBytes).put("mime", mimeType).put("revision", revision)
            .put("modified", modifiedAt).put("created", createdAt).put("taken", takenAt)
            .put("width", width).put("height", height).put("durationMillis", durationMillis).put("favorite", favorite)
            .put("thumbnail", thumbnailPath?.value).put("motion", motionPhoto)
            .put("motionMetadata", motionPhotoMetadata?.let {
                JSONObject().put("imageFormat", it.imageFormat.name).put("imageMimeType", it.imageMimeType)
                    .put("videoMimeType", it.videoMimeType).put("imageSizeBytes", it.imageSizeBytes)
                    .put("videoSizeBytes", it.videoSizeBytes).put("mergedSizeBytes", it.mergedSizeBytes)
                    .put("profileVersion", it.profileVersion).put("videoOffsetBytes", it.videoOffsetBytes)
            })
    }
    private fun decodeNode(json: JSONObject): FsNode {
        val metadata = json.optJSONObject("motionMetadata")?.let {
            com.hea.cli.protocol.filecenter.MotionPhotoMetadata(
                imageFormat = com.hea.cli.protocol.filecenter.MotionPhotoImageFormat.valueOf(it.getString("imageFormat")),
                imageMimeType = it.getString("imageMimeType"),
                videoMimeType = it.getString("videoMimeType"),
                imageSizeBytes = it.longOrNull("imageSizeBytes"),
                videoSizeBytes = it.longOrNull("videoSizeBytes"),
                mergedSizeBytes = it.longOrNull("mergedSizeBytes"),
                profileVersion = it.optInt("profileVersion", 1),
                videoOffsetBytes = it.longOrNull("videoOffsetBytes"),
            )
        }
        return FsNode(json.getString("id"), json.stringOrNull("parent"), json.getString("name"),
            AccessPath(json.getString("path")), FsNodeKind.valueOf(json.getString("kind")), json.longOrNull("size"), json.stringOrNull("mime"),
            json.stringOrNull("revision"), json.stringOrNull("modified"), json.stringOrNull("thumbnail")?.let(::AccessPath),
            json.optBoolean("motion", false), json.stringOrNull("created"), json.stringOrNull("taken"), metadata,
            width = json.longOrNull("width")?.toInt(), height = json.longOrNull("height")?.toInt(),
            durationMillis = json.longOrNull("durationMillis"), favorite = json.optBoolean("favorite", false), childCount = json.longOrNull("childCount"))
    }
}
