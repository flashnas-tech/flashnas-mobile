@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)
package com.hea.cli.mobile.client

import com.hea.cli.mobile.app.IosPlatformStorage
import io.ktor.client.*
import io.ktor.client.engine.darwin.*
import io.ktor.client.plugins.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.utils.io.*
import kotlinx.cinterop.*
import platform.CoreCrypto.*
import platform.Foundation.*

internal class IosFeedbackPlatform(private val storage: IosPlatformStorage, private val logs: IosDiagnosticLogs) : FeedbackPlatform {
    private val root = "${storage.durable}/feedback"
    private fun prepareRoot() {
        AppleIO.mkdir(root)
        if (!NSURL.fileURLWithPath(root).setResourceValue(true, NSURLIsExcludedFromBackupKey, null)) fail("storage_write_failed")
    }
    override fun recordDiagnostic(event: com.hea.cli.common.logging.LogEvent) { logs.write(event) }
    override suspend fun exchangeObserved(url:String,method:String,proof:String,body:ByteArray,requestId:String):String = request(url,method,proof,body,1024*1024,requestId).decodeToString()
    override fun material() = embeddedFeedbackMaterial
    override fun installationId(): String {
        prepareRoot()
        val path = "$root/installation"
        return NSData.dataWithContentsOfFile(path)?.bytesArray()?.decodeToString() ?: uuid().also { write(path, it) }
    }
    override fun uuid() = com.hea.cli.mobile.client.uuid()
    override fun osVersion() = NSProcessInfo.processInfo.operatingSystemVersionString
    override fun now() = nowMillis()
    override fun sha256(bytes: ByteArray) = com.hea.cli.mobile.client.sha256(bytes)
    override fun hmac(key: ByteArray, bytes: ByteArray): String {
        val result = ByteArray(32)
        key.usePinned { k -> bytes.usePinned { input -> result.usePinned { output ->
            CCHmac(kCCHmacAlgSHA256, k.addressOf(0), key.size.toULong(), input.addressOf(0), bytes.size.toULong(), output.addressOf(0))
        } } }
        return result.joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
    }
    override suspend fun exchange(url: String, method: String, proof: String, body: ByteArray): String {
        return request(url, method, proof, body, 1024 * 1024).decodeToString()
    }
    suspend fun download(url: String, limit: Int, proof: String): ByteArray =
        request(url, "GET", proof, null, limit)

    private suspend fun request(url: String, method: String, proof: String, body: ByteArray?, limit: Int, requestId:String=uuid()): ByteArray {
        if (!storage.legalNetwork.allowed) fail("consent_required")
        val client = HttpClient(Darwin) {
            followRedirects = false
            install(HttpTimeout) { requestTimeoutMillis = 60_000 }
            engine { configureSession { HTTPCookieStorage = null; URLCredentialStorage = null; URLCache = null } }
        }
        try {
            return client.prepareRequest(url) {
                this.method = HttpMethod.parse(method)
                header("x-flash-build-proof", proof)
                if (body != null) { contentType(ContentType.Application.Json); setBody(body) }
            }.execute { response ->
                logs.event("request.received","INFO",mapOf("requestId" to requestId,"target" to "cloud","httpStatus" to response.status.value.toString()))
                if (response.status.value !in 200..299) fail("feedback_cloud_failed")
                val input = response.bodyAsChannel(); val chunks = mutableListOf<ByteArray>(); var count = 0
                while (!input.isClosedForRead) {
                    val buffer = ByteArray(8192); val n = input.readAvailable(buffer)
                    if (n < 0) break
                    count += n; if (count > limit) fail("invalid_response")
                    if (n > 0) chunks.add(buffer.copyOf(n))
                }
                val bytes = ByteArray(count); var at = 0
                for (chunk in chunks) { chunk.copyInto(bytes, at); at += chunk.size }
                bytes
            }
        } finally { client.close() }
    }
    override suspend fun diagnosticLines(): List<String> {
        val result = mutableListOf<String>(); var remaining = 1024 * 1024
        for (name in AppleIO.names(storage.logs).filter { it.startsWith("runtime") && it.endsWith(".jsonl") }.sortedDescending()) {
            val path = "${storage.logs}/$name"
            if (!AppleIO.regular(path) || remaining == 0) continue
            val input = AppleIO.openRead(path)
            try {
                val size = AppleIO.size(path); val count = minOf(size, remaining.toLong()).toInt()
                val offset = size - count; AppleIO.seek(input, offset)
                val bytes = AppleIO.read(input, count); remaining -= bytes.size
                val lines = bytes.decodeToString().lines(); result.addAll(if (offset > 0) lines.drop(1) else lines)
            } finally { AppleIO.close(input) }
        }
        return result
    }
    override suspend fun crashRecords(): List<String> {
        val folder = "${storage.durable}/diagnostics/crashes"
        return AppleIO.names(folder).filter { it.endsWith(".json") && AppleIO.regular("$folder/$it") }.sorted()
            .mapNotNull { NSData.dataWithContentsOfFile("$folder/$it")?.bytesArray()?.decodeToString() }
    }
    override suspend fun load(key: String): String? {
        prepareRoot()
        val path = "$root/$key.json"
        val data = NSData.dataWithContentsOfFile(path)
        if (data != null) return data.bytesArray().decodeToString()
        // A protected file or temporarily unreadable directory is not a discarded draft.
        val files = AppleIO.fm.contentsOfDirectoryAtPath(root, null) ?: fail("storage_unavailable")
        if ("$key.json" in files) fail("storage_unavailable")
        return null
    }
    override suspend fun removeFeedback(key: String) { AppleIO.remove("$root/$key.json") }
    override suspend fun save(key: String, value: String) { prepareRoot(); write("$root/$key.json", value) }
    private fun write(path: String, value: String) {
        if (!value.encodeToByteArray().data().writeToFile(path, true)) fail("storage_write_failed")
    }
}
