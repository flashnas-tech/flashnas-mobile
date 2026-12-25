package com.hea.cli.fs

import com.hea.cli.common.scope.AccountScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/** Native bytes stay behind an opaque handle; no URL, credential or platform path in business code. */
data class FsNativeContent(
    val ref: ContentRef,
    val sizeBytes: Long,
    val mimeType: String? = null,
    val revision: String? = null,
    val previewVersion: PreviewVersion? = null,
    val thumbnailSource: FsNode? = null,
)

/** Platform IO only. The common facade decides cache lookup, retention and refresh. */
interface FsNativeContentAccess {
    val scope: AccountScope
    /** Optional reader lease; false means a concurrent removal made the cached handle unavailable. */
    suspend fun acquireRetained(ref: ContentRef): Boolean = true
    /** One acquisition into a transient native resource. Failure must clean up partial content. */
    suspend fun fetchNative(path: AccessPath, variant: FsContentVariant): FsResult<FsNativeContent>
    /** Atomically retain the same complete resource and index; failure preserves the previous index. */
    suspend fun retainNative(path: AccessPath, variant: FsContentVariant, content: FsNativeContent): FsResult<Unit>
    /** Release only transient content. Retained content must survive this call. */
    suspend fun releaseNative(ref: ContentRef)
}

/** Call releaseResource after decoding/exporting, including on cancellation or display failure. */
data class FsResource(val ref: ContentRef, val source: FsSource, val offlineAvailable: Boolean)

/** Metadata may be useful even when refresh or persistence failed. Errors never imply an empty directory. */
data class FsDirectoryUpdate(
    val snapshot: FsRead<FsDirectory>?,
    val refreshing: Boolean,
    val error: FsError? = null,
    val cacheError: FsError? = null,
)

/** Default compatibility path; native-capable implementations avoid BinarySource byte bridging. */
internal suspend fun FileSystem.readResource(path: AccessPath, variant: FsContentVariant, policy: ReadPolicy): FsResult<FsResource> =
    when (val result = read(path, variant, policy)) {
        is FsResult.Failure -> result
        is FsResult.Success -> FsResult.Success(FsResource(result.value.value, result.value.source, true))
    }

internal fun FileSystem.defaultDirectoryUpdates(path: AccessPath, options: FsListOptions): Flow<FsDirectoryUpdate> = flow {
    when (val result = list(path, options)) {
        is FsResult.Failure -> emit(FsDirectoryUpdate(null, false, result.error))
        is FsResult.Success -> emit(FsDirectoryUpdate(result.value, false))
    }
}
