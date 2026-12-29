package com.hea.cli

import com.hea.cli.mobile.client.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlinx.serialization.json.*
import kotlin.test.*

class ClientFeedbackRecoveryTest {
    @Test fun retiredFeedbackStaysLocalAndCannotRestartAnOldSubmission() = runTest {
        for (step in listOf("feedback.create", "feedback.prepareAttachment")) {
            val p = Platform("flashnas").apply { missingAt = step }
            val flow = controller(p, nas { error("retired submission must not enqueue") })
            val first = flow.submit("old record", true, true)
            val id = first.draft!!.submissionId
            assertTrue(first.retired && first.offerNew && !first.submitted)
            assertEquals(FeedbackDelivery.UNCONFIRMED, controller(p).prepare().pending.single().savedDelivery)
            assertEquals(if (step == "feedback.create") null else "app-feedback", first.feedbackId)
            val count = p.calls.size
            assertEquals(if (step == "feedback.create") 1 else 2, count)
            val reopen = controller(p)
            assertTrue(reopen.resume(id).retired)
            assertFalse(reopen.submit("old record", true, true).busy)
            assertEquals(count, p.calls.size)
            p.missingAt = null
            reopen.newSubmission()
            assertTrue(reopen.submit("new record", false, false).submitted)
            assertEquals(listOf(id), reopen.prepare().pending.map { it.submissionId })
            assertTrue(reopen.discard(id).pending.isEmpty())
        }
    }

    @Test fun bare404AndMismatchedResponseStayRetryable() = runTest {
        for (wrong in listOf(false, true)) {
            val p = Platform("flashnas").apply {
                missingAt = "feedback.create"; wrongId = wrong
                if (!wrong) code = 404
            }
            val flow = controller(p)
            val result = flow.submit("network", false, false)
            assertFalse(result.retired)
            assertEquals("failed", result.appState)
            p.missingAt = null
            assertTrue(flow.submit("network", false, false).submitted)
        }
    }

    @Test fun discardSerializesWithNasStatusAndKeepsDeletedAttachmentsDistinct() = runTest {
        for (attachment in listOf(false, true)) {
            val p = Platform("flashnas")
            val reading = CompletableDeferred<Unit>()
            val complete = CompletableDeferred<Unit>()
            val nas = ServerFeedbackApi("nas-a", ServerAccountTransport { method, params, _ ->
                when (method) {
                    "feedback.submit" -> fields("deviceId" to "nas-a", "operationId" to params.text("operationId"),
                        "diagnosticState" to "queued")
                    "feedback.status" -> {
                        reading.complete(Unit)
                        complete.await()
                        fields("deviceId" to "nas-a", "operationId" to params.text("operationId"),
                            "feedbackId" to "nas-feedback", "diagnosticState" to "deleted",
                            "attachment" to if (attachment) fields("state" to "deleted") else null)
                    }
                    else -> error(method)
                }
            })
            val flow = controller(p, nas)
            val id = flow.submit("status", false, true).draft!!.submissionId
            val read = async { flow.refreshServerStatus() }
            reading.await()
            val discard = if (!attachment) async { flow.discard(id) } else null
            yield()
            assertFalse(discard?.isCompleted == true)
            complete.complete(Unit)
            val result = read.await()
            assertEquals(!attachment, result.retired)
            assertEquals(attachment, result.submitted)
            assertEquals("nas-feedback", result.nasFeedbackId)
            if (discard != null) assertTrue(discard.await().pending.isEmpty())
            assertTrue(controller(p).prepare().pending.isEmpty())
        }
    }


    @Test fun removesOnlyOneFrozenSnapshotAndNeverRetriesFromStaleView() = runTest {
        val p = Platform("flashnas")
        var nasCalls = 0
        val stale = controller(p, nas { nasCalls++ })
        val first = stale.submit("first record", true, true).draft!!
        val current = controller(p)
        val second = current.submit("other record", true, false).draft!!
        val calls = p.calls.size
        for (other in listOf(controller(p, scope = "nas-a:other"), controller(p, scope = "nas-b:user-a"),
            controller(p, endpoint = "https://localhost/other"))) {
            assertFailsWith<ClientException> { other.discard(first.submissionId) }
        }
        val result = current.discard(first.submissionId)
        assertEquals(second, result.draft)
        assertEquals(listOf(second), result.pending)
        assertEquals("failed", result.appState)
        assertTrue(p.saved.values.none { "first record" in it })
        assertFailsWith<ClientException> { stale.resume(first.submissionId) }
        assertFailsWith<ClientException> { stale.refreshServerStatus() }
        stale.submit("first record", true, true)
        assertEquals(calls, p.calls.size); assertEquals(1, nasCalls)
        assertEquals(listOf(second), controller(p).prepare().pending)
        assertEquals(ClientFeedbackState(), current.discard(second.submissionId))
        assertTrue(controller(p).prepare().pending.isEmpty())
        assertTrue(p.saved.values.none { "other record" in it || "diagnostics" in it })
        assertEquals("sent", current.submit("new text", false, false).appState)
    }

    @Test fun discardKeepsNewEditorAndSurvivesInterruptedWriteAndSessionChange() = runTest {
        val p = Platform("flashnas")
        val flow = controller(p)
        val task = flow.submit("failed", true, false).draft!!
        flow.newSubmission()
        val before = p.saved.toMap()
        p.failRemoval = true
        assertFails { flow.discard(task.submissionId) }
        assertEquals(before, p.saved)
        p.failRemoval = false; p.failIndex = true
        assertFails { flow.discard(task.submissionId) }
        assertEquals(before, p.saved)
        p.failIndex = false
        val changed = ClientFeedbackController(p, "http://localhost:61880/custom/dispatch", null, "nas-a:user-a") {
            throw ClientException("session_closed")
        }
        assertFailsWith<ClientException> { changed.discard(task.submissionId) }
        assertEquals(before, p.saved)
        assertNull(flow.discard(task.submissionId).draft)
        val next = flow.submit("fresh", true, false).draft!!
        p.saved.remove(p.saved.entries.single { "fresh" in it.value }.key)
        assertTrue(controller(p).prepare().pending.isEmpty())
        assertTrue(p.saved.values.none { next.submissionId in it })
    }

    @Test fun primaryActionFollowsBothReceiptsAndResetsForANewDraft() = runTest {
        val flow = controller(Platform("flashnas"))
        val sent = flow.submit("text", false, false)
        assertTrue(sent.submitted)
        assertEquals(FeedbackDelivery.COMPLETE, sent.delivery)
        assertTrue(sent.pending.isEmpty())
        val joint = sent.copy(draft = sent.draft!!.copy(includeServer = true))
        for (status in listOf("queued", "pending", "ready", "attachmentDeleted")) {
            assertTrue(joint.copy(nasState = status).submitted)
            val expected = if (status == "queued" || status == "pending") FeedbackDelivery.NAS_PENDING else FeedbackDelivery.COMPLETE
            assertEquals(expected, joint.copy(nasState = status).delivery)
            assertFalse(joint.copy(appState = "failed", nasState = status).submitted)
        }
        for (status in listOf("none", "uncertain", "desktopRequired", "failed", "expired", "cancelled", "deleted")) {
            assertFalse(joint.copy(nasState = status).submitted)
        }
        val fresh = flow.newSubmission()
        assertFalse(fresh.submitted)
        assertNull(fresh.draft)
        assertNull(fresh.feedbackId)
    }


    @Test fun flashNasTextOnlyHasNoRegistrationDiagnosticsOrImplicitTarget() = runTest {
        for (os in listOf("android", "ios")) {
            val p = Platform("flashnas", os)
            val flow = controller(p, nas { error("no NAS consent") })
            flow.prepare()
            assertTrue(p.calls.isEmpty())
            val result = flow.submit("text only", false, false)
            assertEquals("sent", result.appState)
            assertEquals("app-feedback", result.feedbackId)
            assertEquals("feedback.create", p.calls.single().text("method"))
            val params = p.calls.single().obj("params")
            assertEquals(JsonNull, params["diagnosticConsentVersion"])
            assertEquals(JsonNull, params.obj("submission")["targetDeviceId"])
            assertEquals("app-a", params.obj("submission").text("originClientInstallationId"))
            assertEquals(0, p.reads)
            assertTrue(p.uploads.isEmpty())
            assertTrue(result.pending.isEmpty())
        }
    }

    @Test fun memberCanSendPhoneTextWithoutNasLogs() = runTest {
        for (os in listOf("android", "ios")) {
            val p = Platform("flashnas", os)
            val requests = mutableListOf<String>()
            val nas = ServerFeedbackApi("nas-a", ServerAccountTransport { method, _, _ ->
                requests += method
                error("phone-only submission contacted NAS")
            })
            val flow = controller(p, nas, scope = "nas-a:member")
            assertEquals("available", flow.prepare().serverState)
            val sent = flow.submit("phone text", false, false)
            assertTrue(sent.submitted)
            assertEquals("app-feedback", sent.feedbackId)
            assertNull(sent.nasFeedbackId)
            assertFalse(sent.canRetryNas || sent.canPollNas)
            assertTrue(sent.pending.isEmpty())
            val call = p.calls.single()
            assertEquals("feedback.create", call.text("method"))
            assertEquals(JsonNull, call.obj("params").obj("submission")["targetDeviceId"])
            assertTrue(requests.isEmpty())
            assertEquals(0, p.reads)
            assertTrue(p.uploads.isEmpty())
        }
    }

    @Test fun bothAccountsCanOptIntoNasDiagnosticsWithoutSharingPhoneLogs() = runTest {
        for (os in listOf("android", "ios")) for (account in listOf("member", "admin")) {
            val p = Platform("flashnas", os)
            val methods = mutableListOf<String>()
            val nas = ServerFeedbackApi("nas-a", ServerAccountTransport { method, params, replay ->
                methods += method
                assertEquals("nas-a", params.text("deviceId"))
                assertFalse("userId" in params || "role" in params)
                val phone = p.calls.single().obj("params")
                val operation = phone.text("operationId") + "-nas"
                assertEquals(operation, params.text("operationId"))
                when (method) {
                    "feedback.submit" -> {
                        assertEquals(com.hea.cli.common.routing.ReplaySafety.NON_REPLAYABLE, replay)
                        assertEquals(JsonPrimitive(true), params["includeDiagnostics"])
                        assertEquals(FEEDBACK_CONSENT, params.text("diagnosticConsentVersion"))
                        assertEquals(phone.obj("submission"), params.obj("submission"))
                        assertEquals("nas-a", params.obj("submission").text("targetDeviceId"))
                        fields("deviceId" to "nas-a", "operationId" to operation, "diagnosticState" to "queued")
                    }
                    "feedback.status" -> fields("deviceId" to "nas-a", "operationId" to operation,
                        "diagnosticState" to "ready", "feedbackId" to "nas-receipt")
                    else -> error(method)
                }
            })
            val flow = controller(p, nas, scope = "nas-a:$account")
            assertEquals("available", flow.prepare().serverState)
            assertTrue(methods.isEmpty())
            val sent = flow.submit("diagnose", false, true)
            assertEquals("sent", sent.appState)
            assertEquals("queued", sent.nasState)
            assertTrue(sent.canPollNas)
            assertFalse(sent.canRetryNas)
            assertTrue(sent.pending.single().statusOnly)
            val reopened = controller(p, nas, scope = "nas-a:$account")
            val row = reopened.prepare().pending.single()
            assertTrue(row.statusOnly)
            assertEquals(FeedbackDelivery.NAS_PENDING, row.savedDelivery)
            assertTrue(controller(p, nas, scope = "nas-a:other").prepare().pending.isEmpty())
            assertEquals("diagnose", row.description)
            assertTrue(reopened.resume(row.submissionId).offerNew)
            assertEquals(listOf("feedback.submit"), methods)
            val done = flow.refreshServerStatus()
            assertEquals("ready", done.nasState)
            assertEquals(FeedbackDelivery.COMPLETE, done.delivery)
            assertTrue(controller(p, nas, scope = "nas-a:$account").prepare().pending.isEmpty())
            assertEquals("nas-receipt", done.nasFeedbackId)
            assertTrue(done.pending.isEmpty())
            assertFalse(done.canPollNas || done.canRetryNas)
            flow.refreshServerStatus()
            assertEquals(listOf("feedback.submit", "feedback.status"), methods)
            assertEquals("feedback.create", p.calls.single().text("method"))
            assertEquals(0, p.reads)
            assertTrue(p.uploads.isEmpty())
        }
    }

    @Test fun flashNasRetriesOnlyConsentedDiagnosticsWithoutRegistration() = runTest {
        val p = Platform("flashnas")
        val first = controller(p)
        val result = first.submit("with logs", true, false)
        assertEquals("failed", result.appState)
        val retry = controller(p)
        retry.prepare()
        retry.resume(result.draft!!.submissionId)
        assertEquals(2, p.calls.size)
        p.failUpload = false
        assertEquals("sent", retry.submit("with logs", true, false).appState)
        assertEquals(List(2) { listOf("feedback.create", "feedback.prepareAttachment") }.flatten(), p.calls.map { it.text("method") })
        assertEquals(p.calls[0].obj("params"), p.calls[2].obj("params"))
        assertEquals(2, p.reads)
        assertEquals(2, p.uploads.size)
        assertEquals(p.uploads[0], p.uploads[1])
        assertFalse(p.uploads.first().contains("never-upload"))
    }

    @Test fun submissionStagesFollowWorkAndSkipPreviouslyCollectedLogs() = runTest {
        val p = Platform()
        val flow = controller(p)
        flow.prepare()
        val seen = mutableListOf<FeedbackStage>()
        val first = flow.submitWithProgress("slow", true, false) { seen += it }
        assertEquals("failed", first.appState)
        assertEquals(listOf(FeedbackStage.COLLECTING, FeedbackStage.SENDING, FeedbackStage.UPLOADING), seen)
        seen.clear()
        p.failUpload = false
        assertEquals("sent", flow.submitWithProgress("slow", true, false) { seen += it }.appState)
        assertEquals(listOf(FeedbackStage.SENDING, FeedbackStage.UPLOADING), seen)
        assertEquals(2, p.reads)
        assertEquals("pip-glide", BrandMotion.feedback)
    }
    @Test fun consentInterruptionDoesNotCollectOrFreezeFeedbackAndNoNasLoginIsNeeded() = runTest {
        val p = Platform().apply { failUpload = false }
        var accepted = false
        val controller = ClientFeedbackController(p, "http://localhost:61880/custom/dispatch", null, "") {
            if(!accepted) throw ClientException("consent_required")
        }
        assertEquals("consent_required", assertFailsWith<ClientException> { controller.prepare() }.code)
        assertEquals("consent_required", assertFailsWith<ClientException> { controller.submit("draft", true, false) }.code)
        assertTrue(p.calls.isEmpty()); assertTrue(p.uploads.isEmpty()); assertTrue(p.saved.isEmpty())
        assertEquals(0, p.reads); assertNull(controller.state.draft)
        accepted = true
        controller.prepare()
        assertTrue(p.calls.isEmpty()); assertEquals(0, p.reads)
        assertEquals("sent", controller.submit("draft", true, false).appState)
        assertEquals(1, p.uploads.size)
    }
    @Test fun installingAConfiguredBuildRecoversOnlyTheMissingPhoneSubmission() = runTest {
        for (os in listOf("ios", "android")) {
            val p = Platform("flashnas", os).apply { configured = false; failUpload = false }
            var submissions = 0
            val nas = nas { submissions++ }
            val first = controller(p, nas)
            assertTrue(first.prepare().appUnavailable)
            assertTrue(p.calls.isEmpty())
            val message = "原文 · text\n  第二行 👋"
            val initial = first.submit(message, true, true)
            assertTrue(initial.pending.single().statusOnly)
            assertEquals(FeedbackDelivery.UNCONFIRMED, initial.pending.single().savedDelivery)
            assertEquals(1, submissions)
            p.configured = true
            val updated = controller(p, nas)
            val ready = updated.prepare()
            assertFalse(ready.appUnavailable)
            val row = ready.pending.single()
            assertFalse(row.statusOnly)
            assertEquals(message, row.description)
            val restored = updated.resume(row.submissionId)
            assertTrue(restored.canRetryApp && !restored.canRetryNas)
            assertTrue(p.calls.isEmpty())
            val sent = updated.submit(row.description, row.includeAppLogs, row.includeServer)
            assertTrue(sent.submitted && sent.pending.single().statusOnly)
            assertEquals(message, p.calls.first().obj("params").text("description"))
            assertEquals(row.submissionId, p.calls.first().obj("params").text("operationId"))
            assertEquals(1, p.uploads.size)
            assertEquals(1, submissions)
        }
    }

    private class Platform(val product: String = "recalquera-flash", val os: String = "android") : FeedbackPlatform {
        val saved = mutableMapOf<String, String>()
        var counter = 0
        var failUpload = true
        var missingAt: String? = null
        var code = -32000
        var wrongId = false
        var reads = 0
        val calls = mutableListOf<JsonObject>()
        val uploads = mutableListOf<String>()
        var attachment = fields()
        var configured = true
        override fun material() = if (!configured) "" else fields("version" to "1.0.0", "keyId" to "key", "product" to product, "platform" to os, "architecture" to "arm64", "buildMaterial" to "01".repeat(32)).toString()
        override fun installationId() = "app-a"
        override fun uuid() = "request-${++counter}"
        override fun now() = 1234L
        override fun sha256(bytes: ByteArray) = bytes.joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
        override fun hmac(key: ByteArray, bytes: ByteArray) = "00".repeat(32)
        override suspend fun exchange(url: String, method: String, proof: String, body: ByteArray): String {
            assertEquals("app-a", Json.parseToJsonElement(proof).jsonObject.text("deviceId"))
            if (method == "PUT") {
                assertEquals("http://localhost:61880/custom/attachments/app-attachment", url)
                uploads += body.decodeToString()
                if (failUpload) error("offline")
                return JsonObject(attachment + ("state" to JsonPrimitive("ready"))).toString()
            }
            val request = Json.parseToJsonElement(body.decodeToString()).jsonObject
            calls += request
            if (request.text("method") == missingAt)
                return fields("jsonrpc" to "2.0", "id" to if (wrongId) "other" else request.text("id"),
                    "error" to fields("code" to code, "message" to "NotFound", "data" to fields("reason" to "NOT_FOUND"))).toString()
            val result = when(request.text("method")) {
                "device.register" -> fields("id" to "app-a", "product" to "recalquera-flash", "clientKind" to "mobileHost")
                "device.reportClient" -> fields()
                "feedback.create" -> fields("id" to "app-feedback", "ownerId" to "app-a")
                "feedback.prepareAttachment" -> {
                    attachment = JsonObject(request.obj("params") + ("id" to JsonPrimitive("app-attachment")))
                    attachment
                }
                else -> error(request.text("method"))
            }
            return fields("id" to request.text("id"), "result" to result).toString()
        }
        override suspend fun diagnosticLines(): List<String> { reads++; return listOf("""{"event":"feedback.test","fields":{"count":1,"password":"never-upload"}}""") }
        override suspend fun crashRecords(): List<String> {
            reads++
            return listOf("bad report", """{"reportId":"12345678-1234-1234-1234-123456789abc","platform":"android","source":"android_handler","kind":"jvm_uncaught","receivedAtMs":1234,"errorType":"TestException","message":"never-upload","frames":[{"class":"Example","method":"run","file":"Example.kt","line":1}]}""")
        }
        override suspend fun load(key: String) = saved[key]
        var failRemoval = false
        var failIndex = false
        override suspend fun save(key: String, value: String) {
            if (failIndex && value.startsWith("[")) error("index write failed")
            saved[key] = value
        }
        override suspend fun removeFeedback(key: String) {
            if (failRemoval) error("remove failed")
            saved.remove(key)
        }
    }
    private fun controller(p: Platform, nas: ServerFeedbackApi? = null, scope: String = "nas-a:user-a", endpoint: String = "http://localhost:61880/custom/dispatch") =
        ClientFeedbackController(p, endpoint, nas, scope) {}
    private fun nas(onSubmit: (JsonObject) -> Unit) = ServerFeedbackApi("nas-a", ServerAccountTransport { method, params, _ ->
        when(method) {
            "feedback.submit" -> { onSubmit(params); fields("deviceId" to "nas-a", "operationId" to params.text("operationId"), "feedbackId" to "nas-feedback", "diagnosticState" to "queued") }
            else -> error(method)
        }
    })
    @Test fun explicitRecoveryKeepsFrozenBytesAndNasSuccessAcrossControllerRestart() = runTest {
        val p = Platform(); var nasCalls = 0
        val nas = nas { nasCalls++ }
        val first = controller(p, nas); first.prepare()
        val result = first.submit("original", true, true)
        assertEquals("failed", result.appState); assertEquals("queued", result.nasState)
        assertEquals(1, nasCalls); assertEquals(2, p.reads)
        val id = result.draft!!.submissionId
        val resumed = controller(p, nas)
        val prepared = resumed.prepare()
        assertEquals(listOf(id), prepared.pending.map { it.submissionId })
        assertEquals(1, p.uploads.size); assertEquals(1, nasCalls)
        resumed.resume(id); p.failUpload = false
        val sent = resumed.submit("original", true, true)
        assertEquals("sent", sent.appState); assertEquals("queued", sent.nasState)
        assertEquals(1, nasCalls); assertEquals(2, p.reads)
        assertEquals(p.uploads.first(), p.uploads.last())
        assertFalse(p.uploads.last().contains("never-upload"))
        assertEquals(1, Json.parseToJsonElement(p.uploads.last()).jsonObject["crashes"]!!.jsonArray.size)
        assertEquals(listOf(id), sent.pending.map { it.submissionId })
        val creates = p.calls.filter { it.text("method") == "feedback.create" }
        assertEquals(creates.first().obj("params"), creates.last().obj("params"))
        val frozen = resumed.submit("edited", false, false)
        assertEquals("sent", frozen.appState); assertEquals("queued", frozen.nasState)
        resumed.newSubmission()
        val second = resumed.submit("original", true, true)
        assertNotEquals(id, second.draft!!.submissionId)
        assertTrue(p.saved.values.none { it.contains("http://") || it.contains("buildMaterial") })
    }
    @Test fun appSuccessSurvivesNasFailureAndExplicitRetryDoesNotResendApp() = runTest {
        val p = Platform(); p.failUpload = false
        var failures = true; var nasCalls = 0
        val nas = nas { nasCalls++; if (failures) error("reply lost") }
        val first = controller(p, nas); first.prepare()
        val stages = mutableListOf<FeedbackStage>()
        val initial = first.submitWithProgress("original", false, true) { stages += it }
        assertEquals(listOf(FeedbackStage.SENDING, FeedbackStage.UPLOADING, FeedbackStage.WAITING_FOR_NAS), stages)
        assertEquals("sent", initial.appState); assertEquals("uncertain", initial.nasState)
        assertEquals(0, p.reads)
        val count = p.calls.size
        val retry = controller(p, nas); retry.prepare(); retry.resume(initial.draft!!.submissionId)
        failures = false
        stages.clear()
        assertEquals("queued", retry.submitWithProgress("original", false, true) { stages += it }.nasState)
        assertEquals(listOf(FeedbackStage.WAITING_FOR_NAS), stages)
        assertEquals(count, p.calls.size); assertEquals(2, nasCalls)
        assertEquals(1, p.uploads.size)
    }
    @Test fun emptyAppEndpointStillAllowsNasAndPendingScopesDoNotLeak() = runTest {
        val p = Platform(); var calls = 0
        val first = controller(p, nas { calls++ }, endpoint = "")
        first.prepare(); val result = first.submit("original", false, true)
        assertEquals("failed", result.appState); assertEquals("queued", result.nasState)
        assertEquals(1, calls); assertTrue(p.calls.isEmpty())
        assertTrue(result.offerNew && result.appUnavailable)
        val id = result.draft!!.submissionId
        val reopened = controller(p, nas { calls++ }, endpoint = "").resume(id)
        assertTrue(reopened.offerNew && reopened.appUnavailable)
        assertEquals("queued", reopened.nasState)
        assertTrue(controller(p, scope = "nas-a:other", endpoint = "").prepare().pending.isEmpty())
        assertTrue(controller(p).prepare().pending.isEmpty())
        assertFailsWith<ClientException> { controller(p).resume(id) }
    }
    @Test fun appSuccessRemainsPendingUntilNasReadyAndStatusFailurePreservesReceipt() = runTest {
        val p = Platform(); p.failUpload = false
        var submits = 0; var broken = true
        val nas = ServerFeedbackApi("nas-a", ServerAccountTransport { method, params, _ ->
            when (method) {
                "feedback.submit" -> { submits++; fields("deviceId" to "nas-a", "operationId" to params.text("operationId"), "diagnosticState" to "queued") }
                "feedback.status" -> {
                    if (broken) error("offline")
                    fields("deviceId" to "nas-a", "operationId" to params.text("operationId"), "feedbackId" to "nas-feedback", "diagnosticState" to "ready")
                }
                else -> error(method)
            }
        })
        val first = controller(p, nas); first.prepare()
        val sent = first.submit("original", false, true)
        assertEquals("sent", sent.appState); assertEquals(1, sent.pending.size)
        val resumed = controller(p, nas); resumed.prepare(); resumed.resume(sent.draft!!.submissionId)
        assertFailsWith<IllegalStateException> { resumed.refreshServerStatus() }
        assertEquals("sent", resumed.state.appState); assertEquals("queued", resumed.state.nasState)
        assertEquals(FeedbackDelivery.NAS_PENDING, resumed.state.pending.single().savedDelivery)
        broken = false
        val ready = resumed.refreshServerStatus()
        assertEquals("sent", ready.appState); assertEquals("ready", ready.nasState)
        assertEquals("nas-feedback", ready.nasFeedbackId); assertTrue(ready.pending.isEmpty())
        assertEquals(1, submits); assertEquals(1, p.uploads.size)
    }

}
