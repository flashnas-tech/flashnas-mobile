package com.hea.cli

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.common.logging.*
import com.hea.cli.common.routing.VerifiedRoute
import com.hea.cli.common.scope.*
import com.hea.cli.mobile.client.*
import com.hea.cli.mobile.network.*
import com.hea.cli.mobile.storage.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlin.test.*

class AndroidFirstContactTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().context
    private val logger = Logger("first-contact-fixture", LogSink {})
    private val http = object : ClientWire {
        override fun uuid() = UUID.randomUUID().toString()
        override fun hash(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
            .joinToString("") { "%02x".format(it) }
        override fun origin(address: String, local: Boolean) = address
        override suspend fun rpc(endpoint: String, method: String, params: JsonObject, token: String?): JsonObject =
            error("system_http_must_not_receive_native_origin")
    }
    private fun found(device: String = "nas"): DiscoveredServer {
        val data = Json.parseToJsonElement(File(context.cacheDir, "tailcat-peer.json").readText()).jsonObject
        return DiscoveredServer(device, emptyList(), DiscoveredTailcatConnection(device, false,
            TailcatMaterial(data.getValue("httpPort").jsonPrimitive.int, data.getValue("address").jsonPrimitive.content)), UUID.randomUUID().toString())
    }

    @Test fun nativeFirstLoginCommitsProtectedMaterialAndRestoresWithoutDiscovery() = runBlocking<Unit> {
        withTimeout(60_000) {
            val networks = AndroidNetworkMonitor(context, logger)
            val found = found()
            var opened = 0; var closed = 0
            val contact = AndroidFirstContact(found, http, networks, logger, {}, open = {
                opened++
                val real = openAndroidTailcat(it)
                object : TailcatByteClient by real { override suspend fun close() { closed++; real.close() } }
            })
            val auth = try {
                val setup = contact.bootstrap()
                assertEquals(ClientConnectionStep.LOGIN, setup.step)
                assertEquals(EndpointTransport.TAILCAT, setup.candidate.transport)
                assertNull(setup.candidate.displayAddress)
                contact.use(setup.candidate) {
                    ServerClientProtocol(it).login(setup.candidate, "first-user", "fixture-password", mapOf("osType" to "android"))
                }
            } finally { contact.close() }
            assertEquals(1, opened); assertEquals(1, closed)
            assertEquals("nas", auth.session.deviceId)
            assertEquals("first-user", auth.session.userId)
            val scope = AccountScope(ServerIdentity(auth.session.deviceId), auth.session.userId)
            val connection = found.native!!.bindAuthenticatedAccount(scope)
            val root = File(context.cacheDir, "first-native-${UUID.randomUUID()}").apply { mkdirs() }
            val isolated = object : ContextWrapper(context) {
                override fun getApplicationContext(): Context = this
                override fun getNoBackupFilesDir() = File(root, "no-backup").apply { mkdirs() }
            }
            val storage = AndroidPlatformStorage(isolated)
            val secrets = AndroidCredentials(isolated, storage)
            val routes = AndroidRouteHttp(networks)
            try {
                val sessions = AndroidAccountSessions(isolated, secrets)
                // This transport fixture models a previously LAN-authorized App, not Cloud enrollment.
                val prior = sessions.common.remember(auth)
                sessions.common.rememberTailcatConnection(scope, prior.session.credential!!, connection, System.currentTimeMillis()) {}
                val saved = sessions.remember(auth, { true }, connection).valueOrThrow()
                val reopened = AndroidAccountSessions(isolated, secrets)
                assertEquals(scope, reopened.registry.selected().valueOrThrow())
                assertEquals("fixture-native-token", secrets.read(scope, saved.credential!!).valueOrThrow())
                val index = File(isolated.noBackupFilesDir, "mobile-client/app/session-registry/accounts-v2.json").readText()
                assertFalse(index.contains(connection.capabilityForTransport()))
                assertFalse(index.contains(auth.token))
                val owner = AndroidTailcatAccount(scope,
                    { reopened.common.tailcatConnection(scope, saved.credential) {} }, {}, {})
                routes.replaceNative(owner)
                routes.open(VerifiedRoute(owner.candidate, networks.current().generation)).use { lease ->
                    lease.native.newCall(Request.Builder().url(lease.resolve("/denied")).build())
                        .awaitResponse().use { assertEquals(401, it.code) }
                }
            } finally { routes.awaitClosed(); AndroidAccountSessions(isolated, secrets).common.clearServerConnection(scope.server); secrets.remove(scope); root.deleteRecursively() }
        }
    }

    @Test fun wrongDeviceCannotReachChallengeOrLoginAndWrongPasswordDoesNotAuthenticate() = runBlocking<Unit> {
        withTimeout(30_000) {
            val networks = AndroidNetworkMonitor(context, logger)
            val goodFound = found()
            val good = AndroidFirstContact(goodFound, http, networks, logger, {})
            val badFound = found("wrong-device")
            val bad = AndroidFirstContact(badFound, http, networks, logger, {})
            suspend fun stats() = good.use(goodFound.nativeCandidate!!) {
                it.rpc(goodFound.nativeCandidate!!.address + ServerContract.RPC, "fixture.stats", fields())
            }
            try {
                val before = stats()
                assertEquals("identity_mismatch", assertFailsWith<ClientException> {
                    bad.use(badFound.nativeCandidate!!) {
                        ServerClientProtocol(it).login(badFound.nativeCandidate!!, "first-user", "fixture-password", emptyMap())
                    }
                }.code)
                assertEquals(before, stats())
                assertEquals("1001", assertFailsWith<ClientException> {
                    good.use(goodFound.nativeCandidate!!) {
                        ServerClientProtocol(it).login(goodFound.nativeCandidate!!, "first-user", "wrong", emptyMap())
                    }
                }.code)
            } finally { bad.close(); good.close() }
        }
    }

    @Test fun changedAttemptStopsBetweenChallengeAndLogin() = runBlocking<Unit> {
        withTimeout(30_000) {
            val networks = AndroidNetworkMonitor(context, logger)
            val found = found(); var current = true
            val contact = AndroidFirstContact(found, http, networks, logger, { if (!current) fail("session_closed") })
            val candidate = found.nativeCandidate!!
            try {
                val before = contact.use(candidate) { it.rpc(candidate.address + ServerContract.RPC, "fixture.stats", fields()) }
                assertEquals("session_closed", assertFailsWith<ClientException> {
                    contact.use(candidate) { bound ->
                        val invalidating = object : ClientWire by bound {
                            override suspend fun rpc(endpoint: String, method: String, params: JsonObject, token: String?): JsonObject =
                                bound.rpc(endpoint, method, params, token).also { if (method == ServerContract.PRE_AUTH) current = false }
                        }
                        ServerClientProtocol(invalidating).login(candidate, "first-user", "fixture-password", emptyMap())
                    }
                }.code)
                // Separate observer, not reviving the invalidated contact.
                val observer = AndroidFirstContact(found, http, networks, logger, {})
                try {
                    val after = observer.use(candidate) { it.rpc(candidate.address + ServerContract.RPC, "fixture.stats", fields()) }
                    assertEquals(before["logins"], after["logins"])
                    assertEquals(before.getValue("challenges").jsonPrimitive.int + 1, after.getValue("challenges").jsonPrimitive.int)
                } finally { observer.close() }
            } finally { contact.close() }
        }
    }
}
