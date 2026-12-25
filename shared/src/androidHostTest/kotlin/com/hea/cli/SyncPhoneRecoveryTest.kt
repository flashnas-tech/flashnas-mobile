package com.hea.cli

import com.hea.cli.common.logging.LogEvent
import com.hea.cli.common.logging.Logger
import com.hea.cli.mobile.client.feedbackLogRecord
import com.hea.cli.mobile.miniapp.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class SyncPhoneRecoveryTest {
    private val path = "/phone/my-photos"
    private fun enrollment(revision: Int) = buildJsonObject {
        put("folderId","f"); put("enrollmentId","member"); put("serverDeviceId","engine"); put("revision",revision)
    }
    private fun registered(paused: Boolean = true) = buildJsonObject {
        put("enrollment", enrollment(5)); put("paused",paused)
    }
    private inner class Local : SyncCoordinatorTest.Native(), PhoneRecoveryNative {
        var proof = PhoneProof(buildJsonObject { put("marker","private-proof") }, "private-certificate", "private-session")
        var shared = false
        var saves = 0
        init { record = registered() }
        override suspend fun phoneProof(id: String, path: String) = proof
        override suspend fun phoneState() = record
        override suspend fun save(value: JsonObject) {
            saves++
            proof = proof.copy(consentCurrent = true)
            super.save(value)
        }
        override suspend fun location() = buildJsonObject {
            put("localPath",path); put("locationSupported",true); put("locationBound",true); put("sharedBinding",shared)
        }
    }
    private inner class Case {
        val native = Local()
        var revision = 7
        var member = true
        var directoryAvailable = true
        var remotePath = "folder"
        var error: Throwable? = null
        var valid = true
        var loseReply = false
        var rejectRevision = false
        var afterRead: suspend () -> Unit = {}
        val calls = mutableListOf<String>()
        val writes = mutableListOf<JsonObject>()
        val wire = AccessWire { method, params, mutation ->
            assertFalse(params.toString().contains(path))
            assertFalse(params.toString().contains("private-"))
            when (method) {
                "sync.capability" -> buildJsonObject {
                    put("installed",true); put("canReviewRoot",true); put("canJoinMobileFolder",true)
                }
                "sync.status" -> {
                    assertFalse(mutation)
                    assertEquals(JsonPrimitive("f"),params["folderId"])
                    if (params.size == 1) calls += "folder" else {
                        calls += "member"
                        assertEquals(setOf("folderId","enrollmentId","serverDeviceId"),params.keys)
                        error?.let { throw it }
                        if (!member) throw SyncSessionMemberMissing()
                    }
                    buildJsonObject {
                        put("folderId","f"); put("available",directoryAvailable); put("revision",revision); put("state","waiting")
                        put("location",buildJsonObject { put("spaceId","space"); put("path",remotePath) })
                        put("devices",buildJsonArray {
                            if (member) add(buildJsonObject { put("enrollmentId","member"); put("connected",false) })
                        })
                    }.also { afterRead() }
                }
                "sync.enroll" -> {
                    assertTrue(mutation)
                    if (rejectRevision) throw SyncRevisionConflict()
                    if (writes.isEmpty()) {
                        assertEquals(JsonPrimitive(revision),params["expectedRevision"])
                        revision++
                    } else assertEquals(writes.single(),params)
                    writes += params
                    member = true
                    if (loseReply) throw java.io.IOException("lost")
                    enrollment(revision)
                }
                else -> error("unexpected RPC")
            }
        }
        val coordinator = SyncCoordinator(wire,native) { check(valid) { "session_closed" } }
        val host = SyncHost(wire, object : SyncDevice by coordinator { override val supportsSharedFolder = true })
        suspend fun review() = coordinator.folder("f").reviewPhone(path)
        suspend fun bridge(ticket: JsonElement? = null, propagate: Boolean = false, folder: String = "f") =
            host.invoke("rpc",buildJsonObject {
                put("folderId",folder)
                if (ticket == null) {
                    put("method","sync.status"); put("reviewPhonePath",path)
                } else {
                    put("method","sync.localJoin"); put("recoveryTicket",ticket)
                    if (propagate) put("confirmPropagation",true)
                }
            }).jsonObject
    }

    @Test fun currentSessionReturnsOriginalDetailWithoutWritingOrChangingPause() = runTest {
        for (paused in listOf(true,false)) with(Case()) {
            native.record = registered(paused)
            val reply = bridge()
            assertEquals(listOf("folder","member"),calls)
            assertEquals(JsonPrimitive(true),reply.getValue("local").jsonObject["joined"])
            if (paused) assertEquals(JsonPrimitive("paused"),reply.getValue("local").jsonObject["state"])
            assertFalse("recoveryTicket" in reply)
            assertFalse(reply.toString().contains("private-"))
            assertEquals(registered(paused),native.record)
            assertEquals(0,native.starts + native.saves + writes.size)
        }
    }

    @Test fun onlyConfirmedRetainedOrMissingSessionCanReauthorize() = runTest {
        for (stopped in listOf(true,false)) with(Case()) {
            member = false
            if (stopped) native.record = buildJsonObject { put("paused",true) }
            val reply = bridge()
            assertEquals(JsonPrimitive(if (stopped) "start" else "authorize"),reply["recovery"])
            assertEquals(0,native.starts + native.saves + writes.size)
            val ticket = reply.getValue("recoveryTicket")
            assertFails { bridge(ticket,folder="unrelated") }
            assertFails { bridge(JsonPrimitive("not-issued")) }
            val result = bridge(ticket)
            assertEquals(JsonPrimitive(true),result.getValue("local").jsonObject["joined"])
            assertFails { bridge(ticket) }
            assertEquals(1,writes.size)
            assertEquals(JsonPrimitive(!stopped),native.record?.get("paused"))
            assertEquals(if (stopped) 1 else 0,native.applies)
            assertEquals(listOf("folder","member"),calls.takeLast(2))
        }
    }

    @Test fun noAssumedStopOnTemporaryFailurePermissionLossOrInvalidProof() = runTest {
        for (kind in 0..8) with(Case()) {
            when (kind) {
                0 -> directoryAvailable = false
                1 -> error = java.io.IOException()
                2 -> error = SyncRevisionConflict()
                3 -> revision = 4
                4 -> native.record = buildJsonObject { put("pendingRevoke",true) }
                5 -> native.record = buildJsonObject { put("pending",buildJsonObject {}) }
                6 -> native.record = null
                7 -> afterRead = { valid = false }
                8 -> afterRead = { native.proof = native.proof.copy(session = "changed") }
            }
            assertFails { review() }
            assertEquals(0,native.saves + native.starts + writes.size)
        }
    }

    @Test fun staleApprovalAndLateReadsNeverStartOrReplaceAnotherBinding() = runTest {
        for (kind in 0..5) with(Case()) {
            member = false
            val ticket = bridge().getValue("recoveryTicket")
            when (kind) {
                0 -> revision++
                1 -> native.proof = native.proof.copy(certificate="other")
                2 -> native.proof = native.proof.copy(session="other")
                3 -> valid = false
                4 -> native.record = registered(false)
                5 -> host.invoke("rpc",buildJsonObject { put("method","sync.capability") })
            }
            assertFails { bridge(ticket) }
            assertEquals(0,native.saves + native.starts + writes.size)
        }
        with(Case()) {
            member = false
            val wait = CompletableDeferred<Unit>()
            val called = CompletableDeferred<Unit>()
            afterRead = { called.complete(Unit); wait.await() }
            val stale = async { runCatching { bridge() } }
            called.await()
            host.invoke("rpc",buildJsonObject { put("method","sync.capability") })
            wait.complete(Unit)
            assertTrue(stale.await().isFailure)
            assertEquals(0,native.starts + writes.size)
        }
    }

    @Test fun receiptRetryUsesTheSameSessionCertificateAndExactOperation() = runTest {
        with(Case()) {
            member = false
            loseReply = true
            assertFails { review().confirm!!.invoke() }
            val proof = native.proof
            native.proof = proof.copy(session="other")
            assertFails { review() }
            native.proof = proof
            loseReply = false
            remotePath = "changed"
            assertFails { review() }
            assertEquals(1,writes.size)
            remotePath = "folder"
            val retry = review()
            assertEquals(JsonPrimitive("receipt"),retry.reply["recovery"])
            retry.confirm!!.invoke()
            assertEquals(2,writes.size)
            assertEquals(writes.first(),writes.last())
            assertEquals(JsonPrimitive(true),native.record?.get("paused"))
        }
    }

    @Test fun rejectedRevisionDropsTheRequestButKeepsTheOldMemberPausedForReview() = runTest {
        with(Case()) {
            member = false
            rejectRevision = true
            assertFailsWith<SyncRevisionConflict> { review().confirm!!.invoke() }
            assertEquals(registered(),native.record)
            member = true
            revision++
            val reply = review().reply
            assertEquals(JsonPrimitive("paused"),reply.getValue("local").jsonObject["state"])
            assertNull(reply["recoveryTicket"])
            assertTrue(writes.isEmpty())
        }
    }

    @Test fun sharedGrantNeedsPropagationConsentEvenWithAnExistingMember() = runTest {
        with(Case()) {
            native.shared = true
            native.proof = native.proof.copy(consentCurrent = false)
            val ticket = bridge().getValue("recoveryTicket")
            assertFails { bridge(ticket) }
            assertEquals(0,native.saves)
            bridge(ticket,propagate=true)
            assertEquals(1,native.saves)
            assertEquals(0,native.starts + writes.size)
            assertEquals(registered(),native.record)
        }
    }

    @Test fun selectionFeedbackKeepsBranchAndCorrelationWithoutAnyPrivateValue() = runTest {
        val logs = mutableListOf<LogEvent>()
        val actual = MiniHost { _,_ ->
            currentCoroutineContext()[SyncSelectionTrace]!!.request("sync.status","12345678-1234-1234-1234-123456789012",true)
            buildJsonObject { put("recovery","authorize"); put("recoveryTicket","private-ticket") }
        }.tracePhoneSelection(Logger("mobile.sync") { logs += it }) {}
        actual.invoke("rpc",buildJsonObject {
            put("method","sync.status"); put("reviewPhonePath",path); put("folderId","private-folder")
        })
        assertEquals(3,logs.size)
        val rows = logs.map { event ->
            assertFalse(event.toString().contains(path) || event.toString().contains("private-"))
            feedbackLogRecord(buildJsonObject {
                put("event",event.event); put("component","mobile.sync")
                put("fields",buildJsonObject { event.fields.forEach { (k,v) -> put(k,v) } })
            }.toString())!!.getValue("fields").jsonObject
        }
        assertNotNull(rows.first()["operationId"])
        assertEquals(1,rows.map { it["operationId"] }.distinct().size)
        assertEquals(JsonPrimitive("authorization_needed"),rows.last()["code"])
        assertNotNull(rows[1]["requestId"])
    }
}
