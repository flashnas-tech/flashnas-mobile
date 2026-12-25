package com.hea.cli.fs

import com.hea.cli.protocol.common.Outcome
import com.hea.cli.protocol.common.PageRequest
import com.hea.cli.protocol.common.RemotePath
import com.hea.cli.protocol.common.SortDirection
import com.hea.cli.protocol.filecenter.FileEntry
import com.hea.cli.protocol.filecenter.FileKind
import com.hea.cli.protocol.filecenter.FileProtocol
import com.hea.cli.protocol.filecenter.FileSort
import com.hea.cli.protocol.filecenter.ListFiles

/**
 * Maps the independent FileCenter contract into Fs metadata values. This is
 * deliberately a metadata adapter: bytes and mutations require their own
 * route-bound transfer adapters and must not be faked here.
 */
class ProtocolFsMetadata(
    private val files: FileProtocol,
    private val clock: () -> Long,
) {
    suspend fun list(path: AccessPath, options: FsListOptions): FsResult<FsRead<FsDirectory>> {
        // The historical FileCenter protocol cannot express these current storage options.
        if (options.sortBy.equals("extension", ignoreCase = true) || !options.foldersFirst)
            return FsResult.Failure(FsError.RemoteFailure("unsupported_sort"))
        val request = ListFiles(
            directory = path.asRemotePath(),
            showHidden = options.includeHidden,
            sort = options.sortBy.toFileSort(),
            direction = if (options.descending) SortDirection.DESCENDING else SortDirection.ASCENDING,
            page = PageRequest(options.page, options.pageSize),
        )
        return when (val result = files.list(request)) {
            is Outcome.Failure -> FsResult.Failure(FsError.RemoteFailure(result.reason.stableCode()))
            is Outcome.Success -> {
                val page = result.value
                FsResult.Success(FsRead(
                    value = FsDirectory(
                        path = path.normalized(),
                        entries = page.items.map { it.toFsNode() },
                        page = page.page,
                        hasMore = page.totalPages?.let { page.page < it }
                            ?: page.totalItems?.let { page.page.toLong() * page.perPage < it }
                            ?: (page.items.size == page.perPage),
                    ),
                    source = FsSource.REMOTE,
                    cachedAtEpochMillis = clock(),
                    stale = false,
                ))
            }
        }
    }

    suspend fun stat(path: AccessPath): FsResult<FsRead<FsNode>> = when (val result = files.stat(path.asRemotePath())) {
        is Outcome.Failure -> FsResult.Failure(FsError.RemoteFailure(result.reason.stableCode()))
        is Outcome.Success -> FsResult.Success(FsRead(
            value = result.value.toFsNode(),
            source = FsSource.REMOTE,
            cachedAtEpochMillis = clock(),
            stale = false,
        ))
    }

    private fun String.toFileSort(): FileSort = when (lowercase()) {
        "created", "datecreated" -> FileSort.CREATED
        "modified", "datemodified" -> FileSort.MODIFIED
        "size" -> FileSort.SIZE
        "type", "filetype" -> FileSort.TYPE
        else -> FileSort.NAME
    }

    private fun com.hea.cli.protocol.common.ProtocolFailure.stableCode(): String = when (this) {
        com.hea.cli.protocol.common.ProtocolFailure.Unauthenticated -> "unauthenticated"
        com.hea.cli.protocol.common.ProtocolFailure.PermissionDenied -> "permission_denied"
        com.hea.cli.protocol.common.ProtocolFailure.NotFound -> "not_found"
        com.hea.cli.protocol.common.ProtocolFailure.Conflict -> "conflict"
        com.hea.cli.protocol.common.ProtocolFailure.InvalidInput -> "invalid_input"
        com.hea.cli.protocol.common.ProtocolFailure.Unavailable -> "unavailable"
        com.hea.cli.protocol.common.ProtocolFailure.Timeout -> "timeout"
        com.hea.cli.protocol.common.ProtocolFailure.Cancelled -> "cancelled"
        is com.hea.cli.protocol.common.ProtocolFailure.Remote -> code
        is com.hea.cli.protocol.common.ProtocolFailure.InvalidResponse -> "invalid_response"
        is com.hea.cli.protocol.common.ProtocolFailure.Unknown -> diagnosticCode ?: "unknown"
    }
}

/** Keep FileCenter's stable id and accessPath when projecting into the Fs domain. */
internal fun FileEntry.toFsNode() = FsNode(
    id = id,
    parentId = parentId.ifBlank { null },
    name = name,
    path = AccessPath(path.value),
    kind = when (kind) {
        FileKind.FILE -> FsNodeKind.FILE
        FileKind.DIRECTORY -> FsNodeKind.DIRECTORY
        FileKind.SYMLINK -> FsNodeKind.SYMLINK
        FileKind.OTHER -> FsNodeKind.OTHER
    },
    sizeBytes = sizeBytes,
    mimeType = mimeType,
    revision = modifiedAt,
    modifiedAt = modifiedAt,
    thumbnailPath = thumbnailPath?.let { AccessPath(it.value) },
    motionPhoto = motionPhoto,
    createdAt = createdAt,
    takenAt = takenAt,
    motionPhotoMetadata = motionPhotoMetadata,
)
