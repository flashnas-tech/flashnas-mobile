package com.hea.cli

import com.hea.cli.common.logging.*
import com.hea.cli.mobile.client.*
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*
import kotlin.test.*

class RequestDiagnosticsTest {
    @Test fun requestLifecyclePreservesCorrelationAndFiltersSecretsOnExport() {
        val events=mutableListOf<LogEvent>()
        val logger=Logger("mobile.cloud",LogSink {events+=it})
        val trace=RequestDiagnostics(logger,"request-1","catalog.getMiniApp","cloud",mapOf("channel" to "main","miniAppId" to "access"))
        trace.started();trace.received(200);trace.failed(ClientException("feedback_cloud_failed","NOT_FOUND"))
        assertEquals(listOf("request.started","request.received","request.failed"),events.map {it.event})
        for(event in events) {
            assertEquals("request-1",event.fields["requestId"])
            assertEquals("main",event.fields["channel"])
            val row=fields("event" to event.event,"level" to event.level.name,"fields" to JsonObject((event.fields+mapOf("password" to "private-password","body" to "private-body")).mapValues {JsonPrimitive(it.value)}))
            val exported=feedbackLogRecord(row.toString())!!
            assertEquals("request-1",exported.obj("fields").text("requestId"))
            assertEquals("main",exported.obj("fields").text("channel"))
            assertFalse(exported.toString().contains("private-"))
        }
        assertEquals("NOT_FOUND",events.last().fields["code"])
        assertNotNull(events.last().fields["durationMs"]?.toLongOrNull())
    }
    @Test fun cancellationAndMalformedMessagesDoNotBecomeBusinessFailuresOrLeak() {
        val events=mutableListOf<LogEvent>()
        val logger=Logger("mobile.nas",LogSink {events+=it})
        RequestDiagnostics(logger,"cancel-1","mgmt.modules.list","nas").failed(CancellationException("private-token"))
        assertEquals("request.cancelled",events.single().event)
        assertEquals(LogLevel.INFO,events.single().level)
        assertFalse(events.toString().contains("private-token"))
        assertEquals("unknown_error",diagnosticCode("Bearer private-token"))
        val row=feedbackLogRecord(fields("event" to "request.completed","fields" to fields("method" to "mgmt.modules.list")).toString())!!
        assertEquals("mgmt.modules.list",row.obj("fields").text("method"))
    }
    @Test fun feedbackBudgetKeepsFailureRequestContextBeforeUnrelatedNoise() {
        fun row(n:Int,event:String,level:String,id:String)=fields("timestamp" to n.toString().padStart(6,'0'),"event" to event,"level" to level,"fields" to fields("requestId" to id,"method" to "catalog.getMiniApp","channel" to "main")).toString()
        val lines=listOf(row(0,"request.started","INFO","failed-1"),row(1,"request.failed","WARN","failed-1"))+(2..80).map {row(it,"request.completed","INFO","noise-$it")}
        val records=feedbackDiagnosticRecords(lines,1500)
        assertTrue(records.any {it.text("event")=="request.started" && it.obj("fields").text("requestId")=="failed-1"})
        assertTrue(records.any {it.text("event")=="request.failed"})
        assertTrue(JsonArray(records).toString().encodeToByteArray().size<=1500)
    }
}
