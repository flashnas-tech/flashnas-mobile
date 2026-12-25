package com.hea.cli.mobile.client

import com.hea.cli.fs.*
import com.hea.cli.mobile.media.MediaTime
import com.hea.cli.mobile.media.SourceFileTimes
import kotlinx.serialization.json.*

/** Mobile mapping of mono_repo/contracts. No legacy FileCenter transport aliases. */
internal object ServerContract {
    const val PREVIEW_EDGE_HEADER = "x-flashnas-preview-edge"
    const val PREVIEW_EDGE = 720
    const val DOWNLOAD_TASK_HEADER = "x-flashnas-download-task"
    const val REQUESTED_WITH_HEADER = "x-requested-with"
    const val REQUESTED_WITH_VALUE = "nas-client"
    const val RPC = "/api/v1/rpc"
    const val UPLOADS = "/uploads"
    const val BOOTSTRAP = "facade.bootstrap"
    const val LOGIN = "facade.login"
    const val PRE_AUTH = "users.preAuth"
    const val REGISTER = "users.register"
    const val CHANGE_PASSWORD = "users.changePassword"
    const val REFRESH_SESSION = "facade.refreshSession"
    const val UPDATE_PROFILE = "users.updateProfile"
    const val CONFIGURE_PERSONAL_SPACE = "users.configurePersonalSpace"
    const val BROWSE_DIRECTORIES = "storage.browseDirectories"
    const val SEARCH = "search.query"
    const val READDIR = "storage.readdir"
    const val TRASH_LIST = "storage.trashList"
    const val TRASH_RESTORE = "storage.trashRestore"
    const val TRASH_DELETE = "storage.trashDelete"
    const val STAT = "storage.stat"
    const val LIBRARY = "gallery.library"
    const val ALBUMS = "gallery.list"
    const val TIMELINE = "gallery.timeline"
    const val MEDIA_WINDOW = "gallery.mediaWindow"
    const val MEDIA = "gallery.media"
    const val FILE_FAVORITE = "storage.favorite"
    const val FILE_FAVORITES = "storage.favorites"
    const val FAVORITE = "gallery.favorite"
    const val FIND_UPLOADS = "gateway.findUploads"

    fun root(spaceId: String) = SpacePaths.root(spaceId)

    /** Keep original file facts AND the resolved album time. Neither overwrites the other. */
    fun uploadTimeMetadata(source: SourceFileTimes, media: MediaTime?, observedAt: Long): JsonObject = buildJsonObject {
        source.createdAt?.let { put("createdAt", it) }
        source.modifiedAt?.let { put("modifiedAt", it) }
        media?.let {
            put("fileMetadata", fields("observedAt" to observedAt, "media" to fields("capturedAt" to it.capturedAt)))
        }
    }

    /** Internal paths are decoded logical paths. Only the HTTP boundary percent-encodes them. */
    fun target(path: String): JsonObject {
        val parts = path.split('/')
        if (parts.size < 4 || parts[0] != "" || parts[1] != "spaces" ||
            (!parts[2].startsWith("sp_") || parts[2].length == 3) || parts[3] !in listOf("files", "items") ||
            parts.drop(2).any { it.isEmpty() || it == "." || it == ".." || '\\' in it || it.any { c -> c.code < 32 } })
            fail("invalid_path")
        return when (parts[3]) {
            "files" -> fields("spaceId" to parts[2], "path" to parts.drop(4).joinToString("/"))
            else -> {
                if (parts.size != 5) fail("invalid_path")
                fields("spaceId" to parts[2], "itemId" to parts[4])
            }
        }
    }
    fun path(location: JsonObject): String {
        val space = location.text("spaceId").ifEmpty { fail("invalid_response") }
        val relative = location.text("path")
        val value = root(space) + relative.takeIf { it.isNotEmpty() }?.let { "/$it" }.orEmpty()
        target(value)
        return value
    }
    /** One current storage contract for native adapters and the document category query. */
    fun directory(path: String, options: FsListOptions): JsonObject = fields(
        "target" to target(path),
        "showHidden" to options.includeHidden,
        "sort" to JsonArray(listOf(fields("field" to options.sortBy,
            "order" to if (options.descending) "desc" else "asc"))),
        "directoryOrder" to if (options.foldersFirst) "first" else "mixed",
        "pagination" to page(options.page, options.pageSize),
    )
    fun page(page: Int, size: Int = 100) = fields("page" to page, "perPage" to size)
    fun more(value: JsonObject) = value.obj("pagination").flag("hasMore")
}

internal fun decodeServerNode(value: JsonObject): FsNode {
    val row = value["file"] as? JsonObject ?: value
    val path = ServerContract.path(row.obj("location"))
    val format = row["format"] as? JsonObject
    val times = row.obj("times")
    val media = row["media"] as? JsonObject
    val image = media?.get("image") as? JsonObject
    val video = media?.get("video") as? JsonObject
    val dimensions = (image?.get("dimensions") ?: video?.get("dimensions")) as? JsonObject
    return FsNode(
        id = row.text("itemId").ifEmpty { path }, parentId = null,
        name = row.text("name"), path = AccessPath(path),
        kind = when (row.text("kind")) {
            "file" -> FsNodeKind.FILE; "directory" -> FsNodeKind.DIRECTORY
            "symlink" -> FsNodeKind.SYMLINK; else -> FsNodeKind.OTHER
        },
        childCount = row.number("childCount")?.takeIf { it >= 0 },
        sizeBytes = row.number("size"), mimeType = format?.text("mimeType"),
        revision = row.text("revision").ifEmpty { null },
        modifiedAt = times.number("modifiedAt")?.toString(),
        createdAt = times.number("createdAt")?.toString(),
        takenAt = media?.number("capturedAt")?.toString(),
        width = dimensions?.number("width")?.toInt(), height = dimensions?.number("height")?.toInt(),
        durationMillis = video?.number("durationMs") ?: (media?.get("audio") as? JsonObject)?.number("durationMs"),
        motionPhoto = media?.flag("isMotionPhoto") == true,
        favorite = value.flag("favorite"),
    )
}
