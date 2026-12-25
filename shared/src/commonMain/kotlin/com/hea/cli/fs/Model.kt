package com.hea.cli.fs

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.protocol.common.BinarySource
import com.hea.cli.protocol.common.RemotePath
import com.hea.cli.protocol.filecenter.MotionPhotoMetadata

/** A logical FileCenter path. It is never a local filesystem path or URL. */
data class AccessPath(val value: String) {
    init { require(value.isNotBlank()) }

    fun normalized(): AccessPath {
        val decoded = value.trim()
        return if (decoded.length > 1 && decoded.endsWith('/')) {
            AccessPath(decoded.dropLast(1))
        } else {
            AccessPath(decoded)
        }
    }

    fun asRemotePath(): RemotePath = RemotePath(normalized().value)
}

enum class FsNodeKind { FILE, DIRECTORY, SYMLINK, OTHER }

data class FsNode(
    val id: String,
    val parentId: String?,
    val name: String,
    val path: AccessPath,
    val kind: FsNodeKind,
    val sizeBytes: Long? = null,
    val mimeType: String? = null,
    val revision: String? = null,
    val modifiedAt: String? = null,
    val thumbnailPath: AccessPath? = null,
    val motionPhoto: Boolean = false,
    val createdAt: String? = null,
    val takenAt: String? = null,
    val motionPhotoMetadata: MotionPhotoMetadata? = null,
    val width: Int? = null,
    val height: Int? = null,
    val durationMillis: Long? = null,
    val favorite: Boolean = false,
    val childCount: Long? = null,
)

data class FsDirectory(
    val path: AccessPath,
    val entries: List<FsNode>,
    val page: Int = 1,
    val hasMore: Boolean = false,
)

enum class FsContentVariant { THUMBNAIL, PREVIEW, ORIGINAL }

/** Provider-owned content handle; no absolute Android/iOS path is exposed. */
data class ContentRef(val id: String)

/** Remote content remains a bounded source until the local store publishes it. */
data class RemoteContent(
    val source: BinarySource,
    val sizeBytes: Long,
    val mimeType: String? = null,
    val revision: String? = null,
)

enum class FsSource { LOCAL, REMOTE }

data class FsRead<T>(
    val value: T,
    val source: FsSource,
    val cachedAtEpochMillis: Long,
    val stale: Boolean,
    /** False means this result is a partial/temporary representation. */
    val complete: Boolean = true,
)

data class FsScope(val account: AccountScope)

data class FsListOptions(
    val page: Int = 1,
    val pageSize: Int = 200,
    val includeHidden: Boolean = false,
    val sortBy: String = "name",
    val descending: Boolean = false,
    val foldersFirst: Boolean = true,
) {
    /** Shared query dimensions; platform stores retain their own account/path/hash boundaries. */
    fun cacheKeyParts(): List<String> = listOf(page.toString(), pageSize.toString(), includeHidden.toString(),
        sortBy, descending.toString(), foldersFirst.toString())

    init {
        require(page >= 1)
        require(pageSize >= 1)
    }
}

enum class ReadPolicy {
    LOCAL_ONLY,
    ONLINE_ONLY,
    LOCAL_THEN_ONLINE,
    /** Legacy content contract; Fs itself uses LOCAL_THEN_ONLINE by default. */
    @Deprecated("Use LOCAL_THEN_ONLINE for local-first access")
    ONLINE_WITH_LOCAL_FALLBACK,
}

sealed interface FsError {
    data object OfflineNotCached : FsError
    data object OnlineRequired : FsError
    data object LocalContentMissing : FsError
    data class RemoteFailure(val reason: String) : FsError
    data class InvalidPath(val reason: String) : FsError
    /** The request may have changed the server; reconcile before retrying. */
    data class MutationUncertain(val invalidation: FsInvalidation) : FsError
}

/** Operation outcome; read APIs explicitly use FsRead<T> as their payload. */
sealed interface FsResult<out T> {
    data class Success<T>(val value: T) : FsResult<T>
    data class Failure(val error: FsError) : FsResult<Nothing>
}

data class OfflineReceipt(
    val path: AccessPath,
    val variants: Set<FsContentVariant>,
    val completedAtEpochMillis: Long,
)

/** Invalidate subtrees plus all cached pages/orderings of affected directories. */
data class FsInvalidation(
    val subtrees: Set<AccessPath>,
    val directories: Set<AccessPath>,
)

/**
 * A confirmed server mutation. Restore includes both trash and original paths;
 * the remote adapter resolves those paths before issuing the command. Cache
 * synchronization failure must not turn a completed mutation into a retry.
 */
data class FsMutationReceipt(
    val invalidation: FsInvalidation,
    val operationId: String? = null,
    val cacheError: FsError? = null,
)
