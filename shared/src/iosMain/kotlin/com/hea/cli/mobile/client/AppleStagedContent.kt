@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hea.cli.mobile.client

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.storage.*
import platform.Foundation.*

internal class AppleStagedContent(private val scope: AccountScope, private val durable: String, private val accountRoot: String) : StagingRecoveryStore {
    companion object {
        val processOwner = uuid()
        val locks = ResourceLocks<String>()
    }
    private val root = "$accountRoot/offline"
    private val journal = "$accountRoot/content-staging"
    init { AppleIO.mkdir(journal) }
    fun register(id: String): StagedContent {
        require(StagedContentCodec.validId(id))
        val record = StagedContent(id, processOwner, scope, id, listOf("$id.partial", id))
        if (!StagedContentCodec.encode(record).encodeToByteArray().data().writeToFile("$journal/$id.json", true)) fail("storage_write_failed")
        return record
    }
    private fun names(path: String): List<String> = AppleIO.fm.contentsOfDirectoryAtPath(path, null)?.map {
        it as? String ?: fail("storage_read_failed")
    } ?: fail("storage_read_failed")
    override suspend fun entries(): Map<String, String> = names(journal).associate { name ->
        require(name.endsWith(".json") && StagedContentCodec.validId(name.removeSuffix(".json")))
        name.removeSuffix(".json") to (NSData.dataWithContentsOfFile("$journal/$name")?.bytesArray()?.decodeToString() ?: fail("storage_read_failed"))
    }
    override suspend fun references(): Set<String> = buildSet {
        for (name in names(root).filter { it.startsWith("content-") && it.endsWith(".plist") }) {
            val row = AppleIO.readPlist("$root/$name") ?: fail("cache_invalid")
            val id = row["id"] as? String ?: fail("cache_invalid")
            require(StagedContentCodec.validId(id)); add(id)
        }
        if (AppleIO.fm.fileExistsAtPath("$accountRoot/account.sqlite")) {
            val tasks = AppleTaskStore.open(scope, durable)
            try { addAll(tasks.stagingReferences()) } finally { tasks.close() }
        }
    }
    internal fun validatedFiles(record: StagedContent): List<String> {
        require(record.scope == scope && record.ref == record.id && record.files == listOf("${record.id}.partial", record.id))
        // Compare resolved paths before any deletion; a journal cannot redirect deletion through a symlink.
        val resolvedRoot = NSURL.fileURLWithPath(root).URLByResolvingSymlinksInPath?.path ?: fail("invalid_source")
        val files = record.files.map { name ->
            val file = "$root/$name"
            require(NSURL.fileURLWithPath(file).URLByResolvingSymlinksInPath?.path == "$resolvedRoot/$name")
            require(!AppleIO.fm.fileExistsAtPath(file) || AppleIO.regular(file))
            file
        }
        return files
    }
    override suspend fun deleteFiles(record: StagedContent) {
        validatedFiles(record).forEach(AppleIO::remove)
    }
    override suspend fun forget(id: String) { require(StagedContentCodec.validId(id)); AppleIO.remove("$journal/$id.json") }
    fun published(id: String) { runCatching { AppleIO.remove("$journal/$id.json") } }
    suspend fun recover() = recoverStagedContent(scope, processOwner, this)
}
