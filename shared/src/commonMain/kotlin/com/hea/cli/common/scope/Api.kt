package com.hea.cli.common.scope

import com.hea.cli.protocol.common.Outcome

/** Minimal pre-login index only; contains neither credentials nor cached business data. */
interface ScopeRegistry {
    suspend fun servers(): Outcome<List<ServerRecord>>
    suspend fun accounts(server: ServerIdentity): Outcome<List<AccountRecord>>
    suspend fun saveServer(server: ServerRecord): Outcome<Unit>
    /** Called only after successful login and confirmation of the server identity. */
    suspend fun saveAccount(account: AccountRecord): Outcome<Unit>
    /** Lifecycle coordinator calls this after closing and deleting the account's local data. */
    suspend fun removeAccount(scope: AccountScope): Outcome<Unit>
}
