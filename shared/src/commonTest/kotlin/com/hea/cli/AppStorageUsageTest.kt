package com.hea.cli

import com.hea.cli.common.storage.*
import kotlin.test.*

class AppStorageUsageTest {
    @Test fun systemCacheIsNotCountedTwice() {
        val system = SystemAppStorage(installedBytes = 100, dataIncludingCacheBytes = 80, cacheBytes = 30)
        assertEquals(50L, system.dataBytes)
        assertEquals(180L, system.totalBytes)
    }
    @Test fun unavailableSystemIsDistinctFromEmptyApp() {
        val usage = AppStorageUsage(1, null, 10, 20, 30, 40, 5)
        assertNull(usage.system)
        assertEquals(100L, usage.managedBytes) // Reclaimable bytes are a subset, not another category.
        assertEquals(5L, CacheUsage(mapOf(CacheKind.THUMBNAILS to 20L), reclaimableBytes = 5).clearableBytes)
    }
    @Test fun unclassifiedFilesRemainInTotalWithoutInventingCache() {
        val usage = AppStorageUsage(1, null, 0, 0, 0, 0, 0, unclassifiedBytes = 165, classificationComplete = false)
        assertEquals(165L, usage.managedBytes)
        assertFalse(usage.classificationComplete)
        assertEquals(0L, usage.reclaimableBytes)
    }
}
