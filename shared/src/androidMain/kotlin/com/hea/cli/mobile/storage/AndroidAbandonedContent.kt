package com.hea.cli.mobile.storage

import com.hea.cli.common.scope.*
import com.hea.cli.common.storage.*
import com.hea.cli.protocol.common.Outcome
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import android.util.AtomicFile
import java.io.File

/** Reuses the durable staging journal. Never sweeps work or download-result directories. */
internal class AndroidAbandonedContent(private val storage: AndroidPlatformStorage, private val caches: AndroidCacheManager) {
    private suspend fun <T> account(root: File, migrate: Boolean = false, block: suspend (AndroidStagedContent, AccountScope) -> T): T {
        val identity = JSONObject(AtomicFile(File(root,"identity.json")).openRead().bufferedReader().use { it.readText() })
        val scope = AccountScope(ServerIdentity(identity.getString("deviceId")), identity.getString("userId"))
        require(storage.accountRoot(scope).canonicalFile == root.canonicalFile)
        return caches.accountLock(scope).withLock {
            val locations = (storage.locate(scope) as? Outcome.Success)?.value ?: error("storage_unavailable")
            val db = storage.database(locations)
            val content = storage.content(locations)
            val staging = AndroidStagedContent(db, content, caches)
            try {
                if (migrate) migrateGalleryCache(db, content, caches, staging)
                block(staging, scope)
            }
            finally { db.close() }
        }
    }
    suspend fun files(): List<File> = withContext(Dispatchers.IO) {
        buildList {
            for(root in storage.allAccountRoots()) {
                if(!File(root,"database/client.db").isFile) continue
                account(root, migrate = true) { store, scope ->
                    for(record in reviewAbandonedContent(scope,AndroidStagedContent.processOwner,store)) addAll(store.validatedFiles(record).filter {it.isFile && !caches.isProtected(it)})
                }
            }
        }
    }
    suspend fun remove(file: CacheFileSnapshot, delete: (File) -> CacheRemoval): CacheRemoval = withContext(Dispatchers.IO) {
        val target=File(file.key)
        val root=storage.allAccountRoots().firstOrNull {target.toPath().startsWith(it.canonicalFile.toPath())} ?: return@withContext CacheRemoval.CHANGED
        account(root) {store,scope ->
            val record=reviewAbandonedContent(scope,AndroidStagedContent.processOwner,store).firstOrNull {candidate -> store.validatedFiles(candidate).any {it.canonicalPath==file.key}} ?: return@account CacheRemoval.CHANGED
            // Store publication takes the same account lock; the reader lock closes the last race.
            val result=caches.withCacheFileLock { delete(target) }
            if(result==CacheRemoval.REMOVED && store.validatedFiles(record).none {it.exists()}) store.forget(record.id)
            result
        }
    }
}
