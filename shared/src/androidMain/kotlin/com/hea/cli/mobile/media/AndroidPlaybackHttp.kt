package com.hea.cli.mobile.media

import com.hea.cli.common.logging.Logger
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.IOException
import java.util.UUID

internal class MediaOriginRejected : IOException("unverified_media_origin")

/** Check logical URLs before any transport-specific rewrite. Never relax origin validation. */
internal fun playbackHttpClient(base: OkHttpClient, origin: String, logger: Logger): OkHttpClient {
    val expected = origin.toHttpUrl()
    require(!base.followRedirects && !base.followSslRedirects)
    return base.newBuilder().dispatcher(Dispatcher()).apply {
        interceptors().add(0, Interceptor { chain ->
            val url = chain.request().url
            if (url.scheme != expected.scheme || url.host != expected.host || url.port != expected.port ||
                url.username.isNotEmpty() || url.password.isNotEmpty()) throw MediaOriginRejected()
            chain.proceed(chain.request())
        })
        eventListenerFactory { call ->
            val delegate = base.eventListenerFactory.create(call)
            object : EventListener() {
                val id = UUID.randomUUID().toString()
                val start = System.nanoTime()
                fun fields() = mapOf("requestId" to id, "durationMs" to ((System.nanoTime() - start) / 1_000_000).toString())
                override fun callStart(call: Call) { delegate.callStart(call); logger.debug("playback.http_started", fields()) }
                override fun callEnd(call: Call) { delegate.callEnd(call) }
                override fun responseHeadersEnd(call: Call, response: Response) {
                    delegate.responseHeadersEnd(call, response)
                    logger.debug("playback.http_headers", fields() + ("httpStatus" to response.code.toString()))
                }
                override fun responseBodyEnd(call: Call, byteCount: Long) {
                    delegate.responseBodyEnd(call, byteCount)
                    logger.debug("playback.http_body", fields() + ("bytes" to byteCount.toString()))
                }
                override fun callFailed(call: Call, ioe: IOException) {
                    delegate.callFailed(call, ioe)
                    logger.warn("playback.http_failed", fields() + playbackFailureFields(ioe))
                }
            }
        }
    }.build()
}

/** Only fixed categories and exception class names, never raw messages or media URLs. */
internal fun playbackFailureFields(error: Throwable): Map<String, String> {
    val chain = generateSequence(error) { it.cause }.take(8).toList()
    val cause = chain.last()
    val code = when {
        chain.any { it is MediaOriginRejected } -> "media_origin_rejected"
        chain.any { it is java.net.SocketTimeoutException } -> "network_timeout"
        chain.any { it is java.net.UnknownHostException } -> "name_resolution_failed"
        chain.any { it is java.net.ConnectException } -> "connection_failed"
        chain.any { it is java.io.EOFException } -> "unexpected_eof"
        else -> "media_io_failed"
    }
    return mapOf("code" to code, "type" to cause.javaClass.simpleName)
}
