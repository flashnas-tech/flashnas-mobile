package com.hea.cli.mobile.ui

import com.hea.cli.mobile.client.SyncRemovalPhase
import com.hea.cli.mobile.testhost.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class SyncRemovalResultTest {
    @Test fun onlyCompletedReportsSuccess() {
        for (permanent in listOf(true, false)) {
            val labels = SyncRemovalPhase.entries.associateWith { removalResultText(it, permanent) }
            assertEquals(labels.size, labels.values.toSet().size)
            assertEquals(R.string.mobile_completed, labels.getValue(SyncRemovalPhase.COMPLETED))
            assertEquals(R.string.mobile_sync_remove_accepted, labels.getValue(SyncRemovalPhase.ACCEPTED))
            assertEquals(R.string.mobile_sync_remove_unknown, labels.getValue(SyncRemovalPhase.UNKNOWN))
            assertEquals(R.string.mobile_sync_remove_partial, labels.getValue(SyncRemovalPhase.PARTIAL))
            assertEquals(R.string.mobile_sync_remove_changed, labels.getValue(SyncRemovalPhase.CHANGED))
            assertEquals(R.string.mobile_sync_remove_stop_failed, labels.getValue(SyncRemovalPhase.STOP_FAILED))
            assertNotEquals(R.string.mobile_file_removal_uncertain, labels.getValue(SyncRemovalPhase.UNKNOWN))
        }
    }

    @Test fun failureAfterStopNamesTheOriginalOperation() {
        assertEquals(R.string.mobile_sync_remove_trash_failed, removalResultText(SyncRemovalPhase.DELETE_FAILED, false))
        assertEquals(R.string.mobile_sync_remove_delete_failed, removalResultText(SyncRemovalPhase.DELETE_FAILED, true))
    }
}
