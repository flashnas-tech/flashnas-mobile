@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hea.cli.mobile.client

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.mobile.app.IosPlatformStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import platform.Foundation.*

/** Rebuildable account facts belong to Caches, never the durable offline content tree. */
internal class AppleSpaceCatalogStore(
    override val scope: AccountScope,
    private val storage: IosPlatformStorage,
) : SpaceCatalogStore {
    private val key = sha256(AppleIO.json(listOf(scope.server.deviceId, scope.userId)).bytesArray())
    private val directory = "${storage.cache}/accounts/$key/directory-metadata"
    private val path = "$directory/space-catalog.json"

    override suspend fun read(): String? = withContext(Dispatchers.Default) {
        storage.withCacheFiles {
            if (!AppleIO.fm.fileExistsAtPath(path)) return@withCacheFiles null
            val input = AppleIO.openRead(path)
            try { SpaceCatalogBytes.read { count -> AppleIO.read(input, count) } }
            finally { AppleIO.close(input) }
        }
    }

    override suspend fun replace(value: String, commit: (() -> Unit) -> Unit) = withContext(Dispatchers.Default) {
        val data = SpaceCatalogBytes.encode(value).data()
        commit {
            storage.withCacheFiles {
                AppleIO.mkdir(directory)
                if (!data.writeToFile(path,
                        NSDataWritingAtomic or NSDataWritingFileProtectionCompleteUntilFirstUserAuthentication, null))
                    fail("storage_write_failed")
            }
        }
    }
}
