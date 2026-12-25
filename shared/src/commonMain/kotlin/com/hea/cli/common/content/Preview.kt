package com.hea.cli.common.content

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.protocol.common.Outcome
import com.hea.cli.protocol.common.RemotePath
import com.hea.cli.protocol.filecenter.AlbumMediaQuery
import com.hea.cli.protocol.filecenter.MediaItem

enum class MediaVariant { THUMBNAIL, PREVIEW, FULL }

data class MediaPreviewRequest(
    val mediaId: String,
    val path: RemotePath? = null,
    val sourceRevision: String? = null,
    val variant: MediaVariant,
) {
    init { require(mediaId.isNotBlank()) }
}

data class MediaPreview(
    val request: MediaPreviewRequest,
    val content: LocalContentRef,
    val mimeType: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val origin: ContentOrigin,
    val cachedAtEpochMillis: Long? = null,
    val stale: Boolean = false,
)

enum class PreviewStage { THUMBNAIL, PREVIEW, FULL }

data class PreviewUpdate(val stage: PreviewStage, val preview: MediaPreview)

/** The cache key is intentionally explicit so a replaced remote file cannot reuse old pixels. */
data class MediaPreviewCacheKey(
    val scope: AccountScope,
    val mediaId: String,
    val variant: MediaVariant,
    val sourceRevision: String?,
)

interface MediaPreviewCache {
    val scope: AccountScope
    suspend fun get(key: MediaPreviewCacheKey): Outcome<MediaPreview?>
    suspend fun save(key: MediaPreviewCacheKey, preview: MediaPreview): Outcome<Unit>
    suspend fun remove(key: MediaPreviewCacheKey): Outcome<Unit>
}

interface MediaPreviewRepository {
    val scope: AccountScope

    /** Looks in the account cache before the selected online route. */
    suspend fun open(
        request: MediaPreviewRequest,
        policy: ReadPolicy = ReadPolicy.ONLINE_WITH_LOCAL_FALLBACK,
    ): Outcome<MediaPreview>

    /** Emits the best cached/online thumbnail first, then upgrades when available. */
    suspend fun openProgressive(
        request: MediaPreviewRequest,
        policy: ReadPolicy = ReadPolicy.ONLINE_WITH_LOCAL_FALLBACK,
        onUpdate: suspend (PreviewUpdate) -> Unit,
    ): Outcome<MediaPreview>

    /** Business-level previous/next navigation; the UI does not need to scan an album. */
    suspend fun neighbors(
        query: AlbumMediaQuery,
        currentMediaId: String,
        radius: Int = 1,
    ): Outcome<List<MediaItem>>
}
