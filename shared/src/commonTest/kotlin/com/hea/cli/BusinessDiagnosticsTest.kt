package com.hea.cli

import com.hea.cli.common.logging.*
import com.hea.cli.mobile.client.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class BusinessDiagnosticsTest {
    @Test fun compactSuccessDoesNotDropExceptionsOrCancellation() = runTest {
        val events = mutableListOf<LogEvent>()
        val logger = Logger("test", LogSink { events += it })
        assertFailsWith<IllegalStateException> {
            businessOutcome<Unit>(logger,"task.enqueue",compactSuccess=true) { error("private-message") }
        }
        assertEquals(listOf("task.enqueue.failed"),events.map {it.event})
        assertFalse(events.toString().contains("private-message"))
        events.clear()
        assertFailsWith<CancellationException> {
            businessOutcome<Unit>(logger,"task.enqueue",compactSuccess=true) { throw CancellationException("private-message") }
        }
        assertEquals(listOf("task.enqueue.cancelled"),events.map {it.event})
    }
    @Test fun outcomeAndCancellationPreserveStageWithoutExceptionText() = runTest {
        val events = mutableListOf<LogEvent>()
        val logger = Logger("test", LogSink { events += it })
        val result = businessOutcome(logger, "backup.settings") {
            it.stage("schedule")
            Outcome.Failure(ProtocolFailure.PermissionDenied)
        }
        assertIs<Outcome.Failure>(result)
        assertEquals("backup.settings.failed", events.last().event)
        assertEquals("schedule", events.last().fields["stage"])
        assertEquals("permission_denied", events.last().fields["code"])
        assertEquals(1, events.map { it.fields["operationId"] }.toSet().size)
        events.clear()
        assertFailsWith<CancellationException> {
            businessOutcome<Unit>(logger, "backup.scan") { throw CancellationException("private-path") }
        }
        assertEquals("backup.scan.cancelled", events.last().event)
        assertFalse(events.toString().contains("private-path"))
        assertFalse(events.any { it.event.endsWith("completed") })
    }

    @Test fun feedbackRetainsBusinessFactsAndRejectsContent() {
        val row = fields("event" to "task.attempt.persisted", "fields" to fields(
            "taskId" to "task-1", "scanId" to "scan-1", "operationId" to "op-1",
            "phase" to "SYNCING", "stage" to "mapping", "queued" to "12", "skipped" to "8",
            "attempt" to "2", "nextAttemptAt" to "1234", "state" to "RETRY_SCHEDULED",
            "path" to "/private/pictures", "album" to "private-album", "message" to "private-message"))
        val exported = feedbackLogRecord(row.toString())!!
        for (key in listOf("taskId", "scanId", "operationId", "phase", "stage", "queued", "skipped", "attempt", "nextAttemptAt", "state"))
            assertEquals(row.obj("fields")[key], exported.obj("fields")[key])
        assertFalse(exported.toString().contains("private-"))
        assertFalse(exported.toString().contains("/private"))
    }

    @Test fun feedbackBudgetLinksTaskFailureToItsScan() {
        fun row(n: Int, event: String, level: String, data: JsonObject) = fields(
            "timestamp" to n.toString().padStart(6, '0'), "event" to event, "level" to level, "fields" to data).toString()
        val rows = listOf(
            row(0, "backup.scan.started", "INFO", fields("scanId" to "scan-a")),
            row(1, "backup.scan.task_registered", "INFO", fields("scanId" to "scan-a", "taskId" to "task-a")),
            row(2, "transfer.upload.failed", "WARN", fields("taskId" to "task-a", "operationId" to "op-a", "stage" to "mapping")),
        ) + (3..90).map { row(it, "task.enqueued", "INFO", fields("taskId" to "noise-$it")) }
        val exported = feedbackDiagnosticRecords(rows, 2000)
        assertTrue(exported.any { it.text("event") == "backup.scan.started" })
        assertTrue(exported.any { it.text("event") == "backup.scan.task_registered" })
        assertTrue(exported.any { it.text("event") == "transfer.upload.failed" })
        assertTrue(JsonArray(exported).toString().encodeToByteArray().size <= 2000)
    }
}
