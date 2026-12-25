package com.hea.cli.mobile

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.common.logging.*
import com.hea.cli.common.routing.*
import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.mobile.network.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.*

@RunWith(AndroidJUnit4::class)
class RoutePoolTest {
    @Test fun consecutiveLeasesReuseAnActualKeepAliveConnection(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val networks = AndroidNetworkMonitor(context, Logger("test", LogSink { }))
        val factory = AndroidRouteHttp(networks, reuseConnections = true)
        val server = java.net.ServerSocket(0, 4, java.net.InetAddress.getByName("127.0.0.1"))
        val accepted = java.util.concurrent.atomic.AtomicInteger()
        val sockets = java.util.concurrent.CopyOnWriteArrayList<java.net.Socket>()
        val threads = java.util.concurrent.Executors.newCachedThreadPool()
        threads.submit {
            while (!server.isClosed) {
                val socket = try { server.accept() } catch (_: java.io.IOException) { break }
                sockets.add(socket); accepted.incrementAndGet()
                threads.submit {
                    try {
                        val reader = socket.getInputStream().bufferedReader()
                        while (reader.readLine() != null) {
                            var line = reader.readLine()
                            while (line != null && line.isNotEmpty()) line = reader.readLine()
                            if (line == null) break
                            socket.getOutputStream().apply {
                                write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: keep-alive\r\n\r\nOK".toByteArray())
                                flush()
                            }
                        }
                    } catch (_: java.io.IOException) { /* Closed by test cleanup. */ }
                }
            }
        }
        val address = "http://127.0.0.1:${server.localPort}"
        val route = VerifiedRoute(Endpoint("keepalive", ServerIdentity("test"),
            ServiceEntry(address, AccessKind.LOCAL_NETWORK)), networks.current().generation)
        try {
            repeat(2) {
                factory.open(route).use { lease ->
                    lease.native.newCall(okhttp3.Request.Builder().url(address).build()).execute().use { response ->
                        assertEquals("OK", response.body!!.string())
                    }
                }
            }
            assertEquals(1, accepted.get(), "Sharing a pool must actually reuse the idle connection")
        } finally {
            factory.close(); server.close(); sockets.forEach { it.close() }; threads.shutdownNow()
        }
    }
    @Test fun leasesReuseOnlyTheirOriginAndDoNotCancelOtherDispatchers(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val networks = AndroidNetworkMonitor(context, Logger("test", LogSink { }))
        val factory = AndroidRouteHttp(networks, reuseConnections = true)
        val route = VerifiedRoute(Endpoint("test", ServerIdentity("test"), ServiceEntry("http://127.0.0.1", AccessKind.LOCAL_NETWORK)), networks.current().generation)
        try {
            val first = factory.open(route)
            val second = factory.open(route)
            val other = factory.open(route.copy(endpoint = route.endpoint.copy(entry = ServiceEntry("http://127.0.0.1:12345", AccessKind.LOCAL_NETWORK))))
            try {
                assertSame(first.native.connectionPool, second.native.connectionPool)
                assertSame(first.native.dns, second.native.dns)
                assertSame(first.native.socketFactory, second.native.socketFactory)
                assertSame(first.native.sslSocketFactory, second.native.sslSocketFactory)
                assertNotSame(first.native.dispatcher, second.native.dispatcher)
                assertNotSame(second.native.connectionPool, other.native.connectionPool)
                first.close()
                assertFalse(second.native.dispatcher.executorService.isShutdown)
            } finally { first.close(); second.close(); other.close() }
            assertFailsWith<java.io.IOException> { factory.open(route.copy(networkGeneration = "stale")) }
        } finally { factory.close() }
        assertFailsWith<IllegalStateException> { factory.open(route) }
    }
}
