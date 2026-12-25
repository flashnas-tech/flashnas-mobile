package com.hea.cli

import com.hea.cli.common.scope.*
import com.hea.cli.common.session.*
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class AccountAuthorizationTest {
    private val alice = AccountScope(ServerIdentity("server-a"), "alice")
    @Test fun concurrentRejectionsCloseAllBoundResourcesExactlyOnce() = runTest {
        val gate = AccountAuthorization()
        val grants = List(20) { gate.bind(alice, "opaque-grant") }
        assertEquals(1, grants.map { it.generation }.distinct().size)
        assertEquals(1, grants.map { async { gate.reject(it) } }.awaitAll().count { it })
        for (grant in grants) assertFailsWith<AuthorizationRequired> { gate.requireAccess(grant) }
        assertFailsWith<AuthorizationRequired> { gate.requireAccess(gate.bind(alice, "opaque-grant")) }
    }
    @Test fun lateFailureCannotRejectReloginOrAnotherAccount() = runTest {
        val gate = AccountAuthorization()
        val old = gate.activate(alice, "old")
        val current = gate.activate(alice, "new")
        val other = gate.bind(AccountScope(alice.server, "bob"), "other")
        assertFalse(gate.reject(old))
        gate.requireAccess(current); gate.requireAccess(other)
        assertFailsWith<AuthorizationRequired> { gate.requireAccess(old) }
        gate.reject(current); gate.requireAccess(other)
    }
    @Test fun passwordChangeAllowsOnlyRestrictedOperationsAndLoginSupersedesIt() = runTest {
        val gate = AccountAuthorization(); val grant = gate.activate(alice, "restricted")
        gate.reject(grant, passwordChange = true)
        assertFailsWith<AuthorizationRequired> { gate.requireAccess(grant) }
        gate.requireAccess(grant, passwordOperation = true)
        gate.reject(grant)
        assertFailsWith<AuthorizationRequired> { gate.requireAccess(grant, passwordOperation = true) }
    }
    @Test fun localExpiryClosesGateAndRenewalCannotReviveRejectedGrant() = runTest {
        var now = 10L
        val gate = AccountAuthorization { now }
        val grant = gate.activate(alice, "expiring", 20)
        gate.requireAccess(grant)
        gate.renew(grant, 30); now = 25; gate.requireAccess(grant)
        now = 30
        assertFailsWith<AuthorizationRequired> { gate.requireAccess(grant) }
        assertEquals(AuthorizationState.LOGIN_REQUIRED, gate.states.value[alice]?.state)
        gate.renew(grant, 100)
        assertFailsWith<AuthorizationRequired> { gate.requireAccess(grant) }
    }
    @Test fun errorsKeepDomainAndOperationMeaning() {
        assertEquals(AuthorizationFailure.LOGIN_REQUIRED, authorizationFailure("1001", true))
        assertEquals(AuthorizationFailure.VERIFY_SESSION, authorizationFailure("1001", true, credentialVerification = true))
        assertEquals(AuthorizationFailure.PASSWORD_CHANGE_REQUIRED, authorizationFailure("1012", true))
        for (code in listOf("401", "http_401", "403", "1002", "network_failed", "http_503", "identity_mismatch"))
            assertEquals(AuthorizationFailure.NONE, authorizationFailure(code, true))
        assertEquals(AuthorizationFailure.NONE, authorizationFailure("401", false))
    }
}
