package com.hea.cli

import com.hea.cli.mobile.client.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class FileBatchOperationsTest {
    @Test fun entitlementRefusalIsDefiniteAndStopsTheRestOfTheBatch() = runTest {
        for (reason in listOf("entitlement_required", "entitlement_verification_required")) {
            val sent = mutableListOf<String>()
            val result = FileBatchOperations.execute(listOf("a", "b"), { true }) {
                sent += it
                throw ClientException(reason)
            }
            assertEquals(listOf("a"), sent)
            assertEquals(listOf("failed", "pending"), result.items.map { it.status })
            assertEquals(reason, result.items.first().code)
        }
    }

    @Test fun explicitFailureContinuesAndDuplicateSelectionRunsOnce() = runTest {
        val sent=mutableListOf<String>()
        val result=FileBatchOperations.execute(listOf("a","b","a","c"), {true}) {
            sent+=it
            if(it=="b") throw ClientException("permission_denied")
            "destination/$it"
        }
        assertEquals(listOf("a","b","c"),sent)
        assertEquals(listOf("success","failed","success"),result.items.map {it.status})
        assertEquals("destination/c",result.items.last().result)
    }
    @Test fun unknownTransportAndAuthenticationStopWithoutReplay() = runTest {
        for(code in listOf("unavailable","unauthenticated","invalid_response","mutation_uncertain","internal","operation_pending","session_closed","file_batch_not_started")) {
            val sent=mutableListOf<String>()
            val result=FileBatchOperations.execute(listOf("a","b","c"),{true}) {
                sent+=it
                if(it=="b") throw ClientException(code)
                ""
            }
            assertEquals(listOf("a","b"),sent,code)
            assertEquals(listOf("success","uncertain","pending"),result.items.map {it.status},code)
        }
    }
    @Test fun changedSessionCannotSendRemainingItems() = runTest {
        var session=true;val sent=mutableListOf<String>()
        val result=FileBatchOperations.execute(listOf("a","b"),{session}) {sent+=it;session=false;""}
        assertEquals(listOf("a"),sent)
        assertEquals(listOf("success","pending"),result.items.map {it.status})
    }
    @Test fun explicitUnsentAdmissionAfterWaitingStopsWithoutLosingEarlierSuccess() = runTest {
        val waiting = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val sent = mutableListOf<String>()
        val result = async {
            FileBatchOperations.execute(listOf("a","b","c"), {true}) {
                if (it == "b") {
                    waiting.complete(Unit)
                    release.await()
                    throw FileBatchNotStarted("session_closed")
                }
                sent += it
                "destination/$it"
            }
        }
        waiting.await()
        assertEquals(listOf("a"), sent)
        release.complete(Unit)
        val completed = result.await()
        assertEquals(listOf("a"), sent)
        assertEquals(listOf("success","pending","pending"), completed.items.map {it.status})
        assertEquals("destination/a", completed.items[0].result)
        assertEquals("session_closed", completed.items[1].code)
        assertTrue(completed.items[2].code.isEmpty())
    }
    @Test fun cancelledJobTakesPriorityOverAnUnsentAdmissionSignal() = runTest {
        val waiting = CompletableDeferred<Unit>()
        val invoked = mutableListOf<String>()
        var returned = false
        val job = launch {
            FileBatchOperations.execute(listOf("a","b","c"), {true}) {
                invoked += it
                if (it == "b") {
                    waiting.complete(Unit)
                    try { awaitCancellation() } finally { throw FileBatchNotStarted("session_closed") }
                }
                ""
            }
            returned = true
        }
        waiting.await()
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
        assertFalse(returned)
        assertEquals(listOf("a","b"), invoked)
    }
    @Test fun cancellationIsNotAnOrdinaryFailure() = runTest {
        val sent=mutableListOf<String>()
        assertFailsWith<CancellationException> {
            FileBatchOperations.execute(listOf("a","b"),{true}) {sent+=it;throw CancellationException()}
        }
        assertEquals(listOf("a"),sent)
    }
    @Test fun explicitSkipConflictsDoesNotReissueTheMutation() = runTest {
        val sent=mutableListOf<String>()
        val result=FileBatchOperations.execute(listOf("a","b"),{true},skipConflicts=true) {
            sent+=it;if(it=="a")throw ClientException("already_exists");""
        }
        assertEquals(listOf("a","b"),sent)
        assertEquals(listOf("skipped","success"),result.items.map {it.status})
    }
    @Test fun unknownExceptionsConservativelyStopAndEmptySelectionDoesNothing() = runTest {
        val result=FileBatchOperations.execute(listOf("a","b"),{true}) {error("no stable code")}
        assertEquals(listOf("uncertain","pending"),result.items.map {it.status})
        assertTrue(FileBatchOperations.execute(emptyList(),{true}) {error("must not run")}.items.isEmpty())
    }
}
