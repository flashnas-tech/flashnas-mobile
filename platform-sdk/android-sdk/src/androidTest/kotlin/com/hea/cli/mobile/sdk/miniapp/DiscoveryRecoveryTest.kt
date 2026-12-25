package com.hea.cli.mobile.sdk.miniapp

import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.common.logging.*
import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.mobile.network.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList

/** Real Android NSD and HTTP probes with synthetic facade, no product account or NAS data. */
@RunWith(AndroidJUnit4::class)
class DiscoveryRecoveryTest {
    @Test fun addressMovesWithoutPhoneNetworkChangeAndForeignIdentityCannotReplaceIt() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().context
        val manager = context.getSystemService(NsdManager::class.java)
        val logger = Logger("discovery.fixture", LogSink {})
        val network = AndroidNetworkMonitor(context, logger)
        val initialGeneration = network.current().generation
        assertTrue("Test requires a LAN", network.current().localNetworkAvailable)
        val http = AndroidRouteHttp(network)
        val catalog = AndroidEndpointCatalog(context)
        val expected = ServerIdentity("connectivity-fixture")
        val seen = Channel<AndroidVerifiedService>(Channel.UNLIMITED)
        val requests = CopyOnWriteArrayList<String>()
        val type = "_flash-test._tcp."
        val controller = AndroidDiscoveryController(type, AndroidServiceDiscovery(context, logger), network,
            AndroidAccountWire.identityProbe(http, logger), logger, onVerified = {
                if (it.server == expected) catalog.mergeDiscovered(it.endpoint)
                seen.send(it)
            }, summaryProbe = AndroidAccountWire.summaryProbe(http, logger))
        val listeners = mutableListOf<NsdManager.RegistrationListener>()
        val sockets = mutableListOf<ServerSocket>()
        val servers = mutableListOf<Job>()
        suspend fun advertise(deviceId: String): Pair<Int, NsdManager.RegistrationListener> {
            val socket = withContext(Dispatchers.IO) { ServerSocket(0) }
            sockets += socket
            servers += launch(Dispatchers.IO) {
                try {
                    while (isActive) socket.accept().use { client ->
                        client.soTimeout = 5_000
                        val reader = client.getInputStream().bufferedReader()
                        val headers = buildList { while (true) { val line = reader.readLine() ?: break; if (line.isEmpty()) break; add(line) } }
                        requests += headers.joinToString("\n")
                        val length = headers.firstOrNull { it.startsWith("Content-Length:", true) }?.substringAfter(':')?.trim()?.toInt() ?: 0
                        val body = CharArray(length); var offset = 0
                        while (offset < length) { val read = reader.read(body, offset, length-offset); if(read < 0) break; offset += read }
                        val call = JSONObject(String(body))
                        val response = JSONObject().put("jsonrpc", "2.0").put("id", call.get("id")).put("result",
                            JSONObject().put("server", JSONObject().put("deviceId", deviceId).put("displayName", "fixture")
                                .put("brandId", "flashnas").put("serverVersion", "4.0.0").put("accessEnabled", false))).toString().toByteArray()
                        client.getOutputStream().apply {
                            write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${response.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            write(response); flush()
                        }
                    }
                } catch (error: java.io.IOException) { if(!socket.isClosed) throw error }
            }
            val ready = CompletableDeferred<Unit>()
            val listener = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(info: NsdServiceInfo) { ready.complete(Unit) }
                override fun onRegistrationFailed(info: NsdServiceInfo, code: Int) { ready.completeExceptionally(IllegalStateException("register $code")) }
                override fun onServiceUnregistered(info: NsdServiceInfo) {}
                override fun onUnregistrationFailed(info: NsdServiceInfo, code: Int) {}
            }
            manager.registerService(NsdServiceInfo().apply {
                serviceName = "connectivity-fixture"; serviceType = type; port = socket.localPort; setAttribute("http_type", "http")
            }, NsdManager.PROTOCOL_DNS_SD, listener)
            listeners += listener
            withTimeout(10_000) { ready.await() }
            return socket.localPort to listener
        }
        suspend fun awaitPort(port: Int) = withTimeout(60_000) {
            var found = seen.receive()
            while (java.net.URI(found.endpoint.entry.address).port != port) found = seen.receive()
            found
        }
        try {
            controller.foreground(true)
            val first = advertise(expected.deviceId)
            assertEquals(expected, awaitPort(first.first).server)
            manager.unregisterService(first.second); listeners.remove(first.second)
            sockets.first().close()
            val second = advertise(expected.deviceId)
            val moved = awaitPort(second.first)
            assertEquals(initialGeneration, moved.networkGeneration)
            assertTrue((catalog.list(expected) as com.hea.cli.protocol.common.Outcome.Success).value.any { it.entry.address == moved.endpoint.entry.address })
            manager.unregisterService(second.second); listeners.remove(second.second)
            sockets[1].close()
            val before = catalog.list(expected)
            val foreign = advertise("foreign-fixture")
            assertEquals("foreign-fixture", awaitPort(foreign.first).server.deviceId)
            assertEquals(before, catalog.list(expected))
            controller.foreground(false)
            assertEquals(before, catalog.list(expected))
            assertTrue(requests.isNotEmpty())
            assertTrue("Discovery must never send login credentials", requests.none {
                it.lineSequence().any { line -> line.startsWith("Authorization:", true) || line.startsWith("Cookie:", true) }
            })
        } finally {
            controller.close()
            listeners.forEach { runCatching { manager.unregisterService(it) } }
            sockets.forEach { it.close() }
            servers.forEach { it.cancelAndJoin() }
            http.close(); seen.close()
        }
    }
}
