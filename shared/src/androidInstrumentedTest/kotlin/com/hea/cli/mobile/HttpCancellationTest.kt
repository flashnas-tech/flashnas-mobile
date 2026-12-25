package com.hea.cli.mobile

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hea.cli.mobile.network.awaitResponse
import com.hea.cli.mobile.network.interruptibleHttpRead
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Test
import org.junit.runner.RunWith
import java.net.ServerSocket
import java.util.concurrent.Executors
import kotlin.test.*
import okio.buffer

@RunWith(AndroidJUnit4::class)
class HttpCancellationTest {
    @Test fun cancelledResponseDeliveryClosesOffMain() = runBlocking {
        val closedOnMain = CompletableDeferred<Boolean>()
        val body = object : okhttp3.ResponseBody() {
            private val stream = object : okio.Source {
                override fun read(sink: okio.Buffer, byteCount: Long): Long = -1
                override fun timeout() = okio.Timeout.NONE
                override fun close() { closedOnMain.complete(android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) }
            }.buffer()
            override fun contentType(): okhttp3.MediaType? = null
            override fun contentLength() = 1L
            override fun source() = stream
        }
        val request = Request.Builder().url("http://127.0.0.1/").build()
        var callback: okhttp3.Callback? = null
        var cancelled = false
        val call = object : okhttp3.Call {
            override fun request() = request
            override fun execute(): okhttp3.Response = error("not used")
            override fun enqueue(value: okhttp3.Callback) { callback = value }
            override fun cancel() { cancelled = true }
            override fun isExecuted() = callback != null
            override fun isCanceled() = cancelled
            override fun timeout() = okio.Timeout.NONE
            override fun clone(): okhttp3.Call = error("not used")
        }
        val response = okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1)
            .code(200).message("OK").body(body).build()
        withContext(Dispatchers.Main) {
            val pending = launch(start = CoroutineStart.UNDISPATCHED) { call.awaitResponse(); error("cancelled delivery escaped") }
            callback!!.onResponse(call, response)
            pending.cancel()
            pending.join()
        }
        assertFalse(withTimeout(2_000) { closedOnMain.await() })
        assertTrue(cancelled)
    }
    @Test fun cancellingBlockedNativeBodyReadStopsTheSocketAndWorker() = runBlocking {
        val server = ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
        val threads = Executors.newSingleThreadExecutor()
        val accepted = CompletableDeferred<java.net.Socket>()
        val reading = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val client = OkHttpClient()
        threads.submit {
            val socket = server.accept(); accepted.complete(socket)
            try {
                val input = socket.getInputStream().bufferedReader()
                while (input.readLine()?.isNotEmpty() == true) {}
                socket.getOutputStream().apply { write("HTTP/1.1 200 OK\r\nContent-Length: 9999\r\n\r\n".toByteArray()); flush() }
                input.read() // Wait for cancellation to close the client connection.
            } finally { socket.close() }
        }
        try {
            val job = launch {
                val call = client.newCall(Request.Builder().url("http://127.0.0.1:${server.localPort}/held").build())
                call.awaitResponse().use { response ->
                    interruptibleHttpRead(call::cancel) {
                        reading.complete(Unit)
                        try { response.body!!.byteStream().read() } finally { stopped.complete(Unit) }
                    }
                }
            }
            withTimeout(3_000) { reading.await() }
            val begin = System.nanoTime()
            withTimeout(2_000) { job.cancelAndJoin(); stopped.await() }
            println("HTTP_BODY_CANCELLATION stop_ms=${(System.nanoTime()-begin)/1_000_000}")
            assertTrue(job.isCancelled)
        } finally {
            server.close(); if (accepted.isCompleted) accepted.await().close()
            client.dispatcher.executorService.shutdownNow(); client.connectionPool.evictAll(); threads.shutdownNow()
        }
    }
}
