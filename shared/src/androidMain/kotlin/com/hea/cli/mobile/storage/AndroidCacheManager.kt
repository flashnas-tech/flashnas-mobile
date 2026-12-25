package com.hea.cli.mobile.storage

import com.hea.cli.common.storage.*
import com.hea.cli.protocol.common.Outcome
import java.io.File
import android.util.AtomicFile
import org.json.JSONObject

/** Only named rebuildable buckets are deletable. Offline/work/database trees never enter it. */
class AndroidCacheManager(private val storage: AndroidPlatformStorage) : CacheManager {
    private val lock = Any()
    /** Catalog IO shares the cleanup boundary. Never call an owner from inside this lock. */
    internal fun <T> withCacheFileLock(block: () -> T): T = synchronized(lock, block)
    @Volatile private var currentPolicy = readPolicy()
    private val pinned = mutableMapOf<String, Int>()
    private val retired = mutableSetOf<String>()
    private val accountLocks = mutableMapOf<com.hea.cli.common.scope.AccountScope, kotlinx.coroutines.sync.Mutex>()
    private val contentVersions = mutableMapOf<com.hea.cli.common.scope.AccountScope, Long>()
    internal fun contentVersion(scope: com.hea.cli.common.scope.AccountScope): Long = synchronized(lock) { contentVersions[scope] ?: 0L }
    internal fun invalidateContent(scope: com.hea.cli.common.scope.AccountScope) = synchronized(lock) {
        contentVersions[scope] = (contentVersions[scope] ?: 0L) + 1L
    }
    // Thumbnail cleanup must also fence delayed crops. Do not cancel unrelated Fs downloads.
    @Volatile private var microVersions = emptyMap<com.hea.cli.common.scope.AccountScope, Long>()
    private var nextMicroVersion = 0L
    internal fun microVersion(scope: com.hea.cli.common.scope.AccountScope) = synchronized(lock) {
        microVersions[scope] ?: (++nextMicroVersion).also { microVersions = microVersions + (scope to it) }
    }
    internal fun currentMicroVersion(scope: com.hea.cli.common.scope.AccountScope, version: Long) = microVersions[scope] == version
    internal fun invalidateMicro(scope: com.hea.cli.common.scope.AccountScope) = synchronized(lock) {
        microVersions = microVersions + (scope to ++nextMicroVersion)
    }
    private val queryStates = mutableMapOf<com.hea.cli.common.scope.AccountScope, com.hea.cli.mobile.client.QuerySnapshotState>()
    internal fun queryState(scope: com.hea.cli.common.scope.AccountScope) = synchronized(lock) {
        queryStates.getOrPut(scope) { com.hea.cli.mobile.client.QuerySnapshotState() }
    }
    internal fun accountLock(scope: com.hea.cli.common.scope.AccountScope) = synchronized(lock) { accountLocks.getOrPut(scope) { kotlinx.coroutines.sync.Mutex() } }
    /** Immutable superseded/offline-removed blobs survive until the last reader closes. */
    fun retire(file: File) = synchronized(lock) {
        val path = file.canonicalPath
        if (path in pinned) retired.add(path)
        else if (file.exists() && !file.delete()) throw java.io.IOException("retired blob deletion failed")
        Unit
    }

    fun protect(file: File): AutoCloseable {
        val path = file.canonicalPath
        synchronized(lock) {
            if (!file.isFile) throw java.io.FileNotFoundException()
            pinned[path] = (pinned[path] ?: 0) + 1
        }
        var closed = false
        return AutoCloseable { synchronized(lock) {
            if (!closed) {
                closed = true
                val count = (pinned[path] ?: 1) - 1
                if (count == 0) {
                    pinned.remove(path)
                    if (path in retired && (!File(path).exists() || File(path).delete())) retired.remove(path)
                } else pinned[path] = count
            }
        } }
    }
    fun isProtected(file: File): Boolean = synchronized(lock) { file.canonicalPath in pinned }
    internal fun hasReaders(root: File): Boolean = synchronized(lock) {
        val path = root.canonicalFile.toPath()
        pinned.keys.any { File(it).toPath().startsWith(path) }
    }
    internal fun bucketPath(root: File, kind: CacheKind): File = File(root, "buckets/${kind.name.lowercase()}")
    fun directory(root: File, kind: CacheKind): File = bucketPath(root, kind).also {
        if (!it.isDirectory && !it.mkdirs()) throw java.io.IOException("cache unavailable")
    }
    /** Same ownership used by accounting and the reviewed cleanup, never by directory names alone. */
    private val abandoned by lazy { AndroidAbandonedContent(storage, this) }
    internal suspend fun classifiedFiles(): Map<String, Pair<LocalStorageCategory, Boolean>> {
        val residue = abandoned.files()
        return synchronized(lock) {
        buildMap {
            for(root in roots(CacheTarget.All)) for(kind in CacheKind.entries) for(file in safeFiles(File(root,"buckets/${kind.name.lowercase()}")))
                put(file.canonicalPath, LocalStorageCategory.CACHE to (file.canonicalPath !in pinned))
            for(root in accountRoots(CacheTarget.All)) for(file in safeFiles(File(root,"offline"))) put(file.canonicalPath,LocalStorageCategory.SAVED to false)
            for(root in workRoots(CacheTarget.All)) for(file in safeFiles(root)) put(file.canonicalPath,LocalStorageCategory.TRANSFER to false)
            for(file in residue) put(file.canonicalPath,LocalStorageCategory.CACHE to (file.canonicalPath !in pinned))
        }
    }
    }
    private fun reviewedFile(file: File): CacheFileSnapshot? {
        if(!file.isFile || java.nio.file.Files.isSymbolicLink(file.toPath())) return null
        val attrs=java.nio.file.Files.readAttributes(file.toPath(),java.nio.file.attribute.BasicFileAttributes::class.java,java.nio.file.LinkOption.NOFOLLOW_LINKS)
        return CacheFileSnapshot(file.canonicalPath,"${attrs.fileKey()}|${attrs.size()}|${attrs.lastModifiedTime()}|${attrs.creationTime()}",attrs.size())
    }
    private val reviewedCleanup = ReviewedCacheCleanup(object: ReviewedCacheFiles {
        override suspend fun candidates(): List<CacheFileSnapshot> = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val residue=abandoned.files()
            synchronized(lock) {
            roots(CacheTarget.All).flatMap { root -> CacheKind.entries.flatMap {kind ->safeFiles(File(root,"buckets/${kind.name.lowercase()}"))} }
                .plus(residue).filter {it.canonicalPath !in pinned}.mapNotNull(::reviewedFile)
        } }
        override suspend fun removeIfUnchanged(file: CacheFileSnapshot): CacheRemoval = kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable + kotlinx.coroutines.Dispatchers.IO) {
            try {
                fun remove(target:File):CacheRemoval = when {
                    !target.exists() -> CacheRemoval.MISSING
                    target.canonicalPath in pinned -> CacheRemoval.IN_USE
                    reviewedFile(target)!=file -> CacheRemoval.CHANGED
                    target.delete() -> CacheRemoval.REMOVED
                    else -> CacheRemoval.FAILED
                }
                val target=File(file.key)
                val bucket=synchronized(lock) {roots(CacheTarget.All).any {root -> CacheKind.entries.any {kind ->target.toPath().startsWith(File(root,"buckets/${kind.name.lowercase()}").canonicalFile.toPath())}}}
                if(bucket) synchronized(lock) { remove(target) } else abandoned.remove(file,::remove)
            } catch(_:Exception) {CacheRemoval.FAILED}
        }
    })
    suspend fun prepareCleanup() = reviewedCleanup.prepare()
    suspend fun cancelCleanup(id: Long) = reviewedCleanup.cancel(id)
    suspend fun executeCleanup(id: Long) = try {
        synchronized(lock) { microVersions = emptyMap() }
        reviewedCleanup.execute(id)
    } finally { synchronized(lock) { microVersions = emptyMap() } }

    override suspend fun usage(target: CacheTarget): Outcome<CacheUsage> = androidIo {
        synchronized(lock) {
            val roots = roots(target)
            CacheUsage(CacheKind.entries.associateWith { kind -> roots.sumOf { size(File(it, "buckets/${kind.name.lowercase()}")) } },
                workRoots(target).sumOf(::size), accountRoots(target).sumOf { size(File(it, "offline")) },
                roots.sumOf { root -> CacheKind.entries.sumOf { kind -> safeFiles(File(root, "buckets/${kind.name.lowercase()}"))
                    .filter { it.canonicalPath !in pinned }.sumOf { it.length() } } })
        }
    }
    override suspend fun clear(request: ClearCacheRequest): Outcome<ClearCacheResult> = clean(request.target, request.kinds, false)
    override suspend fun trim(target: CacheTarget): Outcome<ClearCacheResult> = clean(target, CacheKind.entries.toSet(), true)
    private suspend fun clean(target: CacheTarget, kinds: Set<CacheKind>, trim: Boolean): Outcome<ClearCacheResult> = androidIo {
        synchronized(lock) {
            if (CacheKind.THUMBNAILS in kinds && !trim) when (target) {
                CacheTarget.All -> microVersions = emptyMap()
                is CacheTarget.Account -> invalidateMicro(target.scope)
            }
            val files = roots(target).flatMap { root -> kinds.flatMap { kind ->
                safeFiles(File(root, "buckets/${kind.name.lowercase()}"))
            } }.sortedBy { it.lastModified() }
            var total = files.sumOf { it.length() }
            var removed = 0L
            var protected = workRoots(target).sumOf(::size) + accountRoots(target).sumOf { size(File(it, "offline")) }
            for (file in files) {
                if (file.canonicalPath in pinned) { protected += file.length(); continue }
                val old = currentPolicy.maxAgeMillis?.let { System.currentTimeMillis() - file.lastModified() > it } == true
                val over = currentPolicy.maxBytes?.let { total > it } == true
                if (trim && !old && !over) continue
                val length = file.length()
                if (file.delete()) { removed += length; total -= length }
                else if (file.exists()) throw java.io.IOException("cache deletion failed")
            }
            ClearCacheResult(removed, protected, kinds)
        }
    }
    override suspend fun policy() = Outcome.Success(currentPolicy)
    override suspend fun setPolicy(policy: CachePolicy): Outcome<Unit> = androidIo {
        synchronized(lock) {
            val file = storage.cachePolicyFile(); file.parentFile!!.mkdirs()
            atomicWrite(file, JSONObject().put("bytes", policy.maxBytes).put("age", policy.maxAgeMillis).put("lowStorage", policy.trimOnLowStorage).toString())
            currentPolicy = policy
        }
    }
    private fun readPolicy(): CachePolicy {
        val file = storage.cachePolicyFile()
        if (file.isFile) try {
            val json = JSONObject(AtomicFile(file).openRead().bufferedReader().use { it.readText() })
            return CachePolicy(json.longOrNull("bytes"), json.longOrNull("age"), json.getBoolean("lowStorage"))
        } catch (_: Exception) { /* A corrupt cache policy cannot make protected account files deletable. */ }
        return CachePolicy(maxBytes = 256L * 1024 * 1024, maxAgeMillis = 30L * 24 * 60 * 60 * 1000)
    }
    private fun roots(target: CacheTarget): List<File> = when (target) {
        is CacheTarget.Account -> listOf(storage.accountCache(target.scope))
        CacheTarget.All -> listOf(File(storage.cacheRoot(), "app")) + File(storage.cacheRoot(), "servers").listFiles().orEmpty()
            .flatMap { File(it, "accounts").listFiles().orEmpty().toList() }
    }
    private fun accountRoots(target: CacheTarget): List<File> = when (target) {
        is CacheTarget.Account -> listOf(storage.accountRoot(target.scope))
        CacheTarget.All -> storage.allAccountRoots()
    }
    private fun workRoots(target: CacheTarget): List<File> = accountRoots(target).map { File(it, "work") } + when(target) {
        is CacheTarget.Account -> listOfNotNull(storage.externalWorkRoot(target.scope))
        CacheTarget.All -> storage.externalWorkRoots()
    }
    private fun safeFiles(root: File): List<File> {
        val canonical = root.canonicalFile.toPath()
        return root.walkTopDown().onEnter { !java.nio.file.Files.isSymbolicLink(it.toPath()) && it.canonicalFile.toPath().startsWith(canonical) }
            .filter { it.isFile && !java.nio.file.Files.isSymbolicLink(it.toPath()) && it.canonicalFile.toPath().startsWith(canonical) }.toList()
    }
    private fun size(root: File): Long = safeFiles(root).sumOf { it.length() }
}
