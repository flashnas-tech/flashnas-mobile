package com.hea.cli.mobile.client

import com.hea.cli.common.routing.ReplaySafety
import kotlinx.serialization.json.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** New-server contract mapping shared by both platforms. Transport stays account/route-bound. */
fun interface ServerAccountTransport {
    suspend fun call(method: String, params: JsonObject, replay: ReplaySafety): JsonObject
}
data class ClientSpaceRoot(val path: String, val name: String, val writable: Boolean, val direct: Boolean = false)
data class ClientStorageDevice(val id: String, val name: String, val totalBytes: Long, val availableBytes: Long, val entries: List<ClientSpaceRoot>) {
    val totalCapacity: String get() = ClientStorageCapacity.format(totalBytes)
    val usedCapacity: String get() = ClientStorageCapacity.used(totalBytes, availableBytes)
}
data class ClientHostDirectory(val name: String, val path: String)
data class ClientHostDirectories(val path: String?, val parent: String?, val entries: List<ClientHostDirectory>, val nextOffset: Int?)
data class ClientTrashActorSnapshot(val userId: String, val userName: String, val nickname: String) {
    val displayName: String get() = nickname.takeIf { it.isNotBlank() } ?: userName
}
private fun decodeTrashActor(row: JsonObject): ClientTrashActorSnapshot {
    fun string(key: String): String = (row[key] as? JsonPrimitive)
        ?.takeIf { it.isString }?.content ?: fail("invalid_response")
    val userId = string("userId").also { if(it.isBlank()) fail("invalid_response") }
    val userName = string("userName").also { if(it.isBlank()) fail("invalid_response") }
    return ClientTrashActorSnapshot(userId, userName, string("nickname"))
}
data class ClientTrashEntry(val id: String, val name: String, val path: String, val deletedBy: ClientTrashActorSnapshot, val deletedAt: Long?, val systemTrash: Boolean)
data class ClientSystemTrashEntry(val id: String, val name: String, val originalPath: String?, val deletedAt: Long?, val size: Long?) { /* Transitional iOS presentation property: restoring never opens a destination picker. */ val requiresDestination: Boolean get() = false }
/** nextPage is the next server source page, not a filtered result-page number. */
data class ClientMediaPage(val items: List<com.hea.cli.fs.FsNode>, val nextPage: Int?, val lastSourcePage: Int)
data class ClientFileWindow(val items: List<com.hea.cli.fs.FsNode>, val page: Int, val hasMore: Boolean)
data class ClientAlbumWindow(val items: List<ClientAlbum>, val page: Int, val hasMore: Boolean)
enum class ClientMediaFilter(val wire: String) {
    ALL("all"), PHOTO("photo"), VIDEO("video"), FAVORITES("favorites"), MOTION("motion");
    fun matches(node: com.hea.cli.fs.FsNode): Boolean = when (this) {
        PHOTO -> ClientMediaRules.image(node.name, node.mimeType.orEmpty())
        VIDEO -> ClientMediaRules.video(node.name, node.mimeType.orEmpty())
        MOTION -> node.motionPhoto
        else -> true // Favorites are selected by the server before pagination.
    }
    companion object {
        fun parse(value: String): ClientMediaFilter = entries.firstOrNull { it.wire == value } ?: fail("invalid_params")
    }
}
class ServerAccountApi(private val transport: ServerAccountTransport) {
    internal suspend fun verifyBackup(items: JsonArray): JsonObject =
        read("gallery.verifyBackup", fields("items" to items))
    internal suspend fun backupPage(album: String?, page: Int): JsonObject =
        if (album == null) read(ServerContract.ALBUMS, fields("pagination" to ServerContract.page(page)))
        else read(ServerContract.MEDIA, fields("albumId" to album, "favoritesOnly" to false,
            "pagination" to ServerContract.page(page)))

    // Probing a candidate must never associate a file with an unconfirmed album.
    internal suspend fun findBackupUpload(target: String, size: Long, digest: String, album: String): JsonObject? {
        val value = read("storage.recoverBackup", fields("target" to ServerContract.target(target), "totalBytes" to size, "sha256" to digest, "albumId" to album))
        if (!value.containsKey("upload")) fail("invalid_response")
        if (value["upload"] == JsonNull) return null
        val upload = value["upload"] as? JsonObject ?: fail("invalid_response")
        if (upload.text("state") != "completed") fail("invalid_response")
        val result = upload.obj("result"); val file = result.obj("file")
        val id = file.text("itemId"); if (id.isBlank()) fail("invalid_response")
        return upload
    }
    internal suspend fun recoverBackup(target: String, size: Long, digest: String, album: String): JsonObject? {
        val upload = findBackupUpload(target, size, digest, album) ?: return null
        val result = upload.obj("result"); val file = result.obj("file")
        ensureAlbumMember(album, file.obj("location").text("spaceId"), file.text("itemId"))
        return JsonObject(upload + ("result" to JsonObject(result + ("album" to fields("albumId" to album, "state" to "added")))))
    }
    /** Role is a presentation fact, never a substitute for server authorization. */
    suspend fun currentRole(): ClientAccountRole = when ((read("users.me")["role"] as? JsonPrimitive)?.takeIf { it.isString }?.content) {
        "admin" -> ClientAccountRole.ADMIN
        "member" -> ClientAccountRole.MEMBER
        else -> fail("invalid_response")
    }
    suspend fun recentDestinationPath(path: String, sources: List<String>, moving: Boolean): ClientDestinationPath? =
        ClientDestinationPaths.resolve(path, spaceCatalog(), sources, moving)

    suspend fun directorySize(path: String, refresh: Boolean = false): Long? {
        val result = read("storage.stat_ext", fields("target" to ServerContract.target(path),
            "include" to JsonArray(listOf(JsonPrimitive("directory"))), "refresh" to refresh))
        return (result["directory"] as? JsonObject)?.number("size")?.also { if(it < 0) fail("invalid_response") }
    }
    suspend fun storageDevices(): List<ClientStorageDevice> = read("facade.storageDevices").rows("devices").map { device ->
        ClientStorageDevice(device.text("deviceId"), device.text("name"), requireNotNull(device.number("totalBytes")),
            requireNotNull(device.number("availableBytes")), device.rows("entries").map { entry ->
                ClientSpaceRoot(ServerContract.path(entry.obj("target")), entry.text("name"), entry.flag("writable"), direct = true)
            })
    }
    private suspend fun read(method: String, params: JsonObject = fields()) = transport.call(method, params, ReplaySafety.READ_ONLY)
    private suspend fun write(method: String, params: JsonObject) = transport.call(method, params, ReplaySafety.NON_REPLAYABLE)
    suspend fun context() = read(ServerContract.REFRESH_SESSION).obj("context")
    suspend fun verifiedSession(scope: com.hea.cli.common.scope.AccountScope): JsonObject {
        val result = read(ServerContract.REFRESH_SESSION)
        validateSessionContext(result.obj("context"), scope)
        return result
    }
    suspend fun initialize(parent: String, directoryName: String, nickname: String?) =
        initializeSpace(fields("parentRoot" to parent, "directoryName" to directoryName), nickname)

    /** Use the exact path returned by this server, including native prefixes and trailing spaces. */
    suspend fun initializeExisting(existingRoot: String, nickname: String?) {
        if (existingRoot.isBlank()) fail("invalid_path")
        initializeSpace(fields("existingRoot" to existingRoot), nickname)
    }

    private suspend fun initializeSpace(location: JsonObject, nickname: String?) {
        nickname?.trim()?.takeIf { it.isNotEmpty() }?.let { saveSetupNickname(it) }
        currentCoroutineContext().ensureActive()
        write(ServerContract.CONFIGURE_PERSONAL_SPACE, location)
    }

    internal suspend fun saveSetupNickname(nickname: String) {
        write(ServerContract.UPDATE_PROFILE, fields("nickname" to nickname))
    }

    /** Optional, uncached setup probe. Keep ordinary browsing compatible with strict older servers. */
    internal suspend fun personalSpaceSuggestion(): PersonalSpaceSuggestion =
        decodePersonalSpaceSuggestion(read(ServerContract.BROWSE_DIRECTORIES,
            fields("path" to null, "offset" to 0, "includePersonalSpaceSuggestion" to true)))

    suspend fun browseDirectories(path: String?, offset: Int = 0): ClientHostDirectories {
        val result = read(ServerContract.BROWSE_DIRECTORIES, fields("path" to path, "offset" to offset))
        return ClientHostDirectories(result.text("path").takeIf { it.isNotEmpty() },
            result.text("parent").takeIf { it.isNotEmpty() },
            result.rows("directories").map { ClientHostDirectory(it.text("name"), it.text("path")) },
            result.number("nextOffset")?.toInt())
    }
    suspend fun spaceCatalog(): ClientSpaceCatalog = decodeSpaceCatalog(read("storage.spaces"))
    suspend fun spaces(): List<ClientSpaceRoot> = spaceCatalog().roots()
    suspend fun favorite(path: String, selected: Boolean) { write(ServerContract.FAVORITE, fields("target" to ServerContract.target(path), "favorite" to selected)) }
    /** File favorites include directories and direct-storage references, not only gallery media. */
    suspend fun fileFavorites(page: Int): ClientNodes {
        if (page < 1) fail("invalid_request")
        val result = read(ServerContract.FILE_FAVORITES, fields("pagination" to ServerContract.page(page)))
        val items = result.rows("files").map { decodeServerNode(it).copy(favorite = true) }
        val more = ServerContract.more(result)
        if (more && items.isEmpty()) fail("invalid_response")
        return ClientNodes(items, more)
    }
    suspend fun verifyFavoriteFile(reference: String) {
        val selector = ServerContract.target(reference)
        if (!selector.containsKey("itemId")) fail("invalid_path")
        val file = read("storage.stat", fields("target" to selector))
        if (file.text("itemId") != selector.text("itemId") || file.obj("location").text("spaceId") != selector.text("spaceId") ||
            file.text("kind") != "file") fail("media_unavailable")
    }

    suspend fun favoriteDirectory(path: String, itemId: String, page: Int): ClientNodes {
        val location = ServerContract.target(path)
        val selector = fields("spaceId" to location.text("spaceId"), "itemId" to itemId)
        val file = read("storage.stat", fields("target" to selector))
        if (file.text("itemId") != itemId || file.text("kind") != "directory" || file.obj("location") != location)
            fail("media_unavailable")
        val options = com.hea.cli.fs.FsListOptions(page = page, pageSize = 100)
        val params = JsonObject(ServerContract.directory(path, options) + ("target" to selector))
        val result = read(ServerContract.READDIR, params)
        val items = result.rows("files").map(::decodeServerNode)
        if (items.any { it.path.value.substringBeforeLast('/') != path }) fail("media_unavailable")
        return ClientNodes(items, ServerContract.more(result))
    }

    /** Rebuild the loaded offset window atomically; never expose a partial refresh. */
    suspend fun refreshFileFavorites(loadedPages: Int): ClientFileWindow {
        require(loadedPages >= 1)
        val items = linkedMapOf<String, com.hea.cli.fs.FsNode>()
        var completed = 0
        var more = false
        for (page in 1..loadedPages) {
            currentCoroutineContext().ensureActive()
            val result = fileFavorites(page)
            currentCoroutineContext().ensureActive()
            val before = items.size
            result.items.forEach { items[it.path.value] = it }
            if (result.hasMore && items.size == before) fail("invalid_response")
            completed = page; more = result.hasMore
            if (!more) break
        }
        return ClientFileWindow(items.values.toList(), completed, more)
    }
    suspend fun setFileFavorite(path: String, selected: Boolean) {
        write(ServerContract.FILE_FAVORITE, fields("target" to ServerContract.target(path), "favorite" to selected))
    }
    suspend fun albums(page: Int): ClientAlbums {
        val result = read(ServerContract.ALBUMS, fields("pagination" to ServerContract.page(page)))
        return ClientAlbums(result.rows("albums").map { decodeClientAlbum(it) }, ServerContract.more(result))
    }
    suspend fun library(page: Int, collectionId: String? = null): ClientLibrary {
        val p = buildJsonObject {
            put("pagination", ServerContract.page(page))
            collectionId?.let { put("collectionId", it) }
        }
        return try {
            decodeLibrary(read(ServerContract.LIBRARY, p), page)
        } catch (e: ClientException) {
            // Offline users may have only the pre-upgrade flat list cached.
            if (collectionId != null || !(e.code == "rpc_failed" && e.detail == "-32601" || e.code == "not_cached")) throw e
            val legacy = albums(page)
            ClientLibrary(emptyList(), legacy.items, page, legacy.hasMore, supported = false)
        }
    }
    suspend fun refreshLibrary(loadedPages: Int, collectionId: String?): ClientLibrary {
        var result = library(1, collectionId)
        val items = result.items.toMutableList()
        while (result.hasMore && result.page < loadedPages) {
            currentCoroutineContext().ensureActive()
            val next = library(result.page + 1, collectionId)
            if (next.supported != result.supported) fail("content_invalidated")
            items.addAll(next.items)
            result = result.copy(page = next.page, hasMore = next.hasMore)
        }
        return result.copy(items = items.distinctBy { it.id })
    }
    suspend fun albumChoices(): List<ClientAlbum> {
        val all = linkedMapOf<String, ClientAlbum>()
        var page = 1
        do {
            currentCoroutineContext().ensureActive()
            val response = albums(page++)
            val before = all.size
            response.items.forEach { all[it.id] = it }
            if (response.hasMore && before == all.size) fail("invalid_response")
        } while (response.hasMore)
        return all.values.toList()
    }
    suspend fun saveCollection(draft: CollectionDraft): ClientCollection =
        decodeCollection(write("gallery.saveCollection", draft.parameters()))
    suspend fun removeCollection(collection: ClientCollection) {
        write("gallery.removeCollection", fields("collectionId" to collection.id, "revision" to collection.revision))
    }
    /** Publish only after the entire previously loaded window has been read successfully. */
    suspend fun refreshAlbums(loadedPages: Int): ClientAlbumWindow {
        val items = linkedMapOf<String, ClientAlbum>()
        var completed = 0
        var more = false
        for (page in 1..loadedPages.coerceAtLeast(1)) {
            currentCoroutineContext().ensureActive()
            val result = albums(page)
            currentCoroutineContext().ensureActive()
            if (result.hasMore && result.items.isEmpty()) fail("invalid_response")
            result.items.forEach { items[it.id] = it }
            completed = page
            more = result.hasMore
            if (!more) break
        }
        return ClientAlbumWindow(items.values.toList(), completed, more)
    }
    suspend fun media(albumId: String?, page: Int, favoritesOnly: Boolean = false): ClientNodes {
        val p = buildJsonObject { put("pagination", ServerContract.page(page)); put("favoritesOnly", favoritesOnly); albumId?.let { put("albumId", it) } }
        val result = read(ServerContract.MEDIA, p)
        return ClientNodes(result.rows("items").map(::decodeServerNode), ServerContract.more(result))
    }
    /** Keep at most one source page; never retain unmatched metadata while finding a result. */
    suspend fun filteredMedia(albumId: String?, sourcePage: Int, filter: ClientMediaFilter, throughSourcePage: Int = Int.MAX_VALUE): ClientMediaPage {
        require(sourcePage > 0)
        require(throughSourcePage >= sourcePage)
        var page = sourcePage
        var previousIDs: List<String>? = null
        while (true) {
            currentCoroutineContext().ensureActive()
            val result = media(albumId = albumId, page = page, favoritesOnly = filter == ClientMediaFilter.FAVORITES)
            currentCoroutineContext().ensureActive()
            val matches = result.items.filter(filter::matches)
            // A continuing empty source page cannot advance reliably; fail instead of spinning.
            if (result.hasMore && (result.items.isEmpty() || page == Int.MAX_VALUE)) fail("invalid_response")
            val ids = result.items.map { it.id }
            if (result.hasMore && ids == previousIDs) fail("invalid_response")
            val next = if (result.hasMore) page + 1 else null
            if (matches.isNotEmpty() || next == null || page == throughSourcePage) return ClientMediaPage(matches, next, page)
            previousIDs = ids
            page = next
        }
    }
    suspend fun refreshFilteredMedia(albumId: String?, loadedSourcePages: Int, filter: ClientMediaFilter): ClientMediaPage {
        val items = linkedMapOf<String, com.hea.cli.fs.FsNode>()
        var page = 1
        while (true) {
            val result = filteredMedia(albumId, page, filter, throughSourcePage = loadedSourcePages.coerceAtLeast(1))
            result.items.forEach { items[it.id] = it }
            if (result.nextPage == null || result.lastSourcePage >= loadedSourcePages.coerceAtLeast(1)) {
                return result.copy(items = items.values.toList())
            }
            page = result.nextPage
        }
    }
    /** Search names within the current directory or media scope, including later pages. */
    suspend fun searchNames(term: String, directory: String?, albumId: String?): List<com.hea.cli.fs.FsNode> {
        if (term.isBlank()) return emptyList()
        val matches = mutableListOf<com.hea.cli.fs.FsNode>()
        var page = 1
        do {
            val result = ServerSearch(transport).query(term,
                if (directory == null) ClientSearchScope.MEDIA else ClientSearchScope.FILES,
                page = page, directory = directory, albumId = albumId?.takeIf { directory == null })
            matches += result.items.mapNotNull { it.file }
            if (!result.hasMore) break
            page++
        } while (true)
        return matches
    }
    suspend fun documents(directory: String, page: Int,
                          options: com.hea.cli.fs.FsListOptions = com.hea.cli.fs.FsListOptions(page = page, pageSize = 100)): ClientNodes {
        require(options.page == page)
        val result = read(ServerContract.READDIR, JsonObject(ServerContract.directory(directory, options) +
            ("filter" to fields("categories" to JsonArray(listOf(JsonPrimitive("document")))))))
        return ClientNodes(result.rows("files").map(::decodeServerNode), ServerContract.more(result))
    }
    suspend fun trash(spaceId: String, page: Int): Pair<List<ClientTrashEntry>, Boolean> {
        val result = read(ServerContract.TRASH_LIST, fields("spaceId" to spaceId, "pagination" to ServerContract.page(page)))
        return result.rows("items").map { row ->
            val path = row.obj("original").text("path")
            ClientTrashEntry(row.text("trashId"), path.substringAfterLast('/'), path, decodeTrashActor(row.obj("deletedBy")), row.number("deletedAt"), row.flag("systemTrash"))
        } to ServerContract.more(result)
    }
    suspend fun restoreTrash(id: String): String {
        val file = write(ServerContract.TRASH_RESTORE, fields("trashId" to id))
        return ServerContract.path(file.obj("location"))
    }
    /** OS-account-wide API: authorization is enforced by the server, never inferred from an empty personal list. */
    suspend fun systemTrash(page: Int): Pair<List<ClientSystemTrashEntry>, Boolean> {
        if (page < 1) fail("invalid_params")
        val result = read("storage.systemTrashList", fields("pagination" to ServerContract.page(page)))
        val items = result.rows("items").map { row ->
            val id = row.text("trashId").ifBlank { fail("invalid_response") }
            ClientSystemTrashEntry(id, row.text("name"), row.text("originalPath").takeIf { it.isNotBlank() },
                row.number("deletedAt"), row.number("size"))
        }
        if (items.isEmpty() && ServerContract.more(result)) fail("invalid_response")
        return items to ServerContract.more(result)
    }
    /** Only the server/OS may resolve the original location. */
    suspend fun restoreSystemTrash(id: String): String? {
        if (id.isBlank()) fail("invalid_trash_entry")
        val result = write("storage.systemTrashRestore", fields("trashId" to id))
        val file = result["file"] as? JsonObject
        return file?.let { ServerContract.path(it.obj("location")) }
    }
    suspend fun deleteSystemTrash(id: String) {
        if (id.isBlank()) fail("invalid_trash_entry")
        write("storage.systemTrashDelete", fields("trashId" to id))
    }
    /** One explicit mode, no client-side recycle-then-purge sequence or unsafe fallback. */
    suspend fun removeFile(path: String, permanent: Boolean = false) {
        write("storage.remove", FileMutationContract.remove(path, permanent))
    }
    /** Directory browsing used by copy/move pickers; never an alternative restore destination. */
    suspend fun restoreDestinations(directory: String?, page: Int): Pair<List<ClientSpaceRoot>, Boolean> {
        if (page < 1) fail("invalid_params")
        if (directory == null) {
            if (page != 1) fail("invalid_params")
            return spaces().filter { it.writable }.distinctBy { it.path } to false
        }
        val result = read(ServerContract.READDIR, fields("target" to ServerContract.target(directory),
            "pagination" to ServerContract.page(page), "filter" to fields("kinds" to JsonArray(listOf(JsonPrimitive("directory"))))))
        val directories = result.rows("files").map(::decodeServerNode).filter { it.kind == com.hea.cli.fs.FsNodeKind.DIRECTORY }
        if (directories.isEmpty() && ServerContract.more(result)) fail("invalid_response")
        return directories.map { ClientSpaceRoot(it.path.value, it.name, true) } to ServerContract.more(result)
    }
    suspend fun transferFile(source: String, destination: String, moving: Boolean, keepBoth: Boolean = false): String {
        val params = FileTransferRules.params(source,destination,moving,keepBoth)
        val result = write(if (moving) "storage.move" else "storage.copy",params)
        return FileTransferRules.completedPath(result,source,destination)
    }
    suspend fun createDestination(parent: String, name: String): com.hea.cli.fs.FsNode {
        val response = write("storage.mkdir",fields("parent" to ServerContract.target(parent),"name" to fileName(name),"conflict" to "fail"))
        // A malformed successful reply cannot prove that the write was rejected.
        val result = try { decodeServerNode(response) } catch (_: ClientException) { fail("invalid_response") }
        if (result.kind != com.hea.cli.fs.FsNodeKind.DIRECTORY ||
            result.path.value.substringBeforeLast('/') != parent || result.name.isBlank() ||
            result.name != result.path.value.substringAfterLast('/')) fail("invalid_response")
        return result
    }
    suspend fun trashKind(directory: String): String {
        val spaceId = ServerContract.target(directory).text("spaceId")
        val space = read("storage.spaces").rows("spaces").firstOrNull { it.text("spaceId") == spaceId } ?: fail("permission_denied")
        return space.text("kind").also { if (it !in setOf("personal", "public", "direct")) fail("invalid_response") }
    }
    /** Freeze all pages before confirmation; deletion must not shift a live page cursor. */
    suspend fun trashDeletionSnapshot(spaceId: String): List<ClientTrashEntry> {
        val entries = linkedMapOf<String, ClientTrashEntry>()
        var page = 1
        do {
            val (rows, more) = trash(spaceId, page++)
            if (more && rows.isEmpty()) fail("invalid_response")
            for (row in rows) {
                if (entries.put(row.id, row) != null) fail("trash_changed")
            }
            if (!more) break
        } while (true)
        return entries.values.filterNot { it.systemTrash }
    }
    suspend fun deleteTrash(entry: ClientTrashEntry) {
        if(entry.systemTrash || entry.id.isBlank()) fail("invalid_trash_entry")
        write(ServerContract.TRASH_DELETE, fields("trashId" to entry.id))
    }
    suspend fun albumDirectory(id: String) = ServerContract.path(read("gallery.stat", fields("albumId" to id)).obj("uploadDirectory"))
    /** One non-replayable request. Never broaden an unsupported selection on retry. */
    suspend fun reanalyzeMedia(
        reference: String?, albumId: String?, media: String = "all", recursive: Boolean = true,
    ): String {
        if ((reference == null) == (albumId == null)) fail("invalid_params")
        if (media !in setOf("all", "images", "videos", "audio")) fail("invalid_params")
        val result = if (albumId != null) {
            if (albumId.isBlank() || albumId == "*" || media == "audio") fail("invalid_params")
            write("gallery.reanalyze", fields("albumId" to albumId, "media" to media))
        } else {
            val target = ServerContract.target(requireNotNull(reference))
            if (target.text("path").isEmpty() && target.text("itemId").isEmpty()) fail("invalid_path")
            val part = if (media == "all") "media" else media
            write("storage.scan", fields("target" to target, "recursive" to recursive,
                "analysis" to fields("mode" to "rebuild", "include" to JsonArray(listOf(JsonPrimitive(part))))))
        }
        return (result["jobId"] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() }
            ?.content ?: fail("invalid_response")
    }

    suspend fun importFolder(path: String, merged: Boolean, autoTrack: Boolean, showInAll: Boolean,
        collectionId: String? = null, includeFuture: Boolean = false): String {
        val directory = ServerContract.target(path)
        val result = if (!merged && autoTrack) {
            write("gallery.watchDirectory", buildJsonObject {
                put("directory", directory)
                if (collectionId != null) { put("collectionId", collectionId); put("includeFuture", includeFuture) }
                if (collectionId != null || !showInAll) put("showInAll", showInAll)
            })
        } else {
            write("gallery.importDirectory", buildJsonObject {
                put("directory", directory); put("grouping", if (merged) "merged" else "separate")
                put("autoTrack", autoTrack); put("showInAll", showInAll)
                collectionId?.let { put("collectionId", it) }
            })
        }
        return result.text("jobId").also { require(it.isNotBlank()) }
    }
    suspend fun galleryJobState(id: String): String =
        read("jobs.get", fields("jobId" to id)).text("state")
    suspend fun setAlbumVisibility(id: String, show: Boolean) {
        write("gallery.update", fields("albumId" to id, "showInAll" to show))
    }
    suspend fun renameAlbum(id: String, name: String) { write("gallery.update", fields("albumId" to id, "name" to albumName(name))) }
    suspend fun removeAlbum(id: String) { write("gallery.remove", fields("albumId" to id)) }
    suspend fun createAlbum(name: String): ClientAlbum {
        val a = write("gallery.create", fields("name" to albumName(name)))
        return decodeClientAlbum(a)
    }
    suspend fun rename(path: String, name: String): com.hea.cli.fs.FsNode {
        val response = write("storage.rename", fields("target" to ServerContract.target(path), "name" to fileName(name), "conflict" to "fail"))
        // A malformed successful reply is not evidence that the server rejected the write.
        val result = try { decodeServerNode(response) } catch (_: ClientException) { fail("invalid_response") }
        if (result.path.value.substringBeforeLast('/') != path.substringBeforeLast('/') ||
            result.name.isBlank() || result.name != result.path.value.substringAfterLast('/')) fail("invalid_response")
        return result
    }
    suspend fun mkdir(path: String): com.hea.cli.fs.FsNode =
        createDestination(path.substringBeforeLast('/'), path.substringAfterLast('/'))
    /** Idempotent source identity reconciliation; native code supplies facts, not NAS album IDs. */
    suspend fun syncSource(source: JsonObject, destination: String, recreateRemoved: Boolean = false, profile: com.hea.cli.mobile.backup.BackupProfile? = null): String =
        write("gallery.syncSource", fields("source" to source, "uploadDirectory" to ServerContract.target(destination),
            "recreateRemoved" to recreateRemoved, "backupProfile" to profile?.let { fields("deviceModel" to it.deviceModel, "tag" to it.tag, "backupType" to it.backupType) }))
            .text("albumId").ifEmpty { fail("invalid_response") }
    suspend fun ensureAlbumMember(albumId: String, spaceId: String, itemId: String) {
        write("gallery.add", fields("albumId" to albumId,
            "files" to JsonArray(listOf(fields("spaceId" to spaceId, "itemId" to itemId)))))
    }
    private fun albumName(name: String): String = name.trim().also { if(it.isEmpty() || it.length > 100) fail("invalid_album_name") }
    private fun fileName(name: String): String = name.also { if(it.isBlank() || it in setOf(".", "..") || it.any { c -> c == '/' || c == '\\' || c.code < 32 }) fail("invalid_file_name") }
}

/** Shared wire mode for both filesystem adapters and account APIs. No destructive fallback. */
object FileMutationContract {
    fun remove(path: String, permanent: Boolean): JsonObject = if (permanent)
        fields("target" to ServerContract.target(path), "permanent" to true)
        else fields("target" to ServerContract.target(path))
}
