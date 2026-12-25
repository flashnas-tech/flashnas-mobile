package com.hea.cli.common.storage

import com.hea.cli.protocol.common.Outcome

/** OS accounting: cache is already a subset of Android dataBytes, never add it twice. */
data class SystemAppStorage(val installedBytes: Long, val dataIncludingCacheBytes: Long, val cacheBytes: Long) {
    init { require(installedBytes >= 0 && dataIncludingCacheBytes >= 0 && cacheBytes >= 0) }
    val dataBytes: Long get() = (dataIncludingCacheBytes - cacheBytes).coerceAtLeast(0)
    val totalBytes: Long get() = installedBytes + dataBytes + cacheBytes
}
/** App-wide local snapshot. Logical file categories and OS allocated accounting are distinct. */
data class AppStorageUsage(
    val observedAtMillis: Long,
    val system: SystemAppStorage?,
    val savedBytes: Long,
    val temporaryCacheBytes: Long,
    val transferBytes: Long,
    val otherDataBytes: Long,
    val reclaimableBytes: Long,
    val unclassifiedBytes: Long = 0,
    val classificationComplete: Boolean = true,
) {
    init { require(listOf(savedBytes, temporaryCacheBytes, transferBytes, otherDataBytes, reclaimableBytes, unclassifiedBytes).all { it >= 0 }) }
    val managedBytes: Long get() = savedBytes + temporaryCacheBytes + transferBytes + otherDataBytes + unclassifiedBytes
}
fun interface AppStorageUsageReader { suspend fun read(): Outcome<AppStorageUsage> }
