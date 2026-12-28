package com.hea.cli.mobile.client

import com.hea.cli.common.content.LocalContentRef
import com.hea.cli.mobile.backup.*
import com.hea.cli.protocol.common.Outcome
import com.hea.cli.protocol.common.PageRequest
import com.hea.cli.mobile.task.UploadPublication
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

/** Use a separate reader so looking ahead never advances the active inventory cursor. */
internal suspend fun BackupSourceReader.searchBackupSiblings(
    album: String, current: LocalContentRef, test: suspend (BackupItem) -> Boolean,
) {
    val source = BackupSource.MediaAlbum(album)
    var page = PageRequest(1, 100)
    while (true) {
        val batch = when (val result = scan(source, page)) {
            is Outcome.Success -> result.value
            is Outcome.Failure -> fail("backup_source_unavailable")
        }
        for (item in batch.items) {
            currentCoroutineContext().ensureActive()
            if (item.source != current && test(item)) return
        }
        val next = batch.nextPage ?: return
        if (next.page <= page.page || next.perPage != page.perPage) fail("invalid_backup_cursor")
        page = next
    }
}

internal data class BackupAlbumTarget(val albumId: String, val existing: UploadPublication? = null)

/**
 * Created with one authenticated account executor. Nothing here is shared across sessions.
 * Discovery stays offline. Only a runnable transfer may consult the remote gallery.
 */
internal class BackupAlbumRecovery(
    private val api: ServerAccountApi,
    private val verifiedRoots: suspend () -> Map<String, Set<String>>,
) {
    private data class SourceKey(val phone: String, val platform: String, val album: String,
        val directory: String, val profile: BackupProfile?)
    private data class Candidate(val id: String, val created: Long, val source: JsonObject, val directory: String)
    private data class Member(val id: String, val path: String)
    private class Plan(val candidates: List<Candidate>, var selected: String?, val direct: Boolean)
    private val lock = Mutex()
    private val plans = linkedMapOf<SourceKey, Plan>()
    private val members = linkedMapOf<String, Map<Long, List<Member>>>()
    private var cachedMembers = 0
    private var roots: Map<String, Set<String>> = emptyMap()

    private fun belongsToTag(directory: String, tag: String): Boolean {
        // Nested roots are valid. A more specific tag takes priority over its parent.
        val root = roots.keys.filter { directory == it || directory.startsWith("$it/") }.maxByOrNull { it.length }
        return root != null && roots[root] == setOf(tag)
    }

    private suspend fun pages(album: String?, consume: (JsonObject) -> Unit) {
        var page = 1
        val ids = mutableSetOf<String>()
        while (true) {
            currentCoroutineContext().ensureActive()
            val result = api.backupPage(album, page)
            val pagination = result.obj("pagination")
            val more = (pagination["hasMore"] as? JsonPrimitive)?.booleanOrNull ?: fail("invalid_response")
            if (pagination.number("page")?.let { it != page.toLong() } == true) fail("invalid_response")
            val rows = result.rows(if (album == null) "albums" else "items")
            for (row in rows) {
                val id = if (album == null) row.text("albumId") else row.obj("file").text("itemId")
                if (id.isBlank() || !ids.add(id)) fail("backup_gallery_changed")
                consume(row)
            }
            if (!more) return
            if (rows.isEmpty()) fail("invalid_response")
            page++
        }
    }

    private suspend fun plan(key: SourceKey, local: JsonObject): Plan {
        val tag = key.profile?.tag ?: DEFAULT_BACKUP_TAG
        if (!belongsToTag(key.directory, tag)) fail("backup_root_conflict")
        val candidates = mutableListOf<Candidate>()
        pages(null) { row ->
            if (row.flag("trashed")) return@pages
            val source = when (val value = row["source"]) {
                null, JsonNull -> return@pages // Manual albums have no backup source.
                is JsonObject -> value
                else -> fail("invalid_response")
            }
            if (listOf("deviceId", "platform", "sourceAlbumId", "name").any { source.text(it).isBlank() })
                fail("invalid_response")
            val sameSource = source.text("platform") == key.platform && source.text("sourceAlbumId") == key.album
            if (!sameSource && source.text("name") != local.text("name")) return@pages
            val directory = ServerContract.path(row.obj("uploadDirectory"))
            if (belongsToTag(directory, tag)) {
                candidates += Candidate(row.text("albumId"), row.number("createdAt") ?: Long.MAX_VALUE, source, directory)
            }
        }
        candidates.sortWith(compareBy<Candidate> { it.created }.thenBy { it.id })
        fun Candidate.sameSource() = source.text("platform") == key.platform && source.text("sourceAlbumId") == key.album
        val exact = candidates.firstOrNull { it.sameSource() && it.source.text("deviceId") == key.phone &&
            it.directory == key.directory }
        // Legacy installations sent a UUID or IDFV. Require both the native source and the
        // confirmed destination. If a reinstall already split that binding, resume the original.
        val legacy = candidates.firstOrNull { it.sameSource() && it.directory == key.directory &&
            !it.source.text("deviceId").startsWith("photo-v1-") &&
            it.source.text("relativePath").trimEnd('/') == local.text("relativePath").trimEnd('/') }
        val selected = exact ?: legacy
        return Plan(candidates, selected?.id, exact != null)
    }

    /** Size is only an index. The server checks the full digest against the current file bytes. */
    private suspend fun bySize(album: String, size: Long): List<Member> {
        members[album]?.let { return it[size].orEmpty() }
        val index = mutableMapOf<Long, MutableList<Member>>()
        var count = 0
        pages(album) { row ->
            val file = row.obj("file")
            val bytes = file.number("size") ?: fail("invalid_response")
            if (bytes < 0) fail("invalid_response")
            count++
            if (count <= MAX_MEMBERS || size == bytes) {
                val member = Member(file.text("itemId"), ServerContract.path(file.obj("location")))
                index.getOrPut(bytes) { mutableListOf() }.add(member)
            }
        }
        if (count <= MAX_MEMBERS) {
            while (members.isNotEmpty() && (cachedMembers + count > MAX_MEMBERS || members.size >= MAX_ALBUMS)) {
                cachedMembers -= members.remove(members.keys.first())!!.values.sumOf { it.size }
            }
            members[album] = index
            cachedMembers += count
        }
        return index[size].orEmpty()
    }

    private suspend fun match(album: String, member: Member, size: Long, digest: String): UploadPublication? {
        val upload = api.findBackupUpload(member.path, size, digest, album) ?: return null
        val result = upload.obj("result")
        val file = result.obj("file")
        if (file.text("itemId") != member.id) return null
        if (file.number("size") != size || ServerContract.path(file.obj("location")) != member.path ||
            result.text("uploadId").isBlank()) fail("invalid_response")
        // The index is a hint. A file may have moved or been removed from this album since listing.
        val verified = api.verifyBackup(JsonArray(listOf(fields("albumId" to album,
            "mappedItemId" to member.id, "expectedPath" to ServerContract.target(member.path)))))
            .rows("items").singleOrNull() ?: fail("invalid_response")
        val current = verified["file"] as? JsonObject
        if (!verified.flag("member") || current?.text("itemId") != member.id || current.number("size") != size ||
            ServerContract.path(current.obj("location")) != member.path) {
            members.remove(album)?.let { cachedMembers -= it.values.sumOf { rows -> rows.size } }
            fail("backup_gallery_changed")
        }
        return UploadPublication(result.text("uploadId"), member.id, member.path, size, album, "added")
    }

    suspend fun resolve(source: JsonObject, directory: String, profile: BackupProfile?, fileName: String,
        size: Long, recovering: Boolean,
        searchSiblings: suspend (suspend (Long, suspend () -> String) -> Boolean) -> Unit,
        digest: suspend () -> String,
    ): BackupAlbumTarget = lock.withLock {
        val currentRoots = verifiedRoots()
        if (currentRoots != roots) {
            plans.clear()
            members.clear()
            cachedMembers = 0
            roots = currentRoots
        }
        val key = SourceKey(source.text("deviceId"), source.text("platform"), source.text("sourceAlbumId"), directory, profile)
        if (key.phone.isBlank() || key.album.isBlank() || key.platform.isBlank() || source.text("name").isBlank())
            fail("source_album_unavailable")
        val plan = plans[key] ?: plan(key, source).also {
            if (plans.size >= MAX_ALBUMS) plans.remove(plans.keys.first())
            plans[key] = it
        }
        val selected = plan.selected
        val check = when {
            selected == null -> plan.candidates.map { it.id }
            recovering || !plan.direct -> listOf(selected)
            else -> emptyList()
        }
        val expected = directory.trimEnd('/') + "/" + fileName
        for (album in check) {
            val sameSize = bySize(album, size)
            for (member in sameSize.sortedBy { it.path != expected }) {
                currentCoroutineContext().ensureActive()
                val receipt = match(album, member, size, digest()) ?: continue
                plan.selected = album
                return@withLock BackupAlbumTarget(album, receipt)
            }
        }
        if (selected != null) return@withLock BackupAlbumTarget(selected)
        // The first runnable item may be new. Search the selected local album for a shared
        // original before creating anything. A sibling identifies the album, never this file.
        if (check.any { members[it]?.isEmpty() != true }) {
            searchSiblings { bytes, readDigest ->
                var siblingHash: String? = null
                for (album in check) for (member in bySize(album, bytes)) {
                    val hash = siblingHash ?: readDigest().also { siblingHash = it }
                    if (match(album, member, bytes, hash) != null) {
                        plan.selected = album
                        return@searchSiblings true
                    }
                }
                false
            }
            plan.selected?.let { return@withLock BackupAlbumTarget(it) }
        }
        // No create or gallery.add was issued during candidate probing.
        val id = api.syncSource(source, directory, profile = profile)
        plan.selected = id
        BackupAlbumTarget(id)
    }

    private companion object {
        const val MAX_ALBUMS = 32
        const val MAX_MEMBERS = 32_768
    }
}
