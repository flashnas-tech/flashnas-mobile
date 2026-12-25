package com.hea.cli.mobile.client

import android.content.Context
import android.util.AtomicFile
import com.hea.cli.mobile.app.AndroidClientRuntime
import com.hea.cli.mobile.network.awaitResponse
import com.hea.cli.mobile.network.interruptibleHttpRead
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile
import kotlinx.coroutines.*
import okhttp3.*
import org.bouncycastle.math.ec.rfc8032.Ed25519

internal fun verifyDistributionSignature(key: ByteArray, message: ByteArray, signature: ByteArray): Boolean =
    key.size == 32 && signature.size == 64 && Ed25519.verify(signature, 0, key, 0, message, 0, message.size)

internal class AndroidDistribution(context: Context, private val runtime: AndroidClientRuntime) : DistributionIO {
    private val root = File(context.noBackupFilesDir, "mobile-client/app/distribution")
    private val http by lazy { OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).build() }
    override fun sha256(value: ByteArray) = MessageDigest.getInstance("SHA-256").digest(value).toHexString()
    override fun verify(key: ByteArray, message: ByteArray, signature: ByteArray) =
        verifyDistributionSignature(key, message, signature)
    override suspend fun read(key: String): String? = withContext(Dispatchers.IO) {
        val file = File(root, key)
        if (!file.exists() && !File(root, "$key.bak").exists()) null
        else AtomicFile(file).readFully().decodeToString()
    }
    override suspend fun write(key: String, value: String) = withContext(Dispatchers.IO) {
        check(root.mkdirs() || root.isDirectory)
        val file = AtomicFile(File(root, key))
        val out = file.startWrite()
        try {
            out.write(value.encodeToByteArray())
            file.finishWrite(out)
        } catch (error: Exception) {
            file.failWrite(out)
            throw error
        }
        if (file.readFully().decodeToString() != value) fail("storage_write_failed")
    }

    override suspend fun get(url: String, limit: Int, timeoutMs: Long, githubAsset: Boolean) = withContext(Dispatchers.IO) {
        if (!runtime.businessNetworkAllowed()) fail("consent_required")
        val client = http.newBuilder().callTimeout(timeoutMs, TimeUnit.MILLISECONDS).build()
        publicObject(client, url, githubAsset) { call, response ->
            if (response.code != 200) fail("update_integrity")
            val body = response.body
            if (body.contentLength() > limit) fail("update_integrity")
            interruptibleHttpRead(call::cancel) {
                val source = body.source()
                if (source.request(limit + 1L)) fail("update_integrity")
                source.readByteArray()
            }
        }
    }
}

internal suspend fun <T> publicObject(http: OkHttpClient, url: String, githubAsset: Boolean, start: Long = 0,
    consume: suspend (Call, Response) -> T): T {
    var next = url
    try {
        repeat(2) { attempt ->
            currentCoroutineContext().ensureActive()
            val request = Request.Builder().url(next).header("Accept-Encoding", "identity")
            if (start > 0) request.header("Range", "bytes=$start-")
            val call = http.newCall(request.build())
            call.awaitResponse().use { response ->
                when {
                    response.isRedirect && githubAsset && attempt == 0 -> next = githubAssetRedirect(response.header("Location"))
                    response.code in 300..399 -> fail("update_integrity")
                    !response.isSuccessful -> throw SourceUnavailable()
                    else -> return consume(call, response)
                }
            }
        }
        fail("update_integrity")
    } catch (_: IOException) {
        currentCoroutineContext().ensureActive()
        throw SourceUnavailable()
    }
}

/** Enforce the same embedded inventory as the release job, including omitted or extra seeds. */
internal fun validateEmbeddedApk(file: File, expected: Map<String, String>) {
    if (expected.isEmpty()) return // legacy product
    val found = mutableMapOf<String, String>()
    ZipFile(file).use { archive ->
        val prefix = "assets/mini-apps/"
        for (entry in archive.entries()) {
            if (!entry.name.startsWith(prefix) || !entry.name.endsWith("/latest.json")) continue
            val id = entry.name.removePrefix(prefix).substringBefore('/')
            if (entry.name != "$prefix$id/latest.json" || id !in expected || id in found || entry.size !in 1..131072L)
                fail("update_integrity")
            val bytes = archive.getInputStream(entry).use { input ->
                val raw = ByteArray(entry.size.toInt())
                java.io.DataInputStream(input).readFully(raw)
                if (input.read() != -1) fail("update_integrity")
                raw
            }
            found[id] = miniInventory(bytes, id) { MessageDigest.getInstance("SHA-256").digest(it).toHexString() }
        }
    }
    if (found != expected) fail("update_integrity")
}

// Only a complete 200 (restart) or the precise remaining range may write this private file.
internal fun resumeOffset(offset: Long, size: Long, status: Int, ranges: List<String>, length: Long): Long {
    val start = when {
        status == 200 && ranges.isEmpty() -> 0L
        status == 206 && offset in 1 until size && ranges.singleOrNull() == "bytes $offset-${size - 1}/$size" -> offset
        else -> fail("update_integrity")
    }
    if (length >= 0 && length != size - start) fail("update_integrity")
    return start
}
