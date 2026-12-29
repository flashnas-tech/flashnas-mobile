package com.hea.cli

import com.hea.cli.mobile.client.*
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assume.assumeTrue
import kotlin.test.*

/** Real common ClientCloud over local HTTP; JVM adapter is not Android native acceptance. */
class ClientCloudHttpTest {
    private class Platform(val fixture: JsonObject) : FeedbackPlatform {
        data class Request(val url: String, val method: String, val proof: String, val body: ByteArray)
        var last: Request? = null
        var tamperNext = false
        override fun material() = fixture.obj("material").toString()
        override fun installationId() = "kmp-http-install"
        override fun uuid() = UUID.randomUUID().toString()
        override fun now() = System.currentTimeMillis()
        override fun osVersion() = "Android 15 KMP HTTP fixture"
        private fun ByteArray.hex() = joinToString("") { "%02x".format(it.toInt() and 255) }
        override fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).hex()
        override fun hmac(key: ByteArray, bytes: ByteArray) = Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256")); doFinal(bytes).hex()
        }
        fun send(r: Request): String {
            val connection = URI(r.url).toURL().openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 5000; connection.readTimeout = 10000
                connection.requestMethod = r.method
                connection.setRequestProperty("Content-Type", "application/json")
                connection.setRequestProperty("x-flash-build-proof", r.proof)
                connection.doOutput = true
                connection.outputStream.use { it.write(r.body) }
                val stream = if (connection.responseCode < 400) connection.inputStream else connection.errorStream
                return stream.use { it.readBytes().decodeToString() }
            } finally { connection.disconnect() }
        }
        override suspend fun exchange(url: String, method: String, proof: String, body: ByteArray): String {
            val actual = if (tamperNext) { tamperNext = false; body + byteArrayOf(32) } else body
            return send(Request(url, method, proof, actual).also { last = it })
        }
        override suspend fun diagnosticLines() = emptyList<String>()
        override suspend fun load(key: String): String? = null
        override suspend fun save(key: String, value: String) = error("not part of signing test")
    }
    @Test fun realCloudRegistrationReportsAndRejection() = runTest {
        val path = System.getenv("FLASH_KMP_HTTP_FIXTURE")
        assumeTrue("Explicit isolated Cloud fixture required", !path.isNullOrEmpty())
        val file = File(path!!)
        assertTrue(file.parentFile.name.startsWith("flash-cloud-test-"))
        val fixture = Json.parseToJsonElement(file.readText()).jsonObject
        val endpoint = fixture.text("endpoint")
        assertEquals("127.0.0.1", URI(endpoint).host)
        assertEquals("http", URI(endpoint).scheme)
        val p = Platform(fixture)
        val client = ClientCloud(p, endpoint, p.material())
        if (fixture.text("phase") == "revoked") {
            assertFailsWith<ClientException> { client.register() }
            assertFailsWith<ClientException> { client.call("device.reportClient", fields("osVersion" to "forged", "reportedAt" to p.now())) }
        } else {
            client.register(); client.register()
            val device = client.call("device.self", fields())
            assertEquals(p.installationId(), device.text("id"))
            assertEquals("mobileHost", device.text("clientKind"))
            assertEquals("", device.text("name"))
            val captured = p.last!!
            val replay = Json.parseToJsonElement(p.send(captured)).jsonObject
            assertEquals("UNAUTHORIZED", replay.obj("error").obj("data").text("reason"))
            p.tamperNext = true
            assertFailsWith<ClientException> { client.call("device.reportClient", fields("osVersion" to "forged", "reportedAt" to p.now())) }
            assertFailsWith<ClientException> { client.call("buildKey.list", fields()) }
            val wrong = JsonObject(fixture.obj("material") + ("buildMaterial" to JsonPrimitive("00".repeat(32))))
            assertFailsWith<ClientException> { ClientCloud(p, endpoint, wrong.toString()).register() }
        }
        // Explicit marker prevents an ignored/up-to-date task being mistaken for integration success.
        File(file.parentFile, "kmp-${fixture.text("phase")}-passed.json").writeText(
            fields("passed" to true, "scope" to "kmp-jvm-real-cloud-http").toString())
    }
}
