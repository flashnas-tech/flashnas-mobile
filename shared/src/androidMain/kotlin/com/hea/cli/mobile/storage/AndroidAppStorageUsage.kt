package com.hea.cli.mobile.storage

import android.content.Context
import com.hea.cli.common.storage.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.nio.file.Files

/** Own app directories only; no login, network, media-library access or usage-access permission. */
class AndroidAppStorageUsage(context: Context, private val caches: CacheManager): AppStorageUsageReader {
    private val context = context.applicationContext
    override suspend fun read(): Outcome<AppStorageUsage> = androidIo {
        val classified = (caches as? AndroidCacheManager)?.classifiedFiles() ?: throw IOException("storage_usage_unavailable")
        val roots = listOf(File(context.applicationInfo.dataDir)) +
            context.getExternalFilesDirs(null).filterNotNull() + context.externalCacheDirs.filterNotNull() + context.obbDirs.filterNotNull()
        val canonicalRoots = roots.map { it.canonicalFile }.distinct().filter { root ->
            roots.none { other -> other.canonicalFile != root && root.toPath().startsWith(other.canonicalFile.toPath()) }
        }
        val measured = mutableListOf<LocalStorageFile>()
        for(root in canonicalRoots) {
            if(!root.exists()) continue
            val pending = java.util.ArrayDeque<File>(); pending.add(root)
            while(pending.isNotEmpty()) {
                currentCoroutineContext().ensureActive()
                val file = pending.removeLast()
                if(Files.isSymbolicLink(file.toPath())) continue
                if(file.isDirectory) {
                    val children = file.listFiles()
                    if(children == null && file.exists()) throw IOException("storage_usage_incomplete")
                    children?.forEach { pending.add(it) }
                } else if(file.isFile) {
                    val attrs=Files.readAttributes(file.toPath(),java.nio.file.attribute.BasicFileAttributes::class.java,java.nio.file.LinkOption.NOFOLLOW_LINKS)
                    val category=classified[file.canonicalPath]
                    measured += LocalStorageFile(attrs.fileKey()?.toString() ?: file.canonicalPath,attrs.size(),category?.first ?: LocalStorageCategory.OTHER,category?.second ?: false)
                }
            }
        }
        LocalStorageAccounting.summarize(System.currentTimeMillis(),measured)
    }
}
