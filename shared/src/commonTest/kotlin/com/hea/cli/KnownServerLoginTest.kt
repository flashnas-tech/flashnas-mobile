package com.hea.cli.mobile.client

import com.hea.cli.common.scope.*
import com.hea.cli.common.session.*
import com.hea.cli.protocol.common.UserIdentity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlin.test.*

class KnownServerLoginTest {
    private val original = AccountRecord(AccountScope(ServerIdentity("nas"), "uid-a"), UserIdentity("uid-a", "admin"))
    private val endpoint = ClientEndpoint("https://known.example", true, "nas")

    private class Wire : ClientWire {
        var device = "nas"
        var name = "member"
        var id = "uid-b"
        var restricted = true
        var afterLogin: () -> Unit = {}
        val calls = mutableListOf<String>()
        override suspend fun rpc(endpoint: String, method: String, params: JsonObject, token: String?): JsonObject {
            assertNull(token)
            calls += method
            return when (method) {
                ServerContract.BOOTSTRAP -> fields("server" to fields("deviceId" to device))
                ServerContract.PRE_AUTH -> {
                    assertEquals("member", params.text("userName"))
                    fields("algorithm" to "challenge_v1", "preAuthId" to "id", "salt" to "s", "challenge" to "c")
                }
                ServerContract.LOGIN -> {
                    assertEquals("member", params.text("userName"))
                    assertEquals(if (restricted) "(c(sinitial))" else "(c(sreplacement))", params.text("clientProof"))
                    afterLogin()
                    fields("context" to fields("server" to fields("deviceId" to device),
                        "user" to fields("userId" to id, "userName" to name, "needChangePassword" to restricted)),
                        "session" to fields("accessToken" to if (restricted) "limited" else "new", "expiresAt" to 1000))
                }
                else -> error("unexpected method")
            }
        }
        override fun origin(address: String, local: Boolean) = address
        override fun hash(value: String) = "($value)"
        override fun uuid() = "generation"
    }

    private suspend fun login(wire: Wire, check: () -> Unit = {}) =
        authenticateAnotherUser(original, endpoint, wire, "member", "initial", emptyMap(), check)

    @Test fun sameNameAndUnboundDeviceAreRejectedBeforeSending() = runTest {
        val wire = Wire()
        assertFailsWith<ClientException> { authenticateAnotherUser(original, endpoint, wire, "admin", "initial", emptyMap()) {} }
        assertFailsWith<ClientException> {
            authenticateAnotherUser(original, endpoint.copy(expectedDeviceId = null), wire, "member", "initial", emptyMap()) {}
        }
        assertTrue(wire.calls.isEmpty())
        wire.device = "foreign"
        assertFailsWith<ClientException> { login(wire) }
        assertEquals(listOf(ServerContract.BOOTSTRAP), wire.calls)
    }

    @Test fun oldIdWrongNameChangedDeviceAndLateResultNeverCommit() = runTest {
        for (wire in listOf(Wire().apply { id = "uid-a" }, Wire().apply { name = "other" },
                Wire().apply { afterLogin = { device = "other" } })) {
            assertFailsWith<ClientException> { login(wire) }
            assertEquals(1, wire.calls.count { it == ServerContract.LOGIN })
        }
        var active = true
        val wire = Wire().apply { afterLogin = { active = false } }
        assertFailsWith<CancellationException> { login(wire) { if (!active) throw CancellationException() } }
    }

    @Test fun switchingExitRestartAndNewPasswordLoginPreserveOriginalUser() = runTest {
        val file = object : SessionIndexFile {
            var value: String? = null
            override suspend fun read() = value
            override suspend fun replace(value: String) { this.value = value }
        }
        val secrets = object : CredentialStore {
            val values = mutableMapOf<Pair<AccountScope, CredentialRef>, String>()
            override suspend fun put(scope: AccountScope, reference: CredentialRef, token: String) { values[scope to reference] = token }
            override suspend fun read(scope: AccountScope, reference: CredentialRef) = values[scope to reference]
            override suspend fun remove(scope: AccountScope, reference: CredentialRef) { values.remove(scope to reference) }
        }
        var serial = 0
        fun reopen() = PersistentAccountSessions(file, secrets) { "ref-" + ++serial }
        val store = reopen()
        val a = store.remember(AuthenticatedClient(ClientSession("nas", "uid-a", "admin", endpoint, "first", false), "admin-grant", 1000))
        val b = store.remember(login(Wire()))
        assertEquals("uid-b", b.scope.userId)
        assertEquals(AuthorizationState.PASSWORD_CHANGE_REQUIRED, reopen().selected()!!.session.authorizationState)
        assertFailsWith<ClientException> { store.token(b, 1) }
        assertEquals("limited", store.token(b, 1, passwordOperation = true))
        store.forgetGrant(b.scope)
        assertNull(reopen().selected())
        val saved = reopen().find(b.scope)!!
        assertNull(saved.session.credential)
        assertEquals(endpoint, saved.endpoint)
        val again = store.rememberReauthenticated(authenticateSavedAccount(saved, endpoint, Wire(), "initial", emptyMap()) {}, saved) { true }
        assertFalse(again.session.permits(1))
        store.invalidateGrant(b.scope, again.session.credential!!)
        val next = reopen().find(b.scope)!!
        val authenticated = authenticateSavedAccount(next, endpoint, Wire().apply { restricted = false }, "replacement", emptyMap()) {}
        val fresh = store.rememberReauthenticated(authenticated, next) { true }
        assertEquals("new", reopen().token(fresh, 1))
        assertEquals(a, reopen().find(a.scope))
        assertEquals("admin-grant", reopen().token(a, 1))
        assertEquals(b.scope, reopen().selected()!!.scope)
        assertEquals(2, reopen().accounts().size)
    }
}
