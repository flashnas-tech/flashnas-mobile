@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
package com.hea.cli

import com.hea.cli.common.scope.*
import com.hea.cli.common.session.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlin.test.*

class AccountAuthorizationVerificationTest {
    private val scope = AccountScope(ServerIdentity("verification-server"), "user")

    @Test fun proofErrorsShareProbeAndHoldNewIoUntilVerified() = runTest {
        val gate = AccountAuthorization(); val status = gate.activate(scope, "token")
        val release = CompletableDeferred<Unit>(); var probes = 0; var io = 0
        val proof = List(16) { async {
            gate.verifySession(status) { probes++; release.await(); AuthorizationVerification(AuthorizationState.ALLOWED, 100) }
        } }
        runCurrent()
        val callers = List(16) { async { gate.requireAccess(status); io++ } }
        runCurrent(); assertEquals(1, probes); assertEquals(0, io)
        release.complete(Unit); proof.awaitAll(); callers.awaitAll()
        assertEquals(1, probes); assertEquals(16, io)
    }
    @Test fun temporaryProbeFailureKeepsGrantButCannotStartBusinessUntilRetrySucceeds() = runTest {
        var now = 0L
        val gate = AccountAuthorization { now }; val status = gate.activate(scope, "token")
        var available = false; var probes = 0
        assertFailsWith<AuthorizationVerificationPending> {
            gate.verifySession(status) { probes++; if (!available) error("offline"); AuthorizationVerification(AuthorizationState.ALLOWED) }
        }
        assertEquals(AuthorizationState.ALLOWED, gate.states.value[scope]?.state)
        assertFailsWith<AuthorizationVerificationPending> { gate.requireAccess(status) }
        assertEquals(1, probes) // Per-file callers cannot create a refresh storm while offline.
        available = true; now = 2_000
        gate.requireAccess(status)
        assertEquals(2, probes)
    }
    @Test fun invalidProbeClosesAccountOnceAndCannotBeRetriedAsBusiness() = runTest {
        val gate = AccountAuthorization(); val status = gate.activate(scope, "token")
        var probes = 0
        assertFailsWith<AuthorizationRequired> {
            gate.verifySession(status) { probes++; AuthorizationVerification(AuthorizationState.LOGIN_REQUIRED) }
        }
        repeat(10) { assertFailsWith<AuthorizationRequired> { gate.requireAccess(status) } }
        assertEquals(1, probes); assertEquals(AuthorizationState.LOGIN_REQUIRED, gate.states.value[scope]?.state)
    }
    @Test fun lateProbeCannotReviveRevokedGrantOrReplaceFreshLogin() = runTest {
        val gate = AccountAuthorization(); val old = gate.activate(scope, "old")
        val release = CompletableDeferred<Unit>()
        val work = async { runCatching { gate.verifySession(old) { release.await(); AuthorizationVerification(AuthorizationState.ALLOWED, 1000) } } }
        runCurrent(); gate.reject(old); val fresh = gate.activate(scope, "new")
        release.complete(Unit)
        assertIs<AuthorizationRequired>(work.await().exceptionOrNull())
        gate.requireAccess(fresh)
    }
    @Test fun cancellingOneWaiterDoesNotCancelProbeForOtherWaiters() = runTest {
        val gate = AccountAuthorization(); val status = gate.activate(scope, "token")
        val release = CompletableDeferred<Unit>(); var probes = 0
        val first = launch { gate.verifySession(status) { probes++; release.await(); AuthorizationVerification(AuthorizationState.ALLOWED) } }
        runCurrent()
        val second = async { gate.requireAccess(status) }
        runCurrent(); first.cancelAndJoin(); release.complete(Unit); second.await()
        assertEquals(1, probes)
    }
    @Test fun validRestrictedGrantRemainsRestrictedAfterWrongPasswordProbe() = runTest {
        val gate = AccountAuthorization(); val status = gate.activate(scope, "token")
        gate.reject(status, passwordChange = true)
        gate.verifySession(status) { AuthorizationVerification(AuthorizationState.PASSWORD_CHANGE_REQUIRED) }
        gate.requireAccess(status, passwordOperation = true)
        assertFailsWith<AuthorizationRequired> { gate.requireAccess(status) }
    }
}
