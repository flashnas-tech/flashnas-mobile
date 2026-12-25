@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hea.cli.mobile.client

import com.hea.cli.common.scope.AccountScope
import kotlinx.cinterop.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import platform.Foundation.*

internal class AppleRecentDestinationStore(
    override val scope: AccountScope,
    private val accountRoot: String,
) : RecentDestinationStore {
    private val path = "$accountRoot/recent-destination.json"

    override suspend fun read(access: (() -> String?) -> String?): String? = withContext(Dispatchers.Default) {
        AppleStagedContent.locks.withResource(accountRoot) {
            access {
                memScoped {
                    val error = alloc<ObjCObjectVar<NSError?>>()
                    val handle = NSFileHandle.fileHandleForReadingFromURL(NSURL.fileURLWithPath(path), error.ptr)
                    if (handle == null) {
                        val cause = error.value
                        if (cause != null && cause.domain == NSCocoaErrorDomain &&
                            cause.code in setOf(NSFileNoSuchFileError.toLong(), NSFileReadNoSuchFileError.toLong()))
                            return@memScoped null
                        fail("storage_read_failed")
                    }
                    try { SpaceCatalogBytes.read { count -> AppleIO.read(handle, count) } }
                    finally { AppleIO.close(handle) }
                }
            }
        }
    }

    override suspend fun replace(value: String, commit: (() -> Unit) -> Unit) = withContext(Dispatchers.Default) {
        val data = SpaceCatalogBytes.encode(value).data()
        AppleStagedContent.locks.withResource(accountRoot) {
            commit {
                if (!data.writeToFile(path, NSDataWritingAtomic or NSDataWritingFileProtectionCompleteUntilFirstUserAuthentication, null))
                    fail("storage_write_failed")
            }
        }
    }
}
