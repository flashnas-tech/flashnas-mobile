package com.hea.cli.mobile.storage

import android.database.sqlite.SQLiteDatabaseLockedException
import android.database.sqlite.SQLiteException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

// Android's SQLite driver already waits before reporting BUSY. Bound additional
// attempts within an OS task window; exhausted errors return to task retry policy.
internal const val SQLITE_BUSY_MAX_RETRIES = 3
internal const val SQLITE_BUSY_RETRY_DELAY_MS = 100L

/** Replay a DB-only atomic operation. Never replay file or network side effects. */
internal suspend fun <T> retrySqliteBusy(
    onFailure: (SQLiteException, Int, Boolean) -> Unit,
    operation: suspend () -> T,
): T {
    var retries = 0
    while (true) {
        currentCoroutineContext().ensureActive()
        try { return operation() }
        catch (error: SQLiteException) {
            // SQLITE_LOCKED (table/schema misuse), constraints, corruption and IO
            // failures are not SQLITE_BUSY; never infer retryability from text.
            val retry = error is SQLiteDatabaseLockedException && retries < SQLITE_BUSY_MAX_RETRIES
            onFailure(error, retries, retry)
            if (!retry) throw error
            retries++
            delay(SQLITE_BUSY_RETRY_DELAY_MS)
        }
    }
}
