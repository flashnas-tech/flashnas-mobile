@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package com.hea.cli.mobile.client

import com.hea.cli.common.storage.*
import com.hea.cli.mobile.app.IosPlatformStorage
import kotlinx.coroutines.*
import platform.Foundation.*
import com.hea.cli.common.scope.*
import kotlinx.serialization.json.*

/** Known local ownership only. Never infers permission to delete from the offline directory name. */
class IosAppStorage(private val storage: IosPlatformStorage) {
    private fun files(root: String): List<String> {
        if (!AppleIO.fm.fileExistsAtPath(root)) return emptyList()
        val result = mutableListOf<String>()
        fun visit(path: String) {
            val attrs = AppleIO.fm.attributesOfItemAtPath(path, null) ?: fail("storage_attributes_unavailable")
            when(attrs[NSFileType]) {
                NSFileTypeRegular -> result += path
                NSFileTypeDirectory -> (AppleIO.fm.contentsOfDirectoryAtPath(path,null) ?: fail("storage_directory_unavailable"))
                    .filterIsInstance<String>().forEach { visit("$path/$it") }
                // Symlinks and special nodes never count or grant deletion rights.
            }
        }
        visit(root)
        return result
    }
    private fun staging(root:String):Pair<AccountScope,AppleStagedContent> {
        val identity=NSData.dataWithContentsOfFile("$root/scope.json")?.bytesArray() ?: fail("scope_missing")
        val parts=Json.parseToJsonElement(identity.decodeToString()).jsonArray
        require(parts.size==2)
        val scope=AccountScope(ServerIdentity(parts[0].jsonPrimitive.content),parts[1].jsonPrimitive.content)
        require(root.substringAfterLast('/')==sha256(AppleIO.json(listOf(scope.server.deviceId,scope.userId)).bytesArray()))
        return scope to AppleStagedContent(scope,storage.durable,root)
    }
    private suspend fun abandoned(root:String):List<String> {
        if(!AppleIO.fm.fileExistsAtPath("$root/content-staging")) return emptyList()
        val (scope,store)=staging(root)
        return reviewAbandonedContent(scope,AppleStagedContent.processOwner,store).flatMap(store::validatedFiles)
    }
    private fun metadataFile(parts: List<String>) =
        (parts.size == 4 && parts[1] == "album-metadata" && parts[2] == "query-pages" && parts[3].matches(Regex("page-[a-f0-9]{64}[.]json"))) ||
        parts.size == 3 && parts[1] == "directory-metadata" &&
        (parts[2] == "space-catalog.json" || parts[2].matches(Regex("mini-[a-f0-9]{64}[.]json")))
    private suspend fun classifications(): Map<String,Pair<LocalStorageCategory,Boolean>> {
        val values=mutableMapOf<String,Pair<LocalStorageCategory,Boolean>>()
        for(path in files("${storage.cache}/accounts")) {
            val parts=path.removePrefix("${storage.cache}/accounts/").split('/')
            if(metadataFile(parts))
                values[path]=LocalStorageCategory.CACHE to true
        }
        for(name in AppleIO.names("${storage.durable}/accounts")) {
            if(!name.matches(Regex("[0-9a-f]{64}"))) continue
            val root="${storage.durable}/accounts/$name"
            AppleStagedContent.locks.withResource(root) {
                val content="$root/offline"
                val refs=mutableMapOf<String,MutableList<Boolean?>>()
                for(path in files(content).filter{it.substringAfterLast('/').startsWith("content-") && it.endsWith(".plist")}) {
                    val row=AppleIO.readPlist(path) ?: continue
                    val id=row["id"] as? String ?: fail("cache_invalid")
                    if(!StagedContentCodec.validId(id)) fail("cache_invalid")
                    refs.getOrPut(id){mutableListOf()}.add(if(row.containsKey("retained")) row.bool("retained") else null)
                    // Content indexes stay with their owner; removing the blob safely makes them a cache miss.
                }
                for(path in files(content)) {
                    val file=path.substringAfterLast('/')
                    val flags=refs[file]
                    val kind=when {
                        flags?.any{it==true}==true -> LocalStorageCategory.SAVED
                        flags!=null && flags.all{it==false} -> LocalStorageCategory.CACHE
                        file.endsWith(".partial") -> LocalStorageCategory.TRANSFER
                        StagedContentCodec.validId(file) -> LocalStorageCategory.UNKNOWN
                        path=="$content/${AppleMicroTiles.FILE}" || file.startsWith("directory-") || file.startsWith("stat-") -> LocalStorageCategory.CACHE
                        else -> LocalStorageCategory.OTHER
                    }
                    values[path]=kind to (kind==LocalStorageCategory.CACHE && !AppleCacheReaders.active(path))
                }
                for(path in files("$root/work")+files("$root/backup/work")) values[path]=LocalStorageCategory.TRANSFER to false
                for(path in abandoned(root).filter(AppleIO::regular)) values[path]=LocalStorageCategory.CACHE to !AppleCacheReaders.active(path)
                // Completed explicit downloads are retained results; unfinished downloads are work.
                for(path in files("$root/downloads")) values[path]=(if(path.endsWith(".partial") || path.endsWith(".part") || path.substringAfterLast('/').contains(".part-")) LocalStorageCategory.TRANSFER else LocalStorageCategory.SAVED) to false
            }
        }
        return values
    }
    private suspend fun candidatePaths(): List<String> = classifications().filterValues {it.first==LocalStorageCategory.CACHE && it.second}.keys.toList()
    private fun accountRoot(path:String):String? {
        val prefix="${storage.durable}/accounts/"
        if(!path.startsWith(prefix))return null
        return prefix+path.removePrefix(prefix).substringBefore('/')
    }
    private fun snapshot(path: String): CacheFileSnapshot? {
        if (!AppleIO.regular(path)) return null
        val base=if(path.startsWith(storage.cache+"/")) storage.cache else if(path.startsWith(storage.durable+"/")) storage.durable else return null
        val canonicalRoot = NSURL.fileURLWithPath(base).URLByResolvingSymlinksInPath?.path ?: return null
        if (NSURL.fileURLWithPath(path).URLByResolvingSymlinksInPath?.path != canonicalRoot + path.removePrefix(base)) return null
        val attrs = AppleIO.fm.attributesOfItemAtPath(path,null) ?: return null
        val identity = listOf(NSFileSystemNumber, NSFileSystemFileNumber, NSFileSize, NSFileModificationDate, NSFileCreationDate)
            .map { attrs[it]?.toString() ?: return null }.joinToString("|")
        return CacheFileSnapshot(path,identity,AppleIO.size(path))
    }
    private val cleanup = ReviewedCacheCleanup(object: ReviewedCacheFiles {
        override suspend fun candidates() = withContext(Dispatchers.Default) {
            candidatePaths().mapNotNull(::snapshot)
        }
        override suspend fun removeIfUnchanged(file: CacheFileSnapshot): CacheRemoval = withContext(NonCancellable + Dispatchers.Default) {
            try {
                // Ownership must be checked again: the user may have retained the content since confirmation.
                fun remove():CacheRemoval {
                    if(AppleCacheReaders.active(file.key)) return CacheRemoval.IN_USE
                    val current=snapshot(file.key)
                    return when {
                        !AppleIO.fm.fileExistsAtPath(file.key) -> CacheRemoval.MISSING
                        current!=file -> CacheRemoval.CHANGED
                        AppleIO.fm.removeItemAtPath(file.key,null) -> CacheRemoval.REMOVED
                        else -> CacheRemoval.FAILED
                    }
                }
                val root=accountRoot(file.key)
                if(root==null) storage.withCacheFiles {
                    val parts=file.key.removePrefix("${storage.cache}/accounts/").split('/')
                    if(!file.key.startsWith("${storage.cache}/accounts/") || !metadataFile(parts)) CacheRemoval.CHANGED else remove()
                }
                else AppleStagedContent.locks.withResource(root) {
                    // A retained index must win even if it changed after candidate enumeration.
                    val id=file.key.substringAfterLast('/')
                    val metadata=file.key=="$root/offline/${AppleMicroTiles.FILE}" || id.startsWith("directory-") || id.startsWith("stat-")
                    val clearable=if(metadata) true else if(file.key in abandoned(root)) true else {
                        val refs=files("$root/offline").filter{it.substringAfterLast('/').startsWith("content-") && it.endsWith(".plist")}
                            .mapNotNull(AppleIO::readPlist).filter{it.text("id")==id}
                        refs.isNotEmpty() && refs.all{it.containsKey("retained") && !it.bool("retained")}
                    }
                    if(!clearable) CacheRemoval.CHANGED else remove()
                }
            } catch(_:Exception) {CacheRemoval.FAILED}
        }
    })
    @Throws(Exception::class)
    suspend fun prepareCleanup(): CacheCleanupReview = cleanup.prepare()
    @Throws(Exception::class)
    suspend fun cancelCleanup(id: Long) = cleanup.cancel(id)
    @Throws(Exception::class)
    suspend fun executeCleanup(id: Long): CacheCleanupOutcome = withContext(NonCancellable) { cleanup.execute(id) }

    /** One filesystem-byte inventory; common code owns totals, categories and deduplication. */
    @Throws(Exception::class)
    suspend fun readUsage(): AppStorageUsage = withContext(Dispatchers.Default) {
        val classified=classifications()
        val measured=files(NSHomeDirectory()).map {path ->
            currentCoroutineContext().ensureActive()
            val attrs=AppleIO.fm.attributesOfItemAtPath(path,null) ?: fail("storage_read_failed")
            val bytes=(attrs[NSFileSize] as? Number)?.toLong() ?: (attrs[NSFileSize] as? NSNumber)?.longLongValue ?: fail("storage_size_unavailable")
            val identity="${attrs[NSFileSystemNumber]}:${attrs[NSFileSystemFileNumber]}"
            val kind=classified[path]
            LocalStorageFile(identity,bytes,kind?.first ?: LocalStorageCategory.OTHER,kind?.second ?: false)
        }
        LocalStorageAccounting.summarize(nowMillis(),measured)
    }
}
