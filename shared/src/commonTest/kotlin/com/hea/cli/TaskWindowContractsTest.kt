package com.hea.cli

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.RemotePath
import kotlin.test.Test
import kotlin.test.assertEquals

class TaskWindowContractsTest {
    @Test
    fun executionWindowYieldDoesNotConsumeBusinessRetryBudget() {
        val scope = AccountScope(ServerIdentity("device"), "user")
        val record = TaskRecord(
            ref = TaskRef(scope, "task"),
            request = TaskRequest(
                scope = scope,
                payload = TaskPayload.Upload(
                    source = com.hea.cli.common.content.LocalContentRef("content"),
                    destination = RemotePath("/backup"),
                    fileName = "photo.jpg",
                ),
                idempotencyKey = "idempotency",
            ),
            state = TaskState.RUNNING,
            revision = 4,
            attempts = 1,
            checkpoint = TaskCheckpoint(128, transferId = "transfer"),
        )

        val yielded = record.yieldExecutionWindow("execution_timeout")
        assertEquals(TaskState.RETRY_SCHEDULED, yielded.state)
        assertEquals(0, yielded.attempts)
        assertEquals(null, yielded.nextAttemptAtEpochMillis)
        assertEquals(128, yielded.checkpoint?.completedBytes)
        assertEquals("execution_timeout", yielded.failureCode)
    }
}
