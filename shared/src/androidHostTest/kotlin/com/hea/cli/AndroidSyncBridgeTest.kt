package com.hea.cli

import com.hea.cli.mobile.network.AndroidSyncBridge
import com.hea.cli.mobile.client.TailcatByteStream
import com.hea.cli.mobile.client.TailcatAccountTransport
import com.hea.cli.mobile.client.TailcatConnection
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.scope.ServerIdentity
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import java.net.Socket
import java.net.URI
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

class AndroidSyncBridgeTest {
    private fun connect(address:String)=Socket("127.0.0.1",URI(address).port).apply {soTimeout=5_000}
    @Test fun retiringAccountCancelsIdleNativeStreamAndJavaSocket()=runBlocking<Unit> {
        val entered=CompletableDeferred<Unit>();val disposed=CompletableDeferred<Unit>()
        val scope=AccountScope(ServerIdentity("nas"),"alice")
        val stream=object:TailcatByteStream {
            override suspend fun read(timeoutMillis:Long):ByteArray {entered.complete(Unit);awaitCancellation()}
            override suspend fun write(bytes:ByteArray,timeoutMillis:Long){}
            override suspend fun closeWrite(timeoutMillis:Long){}
            override suspend fun close(){}
        }
        val owner=TailcatAccountTransport(scope,{}, {TailcatConnection(scope,80,"fixture",22000)},
            open={stream},identity={"nas"},dispose={disposed.complete(Unit)})
        val bridge=AndroidSyncBridge { block -> owner.use { block(it);Unit };Unit }
        val socket=connect(bridge.address)
        try {
            withTimeout(3_000){entered.await();owner.close();disposed.await()}
            withContext(Dispatchers.IO){assertEquals(-1,socket.getInputStream().read())}
        } finally {socket.close();bridge.close();owner.close()}
    }
    @Test fun failureBeforeNativeStreamHasSafeConnectDiagnostic()=runBlocking<Unit> {
        val observed=CompletableDeferred<Pair<String,String?>>()
        val bridge=AndroidSyncBridge(observe={stage,code->observed.complete(stage to code)}) {
            throw com.hea.cli.mobile.client.TailcatTransportFailure("timeout")
        }
        try {
            connect(bridge.address).use {
                assertEquals("connect" to "timeout",withTimeout(3000){observed.await()})
            }
        } finally { bridge.close() }
    }
    @Test fun binaryTransferPreservesHalfCloseAndBoundsChunks()=runBlocking<Unit> {
        val chunks=Channel<ByteArray>(2)
        val bridge=AndroidSyncBridge { block -> block(object:TailcatByteStream {
            override suspend fun read(timeoutMillis:Long)=chunks.receiveCatching().getOrNull()?:byteArrayOf()
            override suspend fun write(bytes:ByteArray,timeoutMillis:Long){assertTrue(bytes.size<=65_536);chunks.send(bytes)}
            override suspend fun closeWrite(timeoutMillis:Long){chunks.send(byteArrayOf(1,2,3));chunks.close()}
            override suspend fun close(){}
        }) }
        try {
            withTimeout(10_000) { withContext(Dispatchers.IO) {
                connect(bridge.address).use { socket ->
                    val bytes=ByteArray(1024*1024){(it%251).toByte()}
                    val writer=async(Dispatchers.IO){socket.getOutputStream().write(bytes);socket.shutdownOutput()}
                    val received=socket.getInputStream().readBytes()
                    writer.await()
                    assertContentEquals(bytes+byteArrayOf(1,2,3),received)
                }
            } }
        } finally {withTimeout(3_000){bridge.close()}}
    }
    @Test fun stoppingClosesIdleSocketsAndListenerAndJoinsAllTransfers()=runBlocking<Unit> {
        val entered=CompletableDeferred<Unit>();val ended=CompletableDeferred<Unit>()
        val bridge=AndroidSyncBridge { _ -> entered.complete(Unit);try{awaitCancellation()}finally{ended.complete(Unit)} }
        val socket=connect(bridge.address)
        try {
            withTimeout(3_000){entered.await();bridge.close();ended.await()}
            withContext(Dispatchers.IO){assertEquals(-1,socket.getInputStream().read())}
            assertFails {connect(bridge.address)}
        } finally {socket.close();bridge.close()}
    }
    @Test fun acceptsAtMostFourActiveTransfersAndCloseReleasesQueue()=runBlocking<Unit> {
        val active=AtomicInteger();val peak=AtomicInteger();val ready=CompletableDeferred<Unit>()
        val bridge=AndroidSyncBridge { _ ->
            val n=active.incrementAndGet();peak.accumulateAndGet(n,::maxOf)
            if(n==4)ready.complete(Unit)
            try{awaitCancellation()}finally{active.decrementAndGet()}
        }
        val sockets=mutableListOf<Socket>()
        try {
            repeat(5){sockets+=connect(bridge.address)}
            withTimeout(3_000){ready.await()}
            delay(100)
            assertEquals(4,peak.get());assertEquals(4,active.get())
            withTimeout(3_000){bridge.close()}
            assertEquals(0,active.get())
        } finally {sockets.forEach{it.close()};bridge.close()}
    }
}
