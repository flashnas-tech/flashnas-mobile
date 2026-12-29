package com.hea.cli.mobile.client

import android.content.Context
import android.util.AtomicFile
import com.hea.cli.mobile.app.AndroidClientRuntime
import com.hea.cli.mobile.network.awaitResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class AndroidFeedbackPlatform(context: Context, private val runtime: AndroidClientRuntime) : FeedbackPlatform {
    private val context = context.applicationContext
    private val root = File(context.noBackupFilesDir, "mobile-client/app/feedback")
    private fun file(name: String): AtomicFile { check(root.mkdirs() || root.isDirectory); return AtomicFile(File(root, name)) }
    override fun material() = embeddedFeedbackMaterial
    override fun installationId(): String = synchronized(identityLock) {
        val target = file("installation")
        if (target.baseFile.exists()) target.readFully().decodeToString()
        else UUID.randomUUID().toString().also { write(target, it) }
    }
    override fun uuid() = UUID.randomUUID().toString()
    override fun osVersion() = "Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})"
    override fun manufacturer() = android.os.Build.MANUFACTURER.takeIf { it.isNotBlank() }
    override fun model() = android.os.Build.MODEL.takeIf { it.isNotBlank() }
    override fun now() = System.currentTimeMillis()
    override fun recordDiagnostic(event: com.hea.cli.common.logging.LogEvent) { runtime.logs.write(event) }
    override fun recordFailure(method: String, code: String) {
        com.hea.cli.common.logging.Logger("mobile.feedback", runtime.logs).warn(
            "feedback.rpc_failed", mapOf("method" to method, "code" to code))
    }
    override fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).hex()
    override fun hmac(key: ByteArray, bytes: ByteArray) = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(bytes).hex()
    override suspend fun exchange(url: String, method: String, proof: String, body: ByteArray): String = exchangeObserved(url,method,proof,body,uuid())
    override suspend fun exchangeObserved(url: String, method: String, proof: String, body: ByteArray, requestId: String): String = withContext(Dispatchers.IO) {
        if (!runtime.businessNetworkAllowed()) fail("consent_required")
        val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .callTimeout(60, java.util.concurrent.TimeUnit.SECONDS).build()
        try {
            val request = Request.Builder().url(url).header("x-flash-build-proof", proof)
                .method(method, RequestBody.create("application/json".toMediaType(), body)).build()
            client.newCall(request).awaitResponse().use { response ->
                com.hea.cli.common.logging.Logger("mobile.cloud",runtime.logs).info("request.received",mapOf("requestId" to requestId,"target" to "cloud","httpStatus" to response.code.toString()))
                if (!response.isSuccessful) {
                    com.hea.cli.common.logging.Logger("mobile.feedback", runtime.logs).warn(
                        "feedback.http_rejected", mapOf("httpStatus" to response.code.toString()))
                    fail(if (response.code in setOf(401, 403)) "feedback_cloud_rejected" else "feedback_cloud_failed")
                }
                val source = response.body?.source() ?: fail("invalid_response")
                source.request(1024L * 1024 + 1)
                if (source.buffer.size > 1024 * 1024) fail("invalid_response")
                source.readUtf8()
            }
        } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
        catch (error: Exception) {
            com.hea.cli.common.logging.Logger("mobile.feedback", runtime.logs).warn(
                "feedback.exchange_failed", mapOf("code" to (if (error is ClientException) error.code else "network_unavailable")))
            throw error
        } finally { client.connectionPool.evictAll(); client.dispatcher.executorService.shutdown() }
    }
    // Recent diagnostic copy only; original retention/export is untouched. Never collect reports/media.
    override suspend fun diagnosticLines(): List<String> = withContext(Dispatchers.IO) {
        val folder = File(context.noBackupFilesDir, "mobile-client/app/diagnostics/logs")
        val lines = mutableListOf<String>(); var remaining = 8 * 1024 * 1024
        for (source in folder.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".jsonl") }.sortedWith(compareByDescending<File> { it.name.startsWith("lifecycle") }.thenByDescending { it.lastModified() })) {
            if (remaining == 0) break
            RandomAccessFile(source, "r").use { input ->
                val count = minOf(input.length(), remaining.toLong()).toInt()
                val offset = input.length() - count; input.seek(offset)
                val bytes = ByteArray(count); input.readFully(bytes); remaining -= count
                val rows = bytes.decodeToString().lines()
                lines.addAll(if (offset > 0) rows.drop(1) else rows)
            }
        }
        lines
    }
    override suspend fun crashRecords(): List<String> = withContext(Dispatchers.IO) {
        File(context.noBackupFilesDir, "mobile-client/app/diagnostics/crashes").listFiles().orEmpty()
            .filter { it.isFile && it.name.endsWith(".json") }.sortedBy { it.name }
            .mapNotNull { runCatching { it.readText() }.getOrNull() }
    }
    private fun AtomicFile.hasSnapshot() = baseFile.exists() || File(baseFile.path + ".bak").exists()
    override suspend fun load(key: String): String? = withContext(Dispatchers.IO) {
        val source = file("$key.json")
        if (source.hasSnapshot()) source.readFully().decodeToString() else null
    }
    override suspend fun save(key: String, value: String) = withContext(Dispatchers.IO) { write(file("$key.json"), value) }
    override suspend fun removeFeedback(key: String) = withContext(Dispatchers.IO) {
        val target = file("$key.json")
        target.delete()
        if (target.hasSnapshot()) fail("storage_write_failed")
    }
    private fun write(target: AtomicFile, value: String) {
        val stream = target.startWrite()
        try { stream.write(value.encodeToByteArray()); target.finishWrite(stream) }
        catch (e: Exception) { target.failWrite(stream); throw e }
    }
    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
    private companion object { val identityLock = Any() }
}
