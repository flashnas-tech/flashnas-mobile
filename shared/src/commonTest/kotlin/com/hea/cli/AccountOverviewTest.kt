package com.hea.cli

import com.hea.cli.common.scope.*
import com.hea.cli.common.session.*
import com.hea.cli.common.storage.*
import com.hea.cli.common.routing.*
import com.hea.cli.mobile.client.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class AccountOverviewTest {
    private val a = AccountScope(ServerIdentity("nas-a"), "dev")
    private val b = AccountScope(ServerIdentity("nas-b"), "dev")
    private val registry = object : ScopeRegistry {
        override suspend fun servers() = Outcome.Success(listOf(a, b).map { ServerRecord(it.server, null, "Same name") })
        override suspend fun accounts(server: ServerIdentity) = Outcome.Success(listOf(AccountRecord(AccountScope(server, "dev"), UserIdentity("dev", "dev"))))
        override suspend fun saveServer(server: ServerRecord) = Outcome.Success(Unit)
        override suspend fun saveAccount(account: AccountRecord) = Outcome.Success(Unit)
        override suspend fun removeAccount(scope: AccountScope) = Outcome.Success(Unit)
    }
    private class Caches : CacheManager {
        val targets = mutableListOf<CacheTarget>()
        val requests = mutableListOf<ClearCacheRequest>()
        override suspend fun usage(target: CacheTarget): Outcome<CacheUsage> {
            targets += target
            return Outcome.Success(CacheUsage(mapOf(CacheKind.THUMBNAILS to 4), 20, 30))
        }
        override suspend fun clear(request: ClearCacheRequest): Outcome<ClearCacheResult> {
            requests += request
            return Outcome.Success(ClearCacheResult(4, 50, request.kinds))
        }
        override suspend fun trim(target: CacheTarget) = error("UI must not substitute trim for explicit clear")
        override suspend fun policy() = Outcome.Success(CachePolicy())
        override suspend fun setPolicy(policy: CachePolicy) = Outcome.Success(Unit)
    }
    @Test fun sameDisplayNamesNeverMergeServerOrAccountIdentities() = runTest {
        val result = assertIs<Outcome.Success<List<KnownComputer>>>(AccountOverview(registry, Caches()).computers()).value
        assertEquals(listOf(a, b), result.flatMap { it.accounts }.map { it.scope })
    }
    @Test fun storageAndClearAreExplicitlyScopedAndKeepProtectedAccounting() = runTest {
        val caches = Caches(); val overview = AccountOverview(registry, caches)
        val usage = assertIs<Outcome.Success<CacheUsage>>(overview.storage(a)).value
        val cleared = assertIs<Outcome.Success<ClearCacheResult>>(overview.clearCache(b)).value
        assertEquals<List<CacheTarget>>(listOf(CacheTarget.Account(a)), caches.targets)
        assertEquals<CacheTarget>(CacheTarget.Account(b), caches.requests.single().target)
        assertEquals(4L, usage.cacheBytes)
        assertEquals(50L, usage.offlineBytes + usage.protectedWorkBytes)
        assertEquals(50L, cleared.protectedBytes)
    }
    @Test fun staleNetworkOrAnotherDeviceCannotLookConnected() {
        val network = NetworkState("wifi-new", NetworkTransport.WIFI, false, false)
        val route = VerifiedRoute(Endpoint("lan", a.server, ServiceEntry("http://nas", AccessKind.LOCAL_NETWORK)), network.generation)
        assertEquals(route, currentAccountRoute(a, ActiveRoute(route), network))
        assertNull(currentAccountRoute(b, ActiveRoute(route), network))
        assertNull(currentAccountRoute(a, ActiveRoute(route.copy(networkGeneration = "old")), network))
        assertNull(currentAccountRoute(a, ActiveRoute(route), null))
    }
    @Test fun historyDoesNotAuthorizeExpiredOrDifferentAccountGrants() = runTest {
        var saved: SavedSession? = SavedSession(AccountRecord(a, UserIdentity("dev", "dev")), CredentialRef("secure-ref"), 100)
        val store = object : SessionStore {
            override suspend fun load(scope: AccountScope) = Outcome.Success(saved)
            override suspend fun save(session: SavedSession) = Outcome.Success(Unit)
            override suspend fun remove(scope: AccountScope) = Outcome.Success(Unit)
        }
        assertNotNull(assertIs<Outcome.Success<SavedSession?>>(savedAccountAccess(store, a, 99)).value)
        assertNull(assertIs<Outcome.Success<SavedSession?>>(savedAccountAccess(store, a, 100)).value)
        assertNull(assertIs<Outcome.Success<SavedSession?>>(savedAccountAccess(store, b, 99)).value)
        saved = saved!!.copy(expiresAtEpochMillis = null)
        assertNull(assertIs<Outcome.Success<SavedSession?>>(savedAccountAccess(store, a, 99)).value)
        saved = saved!!.copy(credential = null)
        assertNull(assertIs<Outcome.Success<SavedSession?>>(savedAccountAccess(store, a, 99)).value)
    }
    @Test fun offlineIdentityNeverRestoresGrantOrCrossesScope() = runTest {
        var saved: SavedSession? = SavedSession(AccountRecord(a, UserIdentity("dev", "dev")), null, 0,
            AuthorizationState.LOGIN_REQUIRED)
        val store = object : SessionStore {
            override suspend fun load(scope: AccountScope) = Outcome.Success(saved)
            override suspend fun save(session: SavedSession) = error("offline identity must not write authorization")
            override suspend fun remove(scope: AccountScope) = error("offline identity must not delete")
        }
        assertEquals(a, assertIs<Outcome.Success<AccountRecord?>>(savedOfflineAccount(store, a)).value?.scope)
        assertNull(assertIs<Outcome.Success<AccountRecord?>>(savedOfflineAccount(store, b)).value)
        assertNull(assertIs<Outcome.Success<SavedSession?>>(savedAccountAccess(store, a, 100)).value)
        saved = null
        assertNull(assertIs<Outcome.Success<AccountRecord?>>(savedOfflineAccount(store, a)).value)
        val failed = object : SessionStore by store {
            override suspend fun load(scope: AccountScope) = Outcome.Failure(ProtocolFailure.Unavailable)
        }
        assertIs<Outcome.Failure>(savedOfflineAccount(failed, a))
    }

}
