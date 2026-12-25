package com.hea.cli.common.session

import com.hea.cli.common.scope.AccountRecord
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.protocol.common.Outcome

/** Opaque secure-store key, never the token or password itself. */
data class CredentialRef(val value: String)

enum class SessionMode { ONLINE, OFFLINE, AUTHENTICATION_REQUIRED }

/** Runtime generation prevents late callbacks from a closed session writing into a new one. */
data class AccountSession(val account: AccountRecord, val generation: String, val mode: SessionMode)

data class SavedSession(val account: AccountRecord, val credential: CredentialRef?, val expiresAtEpochMillis: Long?,
    val authorizationState: AuthorizationState = AuthorizationState.ALLOWED) {
    fun permits(now: Long, passwordOperation: Boolean = false): Boolean = credential != null &&
        (expiresAtEpochMillis ?: 0) > now && (authorizationState == AuthorizationState.ALLOWED ||
        passwordOperation && authorizationState == AuthorizationState.PASSWORD_CHANGE_REQUIRED)
}

/** App-level selection contains only stable scope IDs; credentials stay inside that account. */
interface ActiveAccountStore {
    suspend fun selected(): Outcome<AccountScope?>
    suspend fun select(scope: AccountScope?): Outcome<Unit>
}

interface SessionStore {
    suspend fun load(scope: AccountScope): Outcome<SavedSession?>
    suspend fun save(session: SavedSession): Outcome<Unit>
    suspend fun remove(scope: AccountScope): Outcome<Unit>
}

interface SessionLifecycle {
    /** Activate only after the caller verifies deviceId and the login grant userId. */
    suspend fun activate(session: SavedSession): Outcome<AccountSession>
    /** Previously verified account only; never silently restores online authentication. */
    suspend fun openOffline(scope: AccountScope): Outcome<AccountSession>
    /** Quiesce tasks, invalidate callbacks, close handles, then open the next scope. */
    suspend fun close(session: AccountSession): Outcome<Unit>
    /** Close runtime and clear credentials; retained offline data needs explicit reopening. */
    suspend fun logout(scope: AccountScope): Outcome<Unit>
    /** Close runtime, revoke local grants and remove all scoped durable/cache/secret data. */
    suspend fun deleteLocalData(scope: AccountScope): Outcome<Unit>
}
