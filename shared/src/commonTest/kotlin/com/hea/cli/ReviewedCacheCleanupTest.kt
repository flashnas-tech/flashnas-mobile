package com.hea.cli
import com.hea.cli.common.storage.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*
class ReviewedCacheCleanupTest {
    @Test fun confirmationNeverDeletesNewOrReplacedFilesAndCannotReplay() = runTest {
        val values = mutableMapOf("old" to CacheFileSnapshot("old","v1",12),"same" to CacheFileSnapshot("same","v1",9))
        val cleanup = ReviewedCacheCleanup(object:ReviewedCacheFiles {
            override suspend fun candidates() = values.values.toList()
            override suspend fun removeIfUnchanged(file:CacheFileSnapshot):CacheRemoval {
                if(values[file.key]!=file) return CacheRemoval.CHANGED
                values.remove(file.key);return CacheRemoval.REMOVED
            }
        })
        val review=cleanup.prepare()
        values["new"]=CacheFileSnapshot("new","v1",8)
        values["old"]=CacheFileSnapshot("old","v2",12)
        val result=cleanup.execute(review.id)
        assertEquals(9,result.removedBytes);assertEquals(1,result.skippedFiles)
        assertEquals(setOf("new","old"),values.keys)
        assertFailsWith<IllegalStateException> {cleanup.execute(review.id)}
        val cancelled=cleanup.prepare();cleanup.cancel(cancelled.id)
        assertFailsWith<IllegalStateException> {cleanup.execute(cancelled.id)}
        assertEquals(2,values.size)
    }
}
