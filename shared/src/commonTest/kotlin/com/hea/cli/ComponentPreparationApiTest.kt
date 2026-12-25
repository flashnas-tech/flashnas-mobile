package com.hea.cli

import com.hea.cli.common.routing.ReplaySafety
import com.hea.cli.mobile.client.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class ComponentPreparationApiTest {
    private val target = NasUpdateTarget.Component("syncthing")
    private val request = fields("scope" to "component", "componentId" to "syncthing")
    private fun acceptance(state: String = "accepted", operation: String? = "op-1") = fields(
        "deviceId" to "nas", "state" to state, "operationId" to operation, "restart" to "none")
    private fun progress() = fields("componentIndex" to 1, "componentCount" to 2,
        "componentId" to "syncthing", "version" to "2.1.7",
        "transfer" to fields("stage" to "downloading", "completedBytes" to 20, "totalBytes" to 100))
    private fun status(phase: String = "preparing", operation: String? = "op-1", cancel: Boolean = true) = fields(
        "phase" to phase, "operationId" to operation, "request" to request, "canCancel" to cancel,
        "component" to progress())
    private fun changed(row: JsonObject, key: String, value: JsonElement) = JsonObject(row + (key to value))

    @Test fun componentPreparationUsesCapturedTransportAndOnlyTrustedSelection() = runTest {
        val calls = mutableListOf<Triple<String, JsonObject, ReplaySafety>>()
        val api = ServerUpdatesApi("nas") { method, params, replay ->
            calls += Triple(method, params, replay)
            when(method) {
                "mgmt.updates.check" -> fields("deviceId" to "nas", "request" to params,
                    "assignment" to "test", "restart" to "none", "reason" to "ready", "items" to JsonArray(listOf(
                        fields("componentId" to "syncthing", "installedVersion" to null,
                            "targetVersion" to "2.1.7", "sizeBytes" to 100))))
                "mgmt.updates.apply" -> acceptance()
                "mgmt.updates.status" -> status()
                else -> fields("state" to "requested")
            }
        }
        val check = api.checkComponent("syncthing")
        assertEquals("syncthing", check.requiredComponentId); assertNull(check.miniAppReleaseId)
        assertEquals(NasRestartScope.NONE, check.restart)
        val accepted = api.applyComponent("syncthing")
        assertEquals("op-1", accepted.operationId); assertEquals(NasUpdateAcceptance.ACCEPTED, accepted.state)
        val observed = api.status(accepted.operationId, target)
        assertEquals(NasUpdatePhase.PREPARING, observed.phase); assertTrue(observed.canCancel)
        assertEquals(20L, observed.component?.completedBytes)
        assertEquals(NasCancelState.REQUESTED, api.cancel(requireNotNull(accepted.operationId)))
        assertEquals(listOf(
            Triple("mgmt.updates.check", request, ReplaySafety.READ_ONLY),
            Triple("mgmt.updates.apply", request, ReplaySafety.NON_REPLAYABLE),
            Triple("mgmt.updates.status", fields(), ReplaySafety.READ_ONLY),
            Triple("mgmt.updates.cancel", fields("operationId" to "op-1"), ReplaySafety.NON_REPLAYABLE)), calls)
    }

    @Test fun acceptedAndAlreadyRunningNeedIdentityAndUpToDateHasNoTask() = runTest {
        for(state in listOf("accepted", "alreadyRunning")) {
            val row = acceptance(state)
            assertEquals("op-1", ServerUpdatesApi("nas") { _,_,_ -> row }.applyComponent("syncthing").operationId)
            assertFailsWith<ClientException> { ServerUpdatesApi("nas") { _,_,_ -> acceptance(state, null) }.applyComponent("syncthing") }
        }
        assertNull(ServerUpdatesApi("nas") { _,_,_ -> acceptance("upToDate", null) }.applyComponent("syncthing").operationId)
        for(row in listOf(acceptance("upToDate"), acceptance(operation="../op"),
            changed(acceptance(), "deviceId", JsonPrimitive("another-nas")))) {
            assertFailsWith<ClientException> { ServerUpdatesApi("nas") { _,_,_ -> row }.applyComponent("syncthing") }
        }
    }

    @Test fun eachPhaseRetainsMeaningAndServerRestartIdleIsNotCompletion() = runTest {
        for(phase in NasUpdatePhase.entries.filter { it != NasUpdatePhase.IDLE }) {
            val row = status(phase.wire, cancel=phase==NasUpdatePhase.PREPARING)
            assertEquals(phase, ServerUpdatesApi("nas") { _,_,_ -> row }.status("op-1", target).phase)
        }
        val idle = fields("phase" to "idle", "operationId" to null, "request" to null,
            "canCancel" to false, "component" to null)
        val observed = ServerUpdatesApi("nas") { _,_,_ -> idle }.status("op-1", target)
        assertEquals(NasUpdatePhase.IDLE, observed.phase); assertNull(observed.operationId)
        val upToDate = changed(status("completed", null, false), "component", JsonNull)
        assertEquals(NasUpdatePhase.COMPLETED, ServerUpdatesApi("nas") { _,_,_ -> upToDate }.status().phase)
    }

    @Test fun wrongTargetOrNewOperationCannotBeAttachedToTheOldPage() = runTest {
        for(row in listOf(status(operation="op-2"), changed(status(), "request",
            fields("scope" to "component", "componentId" to "ngrok")))) {
            assertEquals("identity_mismatch", assertFailsWith<ClientException> {
                ServerUpdatesApi("nas") { _,_,_ -> row }.status("op-1", target)
            }.code)
        }
        val wrong = fields("deviceId" to "nas", "request" to fields("scope" to "component", "componentId" to "ngrok"))
        assertEquals("identity_mismatch", assertFailsWith<ClientException> {
            ServerUpdatesApi("nas") { _,_,_ -> wrong }.checkComponent("syncthing")
        }.code)
    }

    @Test fun malformedPhaseProgressAndCancelableTerminalStatesAreRejected() = runTest {
        val transfer = fields("stage" to "downloading", "completedBytes" to 101, "totalBytes" to 100)
        val bad = listOf(changed(status(), "phase", JsonPrimitive("success")),
            status("completed"), status(operation=null), changed(status(), "request", JsonNull),
            changed(status(), "request", fields("scope" to "component", "componentId" to "syncthing", "url" to "arbitrary")),
            changed(status(), "component", changed(progress(), "componentIndex", JsonPrimitive(0))),
            changed(status(), "component", changed(progress(), "componentCount", JsonPrimitive(0))),
            changed(status(), "component", changed(progress(), "transfer", transfer)),
            changed(status(), "component", changed(progress(), "transfer", fields("stage" to "done", "completedBytes" to 0, "totalBytes" to 1))))
        for(row in bad) assertFailsWith<ClientException> { ServerUpdatesApi("nas") { _,_,_ -> row }.status() }
    }

    @Test fun cancellationAcknowledgementsAreNotInstallOrCancelCompletion() = runTest {
        for(outcome in NasCancelState.entries) {
            val api = ServerUpdatesApi("nas") { method, params, replay ->
                assertEquals("mgmt.updates.cancel", method)
                assertEquals(fields("operationId" to "old-operation"), params)
                assertEquals(ReplaySafety.NON_REPLAYABLE, replay)
                fields("state" to outcome.wire)
            }
            assertEquals(outcome, api.cancel("old-operation"))
        }
        assertFailsWith<ClientException> { ServerUpdatesApi("nas") { _,_,_ -> fields("state" to "cancelled") }.cancel("op") }
    }

    @Test fun lostResponsesSessionCloseAndCoroutineCancellationNeverReplay() = runTest {
        for(error in listOf(ClientException("unavailable"), ClientException("session_closed"), CancellationException("page closed"))) {
            for(cancel in listOf(false, true)) {
                var calls=0
                val api = ServerUpdatesApi("nas") { _,_,_ -> calls++; throw error }
                val caught = try { if(cancel) api.cancel("op-1") else api.applyComponent("syncthing"); null } catch(e:Exception) {e}
                assertSame(error, caught); assertEquals(1, calls)
            }
        }
    }

    @Test fun invalidComponentOrOperationDoesNotSendAnyRequest() = runTest {
        val api = ServerUpdatesApi("nas") { _,_,_ -> kotlin.test.fail("must not call transport") }
        for(id in listOf("", "..", ".", "../sync", "https://arbitrary", "has space")) {
            assertFailsWith<ClientException> { api.checkComponent(id) }
            assertFailsWith<ClientException> { api.applyComponent(id) }
            assertFailsWith<ClientException> { api.cancel(id) }
        }
    }
}
