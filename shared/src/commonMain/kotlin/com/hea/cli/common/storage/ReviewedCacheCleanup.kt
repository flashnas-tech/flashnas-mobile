package com.hea.cli.common.storage

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Adapter must compare identity and delete under its publication/reader lock. */
data class CacheFileSnapshot(val key: String, val identity: String, val bytes: Long) {
    init { require(bytes >= 0) }
}
enum class CacheRemoval { REMOVED, CHANGED, IN_USE, MISSING, FAILED }
interface ReviewedCacheFiles {
    suspend fun candidates(): List<CacheFileSnapshot>
    suspend fun removeIfUnchanged(file: CacheFileSnapshot): CacheRemoval
}
data class CacheCleanupReview(val id: Long, val bytes: Long, val files: Int)
data class CacheCleanupOutcome(val removedBytes: Long, val skippedFiles: Int, val failedFiles: Int)

/** One-use confirmation fixes the file set; later files never enter a confirmed operation. */
class ReviewedCacheCleanup(private val files: ReviewedCacheFiles) {
    private val lock = Mutex()
    private var revision = 0L
    private var pending: Pair<Long, List<CacheFileSnapshot>>? = null
    suspend fun prepare(): CacheCleanupReview = lock.withLock {
        pending = null
        val snapshot = files.candidates().distinctBy { it.key }
        val id = ++revision
        pending = id to snapshot
        CacheCleanupReview(id, snapshot.sumOf { it.bytes }, snapshot.size)
    }
    suspend fun cancel(id: Long) = lock.withLock { if (pending?.first == id) pending = null }
    suspend fun execute(id: Long): CacheCleanupOutcome = lock.withLock {
        val snapshot = pending?.takeIf { it.first == id }?.second ?: error("cleanup_review_expired")
        pending = null
        var removed = 0L; var skipped = 0; var failed = 0
        // Once confirmed, adapters return per-file failure so earlier results remain reportable.
        for (file in snapshot) when (files.removeIfUnchanged(file)) {
            CacheRemoval.REMOVED -> removed += file.bytes
            CacheRemoval.FAILED -> failed++
            else -> skipped++
        }
        CacheCleanupOutcome(removed, skipped, failed)
    }
}
