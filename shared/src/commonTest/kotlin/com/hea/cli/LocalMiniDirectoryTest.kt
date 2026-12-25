package com.hea.cli

import com.hea.cli.mobile.miniapp.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class LocalMiniDirectoryTest {
    private fun snapshot(updated: Boolean = true) = MiniDirectorySnapshot(
        MiniAppOrder.defaults, if (updated) mapOf("sync" to MiniLocalVersion("3.0.2", "main", false)) else emptyMap())
    @Test fun firstSnapshotIsCompleteAndReentryDoesNotReadAgain() = runTest {
        val gate = CompletableDeferred<Unit>(); var reads = 0
        val directory = LocalMiniDirectory(this) { reads++; gate.await(); snapshot() }
        directory.select("a"); runCurrent()
        assertNull(directory.state.value.snapshot)
        assertTrue(directory.state.value.loading)
        gate.complete(Unit); advanceUntilIdle()
        assertEquals("3.0.2", directory.state.value.snapshot!!.versions.getValue("sync").version)
        repeat(10) { directory.select("a") }
        advanceUntilIdle(); assertEquals(1, reads)
    }
    @Test fun refreshFailureRetainsRowsAndRetryReflectsInstallChanges() = runTest {
        var failed = false; var updated = false
        val directory = LocalMiniDirectory(this) { if(failed) error("disk"); snapshot(updated) }
        directory.select(null); advanceUntilIdle()
        failed = true; directory.refresh(); advanceUntilIdle()
        assertTrue(directory.state.value.failed)
        assertEquals(MiniAppOrder.defaults, directory.state.value.snapshot!!.order)
        failed = false; updated = true; directory.refresh(); advanceUntilIdle()
        assertFalse(directory.state.value.failed)
        assertEquals("3.0.2", directory.state.value.snapshot!!.versions.getValue("sync").version)
    }
    @Test fun switchRejectsOldNonCancellableReadAndNeverUsesOldOrder() = runTest {
        val old = CompletableDeferred<Unit>()
        val directory = LocalMiniDirectory(this) { session ->
            if(session == "a") withContext(NonCancellable) { old.await() }
            snapshot().copy(order=listOf(session ?: "none"))
        }
        directory.select("a"); runCurrent()
        directory.select("b"); assertNull(directory.state.value.snapshot); runCurrent()
        assertEquals(listOf("b"), directory.state.value.snapshot!!.order)
        old.complete(Unit); advanceUntilIdle()
        assertEquals("b", directory.state.value.session)
        assertEquals(listOf("b"), directory.state.value.snapshot!!.order)
    }
    @Test fun initialFailureIsNotAnEmptySuccess() = runTest {
        val directory = LocalMiniDirectory(this) { error("disk") }
        directory.select(null); advanceUntilIdle()
        assertTrue(directory.state.value.failed); assertFalse(directory.state.value.loading)
        assertNull(directory.state.value.snapshot)
    }
}
