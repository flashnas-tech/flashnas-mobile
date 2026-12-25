package com.hea.cli

import com.hea.cli.mobile.client.*
import com.hea.cli.common.routing.ReplaySafety
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class ServerLicensingApiTest {
    private fun summary(device: String = "nas") = fields(
        "deviceId" to device, "formalActivation" to false, "formalActivationUntil" to null,
        "nasBusiness" to fields("allowed" to false, "validUntil" to 100L, "reason" to "expired"),
        "cloudDiscovery" to fields("allowed" to true, "validUntil" to 300L, "reason" to "grant"),
        "trial" to fields("deviceId" to device, "startedAt" to 1L,
            "validUntil" to 100L, "revision" to 1L), "revision" to 2L)
    private fun status(device: String = "nas", summary: JsonElement = summary()) = fields(
        "deviceId" to device, "verification" to "verified", "canUseNasBusiness" to false,
        "status" to summary, "observedAt" to 200L)
    private fun operation(state: String = "applied", id: String = "op", status: JsonObject = status()) =
        fields("operationId" to id, "state" to state, "cloudError" to null, "status" to status)

    @Test fun nasDeadlineAndMonotonicElapsedTimeDriveTheDisplay() {
        val denied = ClientLicenseAccess(false, null, "none")
        val initial = ClientLicenseSummary("nas", false, null, denied, denied, null, revision = 0)
        fun observed(value: ClientLicenseSummary, allowed: Boolean = value.nasBusiness.allowed) =
            ClientLicenseStatus("nas", ClientLicenseVerification.VERIFIED, allowed, value, observedAt = 200L)
        assertEquals(ClientLicensePhase.UNSTARTED, observed(initial).presentation(0).phase)
        val pendingSetup = initial.copy(nasBusiness = denied.copy(reason = "awaitingSetup"))
        assertEquals(ClientLicensePhase.UNSTARTED, observed(pendingSetup).presentation(0).phase)
        assertEquals(ClientLicensePhase.UNKNOWN, observed(pendingSetup.copy(revision = 1L)).presentation(0).phase)
        assertEquals(ClientLicensePhase.UNKNOWN, observed(initial).copy(status = null).presentation(0).phase)
        val limited = initial.copy(nasBusiness = ClientLicenseAccess(true, 60_201L, "trial"))
        val extension = limited.copy(trial = ClientLicenseTrial("nas", 1L, 100L, 1L))
        for (value in listOf(limited, extension)) {
            val result = observed(value)
            assertEquals(ClientLicensePhase.TRIAL, result.presentation(0).phase)
            assertEquals(60_201L, result.presentation(0).until)
            assertEquals(2L, result.presentation(-1000).minutes)
            assertEquals(1L, result.presentation(60_000L).minutes)
            assertEquals(ClientLicensePhase.EXPIRED, result.presentation(60_001L).phase)
            assertEquals(ClientLicensePhase.EXPIRED, result.presentation(Long.MAX_VALUE).phase)
            assertEquals(ClientLicensePhase.UNKNOWN, observed(value, allowed = false).presentation(0).phase)
            assertEquals(ClientLicensePhase.CLOCK_INVALID,
                result.copy(verification = ClientLicenseVerification.CLOCK_INVALID).presentation(0).phase)
        }
        val activated = initial.copy(formalActivation = true, nasBusiness = ClientLicenseAccess(true, null, "perpetual"))
        assertEquals(ClientLicensePhase.ACTIVE, observed(activated).presentation(Long.MAX_VALUE).phase)
        assertEquals(ClientLicensePhase.UNKNOWN, observed(activated, allowed = false).presentation(0).phase)
        assertEquals(ClientLicensePhase.UNKNOWN, observed(activated.copy(deviceId = "other")).presentation(0).phase)
    }

    @Test fun flashNasRequiresANasDecisionConsistentWithItsClockAndRights() {
        fun phase(reason: String, allowed: Boolean, deadline: Long?, activated: Boolean = false, elapsed: Long = 0): ClientLicensePhase {
            val access = ClientLicenseAccess(allowed, deadline, reason)
            val value = ClientLicenseSummary("nas", activated, null, access, access, null, 0)
            return ClientLicenseStatus("nas", ClientLicenseVerification.VERIFIED, allowed, value, 200L, true)
                .presentation(elapsed).phase
        }
        assertEquals(ClientLicensePhase.UNSTARTED, phase("awaitingSetup", false, null))
        assertEquals(ClientLicensePhase.EXPIRED, phase("expired", false, 200))
        assertEquals(ClientLicensePhase.TRIAL, phase("trial", true, 201))
        assertEquals(ClientLicensePhase.EXPIRED, phase("trial", true, 201, elapsed = 1))
        assertEquals(ClientLicensePhase.UNKNOWN, phase("none", false, null))
        assertEquals(ClientLicensePhase.UNKNOWN, phase("expired", true, 200))
        assertEquals(ClientLicensePhase.UNKNOWN, phase("expired", false, 201))
        assertEquals(ClientLicensePhase.UNKNOWN, phase("trial", false, 199))
        assertEquals(ClientLicensePhase.UNKNOWN, phase("trial", true, null, activated = true))
    }

    @Test fun trialDurationOnlyAppearsBeforeTheNasStartsItsClock() = runTest {
        val setup = JsonObject(summary() + fields("trial" to null, "revision" to 0L,
            "nasBusiness" to fields("allowed" to false, "validUntil" to null, "reason" to "awaitingSetup")))
        suspend fun view(details: JsonObject, days: Any?, offline: Boolean = true): ClientLicensePresentation {
            val reply = JsonObject(status(summary = details) + fields("trialDays" to days))
            return ServerLicensingApi("nas", ServerAccountTransport { _, _, _ -> reply }, offline)
                .status().presentation(0)
        }
        assertEquals(7, view(setup, 7).trialDays)
        assertNull(view(setup, "7").trialDays)
        assertNull(view(setup, null).trialDays)
        assertNull(view(setup, 30, offline = false).trialDays)
        val expired = view(summary(), 30)
        assertEquals(100L, expired.until)
        assertNull(expired.trialDays)
    }

    @Test fun flashNasNeverPresentsAnExpiringGrantAsPermanent() = runTest {
        suspend fun phase(until: Long?, expires: Long?, offline: Boolean): ClientLicensePhase {
            val details = JsonObject(summary() + fields(
                "formalActivation" to true, "formalActivationUntil" to until,
                "nasBusiness" to fields("allowed" to true, "validUntil" to expires, "reason" to "perpetual")))
            val reply = JsonObject(status(summary = details) + ("canUseNasBusiness" to JsonPrimitive(true)))
            val api = ServerLicensingApi("nas", ServerAccountTransport { _, _, _ -> reply }, offline)
            return api.status().presentation(0).phase
        }
        assertEquals(ClientLicensePhase.ACTIVE, phase(null, null, true))
        assertEquals(ClientLicensePhase.UNKNOWN, phase(null, 1000L, true))
        assertEquals(ClientLicensePhase.UNKNOWN, phase(1000L, null, true))
        assertEquals(ClientLicensePhase.ACTIVE, phase(1000L, 1000L, false))
    }

    @Test fun flashNasImportsOneOriginalCertificateWithNoCloudOrShortCode() = runTest {
        val calls = mutableListOf<JsonObject>()
        val api = ServerLicensingApi("nas", ServerAccountTransport { method, params, _ ->
            assertEquals("licensing.activate", method)
            calls += params
            operation()
        }, certificateOnly = true)
        val cert = """{"payload":"retained bytes","signature":"fixture"}"""
        val source = "  [ $cert ]\n"
        val atLimit = cert.padEnd(16384)
        for (valid in listOf(cert, source, atLimit)) {
            api.activate("op", 0, valid)
            assertEquals(fields("operationId" to "op", "expectedRevision" to 0, "activationCode" to valid), calls.last())
        }
        for (invalid in listOf("SHORT-CODE", "{}", "[]", "[$cert,$cert]", "[$cert", "$atLimit ", cert + "汉".repeat(5600),
            """{"payload":1,"signature":"fixture"}""", """{"payload":"a","signature":""}""")) {
            assertEquals("invalid_params", assertFailsWith<ClientException> { api.activate("op", 0, invalid) }.code)
        }
        val controller = ServerLicenseController(api, true) { "op" }
        assertTrue(controller.acceptsActivationFile(source))
        assertFalse(controller.acceptsActivationFile("SHORT-CODE"))
        assertFalse(controller.acceptsActivationFile("[$cert,$cert]"))
        assertFailsWith<ClientException> { controller.submit("SHORT-CODE") }
        assertFalse(controller.awaitingResult)
        assertEquals(3, calls.size)
    }

    @Test fun nasCommandsHaveExactBodiesAndNeverChooseCloudIdentity() = runTest {
        val calls = mutableListOf<Triple<String, JsonObject, ReplaySafety>>()
        val api = ServerLicensingApi("nas") { method, params, replay ->
            calls += Triple(method, params, replay)
            if (method in setOf("licensing.status", "licensing.refresh")) status() else operation()
        }
        api.status(); api.activate("op", 2, "secret-code"); api.startTrial("op", 2)
        api.refresh(); api.operation("op")
        assertEquals(listOf(
            Triple("licensing.status", fields(), ReplaySafety.READ_ONLY),
            Triple("licensing.activate", fields("operationId" to "op", "expectedRevision" to 2,
                "activationCode" to "secret-code"), ReplaySafety.NON_REPLAYABLE),
            Triple("licensing.startTrial", fields("operationId" to "op", "expectedRevision" to 2), ReplaySafety.NON_REPLAYABLE),
            Triple("licensing.refresh", fields(), ReplaySafety.NON_REPLAYABLE),
            Triple("licensing.operation", fields("operationId" to "op"), ReplaySafety.NON_REPLAYABLE)), calls)
    }

    @Test fun operationSuccessDoesNotMeanCurrentBusinessAccessOrFormalActivation() = runTest {
        for (state in ClientLicenseOperationState.entries) {
            val api = ServerLicensingApi("nas") { _, _, _ -> operation(state.wire) }
            val result = api.operation("op")
            assertEquals(state, result.state)
            assertFalse(result.status.canUseNasBusiness)
            assertFalse(result.status.status!!.formalActivation)
            assertFalse(result.status.status!!.nasBusiness.allowed)
            assertTrue(result.status.status!!.cloudDiscovery.allowed)
            assertEquals(100L, result.status.status!!.trial!!.validUntil)
        }
        for (verification in ClientLicenseVerification.entries) {
            val row = JsonObject(status(summary = JsonNull) + ("verification" to JsonPrimitive(verification.wire)))
            val result = ServerLicensingApi("nas") { _, _, _ -> row }.status()
            assertEquals(verification, result.verification); assertNull(result.status)
        }
    }

    @Test fun responseChecksEveryDeviceAndTheOriginalOperation() = runTest {
        val foreignTrial = JsonObject(summary() + ("trial" to summary("other").getValue("trial")))
        for (row in listOf(status("other"), status(summary = summary("other")), status(summary = foreignTrial))) {
            assertEquals("identity_mismatch", assertFailsWith<ClientException> {
                ServerLicensingApi("nas") { _, _, _ -> row }.status()
            }.code)
        }
        assertEquals("invalid_response", assertFailsWith<ClientException> {
            ServerLicensingApi("nas") { _, _, _ -> operation(id = "other") }.operation("op")
        }.code)
    }

    @Test fun malformedStatusCannotSilentlyGrantOrHideAuthorization() = runTest {
        val valid = status()
        val badRows = listOf(JsonObject(valid - "status"), JsonObject(valid - "canUseNasBusiness"),
            JsonObject(valid + ("canUseNasBusiness" to JsonPrimitive("true"))),
            JsonObject(valid + ("verification" to JsonPrimitive("unknown"))),
            JsonObject(valid + ("observedAt" to JsonPrimitive("200"))),
            status(summary = JsonObject(summary() - "formalActivationUntil")),
            status(summary = JsonObject(summary() + ("revision" to JsonPrimitive(-1)))))
        for (row in badRows) assertEquals("invalid_response", assertFailsWith<ClientException> {
            ServerLicensingApi("nas") { _, _, _ -> row }.status()
        }.code)
        for (row in listOf(operation("unknown"), JsonObject(operation() - "cloudError"),
            JsonObject(operation() + ("cloudError" to JsonPrimitive("unexpected"))))) {
            assertEquals("invalid_response", assertFailsWith<ClientException> {
                ServerLicensingApi("nas") { _, _, _ -> row }.operation("op")
            }.code)
        }
    }

    @Test fun failureAndCancellationNeverRetryOrChangeOperationIdentity() = runTest {
        for (failure in listOf(ClientException("permission_denied"), ClientException("unavailable"), CancellationException("closed"))) {
            var calls = 0
            val api = ServerLicensingApi("nas") { _, _, _ -> calls++; throw failure }
            val caught = try { api.activate("op", 2, "secret-code"); null } catch (error: Exception) { error }
            assertSame(failure, caught); assertEquals(1, calls)
        }
        var count = 0
        val api = ServerLicensingApi("nas") { _, params, _ ->
            assertEquals("op", params.text("operationId")); count++
            if (count == 1) throw ClientException("unavailable") else operation()
        }
        assertFailsWith<ClientException> { api.activate("op", 2, "secret-code") }
        assertEquals(ClientLicenseOperationState.APPLIED, api.operation("op").state)
        assertEquals(2, count)
    }

    @Test fun invalidInputNeverSendsAndCloudRejectionRemainsOperationData() = runTest {
        val api = ServerLicensingApi("nas") { _, _, _ -> error("must not send") }
        assertFailsWith<ClientException> { api.activate("", 0, "code") }
        assertFailsWith<ClientException> { api.activate("op", -1, "code") }
        assertFailsWith<ClientException> { api.activate("op", 0, " ") }
        assertFailsWith<ClientException> { api.startTrial("op", -1) }
        assertFailsWith<ClientException> { api.operation(" ") }
        val rejected = JsonObject(operation("rejected") + ("cloudError" to JsonPrimitive("FORBIDDEN")))
        val result = ServerLicensingApi("nas") { _, _, _ -> rejected }.operation("op")
        assertEquals(ClientLicenseOperationState.REJECTED, result.state)
        assertEquals("FORBIDDEN", result.cloudError)
    }
}
