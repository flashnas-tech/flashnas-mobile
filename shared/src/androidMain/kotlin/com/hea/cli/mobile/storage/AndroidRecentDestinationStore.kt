package com.hea.cli.mobile.storage

import com.hea.cli.common.storage.AccountStorage
import com.hea.cli.mobile.client.RecentDestinationStore
import com.hea.cli.mobile.client.SpaceCatalogBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/** Durable account data. Share the runtime's existing account lock across replacement owners.
 * No files/directories are touched during construction. AtomicFile recovery is inside access.
 */
internal class AndroidRecentDestinationStore(
    locations: AccountStorage,
    caches: AndroidCacheManager,
) : RecentDestinationStore {
    override val scope = locations.scope
    private val lock = caches.accountLock(scope)
    private val file = File(locations.metadata.value, "recent-destination.json")

    override suspend fun read(access: (() -> String?) -> String?): String? = withContext(Dispatchers.IO) {
        lock.withLock {
            access {
                openAtomicReadOrNull(file)?.use { input ->
                    SpaceCatalogBytes.read { count ->
                        val bytes = ByteArray(count)
                        val read = input.read(bytes)
                        if (read < 0) byteArrayOf() else bytes.copyOf(read)
                    }
                }
            }
        }
    }

    override suspend fun replace(value: String, commit: (() -> Unit) -> Unit) = withContext(Dispatchers.IO) {
        val bytes = SpaceCatalogBytes.encode(value)
        lock.withLock {
            commit {
                val parent = file.parentFile!!
                if (!parent.isDirectory && !parent.mkdirs()) throw java.io.IOException("storage unavailable")
                atomicWrite(file, bytes)
            }
        }
    }
}
