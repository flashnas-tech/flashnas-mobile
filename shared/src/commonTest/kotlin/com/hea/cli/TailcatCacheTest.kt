package com.hea.cli.mobile.client

import com.hea.cli.common.scope.*
import com.hea.cli.common.session.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class TailcatCacheTest {
    private class Index : SessionIndexFile {
        var raw: String? = null
        var fail = false
        var afterWrite: () -> Unit = {}
        override suspend fun read() = raw
        override suspend fun replace(value: String) { if (fail) error("write_failed"); raw = value; afterWrite() }
    }
    private class Secrets : CredentialStore {
        val data = mutableMapOf<Pair<AccountScope, CredentialRef>, String>()
        val serverData = mutableMapOf<Pair<ServerIdentity, CredentialRef>, String>()
        override suspend fun readServer(server: ServerIdentity, reference: CredentialRef): String? {
            if (locked) fail("credential_unavailable")
            return serverData[server to reference]
        }
        override suspend fun putServer(server: ServerIdentity, reference: CredentialRef, material: String) {
            if (failPut) error("secret_write_failed")
            check(server to reference !in serverData)
            serverData[server to reference] = material; afterPut()
        }
        override suspend fun removeServer(server: ServerIdentity, reference: CredentialRef) {
            if (failDelete) error("delete_failed")
            serverData.remove(server to reference)
        }
        var locked = false
        var failDelete = false
        var failPut = false
        var afterPut: () -> Unit = {}
        override suspend fun read(scope: AccountScope, reference: CredentialRef): String? {
            if (locked) fail("credential_unavailable")
            return data[scope to reference]
        }
        override suspend fun put(scope: AccountScope, reference: CredentialRef, token: String) {
            if (failPut) error("secret_write_failed")
            check(scope to reference !in data)
            data[scope to reference] = token; afterPut()
        }
        override suspend fun remove(scope: AccountScope, reference: CredentialRef) {
            if (failDelete) error("delete_failed")
            data.remove(scope to reference)
        }
    }
    private class Fixture {
        val index = Index(); val secrets = Secrets(); var serial = 0
        fun open() = PersistentAccountSessions(index, secrets) { "fixture-${++serial}" }
        val store = open()
        suspend fun login(device: String = "nas-a", user: String = "user-a"): StoredAccount = store.remember(
            AuthenticatedClient(ClientSession(device, user, "same-name", ClientEndpoint("http://127.0.0.1:3000", true, device), "epoch", false),
                "LOGIN-$device-$user", 1000, personalRoot = "/spaces/sp_$user/files"))
        suspend fun save(a: StoredAccount, value: String = "PRIVATE-${a.scope.server.deviceId}-${a.scope.userId}", guard: () -> Unit = {}) =
            store.rememberTailcatConnection(a.scope, a.session.credential!!, TailcatConnection(a.scope, 39090, value), 1, guard)
        suspend fun read(a: StoredAccount) = store.tailcatConnection(a.scope, a.session.credential) {}
    }

    private fun response(a: StoredAccount, value: String) = fields("lanAuthorized" to true, "schemaVersion" to 1,
        "provider" to "tailcat", "deviceId" to a.scope.server.deviceId, "userId" to a.scope.userId, "port" to 39090, "capability" to value)

    @Test fun importedNativeLoginCommitsBothSecretsOrNeitherAndSurvivesRestart() = runTest {
        val f = Fixture()
        val scope = AccountScope(ServerIdentity("nas-a"), "member")
        val payload = "JJi_VfEUcHJpdmF0ZS10ZXN0LWNoYW5uZWwBBW5hcy1hA05BUwDMKfYC"
        val target = importedServer(NAS_LINK + payload, { address, _ -> address }, "attempt")
        assertTrue(target.candidates.single() == target.nativeCandidate)
        val native = assertNotNull(target.native)
        assertTrue(native.capabilityForTransport() == "private-test-channel")
        assertEquals(39103, native.port)
        val connection = native.bindAuthenticatedAccount(scope)
        val auth = AuthenticatedClient(ClientSession(scope.server.deviceId, scope.userId, "Member",
            target.nativeCandidate!!, "epoch", false), "login-secret", 1000)
        f.index.fail = true
        assertFails { f.store.rememberWithConnection(auth, connection) { true } }
        assertNull(f.store.selected())
        assertTrue(f.secrets.serverData.isEmpty())
        assertTrue(f.secrets.data.isEmpty())
        f.index.fail = false
        val account = f.store.rememberWithConnection(auth, connection) { true }
        val reopened = f.open()
        assertEquals(account, reopened.selected())
        assertEquals("login-secret", reopened.token(account, 1))
        val transport = reopened.tailcatConnection(scope, account.session.credential) {}
        assertEquals("private-test-channel", transport!!.capabilityForTransport())
        assertEquals(22001, transport.syncPort)
        assertFalse(f.index.raw!!.contains("private-test-channel"))
        assertFalse(f.index.raw!!.contains("login-secret"))
    }

    @Test fun connectionPresentationTracksCommittedServerStateAndClear() = runTest {
        val f = Fixture(); val a = f.login(); val b = f.login("nas-b")
        assertEquals(P2pConnectionState.MISSING, f.store.connectionState(a.scope.server))
        f.save(a)
        assertEquals(P2pConnectionState.SAVED, f.open().connectionState(a.scope.server))
        assertEquals(P2pConnectionState.MISSING, f.store.connectionState(b.scope.server))
        f.store.clearServerConnection(a.scope.server)
        assertEquals(P2pConnectionState.CLEARED, f.open().connectionState(a.scope.server))
        f.store.allowServerConnection(a.scope.server)
        assertEquals(P2pConnectionState.MISSING, f.store.connectionState(a.scope.server))
        f.save(a)
        f.secrets.locked = true
        assertFailsWith<ClientException> { f.store.connectionState(a.scope.server) }
    }

    @Test fun reauthenticationCommitRequiresSameCapturedAccountAndKeepsTransport() = runTest {
        val f = Fixture(); val a = f.login(); f.save(a, "PRIVATE-old")
        fun authenticated() = AuthenticatedClient(ClientSession(a.scope.server.deviceId, a.scope.userId, "same-name",
            a.endpoint!!, "new-epoch", false), "NEW-LOGIN", 2000)
        f.store.forgetGrant(a.scope)
        assertEquals("session_changed", assertFailsWith<ClientException> {
            f.store.rememberReauthenticated(authenticated(), a) { true }
        }.code)
        val expired = f.store.find(a.scope)!!
        val updated = f.store.rememberReauthenticated(authenticated(), expired) { true }
        assertEquals("NEW-LOGIN", f.store.token(updated, 1))
        assertEquals("PRIVATE-old", f.read(updated)!!.capabilityForTransport())
        assertFailsWith<ClientException> { f.store.rememberReauthenticated(authenticated(), expired) { true } }
        f.store.removeAccount(a.scope)
        assertFailsWith<ClientException> { f.store.rememberReauthenticated(authenticated(), updated) { true } }
        assertNull(f.store.find(a.scope))
    }

    @Test fun refreshCommitsBeforeActivationAndSkipsIdenticalMaterial() = runTest {
        val f = Fixture(); val a = f.login(); var activations = 0
        suspend fun refresh(value: String) = refreshTailcatConnection(a, f.store, {}, { method, params ->
            assertEquals("remoteAccessor.clientConnection", method)
            assertEquals(a.scope.server.deviceId, params.text("expectedDeviceId"))
            response(a, value)
        }, { 1 }) {
            assertEquals(value, f.read(a)!!.capabilityForTransport()); activations++
        }
        assertTrue(refresh("PRIVATE-first")); val before = f.index.raw
        assertFalse(refresh("PRIVATE-first")); assertEquals(before, f.index.raw)
        assertTrue(refresh("PRIVATE-rotated")); assertEquals(2, activations)
    }

    @Test fun ordinaryLanLoginCanAcquireAfterAdministratorEnablesWithoutExplicitAuthorization() = runTest {
        val f = Fixture(); val member = f.login(user = "ordinary-member")
        var enabled = false; var requests = 0
        suspend fun automaticRefresh() = refreshTailcatConnection(member, f.store, {}, { _, _ ->
            requests++
            if (!enabled) fail("unavailable")
            response(member, "PRIVATE-NAS-shared")
        }, { 1 }) {}
        assertFailsWith<ClientException> { automaticRefresh() }
        assertEquals("LOGIN-nas-a-ordinary-member", f.store.token(member, 1))
        assertNull(f.store.serverConnection(member.scope.server))
        enabled = true
        assertTrue(automaticRefresh())
        val other = f.login(user = "another-member")
        assertEquals("PRIVATE-NAS-shared", f.read(other)!!.capabilityForTransport())
        assertFalse(automaticRefresh())
        f.store.clearServerConnection(member.scope.server)
        val before = requests
        assertFalse(automaticRefresh())
        assertEquals(before, requests) // Explicit clear is not undone by the connection monitor.
        f.store.allowServerConnection(member.scope.server)
        assertTrue(automaticRefresh())
    }

    @Test fun refreshFailureOrLateResponseNeverActivatesOrErasesCache() = runTest {
        val f = Fixture(); val a = f.login(); f.save(a, "PRIVATE-old")
        suspend fun attempt(late: Boolean) {
            var current = true
            var activated = false
            assertFails {
                refreshTailcatConnection(a, f.store, { if (!current) throw CancellationException("session_changed") }, { _, _ ->
                    if (!late) error("unavailable")
                    current = false
                    response(a, "PRIVATE-late")
                }, { 1 }) { activated = true }
            }
            assertFalse(activated)
        }
        attempt(false); attempt(true)
        assertEquals("PRIVATE-old", f.read(a)!!.capabilityForTransport())
    }

    @Test fun failedCacheCommitNeverActivatesCandidate() = runTest {
        val f = Fixture(); val a = f.login(); f.save(a, "PRIVATE-old"); f.index.fail = true
        var activated = false
        assertFails {
            refreshTailcatConnection(a, f.store, {}, { _, _ ->
                response(a, "PRIVATE-new")
            }, { 1 }) { activated = true }
        }
        f.index.fail = false
        assertFalse(activated); assertEquals("PRIVATE-old", f.read(a)!!.capabilityForTransport())
    }

    @Test fun isolatedSecretsSurviveRestartWithoutEnteringOrdinaryIndex() = runTest {
        val f = Fixture(); val a = f.login(); val b = f.login(user = "user-b"); val c = f.login(device = "nas-b")
        for (account in listOf(a,b,c)) f.save(account)
        assertFalse(f.index.raw!!.contains("PRIVATE")); assertFalse(f.index.raw!!.contains("LOGIN"))
        val reopened = f.open()
        for (account in listOf(a,b,c)) {
            val actual = reopened.tailcatConnection(account.scope, account.session.credential) {}!!
            assertEquals(account.scope, actual.scope)
            assertEquals(if (account.scope.server.deviceId == "nas-a") "PRIVATE-nas-a-user-b" else "PRIVATE-nas-b-user-a", actual.capabilityForTransport())
            assertFalse(actual.toString().contains("PRIVATE"))
        }
        f.store.select(a.scope)
        assertNotNull(f.read(b))
        f.index.raw = null
        assertEquals("authentication_required", assertFailsWith<ClientException> { f.read(a) }.code)
        assertEquals(3, f.secrets.data.size); assertEquals(2, f.secrets.serverData.size) // absence never enumerates or wipes other secrets
    }

    @Test fun failedOrLateUpdatesPreservePreviousCacheAndLogin() = runTest {
        val f = Fixture(); val a = f.login(); f.save(a, "PRIVATE-old"); val before = f.index.raw
        f.index.fail = true
        assertFails { f.save(a, "PRIVATE-failed") }
        f.index.fail = false
        assertEquals(before, f.index.raw); assertEquals(1, f.secrets.data.size); assertEquals(1, f.secrets.serverData.size)
        f.secrets.failPut = true
        assertFails { f.save(a, "PRIVATE-failed") }
        f.secrets.failPut = false
        var current = true
        f.secrets.afterPut = { current = false }
        assertFailsWith<CancellationException> { f.save(a, "PRIVATE-late") { if (!current) throw CancellationException("session_changed") } }
        f.secrets.afterPut = {}
        assertEquals(before, f.index.raw); assertEquals("PRIVATE-old", f.read(a)!!.capabilityForTransport())
        f.index.afterWrite = { current = false }
        current = true
        assertFailsWith<CancellationException> { f.save(a, "PRIVATE-late-commit") { if (!current) throw CancellationException("session_changed") } }
        f.index.afterWrite = {}
        assertEquals(before, f.index.raw); assertEquals(1, f.secrets.data.size); assertEquals(1, f.secrets.serverData.size)
        assertEquals("LOGIN-nas-a-user-a", f.store.token(a, 1))
    }

    @Test fun coroutineCancellationDuringSecretWriteRollsBack() = runTest {
        val f = Fixture(); val a = f.login(); f.save(a, "PRIVATE-old")
        val job = async(start = CoroutineStart.LAZY) {
            val self = currentCoroutineContext().job
            f.secrets.afterPut = { self.cancel() }
            f.save(a, "PRIVATE-cancelled")
        }
        job.start(); assertFailsWith<CancellationException> { job.await() }
        f.secrets.afterPut = {}
        assertEquals("PRIVATE-old", f.read(a)!!.capabilityForTransport()); assertEquals(1, f.secrets.data.size); assertEquals(1, f.secrets.serverData.size)
    }

    @Test fun renewalPreservesCacheButNewLoginRejectsOldCallback() = runTest {
        val f = Fixture(); val a = f.login(); f.save(a)
        assertTrue(f.store.renewGrant(a.scope, a.session.credential!!, 2000, a.personalRoot))
        assertNotNull(f.read(a))
        val replacement = f.login()
        assertNotNull(f.read(replacement))
        assertEquals("session_changed", assertFailsWith<ClientException> { f.save(a) }.code)
        assertEquals(1, f.secrets.data.size); assertEquals(1, f.secrets.serverData.size)
        f.save(replacement, "PRIVATE-new")
        f.store.invalidateGrant(a.scope, a.session.credential!!)
        assertEquals("PRIVATE-new", f.read(replacement)!!.capabilityForTransport())
    }

    @Test fun expiredOrRemovedGrantsKeepTheRouteButNeverRestoreAuthorization() = runTest {
        for (action in listOf("logout", "invalidate", "restrict", "remove", "save-session")) {
            val f = Fixture(); val a = f.login(); val b = f.login(user = "user-b"); f.save(a); f.save(b)
            val ref = f.store.find(a.scope)!!.tailcatCredential!!
            when (action) {
                "logout" -> f.store.forgetGrant(a.scope)
                "invalidate" -> f.store.invalidateGrant(a.scope, a.session.credential!!)
                "restrict" -> f.store.restrictGrant(a.scope, a.session.credential!!)
                "remove" -> f.store.removeAccount(a.scope)
                else -> f.store.saveSession(a.session.copy(credential = null, expiresAtEpochMillis = null))
            }
            if (action == "remove") {
                assertTrue(a.scope.server to ref in f.secrets.serverData)
                assertFailsWith<ClientException> { f.read(a) }
            } else {
                assertTrue(a.scope.server to ref in f.secrets.serverData)
                val current = f.store.find(a.scope)!!
                assertNotNull(f.read(current))
                assertFailsWith<ClientException> { f.store.token(current, 1) }
            }
            assertNotNull(f.read(b))
        }
    }

    @Test fun deletionFailureDoesNotRestoreUnpublishedMaterial() = runTest {
        val f = Fixture(); val a = f.login(); f.save(a)
        f.secrets.failDelete = true
        assertFails { f.store.forgetGrant(a.scope) }
        assertNotNull(f.store.find(a.scope)!!.tailcatCredential)
        assertNotNull(f.read(f.store.find(a.scope)!!))
        assertFailsWith<ClientException> { f.store.token(f.store.find(a.scope)!!, 1) }
        f.store.removeAccount(a.scope)
        assertNull(f.store.find(a.scope))
        assertFailsWith<ClientException> { f.read(a) }
        val b = f.login(user = "user-b"); f.save(b)
        f.store.forgetTailcatConnection(b.scope, b.session.credential!!) {}
        assertNull(f.read(b)); assertEquals("LOGIN-nas-a-user-b", f.store.token(b, 1))
    }

    @Test fun lockedStoreMissingLoginExpiryAndCorruptMaterialFailWithoutLeaking() = runTest {
        val f = Fixture(); val a = f.login(); f.save(a); val before = f.index.raw
        f.secrets.locked = true
        assertEquals("credential_unavailable", assertFailsWith<ClientException> { f.read(a) }.code)
        assertEquals(before, f.index.raw)
        f.secrets.locked = false
        f.store.saveSession(a.session.copy(expiresAtEpochMillis = 0))
        assertNotNull(f.read(a))
        assertFailsWith<ClientException> { f.save(a) }
        f.store.saveSession(a.session)
        val ref = f.store.find(a.scope)!!.tailcatCredential!!
        for (raw in listOf("{PRIVATE-broken", TailcatConnection(AccountScope(ServerIdentity("wrong"), a.scope.userId), 39090, "PRIVATE-wrong").encodeForSecretStorage(),
            TailcatConnection(a.scope, 0, "PRIVATE-wrong").encodeForSecretStorage(), "x".repeat(16385))) {
            f.secrets.serverData[a.scope.server to ref] = raw
            val error = assertFailsWith<ClientException> { f.read(a) }
            assertEquals("connection_cache_corrupt", error.code); assertFalse(error.toString().contains("PRIVATE"))
        }
        f.secrets.serverData[a.scope.server to ref] = TailcatConnection(a.scope, 39090, "PRIVATE-valid").encodeForSecretStorage()
        f.secrets.data.remove(a.scope to a.session.credential!!)
        assertNotNull(f.read(a)) // Transport does not revive the missing login credential.
        assertEquals("authentication_required", assertFailsWith<ClientException> { f.save(a) }.code)
    }

    @Test fun wrongIdentityOrInvalidMaterialCannotReplaceExistingCache() = runTest {
        val f = Fixture(); val a = f.login(); val b = f.login(user = "user-b"); f.save(a, "PRIVATE-original")
        for (connection in listOf(TailcatConnection(b.scope, 39090, "PRIVATE-wrong"), TailcatConnection(a.scope, 65536, "PRIVATE-wrong"), TailcatConnection(a.scope, 39090, "bad value"))) {
            assertFailsWith<ClientException> { f.store.rememberTailcatConnection(a.scope, a.session.credential!!, connection, 1) {} }
        }
        assertEquals("PRIVATE-original", f.read(a)!!.capabilityForTransport())
    }
    @Test fun serverAuthorizationSurvivesAllAccountsRemovalAndBindsANewUserWithoutCloud() = runTest {
        val f = Fixture(); val admin = f.login(); f.save(admin, "PRIVATE-server")
        f.store.removeAccount(admin.scope)
        val local = f.store.serverConnection(admin.scope.server)!!
        val member = f.login(user = "member")
        assertEquals("PRIVATE-server", f.read(member)!!.capabilityForTransport())
        assertEquals(member.scope, local.bindAuthenticatedAccount(member.scope).scope)
        assertNull(f.store.serverConnection(ServerIdentity("another-nas")))
        assertFailsWith<ClientException> { local.bindAuthenticatedAccount(AccountScope(ServerIdentity("another-nas"), "member")) }
        f.store.forgetGrant(member.scope)
        assertNotNull(f.store.serverConnection(member.scope.server))
        assertFailsWith<ClientException> { f.store.token(f.store.find(member.scope)!!, 1) }
    }

    @Test fun explicitClearFencesDelayedAcquisitionAndRequiresExplicitReauthorization() = runTest {
        val f = Fixture(); val a = f.login(); f.save(a, "PRIVATE-old")
        val revision = f.store.connectionAcquisitionRevision(a.scope.server)!!
        f.store.clearServerConnection(a.scope.server)
        assertNull(f.store.serverConnection(a.scope.server))
        assertNull(f.store.connectionAcquisitionRevision(a.scope.server))
        assertFailsWith<ClientException> { f.store.rememberTailcatConnection(a.scope, a.session.credential!!,
            TailcatConnection(a.scope, 39090, "PRIVATE-late"), 1, {}, revision) }
        assertFalse(refreshTailcatConnection(a, f.store, {}, { _, _ -> error("must not fetch after clear") }, { 1 }, {}))
        f.store.allowServerConnection(a.scope.server)
        assertFailsWith<ClientException> { f.store.rememberTailcatConnection(a.scope, a.session.credential!!,
            TailcatConnection(a.scope, 39090, "PRIVATE-late"), 1, {}, revision) }
        f.save(a, "PRIVATE-new")
        assertEquals("PRIVATE-new", f.read(a)!!.capabilityForTransport())
    }

    @Test fun oldAccountCacheIsNotPromotedButLoginIsPreserved() = runTest {
        val f = Fixture(); val a = f.login()
        val root = Json.parseToJsonElement(f.index.raw!!).jsonObject
        val rows = root["accounts"]!!.jsonArray.map { JsonObject(it.jsonObject + fields("tailcatCredential" to "old-native")) }
        f.index.raw = JsonObject(root + fields("version" to 2, "accounts" to JsonArray(rows))).toString()
        assertNull(f.read(a)); assertNull(f.store.serverConnection(a.scope.server))
        assertEquals("LOGIN-nas-a-user-a", f.store.token(a, 1))
        f.save(a, "PRIVATE-lan-admin")
        assertEquals("PRIVATE-lan-admin", f.read(a)!!.capabilityForTransport())
    }

}
