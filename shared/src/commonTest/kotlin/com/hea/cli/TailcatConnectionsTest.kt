package com.hea.cli

import com.hea.cli.common.scope.*
import com.hea.cli.mobile.client.*
import com.hea.cli.mobile.miniapp.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class TailcatConnectionsTest {
    private val scope = AccountScope(ServerIdentity("nas"), "member")
    private fun response() = fields("lanAuthorized" to true, "schemaVersion" to 1, "provider" to "tailcat", "deviceId" to "nas",
        "userId" to "member", "port" to 38493, "capability" to "private-tailcat-fixture")
    @Test fun optionalSyncPortSurvivesProtectedCacheAndAccountRebinding() = runTest {
        for (extra in listOf(fields(),fields("syncPort" to 22000),buildJsonObject { put("syncPort",JsonNull) })) {
            val connection=TailcatConnections(scope,{}, { _,_->JsonObject(response()+extra) }).read()
            val expected=extra["syncPort"]?.jsonPrimitive?.intOrNull
            assertEquals(expected,connection.syncPort)
            val stored=Json.parseToJsonElement(connection.encodeForSecretStorage()).jsonObject
            val rebound=decodeTailcatMaterial(stored).forAccount(AccountScope(scope.server,"another"))
            assertEquals(expected,rebound.syncPort)
            assertEquals(connection.capabilityForTransport(),rebound.capabilityForTransport())
            assertEquals("another",rebound.scope.userId)
            assertFalse(rebound.toString().contains("private-tailcat"))
            if(expected==null)assertFalse("syncPort" in stored)
        }
    }
    @Test fun rejectsMalformedOrHttpAliasedSyncPort() = runTest {
        for (value in listOf(JsonPrimitive(0),JsonPrimitive(-1),JsonPrimitive(65536),JsonPrimitive(38493),JsonPrimitive("22000"),JsonPrimitive(1.5),fields())) {
            val api=TailcatConnections(scope,{}, { _,_->JsonObject(response()+("syncPort" to value)) })
            assertEquals("invalid_response",assertFailsWith<ClientException>{api.read()}.code)
        }
    }
    @Test fun rejectsLegacyNasWithoutLanAuthenticationAttestation() = runTest {
        for (row in listOf(JsonObject(response() - "lanAuthorized"), JsonObject(response() + fields("lanAuthorized" to false)))) {
            assertEquals("p2p_local_login_required", assertFailsWith<ClientException> { TailcatConnections(scope, {}, { _, _ -> row }).read() }.code)
        }
    }
    @Test fun capturesAccountAndOnlyRequestsConnectionWithoutControls() = runTest {
        val calls = mutableListOf<String>()
        val api = TailcatConnections(scope, {}, { method, params ->
            calls += method
            assertEquals(fields("expectedDeviceId" to "nas"), params)
            response()
        })
        val connection = api.read()
        assertEquals(scope, connection.scope)
        assertEquals(38493, connection.port)
        assertEquals("private-tailcat-fixture", connection.capabilityForTransport())
        assertFalse(connection.toString().contains("private-tailcat-fixture"))
        assertEquals(listOf("remoteAccessor.clientConnection"), calls)
    }
    @Test fun rejectsOtherNasOrUserWithoutExposingRawResponse() = runTest {
        for (key in listOf("deviceId", "userId")) {
            val api = TailcatConnections(scope, {}, { _, _ -> JsonObject(response() + fields(key to "other")) })
            val error = assertFailsWith<ClientException> { api.read() }
            assertEquals("identity_mismatch", error.code)
            assertFalse(error.toString().contains("private-tailcat"))
        }
    }
    @Test fun rejectsMalformedConnectionFields() = runTest {
        val changes = listOf("schemaVersion" to JsonPrimitive(2), "schemaVersion" to JsonPrimitive("1"),
            "provider" to JsonPrimitive("custom"), "port" to JsonPrimitive(0), "port" to JsonPrimitive(65536),
            "port" to JsonPrimitive(1.5), "port" to JsonPrimitive("38493"), "port" to JsonNull,
            "capability" to JsonPrimitive(""), "capability" to JsonPrimitive("a b"),
            "capability" to JsonPrimitive("x\ny"), "capability" to JsonPrimitive("é"),
            "capability" to JsonPrimitive("a".repeat(4097)), "capability" to JsonPrimitive(123))
        for ((key, value) in changes) {
            val api = TailcatConnections(scope, {}, { _, _ -> JsonObject(response() + (key to value)) })
            assertEquals("invalid_response", assertFailsWith<ClientException> { api.read() }.code, key)
        }
        for (key in response().keys) {
            val api = TailcatConnections(scope, {}, { _, _ -> JsonObject(response() - key) })
            assertFailsWith<ClientException> { api.read() }
        }
    }
    @Test fun sessionChangeBeforeRequestSendsNothing() = runTest {
        var calls = 0
        val api = TailcatConnections(scope, { fail("session_closed") }, { _, _ -> calls++; response() })
        assertEquals("session_closed", assertFailsWith<ClientException> { api.read() }.code)
        assertEquals(0, calls)
    }
    @Test fun delayedResponseCannotCrossAccountOrLoginGeneration() = runTest {
        var current = true
        val waiting = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val api = TailcatConnections(scope, { if (!current) fail("session_closed") }, { _, _ ->
            waiting.complete(Unit); release.await(); response()
        })
        val result = async { runCatching { api.read() } }
        waiting.await(); current = false; release.complete(Unit)
        assertEquals("session_closed", (result.await().exceptionOrNull() as ClientException).code)
    }
    @Test fun cancellationCannotReturnMaterialsEvenIfWireIgnoresCancellation() = runTest {
        val waiting = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var delivered = false
        val api = TailcatConnections(scope, {}, { _, _ -> withContext(NonCancellable) {
            waiting.complete(Unit); release.await(); response()
        } })
        val job = launch { api.read(); delivered = true }
        waiting.await(); job.cancel(); release.complete(Unit); job.join()
        assertFalse(delivered)
    }
    @Test fun rejectionDoesNotReplayOrEnable() = runTest {
        var calls = 0
        val api = TailcatConnections(scope, {}, { _, _ -> calls++; fail("unavailable") })
        assertEquals("unavailable", assertFailsWith<ClientException> { api.read() }.code)
        assertEquals(1, calls)
    }
    @Test fun miniappCannotRequestNativeConnectionMaterials() = runTest {
        var calls = 0
        val host = AccessHost(AccessWire { _, _, _ -> calls++; response() }, deviceId = "nas")
        for (method in listOf("remoteAccessor.clientConnection", "remote.clientConnection")) {
            assertFailsWith<IllegalArgumentException> { host.invoke("rpc", fields("method" to method)) }
        }
        assertEquals(0, calls)
    }
}
