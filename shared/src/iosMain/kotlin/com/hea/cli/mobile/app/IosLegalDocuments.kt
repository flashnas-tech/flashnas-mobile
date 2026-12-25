@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)
package com.hea.cli.mobile.app

import com.hea.cli.mobile.client.IosDiagnosticLogs
import com.hea.cli.mobile.client.AppleIO
import com.hea.cli.mobile.client.bytesArray
import com.hea.cli.mobile.client.data
import io.ktor.client.*
import io.ktor.client.engine.darwin.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.utils.io.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import platform.Foundation.*

class IosLegalDocuments(private val storage: IosPlatformStorage, private val logs: IosDiagnosticLogs) : LegalDocumentsPlatform {
    val network: LegalNetworkPolicy get() = storage.legalNetwork
    private val path get() = "${storage.durable}/legal-publication.json"
    override suspend fun fetch(url: String): String {
        val client = HttpClient(Darwin) {
            followRedirects = false
            engine { configureSession { HTTPCookieStorage = null; URLCredentialStorage = null; URLCache = null } }
        }
        try {
            return client.prepareGet(url) { header("Cache-Control", "no-cache") }.execute { response ->
                logs.event("legal.request.received", "INFO", mapOf("httpStatus" to response.status.value.toString()))
                check(response.status.value in 200..299)
                val channel = response.bodyAsChannel()
                val bytes = ByteArray(LegalPolicy.MAX_LEGAL_BYTES + 1)
                var count = 0
                while (count < bytes.size) {
                    val n = channel.readAvailable(bytes, count, bytes.size - count)
                    if (n < 0) break
                    count += n
                }
                check(count <= LegalPolicy.MAX_LEGAL_BYTES)
                bytes.decodeToString(0, count, throwOnInvalidSequence = true)
            }
        } finally { client.close() }
    }
    override suspend fun readCache(): String? = withContext(Dispatchers.Default) {
        val attributes = NSFileManager.defaultManager.attributesOfItemAtPath(path, null) ?: return@withContext null
        val size = (attributes[NSFileSize] as? NSNumber)?.longLongValue ?: error("legal_cache_read_failed")
        check(size in 0..LegalPolicy.MAX_LEGAL_BYTES.toLong())
        checkNotNull(NSFileManager.defaultManager.contentsAtPath(path)).bytesArray().decodeToString(throwOnInvalidSequence = true)
    }
    override suspend fun writeCache(value: String): Unit = withContext(Dispatchers.Default) {
        AppleIO.mkdir(storage.durable)
        check(value.encodeToByteArray().data().writeToFile(path, atomically = true))
    }
}
