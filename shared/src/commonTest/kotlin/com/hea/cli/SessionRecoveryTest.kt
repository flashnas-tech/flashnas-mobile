package com.hea.cli

import com.hea.cli.mobile.client.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class SessionRecoveryTest {
    @Test fun localGrantDelegatesTheFirstRefreshWithoutBlockingOrRetrying() = runTest {
        for (selected in listOf(false, true)) {
            val result = recoverSelectedSession(
                restoreGrant = { selected },
                refresh = { error("only the foreground monitor may refresh") },
                classify = { error("no network call") },
                invalidateGrant = { error("no rejection") },
                retryTemporaryRefresh = true,
                deferRefreshToMonitor = true,
            )
            assertEquals(if (selected) SessionRecoveryState.CACHED else SessionRecoveryState.NONE, result)
        }
    }

    @Test fun localFirstNeverAdmitsAnInvalidGrant() = runTest {
        var rejected = 0
        val result = recoverSelectedSession(
            restoreGrant = { throw Rejected("authentication_required") },
            refresh = { error("no refresh") },
            classify = { sessionFailure((it as Rejected).code) },
            invalidateGrant = { rejected++ },
            deferRefreshToMonitor = true,
        )
        assertEquals(SessionRecoveryState.AUTHENTICATION_REQUIRED, result)
        assertEquals(1, rejected)
    }

    private class Rejected(val code: String) : Exception()
    private class TransportLost : Exception()
    private class Account {
        var selected = true
        var credential = true
        var taskState = "RUNNING"
        var refreshes = 0
        var invalidations = 0
        var error: Exception? = null
        suspend fun restore() = recoverSelectedSession(
            restoreGrant = { selected },
            refresh = { refreshes++; error?.let { throw it } },
            classify = { sessionFailure((it as? Rejected)?.code, it is TransportLost) },
            invalidateGrant = { invalidations++; credential = false; selected = false },
        )
    }
    @Test fun explicitReconnectRetriesOnlyRefreshAndIsBounded() = runTest {
        var grants = 0; var calls = 0; var invalidations = 0
        suspend fun recover(alwaysFail: Boolean) = recoverSelectedSession(
            restoreGrant = { grants++; true },
            refresh = { calls++; if(alwaysFail || calls < 3) throw TransportLost() },
            classify = { SessionFailure.TEMPORARY },
            invalidateGrant = { invalidations++ },
            retryTemporaryRefresh = true,
        )
        assertEquals(SessionRecoveryState.VERIFIED, recover(false))
        assertEquals(1, grants); assertEquals(3, calls); assertEquals(0, invalidations)
        calls = 0
        assertEquals(SessionRecoveryState.CACHED, recover(true))
        assertEquals(2, grants); assertEquals(4, calls); assertEquals(0, invalidations)
    }
    @Test fun outageThenReconnectKeepsAccountGrantAndRunningWork() = runTest {
        val a = Account()
        for (failure in listOf(TransportLost(), Rejected("503"), Rejected("http_504"), Rejected("UNAVAILABLE"), Rejected("1009"))) {
            a.error = failure
            assertEquals(SessionRecoveryState.CACHED, a.restore())
            assertTrue(a.credential); assertTrue(a.selected); assertEquals("RUNNING", a.taskState)
        }
        a.error = null
        assertEquals(SessionRecoveryState.VERIFIED, a.restore())
        assertEquals(0, a.invalidations)
    }
    @Test fun explicitAuthenticationRejectionRevokesOnlyOnceAndDoesNotGuessAnotherAccount() = runTest {
        for (code in listOf("1001", "1012", "UNAUTHENTICATED", "PASSWORD_CHANGE_REQUIRED", "authentication_required", "password_change_required")) {
            val a = Account(); a.error = Rejected(code)
            assertEquals(SessionRecoveryState.AUTHENTICATION_REQUIRED, a.restore())
            assertEquals(SessionRecoveryState.NONE, a.restore())
            assertEquals(1, a.refreshes); assertEquals(1, a.invalidations)
        }
    }
    @Test fun permissionAndBusinessErrorsAreNotLogoutOrOfflineSuccess() = runTest {
        for (code in listOf("401", "http_401", "403", "http_403", "1003", "invalid_response")) {
            val a = Account(); a.error = Rejected(code)
            assertFailsWith<Rejected> { a.restore() }
            assertTrue(a.credential); assertTrue(a.selected); assertEquals(0, a.invalidations)
        }
    }
    @Test fun identityMismatchIsNotAnOutageAndDoesNotEraseOtherValidEndpoints() = runTest {
        val a = Account(); a.error = Rejected("identity_mismatch")
        assertEquals(SessionRecoveryState.IDENTITY_REJECTED, a.restore())
        assertTrue(a.credential); assertEquals(0, a.invalidations)
    }
    @Test fun cancellationNeverFallsBackOrRevokes() = runTest {
        val a = Account(); a.error = CancellationException()
        assertFailsWith<CancellationException> { a.restore() }
        assertTrue(a.credential); assertEquals(0, a.invalidations)
    }
    @Test fun explicitLogoutDoesNotAutomaticallySelectHistory() = runTest {
        val a = Account(); a.selected = false
        assertEquals(SessionRecoveryState.NONE, a.restore())
        assertEquals(0, a.refreshes)
    }
}
