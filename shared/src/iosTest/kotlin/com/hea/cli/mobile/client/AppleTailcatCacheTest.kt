package com.hea.cli.mobile.client

import com.hea.cli.common.scope.*
import com.hea.cli.common.session.*
import kotlinx.coroutines.*
import kotlin.test.*

/** Requires a separately signed fixture access group; never enumerates Keychain items. */
class AppleTailcatCacheTest {
    @Test fun realKeychainCachesAcrossOwnersAndRetiresReplacedSecrets() = runBlocking {
        val platform = AppleCredentialStore()
        val references = mutableListOf<Pair<AccountScope, CredentialRef>>()
        val secrets = object : CredentialStore by platform {
            override suspend fun put(scope: AccountScope, reference: CredentialRef, token: String) {
                references += scope to reference
                platform.put(scope, reference, token)
            }
        }
        val index = object : SessionIndexFile {
            var raw: String? = null
            override suspend fun read() = raw
            override suspend fun replace(value: String) { raw = value }
        }
        val sessions = PersistentAccountSessions(index, secrets, ::uuid)
        val device = "cache-fixture-${uuid()}"
        try {
            val a = sessions.remember(AuthenticatedClient(
                ClientSession(device, "fixture-user", "fixture", ClientEndpoint("http://127.0.0.1:3000", true, device), "fixture-epoch", false),
                "FIXTURE-LOGIN", 1000, personalRoot = "/spaces/sp_fixture-user/files"))
            sessions.rememberTailcatConnection(a.scope, a.session.credential!!, TailcatConnection(a.scope, 39090, "FIXTURE-CAPABILITY-A"), 1) {}
            val old = sessions.find(a.scope)!!.tailcatCredential!!
            val reopened = PersistentAccountSessions(index, secrets, ::uuid)
            assertEquals("FIXTURE-CAPABILITY-A", reopened.tailcatConnection(a.scope, a.session.credential) {}!!.capabilityForTransport())
            reopened.rememberTailcatConnection(a.scope, a.session.credential!!, TailcatConnection(a.scope, 39090, "FIXTURE-CAPABILITY-B"), 1) {}
            assertNull(platform.readServer(a.scope.server, old))
            assertEquals("FIXTURE-CAPABILITY-B", sessions.tailcatConnection(a.scope, a.session.credential) {}!!.capabilityForTransport())
            assertFalse(index.raw!!.contains("CAPABILITY")); assertFalse(index.raw!!.contains("FIXTURE-LOGIN"))
            reopened.forgetGrant(a.scope)
            assertNotNull(reopened.tailcatConnection(a.scope, null) {})
            assertNull(platform.read(a.scope, a.session.credential!!))
            reopened.removeAccount(a.scope)
            assertNotNull(reopened.serverConnection(a.scope.server))
            reopened.clearServerConnection(a.scope.server)
            assertNull(reopened.serverConnection(a.scope.server))
            references.forEach { (scope, ref) -> assertNull(platform.read(scope, ref)) }
        } finally {
            withContext(NonCancellable) { sessions.clearServerConnection(ServerIdentity(device)); references.forEach { (scope, ref) -> platform.remove(scope, ref) } }
        }
    }
}
