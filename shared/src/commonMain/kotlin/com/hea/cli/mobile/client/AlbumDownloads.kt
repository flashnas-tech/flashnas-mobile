package com.hea.cli.mobile.client

import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.TransferProgress
import com.hea.cli.protocol.common.RemotePath
import kotlinx.serialization.json.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import com.hea.cli.protocol.filecenter.*
import io.ktor.http.encodeURLPathPart

fun albumArchiveDownload(id: String, name: String): TaskPayload.Download {
    require(name.isNotBlank())
    val archive = ArchiveOptions(fileName = photoAlbumDirectory(name) + ".zip")
    return TaskPayload.Download(DownloadRequest(DownloadSource.Album(id), archive), null, null)
}

internal fun albumArchivePath(source: DownloadSource.Album) = "/albums/${source.id.encodeURLPathPart()}/archive"

/** A system directory component, never a remote path. */
fun photoAlbumDirectory(name: String): String = name.map { if(it == '/' || it == '\\' || it.code < 32) '_' else it }.joinToString("")
    .trim().take(100).let { if(it.isEmpty() || it == "." || it == "..") "Album" else it }

/** The account store owns immutable blocks. A task update never rewrites the whole album. */
private const val IMPORT_BLOCK = 32

internal fun albumBlockKey(batch: String, index: Int): String {
    require(batch.matches(Regex("[a-fA-F0-9-]{36}")) && index >= 0)
    return "$batch-$index"
}

private fun JsonObject.memberDownload(): TaskPayload.Download {
    fun field(key: String) = getValue(key).jsonPrimitive.content
    val ref = requireNotNull(SpacePaths.storageReference(field("path"), field("id")))
    return TaskPayload.Download(DownloadRequest(DownloadSource.File(RemotePath(ref))), field("id"),
        field("revision").ifBlank { null }, photos = PhotoDownloadTarget(field("album"), field("name"),
            field("mime"), getValue("motion").jsonPrimitive.boolean))
}

/** Fetch all authorized members, independently of visible pages or filters. No media is downloaded here. */
internal suspend fun prepareAlbumImport(
    albums: List<Pair<String, String>>,
    page: suspend (String, Int) -> ClientNodes,
    store: suspend (Int, String) -> Unit,
    empty: (String) -> Unit = {},
    target: (String) -> String = { it },
): TaskPayload.Download? {
    var first: TaskPayload.Download? = null
    var total = 0
    val targets = linkedSetOf<String>()
    val block = ArrayList<JsonObject>(IMPORT_BLOCK)
    suspend fun flush() {
        if (block.isEmpty()) return
        store((total - 1) / IMPORT_BLOCK, JsonArray(block).toString())
        block.clear()
    }
    for ((albumId, albumName) in albums.distinctBy { it.first }) {
        require(albumId.isNotBlank() && albumName.isNotBlank())
        val seen = mutableSetOf<String>()
        var number = 1
        do {
            currentCoroutineContext().ensureActive()
            val loaded = page(albumId, number++)
            val prior = seen.size
            for (item in loaded.items) {
                if (!seen.add(item.id)) continue
                val mime = item.mimeType?.takeIf { it.startsWith("image/") || it.startsWith("video/") }
                    ?: when (item.name.substringAfterLast('.', "").lowercase()) {
                        "jpg", "jpeg" -> "image/jpeg"
                        "gif", "png", "webp", "avif", "heif", "heic", "bmp" -> "image/" + item.name.substringAfterLast('.').lowercase()
                        "mp4", "m4v" -> "video/mp4"
                        "mov" -> "video/quicktime"
                        "mkv" -> "video/x-matroska"
                        "webm" -> "video/webm"
                        else -> fail("unsupported_media")
                    }
                if (item.kind != com.hea.cli.fs.FsNodeKind.FILE || item.id.isBlank() ||
                    !TaskPayload.Download.validFileName(item.name) || SpacePaths.storageReference(item.path.value,item.id) == null ||
                    !(mime.startsWith("image/") || mime.startsWith("video/"))) fail("invalid_response")
                val member = buildJsonObject {
                    put("sourceAlbum",albumId); put("album",target(albumName)); put("id",item.id)
                    put("path",item.path.value); put("name",item.name); put("mime",mime)
                    put("motion",item.motionPhoto); put("revision",item.revision.orEmpty())
                    put("modified",item.modifiedAt); put("size",item.sizeBytes)
                }
                if (first == null) first = member.memberDownload()
                block.add(member)
                total++
                if (block.size == IMPORT_BLOCK) flush()
            }
            if (loaded.hasMore && prior == seen.size) fail("invalid_response")
        } while (loaded.hasMore)
        if (seen.isEmpty()) empty(albumName) else targets.add(target(albumName))
    }
    flush()
    val item = first ?: return null
    return item.copy(albumItems = total, photos = requireNotNull(item.photos).copy(albumName = targets.joinToString(" · ")))
}

/** Stop at the first unconfirmed write. Retry resumes that member, never a published predecessor. */
internal suspend fun runAlbumImport(
    record: TaskRecord,
    read: suspend (Int) -> String,
    checkpoint: suspend (TaskCheckpoint, TransferProgress) -> Unit,
    release: suspend (Int) -> Unit = {},
    save: suspend (TaskRecord, Int, suspend (TaskCheckpoint,TransferProgress) -> Unit) -> TaskExecutionResult,
): TaskExecutionResult {
    val total = requireNotNull((record.request.payload as TaskPayload.Download).albumItems)
    var saved = record.checkpoint?.let { requireNotNull(it.albumSaved) } ?: 0
    require(saved in 0..total)
    var partial = record.checkpoint?.copy(albumSaved = null)
    var members = emptyList<JsonElement>()
    while (saved < total) {
        currentCoroutineContext().ensureActive()
        if (members.isEmpty() || saved % IMPORT_BLOCK == 0) {
            members = Json.parseToJsonElement(read(saved / IMPORT_BLOCK)).jsonArray
            require(members.size == minOf(IMPORT_BLOCK, total - saved + saved % IMPORT_BLOCK))
        }
        val payload = members[saved % IMPORT_BLOCK].jsonObject.memberDownload()
        val child = record.copy(request = record.request.copy(payload = payload), checkpoint = partial, progress = null)
        val result = save(child,saved) { cp, progress -> checkpoint(cp.copy(albumSaved = saved),progress) }
        if (result != TaskExecutionResult.Completed) return result
        saved++
        partial = null
        checkpoint(TaskCheckpoint(0, albumSaved = saved), TransferProgress(0,null))
        release(saved - 1)
    }
    return TaskExecutionResult.Completed
}

fun TaskRecord.albumProgress(): String? = (request.payload as? TaskPayload.Download)?.albumItems?.let {
    "${checkpoint?.albumSaved ?: 0} / $it"
}

enum class AlbumImportResult { COMPLETE, PARTIAL, FAILED }

/** UI and notifications use the same confirmed membership count, never the number of bytes received. */
fun TaskRecord.albumImportResult(): AlbumImportResult? {
    val total = (request.payload as? TaskPayload.Download)?.albumItems ?: return null
    val saved = checkpoint?.albumSaved ?: 0
    return when (state) {
        TaskState.SUCCEEDED -> if (saved == total) AlbumImportResult.COMPLETE else null
        TaskState.FAILED, TaskState.WAITING_PERMISSION, TaskState.RECONCILIATION_REQUIRED, TaskState.ORPHANED ->
            if (saved > 0) AlbumImportResult.PARTIAL else AlbumImportResult.FAILED
        else -> null
    }
}
