package com.hea.cli.mobile.storage

import com.hea.cli.common.storage.AccountStorage
import com.hea.cli.common.storage.CacheKind
import com.hea.cli.mobile.client.SpaceCatalogBytes
import com.hea.cli.mobile.client.SpaceCatalogStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Account cache only; no IO or directory creation during construction or a missing read. */
internal class AndroidSpaceCatalogStore(
    locations: AccountStorage,
    private val caches: AndroidCacheManager,
) : SpaceCatalogStore {
    override val scope = locations.scope
    private val file = File(locations.cache.value,
        "buckets/${CacheKind.DIRECTORY_METADATA.name.lowercase()}/spaces/catalog.json")

    override suspend fun read(): String? = withContext(Dispatchers.IO) {
        caches.withCacheFileLock {
            openAtomicReadOrNull(file)?.use { input ->
                SpaceCatalogBytes.read { count ->
                    val bytes = ByteArray(count)
                    val read = input.read(bytes)
                    if (read < 0) byteArrayOf() else bytes.copyOf(read)
                }
            }
        }
    }

    override suspend fun replace(value: String, commit: (() -> Unit) -> Unit) = withContext(Dispatchers.IO) {
        val bytes = SpaceCatalogBytes.encode(value)
        commit {
            caches.withCacheFileLock {
                val parent = file.parentFile!!
                if (!parent.isDirectory && !parent.mkdirs()) throw java.io.IOException("cache unavailable")
                atomicWrite(file, bytes)
            }
        }
    }
}
