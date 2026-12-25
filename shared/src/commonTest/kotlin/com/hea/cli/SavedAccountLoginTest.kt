package com.hea.cli.mobile.client

import com.hea.cli.common.scope.*
import com.hea.cli.common.session.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlin.test.*

class SavedAccountLoginTest {
    private val scope = AccountScope(ServerIdentity("saved-nas"), "saved-user")
    private val candidate = ClientEndpoint("http://known.example", true, scope.server.deviceId)
    private val saved = StoredAccount(SavedSession(AccountRecord(scope, UserIdentity(scope.userId, "known-user")),
        null, null, AuthorizationState.LOGIN_REQUIRED), candidate, personalRoot = null)
    private class Wire : ClientWire {
        val calls = mutableListOf<String>()
        var device = "saved-nas"; var user = "saved-user"; var failLogin = false
        var afterLogin: () -> Unit = {}
        override suspend fun rpc(endpoint: String, method: String, params: JsonObject, token: String?): JsonObject {
            calls += method; assertNull(token)
            return when (method) {
                ServerContract.BOOTSTRAP -> fields("server" to fields("deviceId" to device))
                ServerContract.PRE_AUTH -> {
                    assertEquals("known-user", params.text("userName"))
                    fields("algorithm" to "challenge_v1", "preAuthId" to "id", "salt" to "salt", "challenge" to "challenge")
                }
                ServerContract.LOGIN -> {
                    assertEquals("hash(challengehash(saltpassword))", params.text("clientProof"))
                    assertFalse(params.toString().contains("\"password\""))
                    if (failLogin) fail("unauthenticated")
                    afterLogin()
                    fields("context" to fields("server" to fields("deviceId" to device),
                        "user" to fields("userId" to user, "userName" to "known-user")),
                        "session" to fields("accessToken" to "new-token", "expiresAt" to 1000))
                }
                else -> error("unexpected_method")
            }
        }
        override fun origin(address: String, local: Boolean) = address
        override fun hash(value: String) = "hash($value)"
        override fun uuid() = "new-generation"
    }
    @Test fun expiredSavedAccountAuthenticatesAndKeepsHttpCandidate() = runTest {
        val wire = Wire()
        val result = authenticateSavedAccount(saved, candidate, wire, "password", emptyMap()) {}
        assertEquals(scope.userId, result.session.userId)
        assertEquals(candidate, result.session.candidate)
        assertEquals(listOf(ServerContract.BOOTSTRAP, ServerContract.PRE_AUTH, ServerContract.LOGIN), wire.calls)
    }
    @Test fun wrongDeviceNeverReceivesPasswordProof() = runTest {
        val wire = Wire().apply { device = "other" }
        assertEquals("identity_mismatch", assertFailsWith<ClientException> {
            authenticateSavedAccount(saved, candidate, wire, "password", emptyMap()) {}
        }.code)
        assertEquals(listOf(ServerContract.BOOTSTRAP), wire.calls)
    }
    @Test fun wrongUserAndLateGenerationCannotBecomeSavedResult() = runTest {
        val wire = Wire().apply { user = "other" }
        assertFailsWith<ClientException> { authenticateSavedAccount(saved, candidate, wire, "password", emptyMap()) {} }
        var current = true
        wire.user = scope.userId; wire.afterLogin = { current = false }
        assertFailsWith<CancellationException> {
            authenticateSavedAccount(saved, candidate, wire, "password", emptyMap()) { if (!current) throw CancellationException() }
        }
    }
    @Test fun sameNameOnSameComputerWithNewUserIdHasItsOwnSavedLoginIssue() = runTest {
        val wire = Wire().apply { user = "new-user" }
        val error = assertFailsWith<ClientException> {
            authenticateSavedAccount(saved, candidate, wire, "password", emptyMap()) {}
        }
        assertEquals("identity_mismatch", error.code)
        assertEquals(SessionFailure.IDENTITY, sessionFailure(error.code))
        assertEquals("saved_account_mismatch", error.savedLoginIssue().code)
        assertEquals("", error.savedLoginIssue().detail)
        assertEquals(1, wire.calls.count { it == ServerContract.LOGIN })
    }
    @Test fun verifyComputerBeforeAccountAndKeepUnrelatedFailuresDistinct() = runTest {
        for (changeAfterLogin in listOf(false, true)) {
            val wire = Wire().apply {
                if (changeAfterLogin) afterLogin = { device = "other"; user = "other" }
                else device = "other"
            }
            val error = assertFailsWith<ClientException> {
                authenticateSavedAccount(saved, candidate, wire, "password", emptyMap()) {}
            }
            assertEquals("saved_computer_mismatch", error.savedLoginIssue().code)
            assertEquals(if (changeAfterLogin) 1 else 0, wire.calls.count { it == ServerContract.LOGIN })
        }
        for (code in listOf("unavailable", "unauthenticated", "network_changed", "invalid_response", "session_closed")) {
            val original = ClientException(code)
            assertSame(original, original.savedLoginIssue())
        }
    }
    @Test fun rejectionIsNotReplayed() = runTest {
        val wire = Wire().apply { failLogin = true }
        assertFailsWith<ClientException> { authenticateSavedAccount(saved, candidate, wire, "password", emptyMap()) {} }
        assertEquals(1, wire.calls.count { it == ServerContract.LOGIN })
    }
    @Test fun unboundCandidateRejectedBeforeIo() = runTest {
        val wire = Wire()
        assertFailsWith<ClientException> { authenticateSavedAccount(saved, candidate.copy(expectedDeviceId = null), wire, "password", emptyMap()) {} }
        assertTrue(wire.calls.isEmpty())
    }
    @Test fun nativeReloginRequiresTheExactSavedCandidateAndMaterialReference() = runTest {
        val native = candidate.copy(address = "https://tailcat-fixture.invalid", lan = false,
            connectionPath = ConnectionPath.UNKNOWN, transport = EndpointTransport.TAILCAT)
        val account = saved.copy(endpoint = native, tailcatCredential = CredentialRef("native-ref"))
        val wire = Wire()
        assertFailsWith<ClientException> { authenticateSavedAccount(saved, native, wire, "password", emptyMap()) {} }
        assertFailsWith<ClientException> { authenticateSavedAccount(account, native.copy(address = "https://other.invalid"), wire, "password", emptyMap()) {} }
        assertTrue(wire.calls.isEmpty())
        assertEquals(native, authenticateSavedAccount(account, native, wire, "password", emptyMap()) {}.session.candidate)
    }
}
