package com.hea.cli

import com.hea.cli.common.scope.*
import com.hea.cli.protocol.common.UserIdentity
import com.hea.cli.mobile.client.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class SavedComputerDirectoryTest {
    private fun computer(device: String) = ServerIdentity(device).let { server ->
        KnownComputer(ServerRecord(server, null, "Same name"), listOf("alice", "bob").map {
            AccountRecord(AccountScope(server, it), UserIdentity(it, it))
        })
    }

    @Test fun directoryLoadsWithoutSessionAndPreservesRowsOnReadFailure() = runTest {
        var rows = listOf(computer("mac"), computer("windows"))
        var fail = false
        val directory = SavedComputerDirectory(this, { if (fail) error("unreadable"); rows }, { emptyMap() })
        directory.refresh(); advanceUntilIdle()
        assertEquals(rows, directory.state.value.computers)
        assertTrue(directory.state.value.loaded)
        fail = true
        directory.refresh(); advanceUntilIdle()
        assertTrue(directory.state.value.failed)
        assertFalse(directory.state.value.loading)
        assertEquals(4, directory.state.value.computers.sumOf { it.accounts.size })
        fail = false
        rows = rows.take(1)
        directory.refresh(); advanceUntilIdle()
        assertFalse(directory.state.value.failed)
        assertEquals(rows, directory.state.value.computers)
    }

    @Test fun missingNicknameDoesNotHideDirectoryAndRemovedAccountLabelsAreDropped() = runTest {
        val mac = computer("mac")
        val windows = computer("windows")
        var rows = listOf(mac, windows)
        var failLabels = false
        val labels = rows.flatMap { it.accounts }.associate { it.scope to ClientAccountPresentation(nickname = "Nick") }
        val directory = SavedComputerDirectory(this, { rows }, { if (failLabels) error("metadata"); labels })
        directory.refresh(); advanceUntilIdle()
        failLabels = true; rows = listOf(mac)
        directory.refresh(); advanceUntilIdle()
        assertEquals(rows, directory.state.value.computers)
        assertEquals(mac.accounts.map { it.scope }.toSet(), directory.state.value.presentations.keys)
        assertFalse(directory.state.value.failed)
        val cold = SavedComputerDirectory(this, { rows }, { error("metadata") })
        cold.refresh(); advanceUntilIdle()
        assertEquals(rows, cold.state.value.computers)
        assertTrue(cold.state.value.loaded)
    }

    @Test fun refreshDuringReadGetsLatestSnapshotWithoutParallelReads() = runTest {
        val barrier = CompletableDeferred<Unit>()
        var rows = listOf(computer("mac"))
        var calls = 0
        val directory = SavedComputerDirectory(this, {
            calls++
            val snapshot = rows
            if (calls == 1) barrier.await()
            snapshot
        }, { emptyMap() })
        directory.refresh(); runCurrent()
        rows = rows + computer("windows")
        repeat(4) { directory.refresh() }
        assertEquals(1, calls)
        barrier.complete(Unit); advanceUntilIdle()
        assertEquals(2, calls)
        assertEquals(rows, directory.state.value.computers)
    }

    @Test fun ownerCancellationRejectsEvenNonCooperativeLateRead() = runTest {
        val owner = CoroutineScope(coroutineContext + Job())
        val barrier = CompletableDeferred<Unit>()
        val directory = SavedComputerDirectory(owner, {
            withContext(NonCancellable) { barrier.await() }
            listOf(computer("mac"))
        }, { emptyMap() })
        directory.refresh(); runCurrent()
        owner.cancel(); barrier.complete(Unit); advanceUntilIdle()
        assertFalse(directory.state.value.loaded)
        assertFalse(directory.state.value.loading)
        assertTrue(directory.state.value.computers.isEmpty())
    }
}
