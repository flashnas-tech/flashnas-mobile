package com.hea.cli

import com.hea.cli.common.scope.*
import com.hea.cli.fs.ContentRef
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.RemotePath
import kotlin.test.*

class BackupProgressTest {
    @Test fun scanningAndNetworkRecoveryReportOnlyKnownPendingItems() {
        assertEquals("…", BackupProgress.fromStates(emptyList()).remainingText(true))
        for (state in listOf(TaskState.WAITING_NETWORK, TaskState.QUEUED, TaskState.RUNNING)) {
            val progress = BackupProgress.fromStates(listOf(TaskState.SUCCEEDED, state, TaskState.FAILED, TaskState.CANCELLED))
            assertEquals("≥1", progress.remainingText(true))
            assertEquals("1", progress.remainingText(false))
        }
        assertEquals("0", BackupProgress.fromStates(listOf(TaskState.SUCCEEDED)).remainingText(false))
    }

    private val scope = AccountScope(ServerIdentity("nas"), "dev")
    private fun record(id: String, state: TaskState, source: String = id, revision: String = "r1") = TaskRecord(
        TaskRef(scope, id), TaskRequest(scope, TaskPayload.Backup(BackupKind.PHOTO_BACKUP, "photos", ContentRef(source), revision,
            RemotePath("/spaces/dev/files/backup"), "$source.jpg"), id), state, 0)
    @Test fun waitingFileDoesNotDescribeAnActiveBackup() {
        val rows = listOf(record("active", TaskState.RUNNING), record("waiting", TaskState.WAITING_NETWORK))
        assertFalse(backupWaitingForNetwork(BackupProgress.from(rows).running, true))
        assertTrue(backupWaitingForNetwork(BackupProgress.from(rows.drop(1)).running, true))
        assertFalse(backupWaitingForNetwork(0, false))
    }
    @Test fun repairReplacesPreviousResultButChangedSourceRemainsSeparate() {
        val progress = BackupProgress.from(listOf(record("old", TaskState.SUCCEEDED, "a"),
            record("repair", TaskState.RUNNING, "a"), record("changed", TaskState.QUEUED, "a", "r2"), record("b", TaskState.SUCCEEDED)))
        assertEquals(3, progress.total)
        assertEquals(1, progress.completed)
        assertEquals(1, progress.running)
        assertFalse(progress.finished)
    }
    @Test fun waitingAndFailuresCannotBeReportedAsSuccessfulBackup() {
        val p = BackupProgress.from(listOf(record("a", TaskState.SUCCEEDED), record("b", TaskState.FAILED), record("c", TaskState.WAITING_PERMISSION)))
        assertEquals(1, p.completed); assertEquals(1, p.failed); assertEquals(1, p.waiting); assertFalse(p.finished)
        assertFalse(BackupProgress.from(emptyList()).finished)
    }
}
