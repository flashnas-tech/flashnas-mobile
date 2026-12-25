package com.hea.cli.mobile

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.common.scope.*
import com.hea.cli.common.storage.*
import com.hea.cli.mobile.storage.*
import com.hea.cli.protocol.common.Outcome
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import kotlin.test.*

@RunWith(AndroidJUnit4::class)
class AccountCacheTest {
    @Test fun clearingOneAccountKeepsOfflineWorkReadersAndOtherAccounts() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val storage = AndroidPlatformStorage(context)
        val id = ServerIdentity("cache-isolation-${UUID.randomUUID()}")
        val a = AccountScope(id, "a"); val b = AccountScope(id, "b")
        val first = assertIs<Outcome.Success<AccountStorage>>(storage.locate(a)).value
        val second = assertIs<Outcome.Success<AccountStorage>>(storage.locate(b)).value
        val database = AccountDatabase.open(context, first)
        val caches = AndroidCacheManager(storage)
        try {
            val content = AndroidContentAccess(context, first, {}, caches::protect)
            val local = AndroidFsLocalStore(first, database, content, caches, {})
            for(i in 0..410) database.records().put(StoredRecord("node", i.toString(), JSONObject().put("path", "/item/$i").toString(), 1))
            database.records().put(StoredRecord("directory", "page", "{}", 1))
            val offline = File(first.offline.value, "saved").also { it.writeBytes(byteArrayOf(1)) }
            database.records().put(StoredRecord("content", "saved", JSONObject()
                .put("ref", content.reference(offline).id).put("size", offline.length())
                .put("path", "/item/1").put("variant", "ORIGINAL").put("offline", true).toString(), 1))
            database.records().put(StoredRecord("backup-mapping", "keep", "{}", 1))
            val work = File(first.downloadWork.value, "partial").also { it.writeBytes(byteArrayOf(2)) }
            val bucket = caches.directory(File(first.cache.value), CacheKind.THUMBNAILS)
            val pinned = File(bucket, "reader").also { it.writeBytes(byteArrayOf(3)) }
            val removable = File(bucket, "ordinary").also { it.writeBytes(byteArrayOf(4)) }
            val other = File(caches.directory(File(second.cache.value), CacheKind.THUMBNAILS), "other").also { it.writeBytes(byteArrayOf(5)) }
            assertEquals(411L, local.entryCount())
            local.clearRebuildable()
            assertEquals(1L, local.entryCount())
            assertEquals(0L, database.records().count("directory"))
            assertNotNull(database.records().get("content", "saved"))
            assertNotNull(database.records().get("backup-mapping", "keep"))
            val external = storage.externalWorkRoot(a)?.let { root ->
                File(root, "usage-fixture").also { it.parentFile!!.mkdirs();it.writeBytes(ByteArray(17)) }
            }
            caches.protect(pinned).use {
                val usage = assertIs<Outcome.Success<CacheUsage>>(caches.usage(CacheTarget.Account(a))).value
                assertEquals(2L, usage.cacheBytes)
                assertEquals(1L, usage.clearableBytes)
                assertEquals(1L + (external?.length() ?: 0), usage.protectedWorkBytes)
                val measured = AndroidAppStorageUsage(context, caches).read()
                val appUsage = assertIs<Outcome.Success<AppStorageUsage>>(measured, (measured as? Outcome.Failure)?.reason?.toString()).value
                assertTrue(appUsage.savedBytes >= 1L)
                assertTrue(appUsage.transferBytes >= usage.protectedWorkBytes)
                assertTrue(appUsage.otherDataBytes >= File(first.database.value).length())
                assertIs<Outcome.Success<ClearCacheResult>>(caches.clear(ClearCacheRequest(CacheTarget.Account(a))))
                assertTrue(pinned.exists()); assertFalse(removable.exists())
                assertTrue(offline.exists()); assertTrue(work.exists()); assertTrue(other.exists())
            }
        } finally {
            database.close()
            storage.externalWorkRoot(a)?.deleteRecursively()
            listOf(first, second).forEach { File(it.root.value).deleteRecursively(); File(it.cache.value).deleteRecursively() }
        }
    }
}
