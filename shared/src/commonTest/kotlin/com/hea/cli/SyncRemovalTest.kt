package com.hea.cli

import com.hea.cli.common.routing.ReplaySafety
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.mobile.client.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class SyncRemovalTest {
    private val id = "98bdad74-7764-41bb-a02d-404b83bd9001"
    private val root = "/spaces/sp_a/files"
    private val source = ClientFileSelectionSource(AccountScope(ServerIdentity("nas-a"), "user-a"),
        "generation", false, "page", root, "all", false)
    private val plain = ClientFileSelectionItem("first", "$root/one.txt", "one.txt", false)
    private val folder = ClientFileSelectionItem("second", "$root/A", "A", true)
    private fun selection(items: List<ClientFileSelectionItem> = listOf(plain, folder)) =
        ClientFileSelections.capture(ClientFileSelectionOwner(source, "choice"), items)
    private fun json(value: String) = Json.parseToJsonElement(value).jsonObject
    private val hit = json("""{"reviewId":"$id","syncFolders":[
        {"location":{"spaceId":"sp_a","path":"A/B"},"participantCount":0},
        {"location":{"spaceId":"sp_a","path":"A/C"},"participantCount":2}]}""")
    private fun job(state: String, phase: String, stopped: Int, removed: Int) = json(
        """{"jobId":"$id","ownerId":"user-a","kind":"storage.removeAfterSync","state":"$state",
        "result":{"phase":"$phase","stoppedFolders":$stopped,"totalFolders":2,"removedTargets":$removed,"totalTargets":2}}""")

    private inner class Wire : ServerAccountTransport {
        val calls = mutableListOf<String>()
        var review = hit
        var submit = json("""{"jobId":"$id"}""")
        var status = job("running", "stopping", 1, 0)
        var error: ((String) -> Unit)? = null
        var current = true
        override suspend fun call(method: String, params: JsonObject, replay: ReplaySafety): JsonObject {
            calls += method
            assertEquals(if (method == "storage.submitRemove") ReplaySafety.NON_REPLAYABLE else ReplaySafety.READ_ONLY, replay)
            error?.invoke(method)
            return when (method) {
                "storage.reviewRemove" -> {
                    assertEquals(setOf("targets", "permanent"), params.keys)
                    assertEquals(JsonPrimitive(true), params["permanent"])
                    assertEquals(json("""{"spaceId":"sp_a","path":"one.txt"}"""), params["targets"]!!.jsonArray.first())
                    assertEquals(json("""{"spaceId":"sp_a","path":"A"}"""), params["targets"]!!.jsonArray.last())
                    review
                }
                "storage.submitRemove" -> {
                    assertEquals(json("""{"reviewId":"$id","confirmParticipants":true}"""), params)
                    submit
                }
                "jobs.get" -> {
                    assertEquals(json("""{"jobId":"$id"}"""), params)
                    status
                }
                else -> fail("unexpected method")
            }
        }
        fun operation() = SyncRemoval(selection(), true, this) { current }
    }

    @Test fun entireSelectionReviewedBeforeOneSubmissionAndSeparateCompletion() = runTest {
        val wire = Wire()
        val removal = wire.operation()
        assertEquals(listOf(SyncRemovalFolder("A/B", 0), SyncRemovalFolder("A/C", 2)), removal.review())
        assertEquals(listOf("storage.reviewRemove"), wire.calls)
        assertEquals(SyncRemovalPhase.ACCEPTED, removal.submit().phase)
        assertEquals(SyncRemovalPhase.STOPPING, removal.query().phase)
        wire.status = job("running", "deleting", 2, 0)
        assertEquals(SyncRemovalPhase.DELETING, removal.query().phase)
        wire.status = job("completed", "completed", 2, 2)
        assertEquals(SyncRemovalPhase.COMPLETED, removal.query().phase)
        assertFailsWith<ClientException> { removal.submit() }
        assertEquals(1, wire.calls.count { it == "storage.submitRemove" })
    }

    @Test fun noDirectoryAndExplicitOldServiceOrEmptyAreTheOnlyOrdinaryPaths() = runTest {
        val wire = Wire()
        assertTrue(SyncRemoval(selection(listOf(plain)), false, wire) { true }.review().isEmpty())
        assertTrue(wire.calls.isEmpty())
        wire.review = json("""{"syncFolders":[]}""")
        assertTrue(wire.operation().review().isEmpty())
        wire.error = { throw ClientException("rpc_failed", "-32601") }
        assertTrue(wire.operation().review().isEmpty())
        for (code in listOf("1002", "1005", "1008", "-32602", "timeout")) {
            wire.error = { throw ClientException("rpc_failed", code) }
            assertFailsWith<ClientException> { wire.operation().review() }
        }
        assertTrue(wire.calls.all { it == "storage.reviewRemove" })
    }

    @Test fun trashOnRootAndItemRefIncludesZeroParticipantsAndNeverSendsOtherFields() = runTest {
        for ((path, expected) in listOf(
            "$root/A" to """{"spaceId":"sp_a","path":"A"}""",
            "/spaces/sp_a/items/f_123" to """{"spaceId":"sp_a","itemId":"f_123"}""",
        )) {
            val calls = mutableListOf<String>()
            val removal = SyncRemoval(selection(listOf(folder.copy(path = path))), false,
                ServerAccountTransport { method, params, replay ->
                    calls += method
                    when (method) {
                        "storage.reviewRemove" -> {
                            assertEquals(ReplaySafety.READ_ONLY, replay)
                            assertEquals(json("""{"targets":[$expected],"permanent":false}"""), params)
                            json("""{"reviewId":"$id","syncFolders":[{"location":{"spaceId":"sp_a","path":"A"},"participantCount":0}]}""")
                        }
                        "storage.submitRemove" -> {
                            assertEquals(ReplaySafety.NON_REPLAYABLE, replay)
                            assertEquals(json("""{"reviewId":"$id","confirmParticipants":true}"""), params)
                            json("""{"jobId":"$id"}""")
                        }
                        else -> fail("unexpected request")
                    }
                }) { true }
            assertFailsWith<ClientException> { removal.submit() }
            assertEquals(listOf(SyncRemovalFolder("A", 0)), removal.review())
            assertEquals(listOf("storage.reviewRemove"), calls)
            assertEquals(SyncRemovalPhase.ACCEPTED, removal.submit().phase)
            assertEquals(listOf("storage.reviewRemove", "storage.submitRemove"), calls)
        }
    }

    @Test fun wholeSelectionMustBeAdmissibleBeforeAnyRequest() = runTest {
        var calls = 0
        fun check(items: List<ClientFileSelectionItem>, local: Boolean = false) = SyncRemoval(
            ClientFileSelections.capture(ClientFileSelectionOwner(source.copy(local = local), "fixed"), items),
            false, ServerAccountTransport { _, params, _ ->
                calls++
                assertEquals(1024, params.getValue("targets").jsonArray.size)
                json("""{"syncFolders":[]}""")
            }) { true }
        val many = List(1025) { folder.copy(path = "$root/$it") }
        for (invalid in listOf(emptyList(), many, listOf(plain, folder.copy(path = root)),
            listOf(plain, folder.copy(path = "$root/A/../B")))) {
            assertFailsWith<ClientException> { check(invalid).review() }
        }
        assertFailsWith<ClientException> { check(listOf(folder), local = true).review() }
        assertEquals(0, calls)
        val valid = check(many.take(1024))
        assertEquals(emptyList(), valid.review())
        assertFailsWith<ClientException> { valid.submit() }
        assertFailsWith<ClientException> { valid.review() }
        assertEquals(1, calls)
    }

    @Test fun explicitRejectionIsNotAnUncertainAcknowledgement() = runTest {
        for (code in listOf("permission_denied", "unauthenticated", "entitlement_required", "online_required")) {
            val wire = Wire()
            val removal = wire.operation()
            removal.review()
            wire.error = { throw ClientException(code) }
            assertEquals(code, assertFailsWith<ClientException> { removal.submit() }.code)
            assertEquals(listOf("storage.reviewRemove", "storage.submitRemove"), wire.calls)
        }
    }

    @Test fun missingReceiptNeverFollowsAnotherIdAndUnknownCountersAreNotInvented() = runTest {
        val wire = Wire()
        val removal = wire.operation()
        removal.review()
        wire.submit = json("""{"jobId":"unrelated"}""")
        fun state(name: String) = json("""{"jobId":"$id","ownerId":"user-a",
            "kind":"storage.removeAfterSync","state":"$name","result":null}""")
        wire.status = state("pending")
        assertEquals(SyncRemovalStatus(SyncRemovalPhase.ACCEPTED), removal.submit())
        wire.status = state("completed")
        assertEquals(SyncRemovalStatus(SyncRemovalPhase.UNKNOWN), removal.query())
        wire.status = job("failed", "changed", 2, 0)
        assertEquals(SyncRemovalStatus(SyncRemovalPhase.CHANGED, 2, 0), removal.query())
        wire.status = job("failed", "needsReview", 2, 1)
        assertEquals(SyncRemovalStatus(SyncRemovalPhase.UNKNOWN, 2, 1), removal.query())
        wire.error = { wire.current = false }
        assertFailsWith<CancellationException> { removal.query() }
        assertEquals(1, wire.calls.count { it == "storage.submitRemove" })
    }

    @Test fun missingOrOutOfScopeInputsNeverAuthorizeAWrite() = runTest {
        val wire = Wire()
        for (bad in listOf("{}", """{"reviewId":"bad","syncFolders":[]}""",
            hit.toString().replace("A/B", "AB"), hit.toString().replace("sp_a", "sp_b"),
            hit.toString().replace("A/B", "A/C"), hit.toString().replace(":0", ":-1"),
            hit.toString().replace(":0", ":\"0\""), hit.toString().replace(id, ""),
            hit.toString().replace("participantCount", "missing"), hit.toString().replace("A/C", "A/../C"),
            hit.toString().replace("A/C", "A//C"))) {
            wire.review = json(bad)
            val removal = wire.operation()
            assertFailsWith<ClientException> { removal.review() }
            assertFailsWith<ClientException> { removal.submit() }
        }
        assertTrue(wire.calls.all { it == "storage.reviewRemove" })
    }

    @Test fun invalidatedSelectionBeforeOrDuringNetworkCannotAuthorizeNewOwner() = runTest {
        val wire = Wire()
        val removal = wire.operation()
        removal.review()
        wire.current = false
        assertFailsWith<CancellationException> { removal.submit() }
        wire.current = true
        wire.error = { wire.current = false }
        assertFailsWith<CancellationException> { wire.operation().review() }
        assertEquals(listOf("storage.reviewRemove", "storage.reviewRemove"), wire.calls)
    }

    @Test fun lostReplyAndDuplicateTapCanOnlyReadOriginalJob() = runTest {
        val wire = Wire()
        val removal = wire.operation()
        removal.review()
        wire.error = { if (it == "storage.submitRemove") throw ClientException("transport_failed") }
        val first = async { removal.submit() }
        val second = async { runCatching { removal.submit() } }
        assertEquals(SyncRemovalPhase.STOPPING, first.await().phase)
        assertTrue(second.await().isFailure)
        assertEquals(listOf("storage.reviewRemove", "storage.submitRemove", "jobs.get"), wire.calls)
        wire.error = { throw ClientException("transport_failed") }
        assertEquals(SyncRemovalPhase.UNKNOWN, removal.query().phase)
    }

    @Test fun changedReviewDoesNotRetryOrQueryANewJob() = runTest {
        val wire = Wire()
        val removal = wire.operation()
        removal.review()
        wire.error = { throw ClientException("conflict", "1005") }
        assertEquals(SyncRemovalPhase.CHANGED, removal.submit().phase)
        assertEquals(listOf("storage.reviewRemove", "storage.submitRemove"), wire.calls)
    }

    @Test fun aTerminalResultCannotBeReplacedByAnOfflineRefresh() {
        for (phase in SyncRemovalPhase.entries) {
            val queryable = phase in setOf(SyncRemovalPhase.ACCEPTED, SyncRemovalPhase.STOPPING,
                SyncRemovalPhase.DELETING, SyncRemovalPhase.UNKNOWN)
            assertEquals(queryable, SyncRemovalStatus(phase).canQuery, phase.toString())
        }
    }

    @Test fun failureAndPartialCompletionStayDistinctAndCountsMustAgree() = runTest {
        val wire = Wire()
        val removal = wire.operation()
        removal.review()
        removal.submit()
        val completed = job("completed", "completed", 2, 2).toString()
        val cases = listOf(
            job("failed", "stopFailed", 1, 0) to SyncRemovalPhase.STOP_FAILED,
            job("failed", "changed", 2, 0) to SyncRemovalPhase.CHANGED,
            job("failed", "deleteFailed", 2, 0) to SyncRemovalPhase.DELETE_FAILED,
            job("failed", "deleteFailed", 2, 1) to SyncRemovalPhase.PARTIAL,
            job("interrupted", "deleting", 2, 0) to SyncRemovalPhase.UNKNOWN,
            job("completed", "completed", 2, 1) to SyncRemovalPhase.UNKNOWN,
            job("failed", "completed", 2, 2) to SyncRemovalPhase.UNKNOWN,
            job("running", "deleting", 1, 0) to SyncRemovalPhase.UNKNOWN,
            json(completed.replace("user-a", "user-b")) to SyncRemovalPhase.UNKNOWN,
            json(completed.replace(id, "other")) to SyncRemovalPhase.UNKNOWN,
            json(completed.replace("removeAfterSync", "scan")) to SyncRemovalPhase.UNKNOWN,
        )
        for ((status, expected) in cases) {
            wire.status = status
            assertEquals(expected, removal.query().phase, status.toString())
        }
    }
}
