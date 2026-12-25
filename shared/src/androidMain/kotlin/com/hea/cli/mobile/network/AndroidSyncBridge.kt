package com.hea.cli.mobile.network

import com.hea.cli.mobile.client.TailcatByteStream
import com.hea.cli.mobile.client.TailcatTransportFailure
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException

/** One engine-owned, bounded listener. The transport owner retains every stream
 * for its entire lifetime, so replacing account materials cancels old traffic. */
internal class AndroidSyncBridge(
    private val observe: (stage: String, failure: String?) -> Unit = { _, _ -> },
    private val transfer: suspend (suspend (TailcatByteStream) -> Unit) -> Unit,
) {
    private val listener=ServerSocket(0,4,InetAddress.getByName("127.0.0.1"))
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val sockets=mutableSetOf<Socket>()
    private var closed=false
    private var lastObservation: Pair<String, String?>? = null
    private fun record(stage: String, failure: String? = null) {
        val observation = stage to failure
        val changed = synchronized(sockets) {
            if (closed || lastObservation == observation) false else { lastObservation = observation; true }
        }
        if (changed) observe(stage, failure)
    }
    val address="tcp://127.0.0.1:${listener.localPort}"
    init {
        scope.launch {
            val slots=Semaphore(4)
            try {
                while(isActive) {
                    slots.acquire()
                    val socket=try { listener.accept() } catch(e:Exception) { slots.release();throw e }
                    val accepted=synchronized(sockets) {
                        if(closed)false else {sockets.add(socket);true}
                    }
                    if(!accepted){socket.close();slots.release();break}
                    launch {
                        var stage = "connect"
                        try {
                            transfer { stream ->
                                stage = "transfer"
                                record(stage)
                                pump(socket, stream)
                            }
                        }
                        catch(e:CancellationException){throw e}
                        catch(error:Exception){
                            val code = when (error) {
                                is TailcatTransportFailure -> when (error.kind) {
                                    "timeout", "closed", "cancelled", "invalid_connection", "invalid_response",
                                    "unsupported", "sync_transport_unavailable" -> error.kind
                                    else -> "network_failed"
                                }
                                is SocketTimeoutException -> "timeout"
                                else -> "connection_failed"
                            }
                            record(stage, code)
                        }
                        finally { socket.close();synchronized(sockets){sockets.remove(socket)};slots.release() }
                    }
                }
            } catch(e:CancellationException){throw e}
              catch(_:Exception){ /* close() interrupts accept. */ }
        }
    }
    suspend fun close()=withContext(NonCancellable) {
        val active=synchronized(sockets){closed=true;sockets.toList()}
        listener.close()
        active.forEach { runCatching { it.close() } }
        scope.coroutineContext.job.cancelAndJoin()
    }
}

private suspend fun pump(socket:Socket,stream:TailcatByteStream)=coroutineScope {
    socket.tcpNoDelay=true
    socket.soTimeout=1_000
    // Close the blocking Java socket as soon as the native account owner cancels.
    val closer=launch(start=CoroutineStart.UNDISPATCHED) {
        try { awaitCancellation() } finally { socket.close() }
    }
    try {
        val outbound=async(Dispatchers.IO) {
            val input=socket.getInputStream();val buffer=ByteArray(65_536)
            while(true) {
                ensureActive()
                val n=try {input.read(buffer)}catch(_:SocketTimeoutException){continue}
                if(n<0) {stream.closeWrite(15_000);break}
                if(n>0)stream.write(buffer.copyOf(n),30_000)
            }
        }
        val inbound=async(Dispatchers.IO) {
            val output=socket.getOutputStream()
            while(true) {
                ensureActive()
                val bytes=try {stream.read(30_000)}catch(e:TailcatTransportFailure){
                    if(e.kind=="timeout")continue else throw e
                }
                if(bytes.isEmpty()) {socket.shutdownOutput();break}
                output.write(bytes)
            }
        }
        awaitAll(outbound,inbound)
    } finally { closer.cancelAndJoin() }
}
