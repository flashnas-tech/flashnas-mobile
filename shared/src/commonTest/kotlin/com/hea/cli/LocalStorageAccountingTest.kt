package com.hea.cli
import com.hea.cli.common.storage.*
import kotlin.test.*
class LocalStorageAccountingTest {
    @Test fun allAccountsAndPublicDataAreSummedOnceWithoutAddingReclaimableAgain() {
        val public=LocalStorageFile("app/settings",7,LocalStorageCategory.OTHER)
        val rows=listOf(public,public,
            LocalStorageFile("serverA/alice/cache",11,LocalStorageCategory.CACHE,true),
            LocalStorageFile("serverA/bob/cache",13,LocalStorageCategory.CACHE,false),
            LocalStorageFile("serverB/alice/retained",17,LocalStorageCategory.SAVED),
            LocalStorageFile("serverB/alice/work",19,LocalStorageCategory.TRANSFER),
            LocalStorageFile("unclassified",23,LocalStorageCategory.UNKNOWN))
        val result=LocalStorageAccounting.summarize(100,rows)
        assertEquals(90,result.managedBytes);assertEquals(24,result.temporaryCacheBytes)
        assertEquals(11,result.reclaimableBytes);assertEquals(17,result.savedBytes)
        assertEquals(19,result.transferBytes);assertEquals(23,result.unclassifiedBytes)
        assertFalse(result.classificationComplete);assertNull(result.system)
    }
    @Test fun inconsistentInventoryAndOverflowAreErrorsNotZero() {
        assertFailsWith<IllegalArgumentException>{LocalStorageAccounting.summarize(1,listOf(LocalStorageFile("same",1,LocalStorageCategory.CACHE),LocalStorageFile("same",2,LocalStorageCategory.CACHE)))}
        assertFailsWith<IllegalArgumentException>{LocalStorageAccounting.summarize(1,listOf(LocalStorageFile("a",Long.MAX_VALUE,LocalStorageCategory.OTHER),LocalStorageFile("b",1,LocalStorageCategory.SAVED)))}
        assertFailsWith<IllegalArgumentException>{LocalStorageFile("work",1,LocalStorageCategory.TRANSFER,true)}
    }
}
