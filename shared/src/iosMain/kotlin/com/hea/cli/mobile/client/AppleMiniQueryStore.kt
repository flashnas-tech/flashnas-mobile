@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package com.hea.cli.mobile.client

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.mobile.app.IosPlatformStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import platform.Foundation.*

internal class AppleMiniQueryStore(override val scope: AccountScope, private val storage: IosPlatformStorage, private val albums: Boolean = false) : QuerySnapshotStore {
    private val account = sha256(AppleIO.json(listOf(scope.server.deviceId, scope.userId)).bytesArray())
    private val directory = "${storage.cache}/accounts/$account/" + if (albums) "album-metadata/query-pages" else "directory-metadata"
    private val prefix = if (albums) "page-" else "mini-"
    private fun path(key: String) = "$directory/$prefix${sha256(key.encodeToByteArray())}.json"

    override suspend fun read(key: String): JsonObject? = withContext(Dispatchers.Default) {
        storage.withCacheFiles {
            NSData.dataWithContentsOfFile(path(key))?.bytesArray()?.let { bytes ->
                try { Json.parseToJsonElement(bytes.decodeToString()) as? JsonObject }
                catch (_: kotlinx.serialization.SerializationException) { null }
            }
        }
    }
    override suspend fun write(key: String, value: JsonObject) = withContext(Dispatchers.Default) {
        storage.withCacheFiles {
            AppleIO.mkdir(directory)
            if (!value.toString().encodeToByteArray().data().writeToFile(path(key),
                NSDataWritingAtomic or NSDataWritingFileProtectionCompleteUntilFirstUserAuthentication, null)) fail("storage_write_failed")
        }
    }
    override suspend fun clear() = withContext(Dispatchers.Default) {
        storage.withCacheFiles {
            AppleIO.names(directory).filter { it.startsWith(prefix) && it.endsWith(".json") }
                .forEach { AppleIO.remove("$directory/$it") }
        }
    }
    override suspend fun remove(key: String) = withContext(Dispatchers.Default) {
        storage.withCacheFiles { if (AppleIO.fm.fileExistsAtPath(path(key))) AppleIO.remove(path(key)); Unit }
    }
}
