package com.hea.cli.mobile.client

import com.hea.cli.common.routing.*
import com.hea.cli.common.scope.*
import com.hea.cli.common.session.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class RemoteHttpAuthorizationTest {
    @Test fun providerResponsesCannotRevokeTheAccountGate() = runTest {
        val gate = AccountAuthorization()
        val scope = AccountScope(ServerIdentity("fixture"), "member")
        val lease = gate.activate(scope, "fixture-token")
        var rejections = 0
        val requests = AuthorizedRequests(AccountAuthorizationLease(lease, gate), {
            clientAuthorizationFailure(it as? ClientException, true)
        }) { rejections++ }
        try {
            for (status in listOf(401, 403, 429, 503)) {
                val failure = ClientException("http_failed", "$status", remoteHttpFailure(status, "9", 0))
                assertFailsWith<ClientException> { requests.run { throw failure } }
                gate.requireAccess(lease)
            }
            assertEquals(0, rejections)
            assertFailsWith<AuthorizationRequired> { requests.run { throw clientRpcFailure("1001") } }
            assertEquals(1, rejections)
        } finally { requests.close() }
    }

    @Test fun malformedRpcCannotSupplyAnAuthenticationDecision() {
        val error = fields("code" to 1001)
        for (response in listOf(fields("error" to error),
            fields("jsonrpc" to "2.0", "id" to "other", "error" to error),
            fields("jsonrpc" to "1.0", "id" to "request", "error" to error),
            fields("jsonrpc" to "2.0", "id" to "request", "error" to error, "result" to fields()))) {
            assertEquals("invalid_response", assertFailsWith<ClientException> {
                validateNasRpcEnvelope(response, "request")
            }.code)
        }
        validateNasRpcEnvelope(fields("jsonrpc" to "2.0", "id" to "request", "error" to error), "request")
        assertEquals(AuthorizationFailure.LOGIN_REQUIRED, clientAuthorizationFailure(clientRpcFailure("1001"), true))
        assertEquals(AuthorizationFailure.PASSWORD_CHANGE_REQUIRED, clientAuthorizationFailure(clientRpcFailure("1012"), true))
    }

    @Test fun httpSourceWinsOverNumericOrSemanticErrorCode() {
        for (code in listOf("unauthenticated", "rpc_failed", "http_failed", "http_401")) {
            val error = ClientException(code, "1001", remoteHttpFailure(401, nowEpochMillis = 0))
            assertEquals(AuthorizationFailure.NONE, clientAuthorizationFailure(error, true))
        }
        assertEquals(AuthorizationFailure.NONE, clientAuthorizationFailure(ClientException("http_failed", "1001"), true))
        assertEquals(SessionFailure.OTHER, sessionFailure("401"))
        assertEquals(SessionFailure.OTHER, sessionFailure("http_401"))
    }

    @Test fun htmlEvidenceIsMimeBasedAndDoesNotGuessTheProvider() {
        assertTrue(isHtmlResponse(" Text/HTML; charset=utf-8"))
        assertTrue(isHtmlResponse("application/xhtml+xml"))
        assertFalse(isHtmlResponse("application/json"))
        assertFalse(isHtmlResponse(null))
        assertEquals(RemoteFailureKind.ACCESS_BLOCKED,
            remoteHttpFailure(200, nowEpochMillis = 0, expectedJsonButReceivedHtml = true)?.kind)
        assertEquals(9000L, remoteHttpFailure(429, "9", 0)?.retryAfterMillis)
    }
}
