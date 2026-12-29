package com.hea.cli

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.mobile.task.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PhotoBackupStatusTest {
    private val waiting = PhotoQueueItem(TaskState.WAITING_NETWORK, "wifi_required")
    private val queued = PhotoQueueItem(TaskState.QUEUED)
    private val claimed = PhotoQueueItem(TaskState.RUNNING)
    private val complete = PhotoQueueItem(TaskState.SUCCEEDED)

    private fun status(vararg items: PhotoQueueItem, scanning: Boolean = false, sending: Boolean = false,
        online: Boolean = true, wifiOnly: Boolean = true, wifi: Boolean = false, phase: TaskPhase? = null) =
        photoBackupStatus(items.toList(), scanning, sending, online, wifiOnly, wifi, phase)

    @Test fun waitingAcrossTagsWinsOverScanHistoryAndFreshlyQueuedFiles() {
        assertEquals(PhotoBackupStatus.WAITING_WIFI, status(waiting, queued, complete, scanning = true))
        assertEquals(PhotoBackupStatus.WAITING_WIFI, status(queued, scanning = true))
        assertEquals(PhotoBackupStatus.OFFLINE, status(waiting, queued, scanning = true, online = false))
        assertEquals(PhotoBackupStatus.OFFLINE, status(waiting, online = false, wifiOnly = false))
    }

    @Test fun onlyLiveFileWritesTakePrecedence() {
        assertEquals(PhotoBackupStatus.TRANSFERRING, status(waiting, claimed, scanning = true, sending = true))
        assertEquals(PhotoBackupStatus.WAITING_WIFI, status(waiting, claimed, scanning = true))
        assertEquals(PhotoBackupStatus.QUEUED, status(claimed, wifi = true))
    }

    @Test fun oldWaitMustBeReevaluatedBeforeReportingTransferOrCompletion() {
        assertEquals(PhotoBackupStatus.QUEUED, status(waiting, scanning = true, wifiOnly = false))
        assertEquals(PhotoBackupStatus.QUEUED, status(waiting, wifi = true))
        assertEquals(PhotoBackupStatus.QUEUED, status(queued, wifiOnly = false))
        assertEquals(PhotoBackupStatus.QUEUED, status(PhotoQueueItem(TaskState.WAITING_NETWORK, "charging_required"), wifi = true))
        assertEquals(PhotoBackupStatus.QUEUED, status(queued, PhotoQueueItem(TaskState.WAITING_NETWORK), wifi = true))
    }

    @Test fun scanningAndHistoryAreNotActiveTransfers() {
        assertNull(status())
        assertNull(status(PhotoQueueItem(TaskState.CANCELLED)))
        assertEquals(PhotoBackupStatus.CHECKING, status(scanning = true))
        assertEquals(PhotoBackupStatus.CHECKING, status(complete, scanning = true))
        assertEquals(PhotoBackupStatus.FINISHED, status(complete))
        assertEquals(PhotoBackupStatus.PAUSED, status(PhotoQueueItem(TaskState.PAUSED), online = false))
        assertEquals(PhotoBackupStatus.PERMISSION, status(PhotoQueueItem(TaskState.WAITING_PERMISSION), scanning = true))
        assertEquals(PhotoBackupStatus.LOGIN, status(PhotoQueueItem(TaskState.WAITING_AUTHENTICATION)))
        assertEquals(PhotoBackupStatus.FAILED, status(PhotoQueueItem(TaskState.FAILED)))
    }

    @Test fun networkWaitIsDistinctFromAnUnreachableServer() {
        assertEquals(PhotoBackupStatus.WAITING_NETWORK, status(PhotoQueueItem(TaskState.WAITING_NETWORK), wifi = true))
        assertEquals(PhotoBackupStatus.CONNECTION_FAILED, status(PhotoQueueItem(TaskState.RETRY_SCHEDULED, "core_transport_failed"), wifi = true))
        assertEquals(PhotoBackupStatus.CONNECTION_FAILED, status(PhotoQueueItem(TaskState.FAILED, "backup_root_unavailable"), wifiOnly = false))
        assertEquals(PhotoBackupStatus.QUEUED, status(queued, PhotoQueueItem(TaskState.RETRY_SCHEDULED, "core_transport_failed"), wifi = true))
    }

    @Test fun livePreparationAndCheckingAreDistinctFromWaitingAndWriting() {
        assertEquals(PhotoBackupStatus.QUEUED, status(queued, wifi = true))
        for (phase in listOf(TaskPhase.READING, TaskPhase.EXTRACTING))
            assertEquals(PhotoBackupStatus.PREPARING, status(queued, claimed, wifi = true, scanning = true, phase = phase))
        for (phase in listOf(TaskPhase.SYNCING, TaskPhase.TRANSFERRING)) {
            assertEquals(PhotoBackupStatus.VERIFYING, status(queued, claimed, wifi = true, scanning = true, phase = phase))
            assertEquals(PhotoBackupStatus.VERIFYING, status(wifiOnly = false, phase = phase))
            assertEquals(PhotoBackupStatus.TRANSFERRING, status(claimed, sending = true, wifi = true, phase = phase))
            assertEquals(PhotoBackupStatus.WAITING_WIFI, status(waiting, claimed, phase = phase))
            assertEquals(PhotoBackupStatus.OFFLINE, status(claimed, online = false, phase = phase))
        }
    }

    @Test fun livePhasesAreScopedAndCleanedAfterCancellationAndLateCallbacks() = runTest {
        val a = AccountScope(ServerIdentity("nas-a"), "one")
        val b = AccountScope(ServerIdentity("nas-a"), "two")
        val work = PhotoBackupWork()
        val ready = CompletableDeferred<Unit>()
        val blocked = launch {
            work.track(TaskRef(a, "1")) { phase ->
                phase(TaskPhase.SYNCING)
                ready.complete(Unit)
                kotlinx.coroutines.awaitCancellation()
            }
        }
        ready.await()
        assertNull(work.observe(b).first())
        work.track(TaskRef(a, "2")) { phase ->
            assertEquals(TaskPhase.SYNCING, work.observe(a).first())
            blocked.cancelAndJoin()
            assertEquals(TaskPhase.READING, work.observe(a).first())
            work.clear(a)
            phase(TaskPhase.EXTRACTING)
            assertNull(work.observe(a).first())
        }
        assertNull(work.observe(a).first())
    }
}
