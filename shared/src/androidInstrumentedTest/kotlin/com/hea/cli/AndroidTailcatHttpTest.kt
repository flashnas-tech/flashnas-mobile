package com.hea.cli

import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.mobile.client.*
import com.hea.cli.mobile.network.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.*
import okio.BufferedSink
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlin.test.*

class AndroidTailcatHttpTest {
    private val origin = "https://tailcat-http-fixture.invalid"
    private suspend fun fixture(block: suspend (AndroidTailcatHttp) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().context
        val data = Json.parseToJsonElement(File(context.cacheDir, "tailcat-peer.json").readText()).jsonObject
        val client = openAndroidTailcat(TailcatMaterial(data.getValue("httpPort").jsonPrimitive.int,
            data.getValue("address").jsonPrimitive.content))
        val http = AndroidTailcatHttp(origin, client) {}
        try { withTimeout(60_000) { block(http) } }
        finally { http.close(); client.close() }
    }
    private fun request(path: String) = Request.Builder().url(origin + path)

    @Test fun streamingUploadChunkedDownloadAndRange() = runBlocking<Unit> {
        fixture { http ->
            val digest = MessageDigest.getInstance("SHA-256")
            val chunk = ByteArray(65536) { (it % 251).toByte() }
            repeat(128) { digest.update(chunk) }
            val expected = digest.digest().joinToString("") { "%02x".format(it) }
            val body = object : RequestBody() {
                override fun contentType(): MediaType? = null
                override fun contentLength() = 8L * 1024 * 1024
                override fun writeTo(sink: BufferedSink) { repeat(128) { sink.write(chunk) } }
            }
            val upload = http.native.newCall(request("/hash").post(body).build())
            upload.awaitResponse().use { response ->
                assertEquals(200, response.code)
                assertEquals(origin + "/hash", response.request.url.toString())
                assertEquals("8388608:$expected", interruptibleHttpRead(upload::cancel) { response.body!!.string() })
            }
            val download = http.native.newCall(request("/chunked").build())
            download.awaitResponse().use { response ->
                assertEquals("chunked", response.header("Transfer-Encoding"))
                val total = interruptibleHttpRead(download::cancel) {
                    val input = response.body!!.byteStream(); val buffer = ByteArray(8192); var count = 0
                    while (true) { val size = input.read(buffer); if (size < 0) break
                        check((0 until size).all { buffer[it] == 120.toByte() }); count += size }
                    count
                }
                assertEquals(524288, total)
            }
            val range = http.native.newCall(request("/range").header("Range", "bytes=10-19").build())
            range.awaitResponse().use { response ->
                assertEquals(206, response.code)
                assertEquals("bytes 10-19/100", response.header("Content-Range"))
                assertEquals("0123456789", interruptibleHttpRead(range::cancel) { response.body!!.string() })
            }
        }
    }

    @Test fun responseErrorsRedirectAndTruncationPreserveHttpSemantics() = runBlocking<Unit> {
        fixture { http ->
            for ((path, status) in listOf("/limited" to 429, "/denied" to 401, "/redirect" to 302)) {
                http.native.newCall(request(path).header("Authorization", "Bearer fixture-only").build()).awaitResponse().use {
                    assertEquals(status, it.code)
                    if (status == 429) assertEquals("12", it.header("Retry-After"))
                }
            }
            val count = http.native.newCall(request("/count").build())
            count.awaitResponse().use { assertEquals("0", interruptibleHttpRead(count::cancel) { it.body!!.string() }) }
            val truncated = http.native.newCall(request("/truncated").build())
            truncated.awaitResponse().use { response ->
                assertFailsWith<IOException> { interruptibleHttpRead(truncated::cancel) { response.body!!.string() } }
            }
        }
    }

    @Test fun cancelOneRequestAndCloseOwnerWhileBodyWaits() = runBlocking<Unit> {
        fixture { http ->
            val call = http.native.newCall(request("/wait").build())
            call.awaitResponse().use { response ->
                val reader = async { interruptibleHttpRead(call::cancel) { response.body!!.string() } }
                delay(100); reader.cancelAndJoin()
                assertTrue(reader.isCancelled)
            }
            http.native.newCall(request("/denied").build()).awaitResponse().use { assertEquals(401, it.code) }
            val blocked = http.native.newCall(request("/wait").build())
            blocked.awaitResponse().use { response ->
                val reader = async { assertFailsWith<IOException> {
                    interruptibleHttpRead(blocked::cancel) { response.body!!.string() }
                } }
                delay(100); http.close(); reader.await()
            }
            assertFailsWith<IOException> { http.native.newCall(request("/denied").build()).awaitResponse() }
        }
    }
}
