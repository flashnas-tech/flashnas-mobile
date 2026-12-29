package com.hea.cli

import com.hea.cli.mobile.task.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PhotoBackupStatusTest {
    private val waiting = PhotoQueueItem(TaskState.WAITING_NETWORK, "wifi_required")
    private val queued = PhotoQueueItem(TaskState.QUEUED)
    private val claimed = PhotoQueueItem(TaskState.RUNNING)
    private val complete = PhotoQueueItem(TaskState.SUCCEEDED)

    private fun status(vararg items: PhotoQueueItem, scanning: Boolean = false, sending: Boolean = false,
        online: Boolean = true, wifiOnly: Boolean = true, wifi: Boolean = false) =
        photoBackupStatus(items.toList(), scanning, sending, online, wifiOnly, wifi)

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
}
