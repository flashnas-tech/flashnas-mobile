package com.hea.cli

import com.hea.cli.mobile.client.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class ClientJointFeedbackTest {
    private class Platform : FeedbackPlatform {
        var counter = 0
        val saved = mutableMapOf<String,String>()
        override fun material() = ""
        override fun installationId() = "app-a"
        override fun uuid() = "submission-${++counter}"
        override fun now() = 1234L
        override fun sha256(bytes: ByteArray) = bytes.joinToString("") { (it.toInt() and 255).toString(16).padStart(2,'0') }
        override fun hmac(key: ByteArray, bytes: ByteArray) = error("unexpected cloud call")
        override suspend fun exchange(url:String,method:String,proof:String,body:ByteArray):String = error("unexpected cloud call")
        override suspend fun diagnosticLines() = emptyList<String>()
        override suspend fun load(key:String) = saved[key]
        override suspend fun save(key:String,value:String) { saved[key]=value }
    }
    @Test fun exportedMediaDiagnosticsKeepPermissionEnumsWithoutNames() {
        val safe=feedbackLogRecord("""{"event":"media.permission.state","fields":{"images":"FULL","videos":"SELECTED","androidApi":"37","legacy":"false","albumName":"private","sourceRef":"content://private"}}""")!!
        assertEquals("FULL",safe.obj("fields").text("images"))
        assertEquals("SELECTED",safe.obj("fields").text("videos"))
        assertFalse(safe.toString().contains("private"))
    }

    @Test fun appFailureDoesNotBlockNasAndNewSubmissionDoesNotMergeByText() = runTest {
        val platform=Platform(); val submissions=mutableListOf<JsonObject>()
        val nas=ServerFeedbackApi("nas-a", ServerAccountTransport { method,p,_ ->
            when(method) {
                "feedback.submit" -> {submissions+=p; fields("deviceId" to "nas-a","operationId" to p.text("operationId"),"feedbackId" to null,"diagnosticState" to "queued")}
                else -> error(method)
            }
        })
        fun controller()=ClientFeedbackController(platform,"http://localhost:61880/flash/api/rpc",nas,"nas-a:user-a"){}
        val first=controller();first.prepare()
        val result=first.submit("same description",true,true)
        assertEquals("materialMissing",result.appState);assertEquals("queued",result.nasState)
        assertTrue(result.offerNew && result.appUnavailable && !result.submitted)
        assertFalse(result.canRetryApp || result.canRetryNas)
        val reopened = controller().resume(result.draft!!.submissionId)
        assertTrue(reopened.offerNew && reopened.appUnavailable)
        assertEquals("queued", reopened.nasState)
        assertEquals(1,submissions.size)
        first.submit("same description",true,true)
        assertEquals(1,submissions.size)
        val second=controller();second.prepare();second.submit("same description",true,true)
        assertEquals(2,submissions.size)
        assertNotEquals(submissions[0].obj("submission").text("submissionId"),submissions[1].obj("submission").text("submissionId"))
        assertEquals("same description",submissions[0].text("description"))
        assertEquals(1234L,submissions[0].number("occurredAt"))
        assertEquals("app-a",submissions[0].obj("submission").text("originClientInstallationId"))
        assertTrue(platform.saved.values.none { it.contains("http://") })
    }
    @Test fun onlyRecoverableOriginsCanRetry() {
        val saved = ClientFeedbackDraft("submission", "example", true, true)
        val state = ClientFeedbackState(draft = saved, appState = "failed", serverState = "available")
        for (status in listOf("queued", "pending", "ready", "attachmentDeleted", "expired", "cancelled", "cancelRequested")) {
            val appOnly = state.copy(nasState = status)
            assertEquals(status == "queued" || status == "pending", appOnly.canPollNas)
            assertTrue(appOnly.canRetryApp && !appOnly.canRetryNas && !appOnly.offerNew)
            assertTrue(appOnly.copy(appState = "sent").offerNew)
            assertTrue(appOnly.copy(appState = "materialMissing").offerNew)
        }
        for (status in listOf("none", "uncertain", "failed")) {
            val nasOnly = state.copy(appState = "sent", nasState = status)
            assertEquals(status == "uncertain", nasOnly.canPollNas)
            assertFalse(nasOnly.copy(draft = saved.copy(includeServer = false)).canPollNas)
            assertFalse(nasOnly.copy(appState = "retired").canPollNas)
            assertTrue(nasOnly.canRetryNas && !nasOnly.canRetryApp && !nasOnly.offerNew)
            assertFalse(nasOnly.copy(appState = "materialMissing").offerNew)
            assertFalse(nasOnly.copy(draft = saved.copy(includeServer = false)).canRetryNas)
        }
        assertTrue(state.copy(appState = "sent", nasState = "desktopRequired", serverState = "offline").offerNew)
        assertFalse(state.copy(nasState = "pending", serverState = "offline").canPollNas)
        assertFalse(ClientFeedbackState().offerNew)
    }
    @Test fun memberAndAdminEachSubmitAndReopenOnlyTheirOwnNasFeedback() = runTest {
        for (accepted in listOf(false, true)) {
            val platform = Platform()
            val operations = mutableMapOf<String, String>()
            val polls = mutableListOf<String>()
            fun nas(user: String) = ServerFeedbackApi("nas-a", ServerAccountTransport { method, params, _ ->
                val op = params.text("operationId")
                when (method) {
                    "feedback.submit" -> {
                        assertNull(operations.put(user, op))
                        if (!accepted && user == "admin") error("reply lost")
                        fields("deviceId" to "nas-a", "operationId" to op,
                            "feedbackId" to "receipt-$user", "diagnosticState" to "queued")
                    }
                    "feedback.status" -> {
                        assertEquals(operations[user], op)
                        polls += user
                        fields("deviceId" to "nas-a", "operationId" to op,
                            "feedbackId" to "receipt-$user", "diagnosticState" to "ready")
                    }
                    else -> error(method)
                }
            })
            fun controller(user: String) = ClientFeedbackController(
                platform, "http://localhost:61880/flash/api/rpc", nas(user), "nas-a:$user") {}
            val first = controller("admin")
            assertEquals("available", first.prepare().serverState)
            val original = first.submit("example", false, true)
            val id = original.draft!!.submissionId
            val member = controller("member")
            val prepared = member.prepare()
            assertEquals("available", prepared.serverState)
            assertTrue(prepared.pending.isEmpty())
            assertFailsWith<ClientException> { member.resume(id) }
            assertFailsWith<ClientException> { member.discard(id) }
            assertNull(member.refreshServerStatus().draft)
            val own = member.submit("member feedback", false, true)
            val memberId = own.draft!!.submissionId
            assertEquals("queued", own.nasState)
            assertEquals("receipt-member", own.nasFeedbackId)
            assertTrue(own.canPollNas && !own.canRetryNas)
            val restored = controller("admin")
            assertEquals(listOf(id), restored.prepare().pending.map { it.submissionId })
            assertFailsWith<ClientException> { restored.resume(memberId) }
            assertFailsWith<ClientException> { restored.discard(memberId) }
            val reopened = restored.resume(id)
            assertEquals(original.nasState, reopened.nasState)
            assertEquals(original.nasFeedbackId, reopened.nasFeedbackId)
            assertTrue(reopened.canPollNas)
            assertEquals(!accepted, reopened.canRetryNas)
            assertEquals("receipt-admin", restored.refreshServerStatus().nasFeedbackId)
            val again = controller("member")
            assertEquals(listOf(memberId), again.prepare().pending.map { it.submissionId })
            assertEquals("receipt-member", again.resume(memberId).nasFeedbackId)
            assertEquals("ready", again.refreshServerStatus().nasState)
            assertEquals(mapOf("admin" to "$id-nas", "member" to "$memberId-nas"), operations)
            assertEquals(listOf("admin", "member"), polls)
        }
    }
    @Test fun nasWithoutCloudDoesNotQueryRoleSubmitOrPoll() = runTest {
        var requests = 0
        val nas = ServerFeedbackApi("nas-a", ServerAccountTransport { _, _, _ ->
            requests++
            error("NAS feedback unavailable")
        }, configured = false)
        val controller = ClientFeedbackController(Platform(), "http://localhost:61880/flash/api/rpc", nas, "nas-a:user-a") {}
        assertEquals("offline", controller.prepare().serverState)
        assertEquals("desktopRequired", controller.submit("explicit test", false, true).nasState)
        controller.refreshServerStatus()
        assertEquals(0, requests)
    }

    @Test fun offlineSubmissionNeverTriggersNasLaterAndFrozenTextDoesNotChange()=runTest {
        val platform=Platform()
        val controller=ClientFeedbackController(platform,"http://localhost:61880/flash/api/rpc",null,""){}
        controller.prepare();val first=controller.submit("original",false,true)
        assertEquals("desktopRequired",first.nasState)
        val saved=platform.saved.toMap()
        controller.submit("edited",false,true)
        assertEquals(saved,platform.saved)
    }
    @Test fun nasReceiptRefreshDoesNotResubmitOrOverwriteAppFailure() = runTest {
        val platform = Platform()
        var submits = 0; var reads = 0; var current = true; var wrongDevice = false
        val nas = ServerFeedbackApi("nas-a", ServerAccountTransport { method, params, replay ->
            when (method) {
                "feedback.submit" -> { submits++; fields("deviceId" to "nas-a", "operationId" to params.text("operationId"), "diagnosticState" to "queued") }
                "feedback.status" -> {
                    assertEquals(com.hea.cli.common.routing.ReplaySafety.READ_ONLY, replay)
                    reads++
                    fields("deviceId" to if(wrongDevice) "nas-b" else "nas-a", "operationId" to params.text("operationId"), "feedbackId" to "nas-feedback", "diagnosticState" to "ready")
                }
                else -> error(method)
            }
        })
        val controller = ClientFeedbackController(platform, "http://localhost:61880/flash/api/rpc", nas, "nas-a:user-a") {
            if (!current) throw ClientException("session_closed")
        }
        controller.prepare(); controller.submit("diagnose", true, true)
        wrongDevice = true
        assertFailsWith<ClientException> { controller.refreshServerStatus() }
        assertEquals("queued", controller.state.nasState)
        wrongDevice = false
        val result = controller.refreshServerStatus()
        assertEquals("ready", result.nasState); assertEquals("nas-feedback", result.nasFeedbackId)
        assertEquals("materialMissing", result.appState); assertEquals(1, result.pending.size)
        assertEquals(1, submits); assertEquals(2, reads)
        current = false
        assertFailsWith<ClientException> { controller.refreshServerStatus() }
        assertEquals(2, reads)
    }

    @Test fun diagnosticProjectionKeepsActionAndRejectionWithoutSensitiveData() {
        val line = """{"timestamp":"2026-11-04T09:06:00Z","level":"warn","component":"mobile.wire","event":"mobile.wire.rpc_rejected","errorType":"IOException","message":"secret","stack":"private","fields":{"method":"users.updateProfile","code":"1002","reason":"ENTITLEMENT_REQUIRED","httpStatus":403,"count":2,"password":"secret","token":"secret","path":"/Users/private","description":"secret","scope":"private"}}"""
        val safe = assertNotNull(feedbackLogRecord(line))
        assertEquals("2026-11-04T09:06:00Z", safe.text("timestamp"))
        assertEquals("users.updateProfile", safe.obj("fields").text("method"))
        assertEquals("1002", safe.obj("fields").text("code"))
        assertEquals("ENTITLEMENT_REQUIRED", safe.obj("fields").text("reason"))
        assertEquals(403L, safe.obj("fields").number("httpStatus"))
        assertFalse(safe.toString().contains("secret")); assertFalse(safe.toString().contains("private"))
        assertNull(feedbackLogRecord("not json"))
        assertTrue(feedbackLogRecord("""{"event":"feedback.test","fields":{"code":"Bearer secret","method":"https://private/path","reason":"free text"}}""")!!.obj("fields").isEmpty())
    }

    @Test fun sessionChangeDuringSubmitLeavesOnlyTheOriginalAccountsUnconfirmedOperation() = runTest {
        val p = Platform()
        var current = true
        var sent = 0
        val nas = ServerFeedbackApi("nas-a", ServerAccountTransport { method, params, _ ->
            assertEquals("feedback.submit", method)
            sent++
            current = false
            fields("deviceId" to "nas-a", "operationId" to params.text("operationId"),
                "feedbackId" to "late", "diagnosticState" to "queued")
        })
        fun account(user: String) = ClientFeedbackController(p, "http://localhost:61880/flash/api/rpc", nas, "nas-a:$user") {
            if (!current) throw ClientException("session_closed")
        }
        val first = account("member")
        first.prepare()
        val id = first.submit("first", false, true).draft!!.submissionId
        assertTrue(p.saved.values.none { "late" in it })
        assertFailsWith<ClientException> { first.refreshServerStatus() }
        current = true
        assertTrue(account("admin").prepare().pending.isEmpty())
        val restored = account("member").resume(id)
        assertEquals("uncertain", restored.nasState)
        assertNull(restored.nasFeedbackId)
        assertEquals(1, sent)
    }

    @Test fun sessionChangeDuringReceiptReadCannotPersistLateResult() = runTest {
        val p = Platform(); var current = true
        val nas = ServerFeedbackApi("nas-a", ServerAccountTransport { method, params, _ ->
            when (method) {
                "feedback.submit" -> fields("deviceId" to "nas-a", "operationId" to params.text("operationId"), "diagnosticState" to "queued")
                "feedback.status" -> {
                    current = false
                    fields("deviceId" to "nas-a", "operationId" to params.text("operationId"), "feedbackId" to "nas-feedback", "diagnosticState" to "ready")
                }
                else -> error(method)
            }
        })
        val controller = ClientFeedbackController(p, "http://localhost:61880/flash/api/rpc", nas, "nas-a:user-a") {
            if (!current) throw ClientException("session_closed")
        }
        controller.prepare(); controller.submit("original", false, true)
        val stored = p.saved.toMap()
        assertFailsWith<ClientException> { controller.refreshServerStatus() }
        assertEquals(stored, p.saved)
        assertEquals("queued", controller.state.nasState)
        assertNull(controller.state.nasFeedbackId)
    }

}
