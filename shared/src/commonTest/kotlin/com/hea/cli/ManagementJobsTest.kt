package com.hea.cli

import com.hea.cli.mobile.miniapp.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class ManagementJobsTest {
    private fun json(raw: String) = Json.parseToJsonElement(raw).jsonObject
    private fun host(call: suspend (String, JsonObject) -> JsonObject) = ManagementHost(object : ManagementWire {
        override suspend fun call(method: String, params: JsonObject, mutation: Boolean): JsonObject {
            assertFalse(mutation)
            return call(method, params)
        }
        override fun sha256(value: String) = error("not needed")
    })
    @Test fun albumReanalysisOnlyExposesCountersAndReportsPartialFailure() = runTest {
        val host = host { method, params ->
            assertEquals("jobs.query", method)
            assertEquals("gallery.reanalyze", params["kind"]?.jsonPrimitive?.content)
            json("""{"items":[{"jobId":"album","state":"completed","kind":"gallery.reanalyze","result":{"processedFiles":2,"skippedFiles":1,"failedFiles":3,"detail":"private"}}]}""")
        }
        val result = host.invoke("rpc", json("""{"method":"management.jobs","kind":"gallery.reanalyze"}""")).jsonObject
        val row = result.getValue("items").jsonArray.single().jsonObject
        assertEquals("partialFailed", row.getValue("displayState").jsonPrimitive.content)
        assertEquals(json("""{"processedFiles":2,"skippedFiles":1,"failedFiles":3}"""), row["albumCounts"])
        assertFalse("private" in result.toString())
    }
    @Test fun listUsesAuthenticatedMineAndPartialFailureIsNotSuccess() = runTest {
        val host = host { method, params ->
            assertEquals("jobs.query", method)
            assertEquals("mine", params["scope"]!!.jsonPrimitive.content)
            assertFalse("ownerId" in params)
            assertFalse("states" in params)
            json("""{"items":[{"jobId":"dir","state":"completed","kind":"storage.scan","scan":{"stage":"partialFailed","failedFiles":1},"result":{"internal":"secret"},"error":"private path"}],"pagination":{"hasMore":false}}""")
        }
        val result = host.invoke("rpc", json("""{"method":"management.jobs","ownerId":"other"}""")).jsonObject
        val row = result["items"]!!.jsonArray.single().jsonObject
        assertEquals("partialFailed", row["displayState"]!!.jsonPrimitive.content)
        assertFalse("result" in row); assertFalse("error" in row)
        assertTrue(row["hasError"]!!.jsonPrimitive.boolean)
    }
    @Test fun directoryLookupTraversesPagesAndMatchesFullTarget() = runTest {
        var calls = 0
        val host = host { method, params ->
            assertEquals("jobs.query", method); calls++
            assertEquals(calls, params["pagination"]!!.jsonObject["page"]!!.jsonPrimitive.int)
            assertEquals(0, params["states"]!!.jsonArray.size)
            assertFalse("scope" in params)
            if (calls == 1) json("""{"items":[{"jobId":"wrong","state":"completed","scan":{"target":{"spaceId":"other","path":"photos"}}}],"pagination":{"hasMore":true}}""")
            else json("""{"items":[{"jobId":"stable","runId":"round2","state":"running","scan":{"target":{"spaceId":"disk","path":"photos"},"trigger":"background"}}],"pagination":{"hasMore":false}}""")
        }
        val row = host.invoke("rpc", json("""{"method":"management.scanTask","target":{"spaceId":"disk","path":"photos"}}""")).jsonObject["job"]!!.jsonObject
        assertEquals(2, calls); assertEquals("stable", row["jobId"]!!.jsonPrimitive.content)
        assertEquals("round2", row["runId"]!!.jsonPrimitive.content)
    }
    @Test fun getReadsStableTaskAgainAndHistoryExplicitlyRequestsTerminalStates() = runTest {
        var calls = 0
        val host = host { method, params ->
            calls++
            if (method == "jobs.query") {
                assertEquals("all", params["scope"]!!.jsonPrimitive.content)
                assertEquals(listOf("completed", "failed", "cancelled", "interrupted"), params["states"]!!.jsonArray.map { it.jsonPrimitive.content })
                json("""{"items":[],"pagination":{"hasMore":false}}""")
            } else {
                assertEquals("jobs.get", method); assertEquals("stable", params["jobId"]!!.jsonPrimitive.content)
                json("""{"jobId":"stable","runId":"new-round","state":"running","scan":{"trigger":"background"}}""")
            }
        }
        host.invoke("rpc", json("""{"method":"management.jobs","scope":"all","view":"history"}"""))
        val result = host.invoke("rpc", json("""{"method":"management.job","jobId":"stable"}""")).jsonObject
        assertEquals("new-round", result["runId"]!!.jsonPrimitive.content); assertEquals(2, calls)
    }
}
