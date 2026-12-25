package com.hea.cli.protocol.filecenter

import com.hea.cli.protocol.common.PageRequest
import com.hea.cli.protocol.common.RemotePath
import com.hea.cli.protocol.common.SortDirection

enum class FileKind { FILE, DIRECTORY, SYMLINK, OTHER }
enum class FileSort { NAME, CREATED, MODIFIED, SIZE, TYPE }

data class FileEntry(
    val name: String,
    val path: RemotePath,
    val kind: FileKind,
    val sizeBytes: Long = 0,
    val mimeType: String? = null,
    val createdAt: String? = null,
    val modifiedAt: String? = null,
    val takenAt: String? = null,
    val favorite: Boolean = false,
    val motionPhoto: Boolean = false,
    val thumbnailPath: RemotePath? = null,
    /** File index identity returned by FC; may be empty when not supplied. */
    val id: String = "",
    /** Parent index identity returned by FC; may be empty when not supplied. */
    val parentId: String = "",
    /** Stable media profile; null means ordinary media or legacy metadata. */
    val motionPhotoMetadata: MotionPhotoMetadata? = null,
)

data class ListFiles(
    val directory: RemotePath,
    val showHidden: Boolean = false,
    val sort: FileSort = FileSort.NAME,
    val direction: SortDirection = SortDirection.ASCENDING,
    val page: PageRequest = PageRequest(),
)

data class MoveFiles(
    val sources: List<RemotePath>,
    val destination: RemotePath,
    val keepSources: Boolean = false,
    val overwrite: Boolean = false,
)

data class RenameFile(val source: RemotePath, val destination: RemotePath, val overwrite: Boolean = false)

data class RemoveFiles(val sources: List<RemotePath>, val permanent: Boolean = false)

data class RestoreFiles(val sources: List<RemotePath>, val overwrite: Boolean = false)
