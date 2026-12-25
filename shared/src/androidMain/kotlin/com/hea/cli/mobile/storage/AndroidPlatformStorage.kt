package com.hea.cli.mobile.storage

import android.content.Context
import android.util.AtomicFile
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.session.AccountSession
import com.hea.cli.common.session.SessionMode
import com.hea.cli.common.storage.*
import com.hea.cli.protocol.common.Outcome
import com.hea.cli.protocol.common.ProtocolFailure
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File

internal fun accountShareRoot(cacheDir: File, scope: AccountScope) =
    File(cacheDir, "mobile-client/share/${storageKey(scope.server.deviceId)}/accounts/${storageKey(scope.userId)}")

class AndroidPlatformStorage(context: Context) : PlatformStorage {
    private val context = context.applicationContext
    private val lock = Any()
    internal fun accountRoot(scope: AccountScope) = File(context.noBackupFilesDir,
        "mobile-client/servers/${storageKey(scope.server.deviceId)}/accounts/${storageKey(scope.userId)}")
    internal fun accountCache(scope: AccountScope) = File(context.cacheDir,
        "mobile-client/servers/${storageKey(scope.server.deviceId)}/accounts/${storageKey(scope.userId)}")
    internal fun externalWorkRoot(scope: AccountScope): File? = context.getExternalFilesDir(null)?.let {
        File(it, "mobile-client/servers/${storageKey(scope.server.deviceId)}/accounts/${storageKey(scope.userId)}/work")
    }
    internal fun externalAccounts(scope: AccountScope) = context.getExternalFilesDirs(null).filterNotNull().map {
        File(it, "mobile-client/servers/${storageKey(scope.server.deviceId)}/accounts/${storageKey(scope.userId)}")
    }.distinct()
    internal fun shareRoot(scope: AccountScope) = accountShareRoot(context.cacheDir, scope)
    internal fun allAccountRoots(): List<File> = File(context.noBackupFilesDir, "mobile-client/servers").listFiles()
        .orEmpty().flatMap { File(it, "accounts").listFiles().orEmpty().toList() }.filter { it.isDirectory }
    internal fun externalWorkRoots(): List<File> = context.getExternalFilesDirs(null).filterNotNull().flatMap { root ->
        File(root, "mobile-client/servers").listFiles().orEmpty().flatMap { server ->
            File(server, "accounts").listFiles().orEmpty().map { File(it, "work") }
        }
    }
    internal fun database(locations: AccountStorage) = AccountDatabase.open(context, locations)
    internal fun content(locations: AccountStorage) = AndroidContentAccess(context, locations)
    internal fun cacheRoot() = File(context.cacheDir, "mobile-client")
    internal fun cachePolicyFile() = File(context.noBackupFilesDir, "mobile-client/app/cache-policy.json")

    override suspend fun roots() = androidIo {
        StorageRoots(location(File(context.noBackupFilesDir, "mobile-client")),
            location(cacheRoot()), location(File(cacheRoot(), "tmp")))
    }
    override suspend fun app() = androidIo {
        val app = File(context.filesDir, "mobile-client/app")
        AppStorage(location(app), location(File(app, "state")),
            location(File(context.noBackupFilesDir, "mobile-client/app/diagnostics/logs")),
            location(File(cacheRoot(), "app")), location(File(cacheRoot(), "app/tmp")))
    }
    override suspend fun locate(scope: AccountScope) = androidIo {
        synchronized(lock) {
            val root = accountRoot(scope)
            checkDirectory(root)
            val identity = AtomicFile(File(root, "identity.json"))
            if (identity.baseFile.exists()) {
                val saved = JSONObject(identity.openRead().bufferedReader().use { it.readText() })
                check(saved.getString("deviceId") == scope.server.deviceId && saved.getString("userId") == scope.userId) { "scope identity collision" }
            } else {
                val output = identity.startWrite()
                try {
                    output.write(JSONObject().put("deviceId", scope.server.deviceId).put("userId", scope.userId).toString().toByteArray())
                    identity.finishWrite(output)
                } catch (error: Exception) { identity.failWrite(output); throw error }
            }
            val cache = accountCache(scope)
            AccountStorage(scope, location(root), location(File(root, "metadata")),
                StorageLocation(File(root, "database/client.db").also { checkDirectory(it.parentFile!!) }.absolutePath),
                location(File(root, "offline")), location(File(root, "work/upload")),
                location(File(root, "work/download")), location(File(root, "work/media")),
                location(cache), location(File(cache, "tmp")))
        }
    }
    private fun location(file: File): StorageLocation { checkDirectory(file); return StorageLocation(file.absolutePath) }
    private fun checkDirectory(file: File) {
        if (!file.isDirectory && !file.mkdirs()) throw java.io.IOException("storage directory unavailable")
    }
}

/** Handles are created after authentication/offline reopening, never at app boot. */
class AndroidAccountStorageManager(
    private val storage: AndroidPlatformStorage,
    private val caches: CacheManager,
) : AccountStorageManager {
    private val mutex = Mutex()
    private val active = mutableMapOf<AccountScope, Int>()
    override suspend fun open(session: AccountSession): Outcome<AccountStorageHandle> = mutex.withLock {
        if (session.mode == SessionMode.AUTHENTICATION_REQUIRED) return@withLock Outcome.Failure(ProtocolFailure.Unauthenticated)
        when (val result = storage.locate(session.account.scope)) {
            is Outcome.Failure -> result
            is Outcome.Success -> {
                active[session.account.scope] = (active[session.account.scope] ?: 0) + 1
                Outcome.Success(object : AccountStorageHandle {
                    override val session = session
                    override val locations = result.value
                    private var closed = false
                    override suspend fun close(): Outcome<Unit> = mutex.withLock {
                        if (!closed) {
                            closed = true
                            active[session.account.scope] = (active[session.account.scope] ?: 1) - 1
                        }
                        Outcome.Success(Unit)
                    }
                })
            }
        }
    }
    override suspend fun clearCache(scope: AccountScope): Outcome<Unit> = when (val result = caches.clear(ClearCacheRequest(CacheTarget.Account(scope)))) {
        is Outcome.Failure -> result
        is Outcome.Success -> Outcome.Success(Unit)
    }
    override suspend fun delete(scope: AccountScope): Outcome<Unit> = mutex.withLock {
        if ((active[scope] ?: 0) > 0) return@withLock Outcome.Failure(ProtocolFailure.Conflict)
        if (caches is AndroidCacheManager && (caches.hasReaders(storage.accountRoot(scope)) || caches.hasReaders(storage.accountCache(scope))))
            return@withLock Outcome.Failure(ProtocolFailure.Conflict)
        androidIo {
            for (account in storage.externalAccounts(scope)) {
                eraseAccountTree(account)
            }
            eraseAccountTree(storage.shareRoot(scope))
            eraseAccountTree(storage.accountCache(scope))
            eraseAccountTree(storage.accountRoot(scope), keepIdentityUntilLast = true)
            active.remove(scope)
            Unit
        }
    }
}
