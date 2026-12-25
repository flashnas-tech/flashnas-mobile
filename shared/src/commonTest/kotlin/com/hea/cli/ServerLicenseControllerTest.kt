package com.hea.cli

import com.hea.cli.mobile.client.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class ServerLicenseControllerTest {
    private fun status() = fields("deviceId" to "nas", "verification" to "verified", "canUseNasBusiness" to false,
        "status" to null, "observedAt" to 1L)
    private fun result(state: String) = fields("operationId" to "op-1", "state" to state, "cloudError" to null, "status" to status())

    @Test fun lostWriteQueriesOriginalIdAndNeverAutomaticallyReplaysCode() = runTest {
        val calls = mutableListOf<Pair<String, JsonObject>>()
        var ids = 0
        val owner = ServerLicenseController(ServerLicensingApi("nas") { method, params, _ ->
            calls += method to params
            when (method) {
                "licensing.activate" -> throw ClientException("unavailable")
                "licensing.operation" -> result("applied")
                else -> status()
            }
        }, true, { "op-${++ids}" })
        owner.load()
        assertFailsWith<ClientException> { owner.submit("private-code") }
        assertTrue(owner.awaitingResult)
        owner.refresh()
        assertEquals(1, ids)
        assertEquals(listOf("licensing.status", "licensing.activate", "licensing.operation"), calls.map { it.first })
        assertEquals(fields("operationId" to "op-1"), calls.last().second)
        assertFalse(owner.awaitingResult)
        assertEquals(ClientLicenseOperationState.APPLIED, owner.operation?.state)
    }

    @Test fun needsInputReusesOriginalOperationAndRevision() = runTest {
        val writes = mutableListOf<JsonObject>()
        var ids = 0
        val owner = ServerLicenseController(ServerLicensingApi("nas") { method, params, _ ->
            when (method) {
                "licensing.activate" -> { writes += params; result(if (writes.size == 1) "needsInput" else "applied") }
                else -> status()
            }
        }, true, { "op-${++ids}" })
        owner.load(); owner.submit("code"); owner.submit("code")
        assertEquals(1, ids); assertEquals(writes.first(), writes.last())
        assertEquals(ClientLicenseOperationState.APPLIED, owner.operation?.state)
    }

    @Test fun pendingSubmitOnlyReconcilesAndMemberRefreshIsReadOnly() = runTest {
        val calls = mutableListOf<String>()
        val api = ServerLicensingApi("nas") { method, _, _ ->
            calls += method
            when (method) {
                "licensing.startTrial" -> result("pending")
                "licensing.operation" -> result("reconciling")
                else -> status()
            }
        }
        val owner = ServerLicenseController(api, true, { "op-1" })
        owner.load(); owner.submit(); owner.submit()
        assertEquals(listOf("licensing.status", "licensing.startTrial", "licensing.operation"), calls)
        val member = ServerLicenseController(api, false, { error("must not create operation") })
        member.refresh()
        assertEquals("licensing.status", calls.last())
        val count = calls.size
        assertFailsWith<ClientException> { member.submit("code") }
        assertEquals(count, calls.size)
    }
    @Test fun sessionChangeDuringReplyDoesNotPublishStatusOrSwitchTarget() = runTest {
        var active = true
        var calls = 0
        val wire = licenseSessionTransport({ if (!active) throw ClientException("session_closed") },
            ServerAccountTransport { _, _, _ -> calls++; active = false; status() })
        val owner = ServerLicenseController(ServerLicensingApi("nas", wire), true, { "op-1" })
        assertFailsWith<ClientException> { owner.load() }
        assertNull(owner.status)
        assertFailsWith<ClientException> { owner.load() }
        assertEquals(1, calls)
    }

    @Test fun sessionChangeDuringFailureDoesNotLeakOldErrorOrSendAgain() = runTest {
        var active = true
        val wire = licenseSessionTransport({ if (!active) throw ClientException("session_closed") },
            ServerAccountTransport { _, _, _ -> active = false; throw ClientException("unavailable") })
        val owner = ServerLicenseController(ServerLicensingApi("nas", wire), true, { "op-1" })
        assertEquals("session_closed", assertFailsWith<ClientException> { owner.load() }.code)
        assertNull(owner.status)
    }


    private val certificate = """{"payload":"sample","signature":"signature"}"""
    private fun local(revision: Long = 0L) = fields(
        "deviceId" to "nas", "verification" to "verified", "observedAt" to 1L, "canUseNasBusiness" to (revision > 0),
        "status" to fields("deviceId" to "nas", "revision" to revision, "formalActivation" to false,
            "formalActivationUntil" to null, "trial" to null,
            "nasBusiness" to fields("reason" to if (revision == 0L) "awaitingSetup" else "trial",
                "allowed" to (revision > 0), "validUntil" to if (revision > 0) 60001L else null),
            "cloudDiscovery" to fields("reason" to "none", "allowed" to false, "validUntil" to null)))
    private fun applied(id: String = "op-1") = fields(
        "operationId" to id, "state" to "applied", "cloudError" to null, "status" to local(1))

    @Test fun offlineRejectionAllowsANewExplicitSelectionWithoutLookingUpANonexistentCommand() = runTest {
        for (reason in listOf("invalid_params", "conflict")) {
            var ids = 0
            val calls = mutableListOf<String>()
            val owner = ServerLicenseController(ServerLicensingApi("nas", ServerAccountTransport { method, params, _ ->
                calls += method
                when (method) {
                    "licensing.status" -> local(if (ids == 2) 1 else 0)
                    "licensing.activate" -> {
                        if (ids == 1) throw ClientException(reason)
                        assertEquals("op-2", params["operationId"]?.jsonPrimitive?.content)
                        applied("op-2")
                    }
                    else -> error(method)
                }
            }, true), true) { "op-" + ++ids }
            owner.load()
            assertEquals(reason, assertFailsWith<ClientException> { owner.submit(certificate) }.code)
            assertFalse(owner.awaitingResult)
            assertEquals(reason == "invalid_params", owner.certificateRejected)
            assertEquals(ClientLicensePhase.TRIAL, owner.submit(certificate).presentation(0).phase)
            assertFalse(owner.certificateRejected)
            assertFalse(owner.awaitingResult)
            assertEquals(listOf("licensing.status", "licensing.activate", "licensing.activate", "licensing.status"), calls)
        }
    }

    @Test fun pendingThenReadFailureKeepsOneRequestAndARefreshClearsTheRejection() = runTest {
        var queries = 0
        var writes = 0
        val owner = ServerLicenseController(ServerLicensingApi("nas", ServerAccountTransport { method, params, _ ->
            when (method) {
                "licensing.status", "licensing.refresh" -> local()
                "licensing.activate" -> { writes++; result("pending") }
                "licensing.operation" -> {
                    assertEquals(fields("operationId" to "op-1"), params)
                    if (++queries == 1) throw ClientException("invalid_params")
                    result("rejected")
                }
                else -> error(method)
            }
        }, true), true) { "op-1" }
        owner.load()
        owner.submit(certificate)
        assertFailsWith<ClientException> { owner.refresh() }
        assertTrue(owner.awaitingResult)
        assertFalse(owner.certificateRejected)
        assertEquals(ClientLicenseOperationState.PENDING, owner.operation?.state)
        owner.refresh()
        assertFalse(owner.awaitingResult)
        assertEquals(ClientLicenseOperationState.REJECTED, owner.operation?.state)
        owner.refresh()
        assertNull(owner.operation)
        assertEquals(1, writes)
        assertEquals(2, queries)
    }

    @Test fun lostOrStaleReadbackCannotReplayOrPromoteAnAppliedImport() = runTest {
        var reads = 0
        val calls = mutableListOf<String>()
        val owner = ServerLicenseController(ServerLicensingApi("nas", ServerAccountTransport { method, params, _ ->
            calls += method
            when (method) {
                "licensing.status" -> when (++reads) {
                    1, 3 -> local()
                    2 -> throw ClientException("invalid_params")
                    else -> local(1)
                }
                "licensing.activate" -> applied()
                "licensing.operation" -> {
                    assertEquals(fields("operationId" to "op-1"), params)
                    applied()
                }
                else -> error(method)
            }
        }, true), true) { "op-1" }
        owner.load()
        assertFailsWith<ClientException> { owner.submit(certificate) }
        assertTrue(owner.awaitingResult)
        assertNull(owner.operation)
        assertFalse(owner.certificateRejected)
        assertFailsWith<ClientException> { owner.refresh() }
        assertTrue(owner.awaitingResult)
        assertEquals(ClientLicensePhase.TRIAL, owner.refresh().presentation(0).phase)
        assertEquals(1, calls.count { it == "licensing.activate" })
        assertEquals(2, calls.count { it == "licensing.operation" })
        assertFalse(owner.awaitingResult)
    }

    @Test fun flashNasNeverRequestsManualTrialAndConcurrentImportsProduceOneWrite() = runTest {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var writes = 0
        val owner = ServerLicenseController(ServerLicensingApi("nas", ServerAccountTransport { method, params, _ ->
            when (method) {
                "licensing.status" -> local(writes.toLong())
                "licensing.activate" -> {
                    assertEquals(fields("operationId" to "op-1", "expectedRevision" to 0L, "activationCode" to certificate), params)
                    writes++
                    entered.complete(Unit)
                    release.await()
                    applied()
                }
                else -> error(method)
            }
        }, true), true) { "op-1" }
        owner.load()
        assertEquals("conflict", assertFailsWith<ClientException> { owner.submit() }.code)
        assertEquals(0, writes)
        val start = async { owner.submit(certificate) }
        entered.await()
        assertEquals("busy", assertFailsWith<ClientException> { owner.submit(certificate) }.code)
        release.complete(Unit)
        assertEquals(ClientLicensePhase.TRIAL, start.await().presentation(0).phase)
        assertEquals("conflict", assertFailsWith<ClientException> { owner.submit() }.code)
        assertEquals(1, writes)
    }
}
