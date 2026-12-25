package com.hea.cli

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.Configuration
import androidx.work.WorkManager
import com.hea.cli.common.scope.*
import com.hea.cli.fs.FsContentVariant
import com.hea.cli.mobile.app.AndroidClientRuntime
import com.hea.cli.mobile.client.*
import com.hea.cli.protocol.common.EndpointTransport
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.io.File
import kotlin.test.*

/** Opt-in: three separate instrumentation processes against real isolated Cloud/NAS. */
class AndroidTailcatLiveChainTest {
    private val base get() = InstrumentationRegistry.getInstrumentation().context
    private suspend fun phase(block: suspend (JsonObject, File, AndroidClientRuntime, AndroidServerClient) -> Unit) {
        withTimeout(180_000) {
            val c = Json.parseToJsonElement(File(base.cacheDir, "tailcat-chain.json").readText()).jsonObject
            val namespace = c.text("namespace")
            require(namespace.matches(Regex("native-chain-[a-f0-9-]+")))
            val root = File(base.noBackupFilesDir, namespace).apply { mkdirs() }
            val isolated = object : ContextWrapper(base) {
                override fun getApplicationContext(): Context = this
                override fun getNoBackupFilesDir() = File(root, "no-backup").apply { mkdirs() }
                override fun getFilesDir() = File(root, "files").apply { mkdirs() }
                override fun getCacheDir() = File(root, "cache").apply { mkdirs() }
            }
            try { WorkManager.getInstance(base) } catch (_: IllegalStateException) {
                WorkManager.initialize(base, Configuration.Builder().build())
            }
            val runtime = AndroidClientRuntime(isolated)
            try { block(c, root, runtime, AndroidServerClient(runtime, localDiscovery = true)) }
            finally { runtime.currentAccount()?.let { runtime.close(it.session).valueOrThrow() } }
        }
    }
    private fun scope(c: JsonObject) = AccountScope(ServerIdentity(c.text("deviceId")), c.text("userId"))
    private suspend fun rpc(runtime: AndroidClientRuntime, method: String, params: JsonObject, mutation: Boolean = false): JsonObject {
        val result = runtime.currentAccount()!!.serverWire().call(method, org.json.JSONObject(params.toString()),
            if (mutation) com.hea.cli.common.routing.ReplaySafety.NON_REPLAYABLE else com.hea.cli.common.routing.ReplaySafety.READ_ONLY)
        return Json.parseToJsonElement(result.toString()).jsonObject
    }
    private fun localSync(c: JsonObject) = File(android.os.Environment.getExternalStorageDirectory(), "Download/${c.text("namespace")}")
    private suspend fun syncRound(c: JsonObject, runtime: AndroidClientRuntime, first: Boolean) {
        if (c["syncEnabled"]?.jsonPrimitive?.boolean != true) return
        val local = localSync(c)
        val server = if (first) rpc(runtime, "sync.configure", buildJsonObject {
            put("operationId", "native-chain-folder"); put("expectedRevision", 0)
            put("location", JsonNull); put("acceptExistingFiles", false)
        }, true) else rpc(runtime, "sync.list", buildJsonObject {}).getValue("folders").jsonArray.single().jsonObject
        val folderId = server.text("folderId")
        val coordinator = runtime.currentAccount()!!.syncCoordinator
        val folder = coordinator.folder(folderId)
        if (first) {
            check(local.mkdirs())
            folder.setLocation(local.canonicalPath, false)
            folder.join()
        } else {
            coordinator.resume()
            assertTrue(folder.status().getValue("joined").jsonPrimitive.boolean)
            assertEquals(local.canonicalPath, folder.status().text("localPath"))
            withTimeout(60_000) {
                while (runCatching { File(local, "while-offline.txt").readText() }.getOrNull() != c.text("proof")) delay(200)
            }
        }
        File(local, if(first) "from-phone.txt" else "from-phone-offline.txt").writeText(c.text("proof"))
        folder.scan()
        withTimeout(60_000) {
            while (folder.status()["connectionPath"]?.jsonPrimitive?.content !in setOf("tailcatIpv4", "tailcatIpv6", "tailcatRelay")) delay(200)
        }
        // Real server file request proves that the peer received the new bytes.
        val path = c.text("file").substringBeforeLast('/') + "/Sync/" + if(first) "from-phone.txt" else "from-phone-offline.txt"
        withTimeout(60_000) {
            while (true) {
                try { readProof(JsonObject(c + ("file" to JsonPrimitive(path))), runtime); break }
                catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { delay(250) }
            }
        }
    }
    private suspend fun readProof(c: JsonObject, runtime: AndroidClientRuntime) {
        val account = runtime.currentAccount() ?: error("no_account")
        val content = account.serverWire().get(c.text("file"), FsContentVariant.ORIGINAL)
        val input = content.source.open(0)
        val result = java.io.ByteArrayOutputStream()
        try { while (true) result.write(input.read(4096) ?: break) } finally { input.close() }
        assertEquals(c.text("proof"), result.toByteArray().decodeToString())
    }
    @Test fun firstProcessDiscoversLogsInAndReadsNas() = runBlocking { phase { c, root, runtime, client ->
        val sessions = runtime.accountSessions.common
        assertTrue(sessions.accounts().isEmpty())
        assertFailsWith<ClientException> { client.resolve(c.text("cloudRpc"), c.text("name"), "") }
        val setup = client.bootstrap(c.text("lanUrl"), c.text("deviceId"))
        val found = listOf(setup.candidate)
        assertEquals(EndpointTransport.HTTP, setup.candidate.transport)
        assertEquals(c.text("deviceId"), setup.server.deviceId)
        suspend fun login(password: String) = client.login(setup.candidate.address, c.text("userName"), password,
            expectedDeviceId = c.text("deviceId"), candidates = found, accessName = c.text("name"),
            connectionPath = setup.candidate.connectionPath, transport = setup.candidate.transport)
        assertFailsWith<ClientException> { login("wrong-password") }
        assertTrue(sessions.accounts().isEmpty())
        assertFalse(login(c.text("password")))
        assertEquals(scope(c), runtime.currentAccount()!!.session.account.scope)
        // Product login must enroll automatically, without opening the access miniapp.
        withTimeout(10_000) {
            while (sessions.serverConnection(scope(c).server) == null) delay(50)
        }
        readProof(c, runtime)
        val saved = sessions.find(scope(c))!!
        val material = sessions.tailcatConnection(scope(c), saved.session.credential) {}!!
        val raw = File(root, "no-backup/mobile-client/app/session-registry/accounts-v2.json").readText()
        val token = sessions.token(saved, System.currentTimeMillis())
        assertFalse(raw.contains(token)); assertFalse(raw.contains(material.capabilityForTransport()))
        val diagnostics = runtime.cloudPlatform.diagnosticLines().joinToString("\n")
        assertFalse(diagnostics.contains(token)); assertFalse(diagnostics.contains(material.capabilityForTransport()))
        if(c["syncEnabled"]?.jsonPrimitive?.boolean == true) assertNotNull(material.syncPort)
        syncRound(c, runtime, true)
    } }
    @Test fun secondProcessRestoresAndRelogsInWhileCloudStopped() = runBlocking { phase { c, _, runtime, client ->
        assertFails { client.resolve(c.text("cloudRpc"), c.text("name"), "") }
        assertTrue(client.restore()); assertEquals(SessionRecoveryState.VERIFIED, client.recoveryState)
        readProof(c, runtime)
        syncRound(c, runtime, false)
        val sessions = runtime.accountSessions.common
        val saved = sessions.find(scope(c))!!
        runtime.close(runtime.currentAccount()!!.session).valueOrThrow()
        sessions.forgetGrant(scope(c))
        assertFailsWith<ClientException> { client.loginSavedAccount(scope(c), c.text("userName"), "wrong-password") }
        assertNull(sessions.find(scope(c))!!.session.credential)
        assertEquals(saved.tailcatCredential, sessions.find(scope(c))!!.tailcatCredential)
        assertFalse(client.loginSavedAccount(scope(c), c.text("userName"), c.text("password")))
        readProof(c, runtime)
    } }
    @Test fun thirdProcessSeesRemovalAndPreservesAccountAfterTunnelStops() = runBlocking { phase { c, root, runtime, client ->
        try {
            assertEquals("invalid_qr", assertFailsWith<ClientException> {
                client.resolve(c.text("cloudRpc"), c.text("name"), "")
            }.code)
            val sessions = runtime.accountSessions.common
            val known = assertNotNull(sessions.serverConnection(scope(c).server))
            assertEquals(c.text("deviceId"), known.deviceId)
            assertFails { client.bootstrapSavedAccount(scope(c)) }
            val saved = sessions.find(scope(c))!!
            assertNotNull(saved.session.credential); assertNotNull(saved.tailcatCredential)
            assertTrue(client.restore()); assertEquals(SessionRecoveryState.CACHED, client.recoveryState)
            assertFails { readProof(c, runtime) }
            assertEquals(saved.session.credential, sessions.find(scope(c))!!.session.credential)
            assertEquals(saved.tailcatCredential, sessions.find(scope(c))!!.tailcatCredential)
        } finally {
            runtime.currentAccount()?.let { runtime.close(it.session).valueOrThrow() }
            runtime.accountSessions.common.clearServerConnection(scope(c).server); runtime.accountSessions.common.removeAccount(scope(c)); runtime.credentials.remove(scope(c))
            root.deleteRecursively()
            if(c["syncEnabled"]?.jsonPrimitive?.boolean == true) localSync(c).deleteRecursively()
        }
    } }
}
