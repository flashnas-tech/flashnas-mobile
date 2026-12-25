package com.hea.cli.mobile.client

import com.hea.cli.common.scope.*
import com.hea.cli.common.storage.*
import com.hea.cli.protocol.common.Outcome
import com.hea.cli.common.routing.*

/** A route from a prior network/account must not be presented as a current connection. */
fun currentAccountRoute(scope: AccountScope?, active: ActiveRoute?, network: NetworkState?): VerifiedRoute? =
    active?.route?.takeIf { scope != null && network != null &&
        it.endpoint.server == scope.server && it.networkGeneration == network.generation }

data class KnownComputer(val server: ServerRecord, val accounts: List<AccountRecord>)

interface AccountMetadataCache {
    val scope: AccountScope
    suspend fun entryCount(): Long
    /** Keep node facts needed to reopen explicitly saved offline content. */
    suspend fun clearRebuildable()
}

/** Shared account/settings use cases. Native screens never enumerate platform directories. */
class AccountOverview(private val registry: ScopeRegistry, private val caches: CacheManager) {
    suspend fun computers(): Outcome<List<KnownComputer>> {
        val servers = when(val result = registry.servers()) {
            is Outcome.Success -> result.value
            is Outcome.Failure -> return result
        }
        val computers = mutableListOf<KnownComputer>()
        for (server in servers) {
            when(val accounts = registry.accounts(server.identity)) {
                is Outcome.Success -> computers += KnownComputer(server, accounts.value)
                is Outcome.Failure -> return accounts
            }
        }
        return Outcome.Success(computers)
    }

    suspend fun storage(scope: AccountScope): Outcome<CacheUsage> = caches.usage(CacheTarget.Account(scope))
    /** Explicit scope is captured before suspension, never an ambient current-account lookup. */
    suspend fun clearCache(scope: AccountScope, metadata: AccountMetadataCache? = null): Outcome<ClearCacheResult> {
        require(metadata == null || metadata.scope == scope)
        metadata?.clearRebuildable()
        return caches.clear(ClearCacheRequest(CacheTarget.Account(scope)))
    }
}
