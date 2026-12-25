package com.hea.cli.mobile.ui

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.mobile.task.TaskPayload
import com.hea.cli.mobile.task.TaskRecord
import com.hea.cli.mobile.task.TaskRef
import com.hea.cli.mobile.task.TaskRequest
import com.hea.cli.mobile.task.TaskState
import com.hea.cli.mobile.testhost.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskCancellationTest {
    private val scope = AccountScope(ServerIdentity("test-nas"), "test-user")

    private fun task(id: String, state: TaskState) = TaskRecord(
        TaskRef(scope, id), TaskRequest(scope, TaskPayload.RemoteDownload(id), id), state, revision = 1,
    )

    @Test fun cancellationUsesExplicitActionsEvenWhenTheTitleUsesSingularGrammar() {
        assertEquals(R.string.mobile_task_cancel_action, taskActionLabel("cancel"))
        assertNotEquals(R.string.mobile_cancel, taskActionLabel("cancel"))
        for (count in listOf(2, 5, 11, 14, 21, 22, 101)) {
            assertEquals(R.string.mobile_tasks_cancel_action, taskActionLabel("cancel", count))
        }
    }

    @Test fun selectionCountsOnlyCancellableTasksAndTracksCompletion() {
        val running = task("running", TaskState.RUNNING)
        val paused = task("paused", TaskState.PAUSED)
        val history = listOf(task("done", TaskState.SUCCEEDED), task("cancelled", TaskState.CANCELLED))
        val both = tasksForAction(history + running + paused, "cancel")
        assertEquals(listOf(running, paused), both)
        assertEquals(R.string.mobile_tasks_cancel_action, taskActionLabel("cancel", both.size))
        val one = tasksForAction(history + running.copy(state = TaskState.SUCCEEDED) + paused, "cancel")
        assertEquals(listOf(paused), one)
        assertEquals(R.string.mobile_task_cancel_action, taskActionLabel("cancel", one.size))
        assertTrue(tasksForAction(history, "cancel").isEmpty())
        assertTrue(tasksForAction(emptyList(), "cancel").isEmpty())
    }

    @Test fun otherControlsKeepTheirOwnLabelsAndEligibility() {
        val running = task("running", TaskState.RUNNING)
        val paused = task("paused", TaskState.PAUSED)
        val failed = task("failed", TaskState.FAILED)
        val selection = listOf(running, paused, failed)
        assertEquals(listOf(running), tasksForAction(selection, "pause"))
        assertEquals(listOf(paused), tasksForAction(selection, "resume"))
        assertEquals(listOf(failed), tasksForAction(selection, "retry"))
        assertEquals(selection, tasksForAction(selection, "cancel"))
        assertEquals(R.string.mobile_pause, taskActionLabel("pause"))
        assertEquals(R.string.mobile_resume, taskActionLabel("resume"))
        assertEquals(R.string.mobile_retry, taskActionLabel("retry"))
    }
}
