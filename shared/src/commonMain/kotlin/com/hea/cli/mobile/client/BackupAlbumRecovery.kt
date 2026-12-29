package com.hea.cli.mobile.client

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.mobile.backup.BackupProfile
import com.hea.cli.mobile.backup.DEFAULT_BACKUP_TAG
import com.hea.cli.mobile.task.*
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.time.TimeSource
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

internal data class VerifiedPhoto(val itemId: String, val path: String, val size: Long, val revision: String? = null)
internal data class BackupAlbumTarget(val albumId: String, val existing: VerifiedPhoto? = null,
    val replaceRevision: String? = null)

/** Only a checked size conflict may replace a file. A new collision must never auto-rename. */
internal fun photoBackupConflict(revision: String?): JsonObject = when {
    revision == null -> fields("conflict" to "fail")
    revision.isBlank() -> fail("backup_revision_missing")
    else -> fields("conflict" to "replace", "expectedRevision" to revision)
}

/** Check actual destination files independently of gallery membership and local upload history. */
internal class BackupAlbumRecovery private constructor(
    private val api: ServerAccountApi,
    private val verifiedRoots: suspend () -> Map<String, Set<String>>,
    private val window: Window,
    private val trace: PhotoBackupTrace?,
) {
    /** One account and one queue drain. Read-ahead never claims tasks or opens other sources. */
    class Window(internal val owner: AccountScope, internal val upcoming: suspend () -> List<TaskRecord> = { emptyList() }) :
        AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<Window>
        private val lock = Mutex()
        private var roots: Map<String, Set<String>> = emptyMap()
        private val lookups = linkedMapOf<SourceKey, Lookup>()

        fun forTask(scope: AccountScope, api: ServerAccountApi, trace: PhotoBackupTrace? = null,
            roots: suspend () -> Map<String, Set<String>>): BackupAlbumRecovery {
            require(scope == owner)
            return BackupAlbumRecovery(api, roots, this, trace)
        }

        internal suspend fun lookup(key: SourceKey, current: Map<String, Set<String>>) = lock.withLock {
            if (roots != current) {
                lookups.clear()
                roots = current
            }
            lookups[key] ?: Lookup().also { fresh ->
                if (lookups.size >= 32)
                    lookups.entries.firstOrNull { !it.value.lock.isLocked }?.let { lookups.remove(it.key) }
                lookups[key] = fresh
            }
        }

        internal suspend fun requireCurrent(key: SourceKey, lookup: Lookup) = lock.withLock {
            if (lookups[key] !== lookup) fail("backup_gallery_changed")
        }
    }

    internal data class SourceKey(val source: JsonObject, val directory: String, val root: String,
        val profile: BackupProfile?, val policy: String)
    internal data class Probe(val file: VerifiedPhoto?, val member: Boolean)
    internal class Lookup {
        val lock = Mutex()
        var album: String? = null
        var checked = TimeSource.Monotonic.markNow()
        val pending = mutableMapOf<Pair<TaskRef, String>, Probe>()
    }

    private suspend fun findAlbum(key: SourceKey): String? {
        val source = key.source
        val ids = mutableSetOf<String>()
        var page = 1
        var chosen: String? = null
        var priority = Int.MAX_VALUE
        var created = Long.MAX_VALUE
        while (true) {
            currentCoroutineContext().ensureActive()
            val result = trace?.page(false, page) { api.backupPage(page) } ?: api.backupPage(page)
            val pagination = result.obj("pagination")
            val more = (pagination["hasMore"] as? JsonPrimitive)?.booleanOrNull ?: fail("invalid_response")
            if (pagination.number("page")?.let { it != page.toLong() } == true) fail("invalid_response")
            val rows = result.rows("albums")
            for (row in rows) {
                val id = row.text("albumId")
                if (id.isBlank() || !ids.add(id)) fail("backup_gallery_changed")
                if (row.flag("trashed") || row["source"] == null || row["source"] == JsonNull) continue
                val other = row.obj("source")
                if (ServerContract.path(row.obj("uploadDirectory")) != key.directory ||
                    other.text("platform") != source.text("platform")) continue
                val sameId = other.text("sourceAlbumId") == source.text("sourceAlbumId")
                val relative = source.text("relativePath").trimEnd('/')
                // A changed bucket on Android can still denote the same physical folder.
                // Distinct virtual albums sharing an iOS folder keep separate memberships.
                val sameFolder = source.text("platform") == "android" && relative.isNotEmpty() &&
                    other.text("relativePath").trimEnd('/') == relative
                val rank = when {
                    sameId && other.text("deviceId") == source.text("deviceId") -> 0
                    sameId -> 1
                    sameFolder -> 2
                    else -> continue
                }
                val time = row.number("createdAt") ?: Long.MAX_VALUE
                if (rank < priority || rank == priority && (time < created || time == created && id < chosen.orEmpty())) {
                    chosen = id
                    priority = rank
                    created = time
                }
            }
            if (!more) return chosen
            if (rows.isEmpty()) fail("invalid_response")
            page++
        }
    }

    private suspend fun verify(paths: List<String>, album: String? = null,
        mapped: Map<String, VerifiedPhoto> = emptyMap()): Map<String, Probe> {
        require(paths.size in 1..BACKUP_VERIFY_BATCH_SIZE)
        val inputs = JsonArray(paths.map { path ->
            buildJsonObject {
                put("expectedPath", ServerContract.target(path))
                if (album != null) {
                    put("albumId", album)
                    put("mappedItemId", mapped.getValue(path).itemId)
                }
            }
        })
        val rows = (trace?.batch(paths.size) { api.verifyBackup(inputs) } ?: api.verifyBackup(inputs)).rows("items")
        if (rows.size != paths.size) fail("invalid_response")
        return paths.zip(rows).associate { (path, row) ->
            val member = (row["member"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
                ?: fail("invalid_response")
            if (row["file"] == JsonNull) {
                if (member) fail("invalid_response")
                if (album != null) fail("backup_gallery_changed")
                path to Probe(null, false)
            } else {
                val file = row.obj("file")
                val id = (file["itemId"] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
                val size = (file["size"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
                    ?: fail("invalid_response")
                if (id.isBlank() || size < 0 || file.text("kind") != "file" || album == null && !member)
                    fail("invalid_response")
                val revision = (file["revision"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
                val actual = VerifiedPhoto(id, ServerContract.path(file.obj("location")), size, revision)
                if (actual.path != path || album != null && actual != mapped[path]) fail("backup_gallery_changed")
                path to Probe(actual, member)
            }
        }
    }

    private suspend fun batch(record: TaskRecord, payload: TaskPayload.Backup, key: SourceKey,
        lookup: Lookup, expected: String): Probe {
        if (lookup.checked.elapsedNow().inWholeSeconds >= 30) lookup.pending.clear()
        lookup.pending.remove(record.ref to expected)?.let {
            if (trace != null) trace.indexHits++
            return it
        }
        val paths = linkedMapOf(expected to record.ref)
        for (next in window.upcoming()) {
            if (paths.size >= BACKUP_VERIFY_BATCH_SIZE) break
            val candidate = next.request.payload as? TaskPayload.Backup ?: continue
            if (next.ref.scope != record.ref.scope || candidate.kind != BackupKind.PHOTO_BACKUP ||
                candidate.policyId != payload.policyId || candidate.profile != payload.profile ||
                candidate.backupRoot != payload.backupRoot || candidate.destination != payload.destination ||
                next.request.constraints != record.request.constraints || next.checkpoint?.transferId != null ||
                next.checkpoint?.publication != null || !TaskPayload.Download.validFileName(candidate.fileName)) continue
            val path = key.directory + "/" + candidate.fileName
            if (path !in paths) paths[path] = next.ref
        }
        // Without a mapping, sending albumId would hide a present file missing that membership.
        val files = verify(paths.keys.toList())
        val current = files.getValue(expected)
        val album = lookup.album ?: findAlbum(key) ?: run {
            window.requireCurrent(key, lookup)
            api.syncSource(key.source, key.directory, profile = key.profile)
        }
        lookup.album = album
        val mapped = files.mapNotNull { (path, probe) -> probe.file?.let { path to it } }.toMap()
        val confirmed = if (mapped.isEmpty()) emptyMap() else verify(mapped.keys.toList(), album, mapped)
        lookup.pending.clear()
        lookup.checked = TimeSource.Monotonic.markNow()
        for ((path, ref) in paths) {
            if (path != expected) lookup.pending[ref to path] = confirmed[path] ?: files.getValue(path)
        }
        return confirmed[expected] ?: current
    }

    suspend fun resolve(source: JsonObject, record: TaskRecord, size: Long): BackupAlbumTarget {
        trace?.verifying()
        return try {
            val result = resolveTarget(source, record, size)
            trace?.lookup(when {
                result.existing != null -> "existing"
                result.replaceRevision != null -> "replace"
                else -> "unmatched"
            })
            result
        } catch (e: Exception) {
            trace?.lookup(when (e) {
                is kotlinx.coroutines.CancellationException -> "cancelled"
                is ClientException -> diagnosticCode(e.code)
                else -> "lookup_failed"
            })
            throw e
        }
    }

    private suspend fun resolveTarget(source: JsonObject, record: TaskRecord, size: Long): BackupAlbumTarget {
        val payload = record.request.payload as? TaskPayload.Backup ?: fail("invalid_task")
        if (record.ref.scope != window.owner || payload.kind != BackupKind.PHOTO_BACKUP ||
            record.checkpoint?.transferId != null || record.checkpoint?.publication != null ||
            size < 0 || !TaskPayload.Download.validFileName(payload.fileName)) fail("invalid_task")
        if (listOf("deviceId", "platform", "sourceAlbumId", "name").any { source.text(it).isBlank() })
            fail("source_album_unavailable")
        val root = payload.backupRoot?.value?.trimEnd('/') ?: fail("backup_root_missing")
        val directory = payload.destination.value.trimEnd('/')
        val roots = verifiedRoots()
        if ((payload.profile?.tag ?: DEFAULT_BACKUP_TAG) !in roots[root].orEmpty() ||
            directory != root && !directory.startsWith("$root/")) fail("backup_root_conflict")
        val key = SourceKey(source, directory, root, payload.profile, payload.policyId)
        val expected = directory + "/" + payload.fileName
        val lookup = window.lookup(key, roots)
        val waiting = TimeSource.Monotonic.markNow()
        return lookup.lock.withLock {
            trace?.waitMs = waiting.elapsedNow().inWholeMilliseconds
            window.requireCurrent(key, lookup)
            if (trace != null && lookup.album != null) trace.planHits++
            try {
                val probe = batch(record, payload, key, lookup, expected)
                val file = probe.file
                val album = lookup.album ?: fail("album_missing")
                window.requireCurrent(key, lookup)
                if (file != null && file.size != size) {
                    val revision = file.revision ?: fail("backup_revision_missing")
                    // Re-read the destination itself before preparing a conditional replacement.
                    val latest = verify(listOf(expected)).getValue(expected).file
                    if (latest != file) fail("backup_gallery_changed")
                    window.requireCurrent(key, lookup)
                    return@withLock BackupAlbumTarget(album, replaceRevision = revision)
                }
                if (file != null && !probe.member) {
                    currentCoroutineContext().ensureActive()
                    api.ensureAlbumMember(album, ServerContract.target(expected).text("spaceId"), file.itemId)
                    val repaired = verify(listOf(expected), album, mapOf(expected to file)).getValue(expected)
                    if (!repaired.member) fail("album_association_unconfirmed")
                    window.requireCurrent(key, lookup)
                }
                BackupAlbumTarget(album, file)
            } catch (e: Exception) {
                lookup.pending.clear()
                lookup.album = null
                throw e
            }
        }
    }
}
