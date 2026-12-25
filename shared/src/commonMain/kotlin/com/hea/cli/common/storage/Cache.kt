package com.hea.cli.common.storage

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.protocol.common.Outcome

enum class CacheKind {
    THUMBNAILS,
    MEDIA_PREVIEWS,
    FILE_CONTENT,
    VIDEO_PLAYBACK,
    DIRECTORY_METADATA,
    ALBUM_METADATA,
    REQUEST_RESPONSES,
    DECODE_TEMP,
}

data class CacheUsage(
    val byKind: Map<CacheKind, Long> = emptyMap(),
    val protectedWorkBytes: Long = 0,
    val offlineBytes: Long = 0,
    val reclaimableBytes: Long? = null,
) {
    init {
        require(byKind.values.all { it >= 0 })
        require(protectedWorkBytes >= 0)
        require(offlineBytes >= 0)
        require(reclaimableBytes == null || reclaimableBytes >= 0)
    }

    val cacheBytes: Long get() = byKind.values.sum()
    val clearableBytes: Long get() = reclaimableBytes ?: cacheBytes
}

data class CachePolicy(
    val maxBytes: Long? = null,
    val maxAgeMillis: Long? = null,
    val trimOnLowStorage: Boolean = true,
) {
    init {
        require(maxBytes == null || maxBytes > 0)
        require(maxAgeMillis == null || maxAgeMillis >= 0)
    }
}

sealed interface CacheTarget {
    data object All : CacheTarget
    data class Account(val scope: AccountScope) : CacheTarget
}

data class ClearCacheRequest(
    val target: CacheTarget = CacheTarget.All,
    val kinds: Set<CacheKind> = CacheKind.entries.toSet(),
) {
    init {
        require(kinds.all { it in CacheKind.entries })
    }
}

data class ClearCacheResult(
    val removedBytes: Long,
    /** Work files and offline files are protected and reported, never silently deleted. */
    val protectedBytes: Long,
    val clearedKinds: Set<CacheKind>,
) {
    init {
        require(removedBytes >= 0)
        require(protectedBytes >= 0)
    }
}

interface CacheManager {
    /** Includes app/account cache buckets but excludes offline and resumable work. */
    suspend fun usage(target: CacheTarget = CacheTarget.All): Outcome<CacheUsage>
    suspend fun clear(request: ClearCacheRequest = ClearCacheRequest()): Outcome<ClearCacheResult>
    suspend fun trim(target: CacheTarget = CacheTarget.All): Outcome<ClearCacheResult>
    suspend fun policy(): Outcome<CachePolicy>
    suspend fun setPolicy(policy: CachePolicy): Outcome<Unit>
}
