package com.hea.cli

import com.hea.cli.mobile.client.*
import com.hea.cli.mobile.network.AndroidNativeAccounts
import com.hea.cli.mobile.network.AndroidTailcatAccount
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.common.session.CredentialRef
import com.hea.cli.common.routing.VerifiedRoute
import kotlinx.coroutines.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.*

class AndroidTailcatOwnerTest {
    @Test fun foregroundAndWorkerShareOnlyMatchingGrantAndRetireOnLastRelease() = runBlocking<Unit> {
        val pool = AndroidNativeAccounts()
        val scope = AccountScope(ServerIdentity("nas"), "member")
        var defaultPath = "wifi"
        var rotations = 0
        var loads = 0
        fun acquire(login: String, material: String = "transport") =
            pool.acquire(scope, CredentialRef(login), CredentialRef(material)) {
                AndroidTailcatAccount(scope, { loads++; null }, {}, {}, defaultNetwork = { defaultPath },
                    onNetworkChange = { rotations++ })
            }
        val foreground = acquire("grant")
        val worker = acquire("grant")
        assertSame(foreground.account, worker.account)
        val renewed = acquire("new-grant")
        val rotated = acquire("grant", "new-material")
        assertNotSame(foreground.account, renewed.account)
        assertNotSame(foreground.account, rotated.account)
        val route = VerifiedRoute(foreground.account.candidate, "route")
        assertFailsWith<java.io.IOException> { foreground.account.client(route) }
        defaultPath = "cellular"
        assertFailsWith<java.io.IOException> { worker.account.client(route) }
        assertEquals(1, rotations)
        assertNull(worker.release())
        assertNull(worker.release())
        assertFailsWith<java.io.IOException> { foreground.account.client(route) }
        assertEquals(1, rotations)
        assertEquals(3, loads)
        assertSame(foreground.account, foreground.release())
        foreground.account.close()
        val reopened = acquire("grant")
        assertNotSame(foreground.account, reopened.account)
        for (lease in listOf(renewed, rotated, reopened)) lease.release()!!.close()
    }

    @Test fun syncDialUsesOnlyPortCapturedFromProtectedMaterial()=runBlocking<Unit> {
        val ports=mutableListOf<Int>()
        val api=object:Api(){override fun dial(client:Long,token:Long,port:Int):LongArray{ports+=port;return longArrayOf(0,2)}}
        val client=openAndroidTailcat(TailcatMaterial(80,"fixture",22000),api)
        try { client.dial(100).close();client.dialSync(100).close();assertEquals(listOf(80,22000),ports) }
        finally {client.close()}
        val noSync=openAndroidTailcat(TailcatMaterial(80,"fixture"),api)
        try {assertEquals("sync_transport_unavailable",assertFailsWith<TailcatTransportFailure>{noSync.dialSync(100)}.kind);assertEquals(2,ports.size)}
        finally {noSync.close()}
    }
    private open class Api : AndroidTailcatApi {
        val closed = java.util.Collections.synchronizedList(mutableListOf<Long>())
        val tokens = AtomicLong(100)
        override fun abiVersion() = 1
        override fun token(nanos: Long) = longArrayOf(0, tokens.incrementAndGet())
        override fun cancel(token: Long) = 0
        override fun close(handle: Long): Int { closed.add(handle); return 0 }
        override fun client(config: ByteArray) = longArrayOf(0, 1)
        override fun dial(client: Long, token: Long, port: Int) = longArrayOf(0, 2)
        override fun probePath(client: Long, token: Long, bytes: ByteArray) = packed(3, 0)
        override fun read(stream: Long, token: Long, bytes: ByteArray, offset: Int, length: Int) = packed(6, 0)
        override fun write(stream: Long, token: Long, bytes: ByteArray, offset: Int, length: Int) = packed(0, length)
        override fun closeWrite(stream: Long, token: Long) = 0
    }
    private fun stream(api: Api) = AndroidTailcatCalls(api).let {
        AndroidTailcatStream(AndroidTailcatHandle(2, it), it)
    }
    private fun CountDownLatch.waitBounded() { check(await(5, TimeUnit.SECONDS)) { "fixture_timeout" } }

    @Test fun pathProbeUsesOwnedClientAndReleasesTokenOnSuccessAndFailure() = runBlocking<Unit> {
        var calls = 0
        val api = object : Api() {
            override fun probePath(client: Long, token: Long, bytes: ByteArray): Long {
                assertEquals(1L, client)
                calls++
                if (calls == 2) return packed(3, 0)
                val text = """{"endpoint":"[2409::1]:41641","derp_region_id":1}""".encodeToByteArray()
                text.copyInto(bytes)
                return packed(0, text.size)
            }
        }
        val client = openAndroidTailcat(TailcatMaterial(80, "fixture"), api)
        try {
            assertEquals(TailcatPath.DIRECT_IPV6, client.probePath(100))
            assertEquals("timeout", assertFailsWith<TailcatTransportFailure> { client.probePath(100) }.kind)
            assertTrue(api.closed.containsAll(listOf(101L, 102L, 103L)))
        } finally { client.close() }
        assertEquals("closed", assertFailsWith<TailcatTransportFailure> { client.probePath(100) }.kind)
    }

    @Test fun partialReadDefersErrorAndEofIsSticky() = runBlocking<Unit> {
        var reads = 0
        val api = object : Api() {
            override fun read(stream: Long, token: Long, bytes: ByteArray, offset: Int, length: Int): Long {
                reads++
                if (reads == 1) { bytes[0] = 42; return packed(3, 1) }
                return packed(6, 0)
            }
        }
        val connection = stream(api)
        try {
            assertContentEquals(byteArrayOf(42), connection.read(100))
            assertEquals("timeout", assertFailsWith<TailcatTransportFailure> { connection.read(100) }.kind)
            assertEquals(1, reads)
            assertTrue(connection.read(100).isEmpty())
            assertTrue(connection.read(100).isEmpty())
            assertEquals(2, reads)
        } finally { connection.close() }
    }

    @Test fun partialWriteRetainsCountAndSingleDeadlineWithoutReplay() = runBlocking<Unit> {
        val usedTokens = mutableListOf<Long>()
        val offsets = mutableListOf<Int>()
        val api = object : Api() {
            override fun write(stream: Long, token: Long, bytes: ByteArray, offset: Int, length: Int): Long {
                usedTokens.add(token); offsets.add(offset)
                return if (offset == 0) packed(0, 3) else packed(3, 2)
            }
        }
        val connection = stream(api)
        try {
            val error = assertFailsWith<TailcatTransportFailure> { connection.write(ByteArray(10), 100) }
            assertEquals("timeout", error.kind)
            assertEquals(5L, error.transferred)
            assertEquals(listOf(0, 3), offsets)
            assertEquals(1, usedTokens.distinct().size)
        } finally { connection.close() }
    }

    @Test fun cancellationWaitsForNativeExitAndDisposesSuccessfulHandle() = runBlocking<Unit> {
        val entered = CountDownLatch(1); val cancelled = CountDownLatch(1); val leave = CountDownLatch(1)
        val api = object : Api() {
            override fun cancel(token: Long): Int { cancelled.countDown(); return 0 }
        }
        val calls = AndroidTailcatCalls(api)
        val job = launch(Dispatchers.Default) {
            calls.call<Long>(5000, discard = { calls.close(it) }) { entered.countDown(); leave.waitBounded(); 9L }
        }
        try {
            withContext(Dispatchers.IO) { entered.waitBounded() }
            job.cancel()
            withContext(Dispatchers.IO) { cancelled.waitBounded() }
            assertFalse(job.isCompleted)
            assertTrue(api.closed.isEmpty())
        } finally { leave.countDown(); job.join() }
        assertEquals(listOf(9L, 101L), api.closed.toList())
    }

    @Test fun concurrentCloseWaitsForSingleNativeClose() = runBlocking<Unit> {
        val entered = CountDownLatch(1); val leave = CountDownLatch(1)
        val api = object : Api() {
            override fun close(handle: Long): Int { entered.countDown(); leave.waitBounded(); return super.close(handle) }
        }
        val connection = stream(api)
        val first = launch { connection.close() }
        withContext(Dispatchers.IO) { entered.waitBounded() }
        val second = launch(start = CoroutineStart.UNDISPATCHED) { connection.close() }
        try {
            assertFalse(second.isCompleted)
            assertEquals("closed", assertFailsWith<TailcatTransportFailure> { connection.read(100) }.kind)
        } finally { leave.countDown(); joinAll(first, second) }
        assertEquals(listOf(2L), api.closed.toList())
    }

    @Test fun parentCloseRacingSuccessfulDialDoesNotPublishStream() = runBlocking<Unit> {
        val entered = CountDownLatch(1); val leave = CountDownLatch(1)
        val api = object : Api() {
            override fun dial(client: Long, token: Long, port: Int): LongArray {
                entered.countDown(); leave.waitBounded(); return super.dial(client, token, port)
            }
        }
        val client = openAndroidTailcat(TailcatMaterial(80, "test-capability"), api)
        val result = async { assertFailsWith<TailcatTransportFailure> { client.dial(5000) } }
        withContext(Dispatchers.IO) { entered.waitBounded() }
        try { client.close() } finally { leave.countDown() }
        assertEquals("closed", result.await().kind)
        assertEquals(1, api.closed.count { it == 2L })
    }

    @Test fun invalidConfigDoesNotLoadLibraryOrCreateClient() = runBlocking<Unit> {
        // Default JNI implementation: on the host any accidental native loading fails this test.
        assertEquals("invalid_connection", assertFailsWith<TailcatTransportFailure> {
            openAndroidTailcat(TailcatMaterial(0, "secret"))
        }.kind)
    }

    @Test fun invalidNativeCountsAndZeroProgressDoNotLoop() = runBlocking<Unit> {
        val api = object : Api() {
            override fun read(stream: Long, token: Long, bytes: ByteArray, offset: Int, length: Int) = packed(0, length + 1)
            override fun write(stream: Long, token: Long, bytes: ByteArray, offset: Int, length: Int) = packed(0, 0)
        }
        val connection = stream(api)
        try {
            assertEquals("invalid_response", assertFailsWith<TailcatTransportFailure> { connection.read(100) }.kind)
            assertEquals("network_failed", assertFailsWith<TailcatTransportFailure> { connection.write(byteArrayOf(1), 100) }.kind)
            assertFailsWith<IllegalArgumentException> { connection.write(ByteArray(65537), 100) }
        } finally { connection.close() }
    }

    companion object { private fun packed(status: Int, count: Int) = (status.toLong() shl 32) or count.toLong() }
}
