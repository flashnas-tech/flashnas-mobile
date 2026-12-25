package com.hea.cli.mobile.client

import com.hea.cli.common.scope.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class TailcatAccountTransportTest {
    private val scope = AccountScope(ServerIdentity("nas"), "user")
    private fun material(target: AccountScope = scope) = TailcatConnection(target, 1234, "fixture-private")
    private class Handle

    @Test fun noCacheAndWrongAccountNeverOpen() = runTest {
        var opens = 0
        for (connection in listOf(null, material(scope.copy(userId = "other")))) {
            val owner = TailcatAccountTransport(scope, {}, { connection }, { opens++; Handle() }, { "nas" }, {})
            if (connection == null) assertNull(owner.use { error("unexpected_business") })
            else assertEquals("identity_mismatch", assertFailsWith<ClientException> { owner.use { Unit } }.code)
            owner.close()
        }
        assertEquals(0, opens)
    }

    @Test fun concurrentCallsShareVerifiedHandleWithoutSerializingBusiness() = runTest {
        var opens = 0; var identities = 0; var disposals = 0
        val verify = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val owner = TailcatAccountTransport(scope, {}, { material() }, { opens++; Handle() },
            { identities++; verify.await(); "nas" }, { disposals++ })
        val first = async { owner.use { entered.complete(Unit); release.await(); it } }
        val second = async { owner.use { entered.await(); release.complete(Unit); it } }
        runCurrent()
        assertEquals(1, opens); assertEquals(1, identities)
        verify.complete(Unit)
        assertSame(first.await(), second.await())
        owner.close(); owner.close()
        assertEquals(1, disposals)
        assertEquals("session_closed", assertFailsWith<ClientException> { owner.use { Unit } }.code)
    }

    @Test fun mismatchClosesCandidateBeforeAnyBusinessAndDoesNotReplay() = runTest {
        var opens = 0; var disposals = 0; var business = 0
        val owner = TailcatAccountTransport(scope, {}, { material() }, { opens++; Handle() }, { "wrong" }, { disposals++ })
        assertEquals("identity_mismatch", assertFailsWith<ClientException> { owner.use { business++ } }.code)
        assertEquals(1, opens); assertEquals(1, disposals); assertEquals(0, business)
        owner.close()
        assertEquals(1, disposals)
    }

    @Test fun closingDuringCreationDisposesLateSuccessAndJoins() = runTest {
        val opened = CompletableDeferred<Unit>(); val finish = CompletableDeferred<Unit>()
        var disposed = 0; var business = false
        val owner = TailcatAccountTransport(scope, {}, { material() }, {
            withContext(NonCancellable) { opened.complete(Unit); finish.await(); Handle() }
        }, { "nas" }, { disposed++ })
        val request = async { owner.use { business = true } }
        opened.await()
        val closing = async { owner.close() }
        runCurrent(); assertFalse(closing.isCompleted)
        finish.complete(Unit)
        assertFailsWith<CancellationException> { request.await() }
        closing.await()
        assertEquals(1, disposed); assertFalse(business)
    }

    @Test fun singleCancellationKeepsOtherRequestAndOwnerCloseJoinsBoth() = runTest {
        var disposed = 0; var stopped = 0
        val owner = TailcatAccountTransport(scope, {}, { material() }, { Handle() }, { "nas" }, { disposed++ })
        val a = launch { owner.use { try { awaitCancellation() } finally { stopped++ } } }
        val b = launch { owner.use { try { awaitCancellation() } finally { stopped++ } } }
        runCurrent(); a.cancelAndJoin()
        assertTrue(b.isActive); assertEquals(0, disposed); assertEquals(1, stopped)
        owner.close()
        assertTrue(b.isCompleted); assertEquals(1, disposed); assertEquals(2, stopped)
    }

    @Test fun cancellationOfCloseWaiterStillFinishesSingleCleanup() = runTest {
        val disposeStarted = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        var disposed = 0
        val owner = TailcatAccountTransport(scope, {}, { material() }, { Handle() }, { "nas" },
            { disposeStarted.complete(Unit); release.await(); disposed++ })
        owner.use { Unit }
        val first = launch { owner.close() }
        disposeStarted.await(); first.cancel()
        val second = async { owner.close() }
        runCurrent(); assertFalse(second.isCompleted)
        release.complete(Unit)
        first.join(); second.await()
        assertEquals(1, disposed)
    }

    @Test fun staleCacheVerificationAndBusinessResultsAreRejected() = runTest {
        for (stage in listOf("cache", "identity", "business")) {
            var current = true; var disposed = 0; var entered = false
            val owner = TailcatAccountTransport(scope, { if (!current) fail("session_closed") },
                { if (stage == "cache") current = false; material() }, { Handle() },
                { if (stage == "identity") current = false; "nas" }, { disposed++ })
            assertEquals("session_closed", assertFailsWith<ClientException> { owner.use {
                entered = true
                if (stage == "business") current = false
                "late_value"
            } }.code)
            assertEquals(stage == "business", entered)
            owner.close()
            assertEquals(if (stage == "cache") 0 else 1, disposed)
        }
    }

    @Test fun distinctOwnersNeverShareResourceOrAuthorization() = runTest {
        var opened = 0; var disposed = 0
        fun owner(account: AccountScope) = TailcatAccountTransport(account, {}, { material(account) },
            { opened++; Handle() }, { "nas" }, { disposed++ })
        val a = owner(scope); val b = owner(scope.copy(userId = "other"))
        assertNotSame(a.use { it }, b.use { it })
        a.close()
        assertNotNull(b.use { it })
        b.close()
        assertEquals(2, opened); assertEquals(2, disposed)
    }
}
