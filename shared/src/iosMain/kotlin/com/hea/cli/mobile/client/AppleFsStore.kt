@file:OptIn(
    kotlinx.cinterop.ExperimentalForeignApi::class,
    kotlin.experimental.ExperimentalNativeApi::class,
)

package com.hea.cli.mobile.client

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.fs.*
import com.hea.cli.protocol.common.BinarySource
import kotlin.native.ref.createCleaner
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import kotlinx.coroutines.sync.*
import platform.Foundation.*

/**
 * Preserves the former Swift JSON-hash keys and binary plist schemas. All content IO stays Kotlin.
 */
internal class AppleFsStore(override val scope: AccountScope, durable: String) : FsStreamingStore, PreviewCacheIndex {
    private val identity = AppleIO.json(listOf(scope.server.deviceId, scope.userId))
    private val accountRoot = "$durable/accounts/${sha256(identity.bytesArray())}"
    fun recentDestination(session: String) = ClientRecentDestination(scope, session, AppleRecentDestinationStore(scope, accountRoot))

    private val root = "$accountRoot/offline"
    private val micro = AppleMicroTiles(root, scope)

    suspend fun readTiles(keys: List<MicroThumbnailKey>) = locked { micro.read(keys) }
    suspend fun saveTile(key: MicroThumbnailKey, pixels: ByteArray) = locked {
        currentCoroutineContext().ensureActive()
        // File deletion, replacement or cleanup while the crop was in progress wins.
        val at = index(AccessPath(key.path), FsContentVariant.THUMBNAIL)
        val row = AppleIO.readPlist(at) ?: return@locked
        val id = row.text("id")
        val expected = micro.id(key) ?: return@locked
        if (validRef(id) && AppleIO.regular("$root/$id") && row["thumbnailSource"] == expected)
            micro.write(key, pixels)
    }
    private val staging = AppleStagedContent(scope, durable, accountRoot)
    private var recoveredStaging = false
    private val resourceLeases=mutableMapOf<String,MutableList<AppleCacheLease>>()

    private class Garbage {
        val transients = mutableMapOf<String, String>()
        val retired = mutableListOf<String>()

        fun clean() {
            (retired + transients.values).forEach { path ->
                kotlin.runCatching { AppleIO.remove(path) }
            }
        }
    }

    private val garbage = Garbage()
    // Sources, readers and image leases retain the store. Cleanup only runs after all release it.
    private val cleanup = createCleaner(garbage, Garbage::clean)
    private val transients
        get() = garbage.transients

    private val retired
        get() = garbage.retired

    init {
        AppleIO.mkdir(root)
        val manifest = "$accountRoot/scope.json"
        val old = NSData.dataWithContentsOfFile(manifest)
        if (old != null && !old.bytesArray().contentEquals(identity.bytesArray()))
            fail("scope_mismatch")
        if (old == null && !identity.writeToFile(manifest, true)) fail("storage_write_failed")
        NSURL.fileURLWithPath(accountRoot)
            .setResourceValue(true, NSURLIsExcludedFromBackupKey, null)
    }

    private fun validRef(id: String) =
        id.matches(
            Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
        )

    private fun key(pieces: List<String>) = sha256(AppleIO.json(pieces).bytesArray())

    private fun index(path: AccessPath, variant: FsContentVariant) =
        "$root/content-${key(listOf(path.value,variant.name))}.plist"

    private fun statIndex(path: AccessPath) = "$root/stat-${key(listOf(path.value))}.plist"

    private fun dirIndex(path: AccessPath, o: FsListOptions) =
        "$root/directory-${key(listOf(path.value) + o.cacheKeyParts())}.plist"

    private fun <T> read(value: T, at: Long = nowMillis(), stale: Boolean = false) =
        FsRead(value, FsSource.LOCAL, at, stale, true)

    private suspend fun <T> locked(block: suspend () -> T): T =
        withContext(Dispatchers.Default) { AppleStagedContent.locks.withResource(accountRoot) {
            if (!recoveredStaging) {
                val result = staging.recover()
                if (result.deferred > 0) NSLog("MobileCache staging recovery deferred: %d", result.deferred)
                recoveredStaging = true
            }
            block()
        } }

    suspend fun searchHistory(): List<String> = locked {
        val data = NSData.dataWithContentsOfFile("$accountRoot/search-history.json")
            ?: return@locked emptyList()
        if (data.length > 16_384uL) fail("storage_read_failed")
        try {
            Json.parseToJsonElement(data.bytesArray().decodeToString()).jsonArray
                .map { it.jsonPrimitive.content }.take(10)
        } catch (_: Exception) { fail("storage_read_failed") }
    }

    suspend fun saveSearchHistory(values: List<String>) = locked {
        val encoded = JsonArray(values.take(10).map(::JsonPrimitive)).toString().encodeToByteArray()
        if (!encoded.data().writeToFile("$accountRoot/search-history.json", true)) fail("storage_write_failed")
    }

    suspend fun file(ref: ContentRef): String = locked { location(ref) }

    private fun location(ref: ContentRef): String {
        if (!validRef(ref.id)) fail("invalid_content_ref")
        return transients[ref.id] ?: "$root/${ref.id}"
    }

    internal data class Reservation(val ref: ContentRef, val file: String)
    private fun reserveLocked(): Reservation {
        val ref = ContentRef(uuid())
        staging.register(ref.id) // Durable ownership precedes the network writer.
        val file = "$root/${ref.id}.partial"
        transients[ref.id] = file
        return Reservation(ref, file)
    }
    suspend fun reserveStage(): Reservation = locked { reserveLocked() }
    suspend fun stage(reservation: Reservation, meta: AppleNetwork.Metadata): FsNativeContent = locked {
        require(transients[reservation.ref.id] == reservation.file)
        if (AppleIO.size(reservation.file) != meta.size) fail("content_truncated")
        FsNativeContent(reservation.ref, meta.size, meta.mime, meta.revision)
    }

    private suspend fun releaseLocked(ref: ContentRef) {
        val file = transients[ref.id] ?: return
        AppleIO.remove(file)
        transients.remove(ref.id)
        staging.forget(ref.id)
    }
    suspend fun release(ref: ContentRef) = withContext(NonCancellable) { locked {
        resourceLeases[ref.id]?.let {leases -> if(leases.isNotEmpty()) leases.removeAt(leases.lastIndex).close();if(leases.isEmpty()) resourceLeases.remove(ref.id)}
        releaseLocked(ref)
    } }
    suspend fun acquireRetained(ref:ContentRef):Boolean = locked {
        val path=location(ref)
        if(!AppleIO.regular(path)) false else {resourceLeases.getOrPut(ref.id){mutableListOf()}.add(AppleCacheReaders.acquire(path));true}
    }

    suspend fun retain(
        path: AccessPath,
        variant: FsContentVariant,
        value: FsNativeContent,
    ): FsResult<Unit> = fsAttempt {
        locked {
            val file = location(value.ref)
            if (AppleIO.size(file) != value.sizeBytes) fail("content_truncated")
            val final = "$root/${value.ref.id}"
            if (file != final) {
                AppleIO.move(file, final)
                transients[value.ref.id] = final
            }
            publish(
                path, variant, value.previewVersion,
                value.ref,
                value.sizeBytes,
                value.mimeType,
                value.revision, value.thumbnailSource,
            )
            resourceLeases.getOrPut(value.ref.id){mutableListOf()}.add(AppleCacheReaders.acquire(final))
            transients.remove(value.ref.id)
            staging.published(value.ref.id)
            Unit
        }
    }

    private fun publish(
        path: AccessPath, variant: FsContentVariant, version: PreviewVersion?,
        ref: ContentRef,
        size: Long,
        mime: String?,
        revision: String?, source: FsNode? = null,
    ) {
        val index=index(path,variant)
        val old = AppleIO.readPlist(index)
        val value =
            mutableMapOf<String, Any>("id" to ref.id, "size" to size, "savedAt" to nowMillis(), "retained" to (old?.bool("retained") ?: false))
        value["path"]=path.normalized().value
        value["variant"]=variant.name
        version?.let { value["previewName"]=it.name; value["modified"]=it.modified.orEmpty() }
        mime?.let { value["mime"] = it }
        revision?.let { value["revision"] = it }
        source?.let { micro.id(MicroThumbnailKey.from(it)) }?.let { value["thumbnailSource"] = it }
        AppleIO.writePlist(index, value)
        old?.text("id")?.takeIf { it != ref.id && validRef(it) }?.let { retired += "$root/$it" }
    }

    override suspend fun directory(path: AccessPath, options: FsListOptions): FsRead<FsDirectory>? =
        locked {
            val row = AppleIO.readPlist(dirIndex(path, options)) ?: return@locked null
            val nodes =
                runCatching {
                        (row["nodes"] as? List<*>)?.map {
                            decode(it as? Map<*, *> ?: return@locked null)
                        }
                    }
                    .getOrNull() ?: return@locked null
            read(
                FsDirectory(path, nodes, row.long("page").toInt(), row.bool("more")),
                row.long("savedAt"),
                row.bool("stale"),
            )
        }

    override suspend fun stat(path: AccessPath): FsRead<FsNode>? = locked {
        AppleIO.readPlist(statIndex(path))?.let { runCatching { read(decode(it)) }.getOrNull() }
    }

    override suspend fun originalVersion(path: AccessPath): PreviewVersion? = locked {
        val row=AppleIO.readPlist(index(path,FsContentVariant.ORIGINAL)) ?: return@locked null
        val name=row["previewName"] as? String ?: return@locked null
        PreviewVersion(name,row.long("size"),row.text("modified").ifBlank {null})
    }

    private fun previewPart(at: String): PreviewPart? {
        val row=AppleIO.readPlist(at) ?: return null
        if (row.bool("retained")) return null
        val path=(row["path"] as? String)?.takeIf { it.isNotBlank() }?.let(::AccessPath) ?: return null
        val variant=FsContentVariant.entries.firstOrNull { it.name==row["variant"] } ?: return null
        if (index(path,variant)!=at) return null
        val id=row.text("id")
        if (!validRef(id)) return null
        val file="$root/$id"
        if (!AppleIO.regular(file) || AppleIO.size(file)!=row.long("size")) return null
        return PreviewPart(scope,path,variant,ContentRef(id),row.long("size"),row.long("savedAt"),row["modified"] as? String)
    }
    override suspend fun previewParts(path: AccessPath?): List<PreviewPart> = locked {
        if (path!=null) return@locked FsContentVariant.entries.mapNotNull { previewPart(index(path,it)) }
        AppleIO.names(root).filter { it.startsWith("content-") && it.endsWith(".plist") }
            .mapNotNull { currentCoroutineContext().ensureActive(); previewPart("$root/$it") }
    }
    override suspend fun removePreviewPart(part: PreviewPart): Boolean = locked {
        if (part.scope!=scope) return@locked false
        val at=index(part.path,part.variant)
        if (previewPart(at)!=part) return@locked false
        val file="$root/${part.ref.id}"
        if (AppleCacheReaders.active(file)) return@locked false
        if (part.variant == FsContentVariant.THUMBNAIL) micro.remove(part.path.normalized().value)
        AppleIO.remove(file); AppleIO.remove(at)
        true
    }

    override suspend fun content(path: AccessPath, variant: FsContentVariant): FsRead<ContentRef>? =
        locked {
            val row = AppleIO.readPlist(index(path, variant)) ?: return@locked null
            val ref = ContentRef(row.text("id"))
            val file = runCatching { location(ref) }.getOrNull() ?: return@locked null
            if (!AppleIO.regular(file) || AppleIO.size(file) != row.long("size")) return@locked null
            read(ref, row.long("savedAt"))
        }

    // A thumbnail at the same path can belong to a replaced photo.
    override suspend fun retainedThumbnail(node: FsNode, localOnly: Boolean): FsResult<FsRead<ContentRef>>? = locked {
        val key = micro.id(MicroThumbnailKey.from(node)) ?: return@locked null
        val row = AppleIO.readPlist(index(node.path.normalized(), FsContentVariant.THUMBNAIL)) ?: return@locked null
        if (row["thumbnailSource"] != key) return@locked null
        val ref = ContentRef(row.text("id"))
        val file = runCatching { location(ref) }.getOrNull() ?: return@locked null
        if (!AppleIO.regular(file) || AppleIO.size(file) != row.long("size")) return@locked null
        FsResult.Success(read(ref, row.long("savedAt")))
    }

    // A cache hit is not a user request to retain the file indefinitely.
    override suspend fun retainedContent(path:AccessPath,variant:FsContentVariant):FsResult<FsRead<ContentRef>>? =
        content(path,variant)?.let{FsResult.Success(it)}

    override suspend fun saveDirectory(
        value: FsRead<FsDirectory>,
        options: FsListOptions,
    ): FsResult<Unit> = fsAttempt {
        locked {
            val dir = value.value
            AppleIO.writePlist(
                dirIndex(dir.path, options),
                mapOf(
                    "path" to dir.path.value,
                    "nodes" to dir.entries.map(::encode),
                    "page" to dir.page,
                    "more" to dir.hasMore,
                    "savedAt" to value.cachedAtEpochMillis,
                ),
            )
            dir.entries.forEach { AppleIO.writePlist(statIndex(it.path), encode(it)) }
        }
    }

    override suspend fun saveStat(value: FsRead<FsNode>): FsResult<Unit> = fsAttempt {
        locked { AppleIO.writePlist(statIndex(value.value.path), encode(value.value)) }
    }

    override suspend fun retainOffline(path: AccessPath, variant: FsContentVariant): FsResult<Unit> = fsAttempt {
        locked {
            val at=index(path,variant)
            val row=AppleIO.readPlist(at)?.entries?.associate {it.key.toString() to requireNotNull(it.value)}?.toMutableMap() ?: fail("local_content_missing")
            val id=row["id"] as? String ?: fail("cache_invalid")
            if(!AppleIO.regular(location(ContentRef(id)))) fail("local_content_missing")
            row["retained"]=true;AppleIO.writePlist(at,row)
        }
    }

    override suspend fun removeOffline(path: AccessPath): FsResult<Unit> = fsAttempt {
        locked {
            micro.remove(path.normalized().value)
            for (variant in FsContentVariant.entries) {
                val index = index(path, variant)
                AppleIO.readPlist(index)?.text("id")?.let { retired += location(ContentRef(it)) }
                AppleIO.remove(index)
            }
        }
    }

    override suspend fun invalidate(change: FsInvalidation): FsResult<Unit> = fsAttempt {
        locked {
            for (path in change.subtrees) micro.remove(path.normalized().value, subtree = true)
            for (name in AppleIO.names(root).filter { it.startsWith("directory-") }) {
                val row = AppleIO.readPlist("$root/$name") ?: continue
                val path = row.text("path")
                if (
                    change.directories.any { it.value == path } ||
                        change.subtrees.any { path == it.value || path.startsWith(it.value + "/") }
                ) {
                    val value =
                        row.entries
                            .associate { it.key.toString() to (it.value ?: "") }
                            .toMutableMap()
                    value["stale"] = true
                    AppleIO.writePlist("$root/$name", value)
                }
            }
        }
    }

    suspend fun leasedFile(ref: ContentRef): Pair<String,AppleCacheLease> = locked {
        val path=location(ref);path to AppleCacheReaders.acquire(path)
    }
    override suspend fun source(ref: ContentRef): BinarySource {
        val (path,lease)=leasedFile(ref)
        return AppleFileSource(path,Pair(this,lease))
    }

    override suspend fun beginContent(
        path: AccessPath,
        variant: FsContentVariant,
        metadata: RemoteContent,
    ): FsContentWriter = locked {
        val reserved = reserveLocked()
        val ref = reserved.ref
        val partial = reserved.file
        val final = "$root/${ref.id}"
        val file = try { AppleIO.openWrite(partial) } catch (e: Exception) { releaseLocked(ref); throw e }
        object : FsContentWriter {
            var count = 0L
            var finished = false

            override suspend fun append(bytes: ByteArray) {
                locked {
                    if (
                        finished ||
                            bytes.isEmpty() ||
                            bytes.size > 65536 ||
                            count + bytes.size > metadata.sizeBytes
                    )
                        fail("invalid_content_length")
                    AppleIO.write(file, bytes)
                    count += bytes.size
                }
            }

            override suspend fun commit(): ContentRef = locked {
                if (finished || count != metadata.sizeBytes) fail("content_truncated")
                AppleIO.sync(file)
                AppleIO.close(file)
                AppleIO.move(partial, final)
                transients[ref.id] = final
                publish(path,variant,null,ref,count,metadata.mimeType,metadata.revision)
                finished = true
                transients.remove(ref.id)
                staging.published(ref.id)
                ref
            }

            override suspend fun abort() {
                locked {
                    if (!finished) {
                        AppleIO.close(file)
                        releaseLocked(ref)
                        finished = true
                    }
                }
            }
        }
    }

    override suspend fun saveContent(
        path: AccessPath,
        variant: FsContentVariant,
        value: RemoteContent,
        offline: Boolean,
    ): FsResult<FsRead<ContentRef>> = fsAttempt {
        val writer = beginContent(path, variant, value)
        var done = false
        try {
            val reader = value.source.open()
            try {
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val bytes = reader.read(65536) ?: break
                    writer.append(bytes)
                }
            } finally {
                withContext(NonCancellable) { reader.close() }
            }
            val ref = writer.commit()
            if(offline) when(val kept=retainOffline(path,variant)) {is FsResult.Failure -> fail("storage_write_failed");is FsResult.Success -> Unit}
            done = true
            read(ref)
        } finally {
            if (!done) withContext(NonCancellable) { writer.abort() }
        }
    }

    private fun encode(n: FsNode): Map<String, Any> {
        val row =
            mutableMapOf<String, Any>(
                "id" to n.id,
                "name" to n.name,
                "path" to n.path.value,
                "directory" to (n.kind == FsNodeKind.DIRECTORY),
                "mime" to n.mimeType.orEmpty(),
                "modified" to n.modifiedAt.orEmpty(),
                "motionPhoto" to n.motionPhoto,
                "nodeKind" to n.kind.name.lowercase(),
            )
        n.parentId?.let { row["parentID"] = it }
        n.sizeBytes?.let { row["size"] = it }
        n.childCount?.let { row["childCount"] = it }
        n.createdAt?.let { row["created"] = it }
        n.takenAt?.let { row["taken"] = it }
        row["favorite"] = n.favorite
        n.width?.let { row["width"] = it }
        n.height?.let { row["height"] = it }
        n.durationMillis?.let { row["durationMillis"] = it }
        n.thumbnailPath?.let { row["thumbnailPath"] = it.value }
        return row
    }

    private fun decode(r: Map<*, *>): FsNode {
        if (
            listOf("id", "name", "path", "directory", "mime", "modified").any {
                !r.containsKey(it)
            }
        )
            fail("cache_invalid")
        return FsNode(
            r.text("id"),
            r.text("parentID").ifEmpty { null },
            r.text("name"),
            AccessPath(r.text("path")),
            if (r.bool("directory")) FsNodeKind.DIRECTORY
            else
                when (r.text("nodeKind")) {
                    "2",
                    "symlink",
                    "link" -> FsNodeKind.SYMLINK
                    "3",
                    "other" -> FsNodeKind.OTHER
                    else -> FsNodeKind.FILE
                },
            if (r.containsKey("size")) r.long("size") else null,
            r.text("mime"),
            r.text("modified").ifEmpty { null },
            r.text("modified"),
            r.text("thumbnailPath").takeIf { it.isNotEmpty() }?.let(::AccessPath),
            r.bool("motionPhoto"),
            r.text("created").ifEmpty { null },
            r.text("taken").ifEmpty { null },
            favorite = r.bool("favorite"),
            childCount = if(r.containsKey("childCount")) r.long("childCount") else null,
            width = if (r.containsKey("width")) r.long("width").toInt() else null,
            height = if (r.containsKey("height")) r.long("height").toInt() else null,
            durationMillis = if (r.containsKey("durationMillis")) r.long("durationMillis") else null,
        )
    }
}
