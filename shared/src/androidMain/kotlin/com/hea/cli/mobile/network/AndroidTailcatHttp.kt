package com.hea.cli.mobile.network

import com.hea.cli.mobile.client.TailcatByteClient
import com.hea.cli.mobile.client.TailcatByteStream
import com.hea.cli.mobile.client.TailcatTransportFailure
import kotlinx.coroutines.*
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.*
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

internal class TailcatSocketFailure(val kind: String, val transferred: Long) : IOException("tailcat_$kind")

/** Private HTTP/1.1 carrier. The account owner verifies NAS identity before exposing this client.
 * It owns sockets, not the Tailcat client. No OS socket, DNS, proxy or TLS path is reachable.
 */
internal class AndroidTailcatHttp(
    logicalOrigin: String,
    private val transport: TailcatByteClient,
    private val requireAccess: () -> Unit,
) {
    private val origin = logicalOrigin.toHttpUrl().also {
        require(it.username.isEmpty() && it.password.isEmpty() && it.encodedPath == "/" &&
            it.query == null && it.fragment == null) { "invalid_origin" }
    }
    private val lock = Any()
    private var closed = false
    private val sockets = mutableSetOf<TailcatSocket>()
    private val teardown = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val address = InetAddress.getByAddress(origin.host, byteArrayOf(192.toByte(), 0, 2, 1))
    private fun checkAccess() {
        synchronized(lock) { if (closed) throw IOException("tailcat_closed") }
        requireAccess()
    }
    private val factory = object : SocketFactory() {
        override fun createSocket(): Socket = synchronized(lock) {
            checkAccess()
            TailcatSocket(origin.port, address, transport, teardown, ::checkAccess) { socket ->
                synchronized(lock) { sockets.remove(socket) }
            }.also { sockets.add(it) }
        }
        override fun createSocket(host: String, port: Int): Socket = throw IOException("tailcat_unbound_socket")
        override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int): Socket = throw IOException("tailcat_unbound_socket")
        override fun createSocket(host: InetAddress, port: Int): Socket = throw IOException("tailcat_unbound_socket")
        override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int): Socket = throw IOException("tailcat_unbound_socket")
    }
    val native: OkHttpClient = OkHttpClient.Builder()
        .socketFactory(factory)
        .dns { host -> checkAccess(); if (host != origin.host) throw UnknownHostException("tailcat_origin_mismatch"); listOf(address) }
        .proxy(Proxy.NO_PROXY)
        .protocols(listOf(Protocol.HTTP_1_1))
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .connectionPool(okhttp3.ConnectionPool(0, 1, TimeUnit.NANOSECONDS))
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(120, TimeUnit.SECONDS).writeTimeout(30, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            checkAccess()
            val request = chain.request()
            if (!matches(request.url) || request.url.username.isNotEmpty() || request.url.password.isNotEmpty())
                throw IOException("tailcat_origin_mismatch")
            // The WireGuard stream already encrypts the carrier. This URL never reaches OS networking.
            val carried = request.newBuilder().url(request.url.newBuilder().scheme("http").port(origin.port).build())
                .header("Host", origin.toUri().rawAuthority).build()
            chain.proceed(carried).newBuilder().request(request).build()
        }.build()

    private fun matches(url: HttpUrl) = url.scheme == origin.scheme && url.host == origin.host && url.port == origin.port

    suspend fun close() = withContext(NonCancellable) {
        val pending = synchronized(lock) { closed = true; sockets.toList() }
        native.dispatcher.cancelAll()
        pending.forEach { it.close() }
        pending.forEach { it.awaitClosed() }
        native.connectionPool.evictAll()
        native.dispatcher.executorService.shutdown()
    }
}

/** OkHttp calls blocking stream methods on its IO workers. close() itself never waits for native IO. */
private class TailcatSocket(
    private val port: Int,
    private val address: InetAddress,
    private val client: TailcatByteClient,
    private val teardown: CoroutineScope,
    private val requireAccess: () -> Unit,
    private val onClosed: (TailcatSocket) -> Unit,
) : Socket() {
    private val lock = Any()
    private val work = SupervisorJob()
    private val closedResult = CompletableDeferred<Unit>()
    private var stream: TailcatByteStream? = null
    @Volatile private var stopped = false
    @Volatile private var connected = false
    @Volatile private var readTimeout = 0
    @Volatile private var inputStopped = false
    @Volatile private var outputStopped = false
    private val reader = object : InputStream() {
        private var pending = ByteArray(0)
        private var offset = 0
        override fun read(): Int { val one = ByteArray(1); return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 255 }
        @Synchronized override fun read(buffer: ByteArray, start: Int, count: Int): Int {
            checkBounds(buffer, start, count)
            val current = currentStream()
            if (count == 0) return 0
            if (inputStopped) return -1
            if (offset == pending.size) {
                pending = blocking { current.read(deadline(readTimeout)) }; offset = 0
                if (pending.isEmpty()) return -1
            }
            val copied = minOf(count, pending.size - offset)
            pending.copyInto(buffer, start, offset, offset + copied); offset += copied
            return copied
        }
        @Synchronized override fun available() = pending.size - offset
        override fun close() = this@TailcatSocket.close()
    }
    private val writer = object : OutputStream() {
        override fun write(value: Int) = write(byteArrayOf(value.toByte()), 0, 1)
        @Synchronized override fun write(buffer: ByteArray, start: Int, count: Int) {
            checkBounds(buffer, start, count)
            val current = currentStream()
            if (outputStopped) throw IOException("tailcat_closed")
            // Okio's socket watchdog closes this socket at its write deadline.
            blocking {
                var offset = start
                while (offset < start + count) {
                    val end = minOf(offset + 65536, start + count)
                    try { current.write(buffer.copyOfRange(offset, end), deadline(0)) }
                    catch (error: TailcatTransportFailure) {
                        throw TailcatTransportFailure(error.kind, offset - start + error.transferred)
                    }
                    offset = end
                }
            }
        }
        override fun close() = this@TailcatSocket.close()
    }
    override fun connect(endpoint: SocketAddress?) = connect(endpoint, 0)
    override fun connect(endpoint: SocketAddress?, timeout: Int) {
        require(timeout >= 0)
        val target = endpoint as? InetSocketAddress ?: throw IOException("tailcat_origin_mismatch")
        if (target.port != port || target.address != address) throw IOException("tailcat_origin_mismatch")
        requireAccess()
        synchronized(lock) { if (stopped || connected) throw IOException("tailcat_closed") }
        blocking {
            val opened = client.dial(deadline(timeout))
            withContext(NonCancellable) {
                val accepted = synchronized(lock) {
                    if (stopped) false else { stream = opened; connected = true; true }
                }
                if (!accepted) { opened.close(); throw IOException("tailcat_closed") }
            }
        }
    }
    private fun currentStream(): TailcatByteStream = synchronized(lock) {
        if (stopped) throw IOException("tailcat_closed")
        stream ?: throw IOException("tailcat_not_connected")
    }
    private fun <T> blocking(block: suspend () -> T): T = try { runBlocking(work) { block() } }
    catch (error: TailcatTransportFailure) {
        if (error.kind == "timeout" && error.transferred == 0L) throw SocketTimeoutException("tailcat_timeout")
        throw TailcatSocketFailure(error.kind, error.transferred)
    } catch (_: CancellationException) { throw IOException("tailcat_closed") }
    override fun getInputStream(): InputStream { currentStream(); return reader }
    override fun getOutputStream(): OutputStream { currentStream(); return writer }
    override fun close() {
        synchronized(lock) { if (stopped) return; stopped = true }
        work.cancel()
        teardown.launch {
            try {
                work.join()
                synchronized(lock) { stream.also { stream = null } }?.close()
                closedResult.complete(Unit)
            } catch (error: Throwable) { closedResult.completeExceptionally(error) }
            finally { onClosed(this@TailcatSocket) }
        }
    }
    suspend fun awaitClosed() = closedResult.await()
    override fun shutdownInput() { inputStopped = true }
    override fun shutdownOutput() { blocking { currentStream().closeWrite(deadline(0)) }; outputStopped = true }
    override fun isInputShutdown() = inputStopped
    override fun isOutputShutdown() = outputStopped
    override fun isClosed() = stopped
    override fun isConnected() = connected
    override fun isBound() = connected
    override fun getInetAddress(): InetAddress = address
    override fun getPort() = port
    override fun getRemoteSocketAddress(): SocketAddress = InetSocketAddress(address, port)
    override fun setSoTimeout(timeout: Int) { require(timeout >= 0); readTimeout = timeout }
    override fun getSoTimeout() = readTimeout
    override fun setTcpNoDelay(on: Boolean) = Unit
    override fun getTcpNoDelay() = true
    override fun setKeepAlive(on: Boolean) = Unit
    override fun getKeepAlive() = false
    override fun toString() = "TailcatSocket([redacted])"
    companion object {
        private fun deadline(milliseconds: Int): Long = if (milliseconds == 0) Long.MAX_VALUE / 1_000_000 else milliseconds.toLong()
        private fun checkBounds(bytes: ByteArray, offset: Int, count: Int) {
            if (offset < 0 || count < 0 || offset > bytes.size || count > bytes.size - offset) throw IndexOutOfBoundsException()
        }
    }
}
