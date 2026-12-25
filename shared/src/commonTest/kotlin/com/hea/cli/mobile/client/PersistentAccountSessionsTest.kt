package com.hea.cli.mobile.client

import com.hea.cli.common.scope.*
import com.hea.cli.common.session.CredentialRef
import com.hea.cli.common.session.AuthorizationState
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class PersistentAccountSessionsTest {
    @Test fun directoryUsesOneVerifiedIndexForAllDeviceNames() = runTest {
        val file = File(); val secrets = Secrets(); val sessions = store(file, secrets)
        val first = sessions.remember(grant().copy(server =
            ClientServerInfo("server-A", "Desk", "flashnas", "4.0.0", null, accessName = "home")))
        val second = sessions.remember(grant(user = "user-2"))
        val other = sessions.remember(grant(device = "server-B"))
        val previous = file.content
        val before = file.reads
        val (rows, names) = store(file, secrets).directorySnapshot()
        assertEquals(before + 1, file.reads)
        assertEquals(setOf(first.scope, second.scope, other.scope), rows.map { it.scope }.toSet())
        assertEquals("home", names[first.scope.server.deviceId])
        assertNull(names[other.scope.server.deviceId])
        assertEquals(previous, file.content)
        sessions.rememberVerifiedServer(first.scope, first.session.credential!!,
            info = ClientServerInfo("server-A", "Desk", "flashnas", "4.0.0", null, accessEnabled = false)) {}
        assertNull(sessions.directorySnapshot().second[first.scope.server.deviceId])
    }

    @Test fun verifiedNameAndMovedAddressAreDeviceScopedAndSurviveRestart() = runTest {
        val file = File(); val secrets = Secrets(); val sessions = store(file, secrets)
        val first = sessions.remember(grant().copy(server = ClientServerInfo("server-A", "NAS", "flashnas", "4.0.0", null, accessName = "home")))
        val second = sessions.remember(grant(user = "user-2"))
        val other = sessions.remember(grant(device = "server-B"))
        val moved = ClientEndpoint("http://192.168.1.9:39090", true, "server-A")
        sessions.rememberVerifiedServer(first.scope, first.session.credential!!, endpoint = moved) {}
        val restart = store(file, secrets)
        assertEquals("home", restart.accessName(first.scope.server))
        assertEquals(moved, restart.find(second.scope)!!.endpoint)
        assertEquals(other.endpoint, restart.find(other.scope)!!.endpoint)
        restart.rememberVerifiedServer(first.scope, first.session.credential!!,
            info = ClientServerInfo("server-A", "NAS", "flashnas", "4.0.0", null, accessEnabled = null)) {}
        assertEquals("home", restart.accessName(first.scope.server))
        restart.rememberVerifiedServer(first.scope, first.session.credential!!,
            info = ClientServerInfo("server-A", "NAS", "flashnas", "4.0.0", null, accessName = "old", accessEnabled = false)) {}
        assertNull(store(file, secrets).accessName(first.scope.server))
        assertEquals("secret-A", restart.token(second, 1))
    }
    @Test fun staleGrantForeignIdentityAndCancelledCommitCannotChangeLocator() = runTest {
        val file = File(); val secrets = Secrets(); val sessions = store(file, secrets)
        val old = sessions.remember(grant())
        val fresh = sessions.remember(grant(token = "new"))
        val info = ClientServerInfo("server-A", "NAS", "flashnas", "4.0.0", null, accessName = "home")
        assertFailsWith<ClientException> { sessions.rememberVerifiedServer(old.scope, old.session.credential!!, info = info) {} }
        assertFailsWith<ClientException> { sessions.rememberVerifiedServer(fresh.scope, fresh.session.credential!!, info = info.copy(deviceId = "foreign")) {} }
        assertFailsWith<kotlinx.coroutines.CancellationException> {
            sessions.rememberVerifiedServer(fresh.scope, fresh.session.credential!!, info = info) { throw kotlinx.coroutines.CancellationException() }
        }
        assertNull(sessions.accessName(fresh.scope.server))
        assertEquals("new", sessions.token(fresh, 1))
    }

    @Test fun lateLocatorCommitRollsBackWithoutChangingSelectionOrCredentials() = runTest {
        val file = File(); val secrets = Secrets(); val sessions = store(file, secrets)
        val saved = sessions.remember(grant())
        val other = sessions.remember(grant(device = "other-device", token = "other-secret"))
        val before = file.content
        var checks = 0
        assertFailsWith<kotlinx.coroutines.CancellationException> {
            sessions.rememberVerifiedServer(saved.scope, saved.session.credential!!,
                endpoint = ClientEndpoint("http://192.168.1.8:39090", true, "server-A")) {
                if (++checks == 3) throw kotlinx.coroutines.CancellationException("network_changed")
            }
        }
        assertEquals(before, file.content)
        assertEquals(other.scope, sessions.selected()!!.scope)
        assertEquals("secret-A", sessions.token(saved, 1))
        assertEquals("other-secret", sessions.token(other, 1))
    }

    @Test fun failedLocatorWriteKeepsPreviousAddressAndCanRetry() = runTest {
        val file = File(); val secrets = Secrets(); val sessions = store(file, secrets)
        val saved = sessions.remember(grant())
        val endpoint = ClientEndpoint("http://192.168.1.8:39090", true, "server-A")
        file.failWrite = true
        assertFailsWith<IllegalStateException> {
            sessions.rememberVerifiedServer(saved.scope, saved.session.credential!!, endpoint = endpoint) {}
        }
        assertEquals(saved.endpoint, sessions.find(saved.scope)!!.endpoint)
        assertEquals("secret-A", sessions.token(saved, 1))
        file.failWrite = false
        sessions.rememberVerifiedServer(saved.scope, saved.session.credential!!, endpoint = endpoint) {}
        assertEquals(endpoint, store(file, secrets).find(saved.scope)!!.endpoint)
    }

    @Test fun unprovisionedNativeLoginCannotCreateServerAuthorization() = runTest {
        val file = File(); val secrets = Secrets(); val sessions = store(file, secrets)
        val login = grant()
        val scope = AccountScope(ServerIdentity(login.session.deviceId), login.session.userId)
        assertEquals("connection_unavailable", assertFailsWith<ClientException> {
            sessions.rememberWithConnection(login, TailcatConnection(scope, 443, "untrusted-material")) { true }
        }.code)
        assertTrue(sessions.accounts().isEmpty()); assertTrue(secrets.values.isEmpty())
    }
    @Test fun legacyHttpIndexDefaultsTransportButUnknownTransportIsNotDowngraded() = runTest {
        val file = File(); val secrets = Secrets(); val sessions = store(file, secrets)
        sessions.remember(grant())
        file.content = file.content!!.replace(",\"transport\":\"HTTP\"", "")
        assertEquals(com.hea.cli.protocol.common.EndpointTransport.HTTP, sessions.selected()!!.endpoint!!.transport)
        file.content = file.content!!.replace("\"lan\":true", "\"lan\":true,\"transport\":\"OTHER\"")
        assertEquals("session_index_corrupt", assertFailsWith<ClientException> { sessions.selected() }.code)
    }

    @Test fun ipThenNamedConnectionKeepsTheSameAccountAndDeviceScope() = runTest {
        val file = File(); val secrets = Secrets(); val sessions = store(file, secrets)
        val local = sessions.remember(grant(address = "http://192.168.2.116:39090"))
        val viaName = sessions.remember(grant(address = "http://192.168.2.117:39090", token = "named-login").let {
            it.copy(server = ClientServerInfo("server-A", "My NAS", "flashnas", "3.0.0", null, accessName = "my-nas"))
        })
        assertEquals(local.scope, viaName.scope)
        assertEquals(1, sessions.accounts().size)
        assertEquals("named-login", sessions.token(viaName, 1))
        val restarted = store(file, secrets)
        assertEquals("http://192.168.2.117:39090", restarted.selected()!!.endpoint!!.address)
        assertEquals(viaName.scope, restarted.selected()!!.scope)
        sessions.remember(grant(device = "other-device", token = "other-login"))
        assertEquals(2, sessions.accounts().size)
        assertEquals("named-login", sessions.token(viaName, 1))
    }

    @Test fun presentationSurvivesRestartAndRefreshWithoutChangingIdentity() = runTest {
        val file=File(); val secrets=Secrets(); val target=store(file,secrets)
        val first=target.remember(grant().copy(nickname="神农",
            server=ClientServerInfo("server-A","电脑甲","recalquera","2.0.2",null)))
        val other=target.remember(grant(device="nas-b").copy(nickname="另一人"))
        val restarted=store(file,secrets)
        assertEquals(ClientAccountPresentation("神农","电脑甲"),restarted.find(first.scope)!!.presentation)
        assertTrue(restarted.renewGrant(first.scope,first.session.credential!!,2000,first.personalRoot,
            ClientAccountPresentation("新昵称","新电脑")))
        assertEquals("新昵称",restarted.find(first.scope)!!.presentation.nickname)
        assertEquals("另一人",restarted.find(other.scope)!!.presentation.nickname)
        val fresh=restarted.remember(grant(token="replacement").copy(nickname="重新登录"))
        assertFalse(restarted.renewGrant(first.scope,first.session.credential!!,3000,first.personalRoot,
            ClientAccountPresentation("迟到","错误")))
        assertEquals("重新登录",restarted.find(fresh.scope)!!.presentation.nickname)
        val session=grant().session
        assertEquals(session.userName,session.copy(presentation=ClientAccountPresentation("  ")).displayName)
        assertEquals("神农",session.copy(presentation=ClientAccountPresentation(" 神农 ")).displayName)
        assertEquals(session.userId,session.copy(presentation=ClientAccountPresentation("神农")).userId)
    }
    @Test fun restrictedGrantRestoresOnlyPasswordAccessAndKeepsRealExpiry() = runTest {
        val file = File(); val secrets = Secrets(); val first = store(file, secrets)
        val login = grant().let { it.copy(session = it.session.copy(passwordChangeRequired = true)) }
        val old = first.remember(login)
        val restarted = store(file, secrets)
        val saved = restarted.selected()!!
        assertEquals(AuthorizationState.PASSWORD_CHANGE_REQUIRED, saved.session.authorizationState)
        assertEquals(1000L, saved.session.expiresAtEpochMillis)
        assertFalse(saved.session.permits(1))
        assertFailsWith<ClientException> { restarted.token(saved, 1) }
        assertEquals("secret-A", restarted.token(saved, 1, passwordOperation = true))
        assertFailsWith<ClientException> { restarted.token(saved, 1000, passwordOperation = true) }
        assertTrue(restarted.renewGrant(saved.scope, saved.session.credential!!, 2000, saved.personalRoot))
        assertEquals(AuthorizationState.PASSWORD_CHANGE_REQUIRED, restarted.selected()!!.session.authorizationState)
        val fresh = restarted.remember(grant(token = "new-login"))
        restarted.restrictGrant(old.scope, old.session.credential!!)
        assertEquals(AuthorizationState.ALLOWED, restarted.selected()!!.session.authorizationState)
        assertEquals("new-login", restarted.token(fresh, 1))
    }
    @Test fun runtimeRestrictionSurvivesReopenAndFailedPersistenceRemovesSecret() = runTest {
        val file = File(); val secrets = Secrets(); val first = store(file, secrets)
        val old = first.remember(grant())
        first.restrictGrant(old.scope, old.session.credential!!)
        val saved = store(file, secrets).selected()!!
        assertEquals(AuthorizationState.PASSWORD_CHANGE_REQUIRED, saved.session.authorizationState)
        assertEquals(old.session.expiresAtEpochMillis, saved.session.expiresAtEpochMillis)
        val fresh = first.remember(grant(token = "fresh"))
        file.failWrite = true
        assertFails { first.restrictGrant(fresh.scope, fresh.session.credential!!) }
        assertFailsWith<ClientException> { first.token(fresh, 1) }
    }
    @Test fun identityWritesKeepGrantAndSelectionAndRestrictedGrantCannotRestoreOnline() = runTest {
        val file = File(); val secrets = Secrets(); val target = store(file, secrets)
        val a = target.remember(grant())
        target.saveIdentity(a.session.account)
        assertEquals(a, target.selected())
        target.saveSession(a.session.copy(expiresAtEpochMillis = 0))
        val restricted = target.find(a.scope)!!
        assertEquals(a.session.credential, restricted.session.credential)
        assertEquals("authentication_required", assertFailsWith<ClientException> { target.token(restricted, 1) }.code)
        target.select(null)
        assertNull(target.selected())
        target.removeAccount(a.scope)
        assertTrue(target.accounts().isEmpty())
        assertTrue(secrets.values.isEmpty())
    }
    private class File : SessionIndexFile {
        var content: String? = null
        var failWrite = false
        var reads = 0
        override suspend fun read(): String? { reads++; return content }
        override suspend fun replace(value: String) { if (failWrite) error("write_failure"); content = value }
    }
    private class Secrets : CredentialStore {
        val values = mutableMapOf<Pair<AccountScope, CredentialRef>, String>()
        var unavailable = false
        var failRemove = false
        var afterPut: () -> Unit = {}
        override suspend fun put(scope: AccountScope, reference: CredentialRef, token: String) { values[scope to reference] = token; afterPut() }
        override suspend fun read(scope: AccountScope, reference: CredentialRef): String? {
            if (unavailable) fail("credential_unavailable")
            return values[scope to reference]
        }
        override suspend fun remove(scope: AccountScope, reference: CredentialRef) {
            if (failRemove) error("delete_failure")
            values.remove(scope to reference)
        }
    }
    private fun grant(device: String = "server-A", user: String = "user-1", address: String = "http://127.0.0.1:39090", token: String = "secret-A") =
        AuthenticatedClient(ClientSession(device,user,"same-name",ClientEndpoint(address,true,device),"generation",false), token,1000,personalRoot="/spaces/sp_$user/files")
    private var serial = 0
    private fun store(file: File, secrets: Secrets) = PersistentAccountSessions(file,secrets) { "ref-${++serial}" }

    @Test fun validatedRefreshRenewsOnlyTheMatchingGrant() = runTest {
        val file = File(); val secrets = Secrets(); val store = store(file, secrets)
        val old = store.remember(grant())
        assertTrue(store.renewGrant(old.scope, old.session.credential!!, 2000, old.personalRoot))
        val renewed = store.find(old.scope)!!
        assertEquals("secret-A", store.token(renewed, 1500))
        val fresh = store.remember(grant(token = "fresh"))
        assertFalse(store.renewGrant(old.scope, old.session.credential!!, 3000, old.personalRoot))
        assertEquals(fresh, store.find(old.scope))
        store.invalidateGrant(fresh.scope, fresh.session.credential!!)
        assertFalse(store.renewGrant(fresh.scope, fresh.session.credential!!, 4000, fresh.personalRoot))
    }

    @Test fun rejectedGrantKeepsSelectionAndCannotEraseLaterLogin() = runTest {
        val file = File(); val secrets = Secrets(); val store = store(file, secrets)
        val old = store.remember(grant())
        store.invalidateGrant(old.scope, old.session.credential!!)
        assertEquals(old.scope, store.selected()?.scope)
        assertNull(store.selected()?.session?.credential)
        assertFailsWith<ClientException> { store.token(old, 1) }
        val fresh = store.remember(grant(token = "fresh"))
        store.invalidateGrant(old.scope, old.session.credential!!)
        assertEquals("fresh", store.token(fresh, 1))
        assertEquals(fresh, store.selected())
    }
    @Test fun failedRevocationIndexWriteRemovesOldSecretAndReportsFailure() = runTest {
        val file = File(); val secrets = Secrets(); val store = store(file, secrets)
        val old = store.remember(grant())
        file.failWrite = true
        assertFails { store.invalidateGrant(old.scope, old.session.credential!!) }
        assertTrue(secrets.values.isEmpty())
        assertFailsWith<ClientException> { store.token(old, 1) }
    }

    @Test fun compoundIdentityAndAddressChangesRemainIsolated() = runTest {
        val file = File(); val secrets = Secrets(); val store = store(file,secrets)
        val a = store.remember(grant())
        val b = store.remember(grant(user="user-2",token="secret-B"))
        val c = store.remember(grant(device="server-B",token="secret-C"))
        assertEquals(3,store.accounts().size)
        assertEquals(c,store.selected())
        assertEquals("secret-A",store.token(a,1))
        val moved = store.remember(grant(address="http://192.168.2.212:39090",token="secret-A2"))
        assertEquals(a.scope,moved.scope); assertEquals(3,store.accounts().size)
        store.forgetGrant(moved.scope)
        assertNull(store.selected()); assertEquals("secret-B",store.token(b,1)); assertEquals("secret-C",store.token(c,1))
        assertFalse(file.content!!.contains("secret-"))
    }
    @Test fun failedCommitPreservesPreviousGrantAndSelection() = runTest {
        val file = File(); val secrets = Secrets(); val store = store(file,secrets)
        val previous = store.remember(grant()); val before = file.content
        file.failWrite = true
        assertFails { store.remember(grant(token="replacement")) }
        assertEquals(before,file.content); assertEquals(previous,store.selected())
        assertEquals("secret-A",store.token(previous,1)); assertEquals(1,secrets.values.size)
    }
    @Test fun unavailableSecretDoesNotEraseAuthorizationAndExpiryIsStrict() = runTest {
        val file = File(); val secrets = Secrets(); val store = store(file,secrets)
        val account = store.remember(grant()); val before = file.content
        secrets.unavailable = true
        assertEquals("credential_unavailable",assertFailsWith<ClientException> { store.token(account,1) }.code)
        assertEquals(before,file.content)
        secrets.unavailable = false
        assertEquals("secret-A",store.token(account,999))
        assertEquals("authentication_required",assertFailsWith<ClientException> { store.token(account,1000) }.code)
        assertFails { store.remember(grant().copy(expiresAt=null)) }
    }
    @Test fun corruptIndexIsNotTreatedAsEmptyOrOverwritten() = runTest {
        val file = File(); val secrets = Secrets(); val store = store(file,secrets)
        store.remember(grant()); file.content = "{broken"
        assertEquals("session_index_corrupt",assertFailsWith<ClientException> { store.selected() }.code)
        assertFails { store.remember(grant(user="user-2")) }
        assertEquals("{broken",file.content); assertEquals(1,secrets.values.size)
    }
    @Test fun interruptedSecretRemovalCannotRestoreRevokedAccount() = runTest {
        val file = File(); val secrets = Secrets(); val store = store(file,secrets)
        val a = store.remember(grant()); secrets.failRemove = true
        assertFails { store.forgetGrant(a.scope) }
        val reopened = store(file,secrets)
        assertNull(reopened.selected())
        assertNull(reopened.find(a.scope)!!.session.credential)
        assertFailsWith<ClientException> { reopened.token(a,1) }
    }
    @Test fun lateLoginCannotOverwriteNewSelection() = runTest {
        val file = File(); val secrets = Secrets(); val store = store(file,secrets)
        val a = store.remember(grant()); val before = file.content
        var allowed = true; secrets.afterPut = { allowed = false }
        assertFailsWith<kotlinx.coroutines.CancellationException> {
            store.remember(grant(user="user-2")) { allowed }
        }
        assertEquals(before,file.content); assertEquals(a,store.selected()); assertEquals(1,secrets.values.size)
    }
    @Test fun newInstallCannotDiscoverLeftoverKeychainItems() = runTest {
        val file = File(); val secrets = Secrets(); store(file,secrets).remember(grant())
        val fresh = store(File(),secrets)
        assertNull(fresh.selected()); assertTrue(fresh.accounts().isEmpty()); assertEquals(1,secrets.values.size)
    }
}
