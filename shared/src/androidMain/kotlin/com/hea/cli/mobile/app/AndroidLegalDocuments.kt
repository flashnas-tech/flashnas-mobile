package com.hea.cli.mobile.app

import android.content.Context
import android.util.AtomicFile
import com.hea.cli.common.logging.Logger
import com.hea.cli.mobile.network.awaitResponse
import com.hea.cli.mobile.network.interruptibleHttpRead
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

data class AndroidLegalConfiguration(val productId: String, val version: String, val manifestUrl: String, val timeoutMs: Long)

/** Dedicated public reader: no NAS credentials, cookies, device registration or analytics. */
class AndroidLegalDocuments(context: Context, private val logger: Logger, private val timeoutMs: Long) : LegalDocumentsPlatform {
    private val file = AtomicFile(File(context.noBackupFilesDir, "mobile-client/app/legal-publication.json"))
    override suspend fun fetch(url: String): String = withContext(Dispatchers.IO) {
        // Include blocking body reads in the deadline, not only the header await.
        val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .callTimeout(timeoutMs, TimeUnit.MILLISECONDS).build()
        try {
            val call = client.newCall(Request.Builder().url(url).header("Cache-Control", "no-cache").build())
            call.awaitResponse().use { response ->
                logger.info("legal.request.received", mapOf("httpStatus" to response.code.toString()))
                check(response.isSuccessful)
                interruptibleHttpRead(call::cancel) {
                    val source = checkNotNull(response.body).source()
                    source.request(LegalPolicy.MAX_LEGAL_BYTES.toLong() + 1)
                    check(source.buffer.size <= LegalPolicy.MAX_LEGAL_BYTES)
                    source.readUtf8()
                }
            }
        } finally { client.connectionPool.evictAll(); client.dispatcher.executorService.shutdown() }
    }
    override suspend fun readCache(): String? = withContext(Dispatchers.IO) {
        if (!file.baseFile.exists()) null else {
            check(file.baseFile.length() <= LegalPolicy.MAX_LEGAL_BYTES)
            file.readFully().decodeToString()
        }
    }
    override suspend fun writeCache(value: String): Unit = withContext(Dispatchers.IO) {
        check(file.baseFile.parentFile!!.mkdirs() || file.baseFile.parentFile!!.isDirectory)
        val output = file.startWrite()
        try { output.write(value.encodeToByteArray()); file.finishWrite(output) }
        catch (e: Exception) { file.failWrite(output); throw e }
    }
}
