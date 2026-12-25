package com.hea.cli.common.storage

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.session.AccountSession
import com.hea.cli.protocol.common.Outcome

/** Opaque platform location; never concatenate user-provided paths or identifiers. */
data class StorageLocation(val value: String) {
    init { require(value.isNotBlank()) }
}

data class StorageRoots(val durable: StorageLocation, val cache: StorageLocation, val temporary: StorageLocation)

/** App-global locations. They are intentionally outside every AccountStorage. */
data class AppStorage(
    val root: StorageLocation,
    val state: StorageLocation,
    val logs: StorageLocation,
    val cache: StorageLocation,
    val temporary: StorageLocation,
)

data class AccountStorage(
    val scope: AccountScope,
    val root: StorageLocation,
    val metadata: StorageLocation,
    val database: StorageLocation,
    val offline: StorageLocation,
    val uploadWork: StorageLocation,
    val downloadWork: StorageLocation,
    val mediaWork: StorageLocation,
    val cache: StorageLocation,
    val temporary: StorageLocation,
)

/**
 * Android uses filesDir for small app state, noBackupFilesDir for account data
 * and cacheDir for rebuildable data. iOS uses Application Support/Caches with
 * backup exclusion on account trees. Concrete absolute paths stay platform-owned.
 */
interface PlatformStorage {
    suspend fun roots(): Outcome<StorageRoots>
    /** Holds consent, locale, onboarding, update state and process-level diagnostics. */
    suspend fun app(): Outcome<AppStorage>
    /** Uses stable encoded deviceId/userId segments, never names or endpoint addresses. */
    suspend fun locate(scope: AccountScope): Outcome<AccountStorage>
}

interface AccountStorageHandle {
    val session: AccountSession
    val locations: AccountStorage
    /** Idempotent. All repositories from this handle become unusable after closing. */
    suspend fun close(): Outcome<Unit>
}

interface AccountStorageManager {
    /** Only authenticated or explicitly reopened offline sessions may open business data. */
    suspend fun open(session: AccountSession): Outcome<AccountStorageHandle>
    /** Lower-level scoped helper; public cache policy and reporting live in CacheManager. */
    suspend fun clearCache(scope: AccountScope): Outcome<Unit>
    /** Fails while handles/tasks are active. Does not delete user-exported documents. */
    suspend fun delete(scope: AccountScope): Outcome<Unit>
}
