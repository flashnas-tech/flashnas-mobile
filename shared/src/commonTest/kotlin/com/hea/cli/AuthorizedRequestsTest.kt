package com.hea.cli

import com.hea.cli.common.scope.*
import com.hea.cli.common.session.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlin.test.*

class AuthorizedRequestsTest {
    private val scope = AccountScope(ServerIdentity("server"), "user")
    private class Rejected(val code: String) : Exception(code)
    private fun classify(error: Exception) = authorizationFailure((error as? Rejected)?.code, true)

    @Test fun rejectionStopsPeersAndPreventsNewIoOnce() = runTest {
        val gate = AccountAuthorization()
        val lease = AccountAuthorizationLease(gate.activate(scope, "token"), gate)
        val events = mutableListOf<AuthorizationState>()
        val requests = AuthorizedRequests(lease, ::classify, events::add)
        var stopped = false; var io = 0
        val running = launch { requests.run { try { io++; awaitCancellation() } finally { stopped = true } } }
        runCurrent()
        assertFailsWith<AuthorizationRequired> { requests.run { io++; throw Rejected("1001") } }
        running.join()
        repeat(16) { assertFailsWith<AuthorizationRequired> { requests.run { io++ } } }
        assertTrue(stopped); assertEquals(2, io)
        assertEquals(listOf(AuthorizationState.LOGIN_REQUIRED), events)
    }

    @Test fun resourcesAndTransientErrorsDoNotCloseAccount() = runTest {
        val gate = AccountAuthorization()
        val requests = AuthorizedRequests(AccountAuthorizationLease(gate.activate(scope, "token"), gate), ::classify) { fail("unexpected logout") }
        for (code in listOf("401", "403", "503", "1002", "provider_401"))
            assertFailsWith<Rejected> { requests.run { throw Rejected(code) } }
        assertEquals("ok", requests.run { "ok" })
    }

    @Test fun restrictedGrantAllowsOnlyPasswordOperationsAndDoesNotDowngrade() = runTest {
        val gate = AccountAuthorization()
        val events = mutableListOf<AuthorizationState>()
        val requests = AuthorizedRequests(AccountAuthorizationLease(gate.activate(scope, "token"), gate), ::classify, events::add)
        assertFailsWith<Rejected> { requests.run { throw Rejected("1012") } }
        assertFailsWith<AuthorizationRequired> { requests.run { fail("must not run") } }
        assertEquals("password", requests.run(passwordOperation = true) { "password" })
        assertEquals(listOf(AuthorizationState.PASSWORD_CHANGE_REQUIRED), events)
    }

    @Test fun expiredGrantNotifiesAndLateOldFailureCannotInvalidateNewGrant() = runTest {
        var now = 0L
        val gate = AccountAuthorization { now }
        val events = mutableListOf<AuthorizationState>()
        val old = gate.activate(scope, "old", 10)
        val requests = AuthorizedRequests(AccountAuthorizationLease(old, gate), ::classify, events::add)
        now = 10
        assertFailsWith<AuthorizationRequired> { requests.run { fail("expired") } }
        val fresh = gate.activate(scope, "new", 20)
        assertFalse(gate.reject(old))
        gate.requireAccess(fresh)
        assertEquals(listOf(AuthorizationState.LOGIN_REQUIRED), events)
    }
}
