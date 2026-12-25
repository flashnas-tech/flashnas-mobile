package com.hea.cli.common.content

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.protocol.common.RemotePath
import com.hea.cli.fs.ContentRef
import com.hea.cli.fs.ReadPolicy as FsReadPolicy

/** Compatibility alias; new business code should depend on com.hea.cli.fs. */
typealias ReadPolicy = FsReadPolicy
enum class ContentOrigin { LOCAL, ONLINE }

data class ContentSnapshot<T>(val value: T, val origin: ContentOrigin, val savedAtEpochMillis: Long, val stale: Boolean)

/** Provider-managed reference, not a platform SDK object or an absolute path. */
typealias LocalContentRef = ContentRef

data class OfflineFile(
    val scope: AccountScope,
    val remotePath: RemotePath,
    val fileId: String?,
    val content: LocalContentRef,
    val sizeBytes: Long,
    val revision: String?,
    val savedAtEpochMillis: Long,
)

enum class OfflineCapability { DIRECTORY_METADATA, ALBUM_METADATA, MEDIA_METADATA, FILE_BYTES }
