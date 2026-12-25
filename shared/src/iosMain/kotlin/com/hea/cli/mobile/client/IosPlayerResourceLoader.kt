@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hea.cli.mobile.client

import com.hea.cli.fs.RemoteContent
import com.hea.cli.protocol.common.BinaryReader
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.coroutines.*
import platform.AVFoundation.*
import platform.Foundation.*
import platform.UniformTypeIdentifiers.*
import platform.darwin.NSObject
import platform.darwin.dispatch_get_main_queue

/** Swift-exportable facade; Kotlin subclasses of Objective-C classes must stay private. */
class IosPlayerResourceLoader(logs: IosDiagnosticLogs) {
    private val delegate = ApplePlayerResourceLoader(logs)

    fun item(content: RemoteContent, mime: String): AVPlayerItem = delegate.item(content, mime)

    fun close() = delegate.close()
}

/** Main-thread AVFoundation adapter. All bytes and range handling remain behind common Fs. */
private class ApplePlayerResourceLoader(private val logs: IosDiagnosticLogs) :
    NSObject(), AVAssetResourceLoaderDelegateProtocol {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val pending = mutableMapOf<AVAssetResourceLoadingRequest, Job>()
    private var asset: AVURLAsset? = null
    private var content: RemoteContent? = null
    private var mime = ""

    // Swift @MainActor owns this adapter and explicitly closes it with its player.
    fun item(content: RemoteContent, mime: String): AVPlayerItem {
        close()
        this.content = content
        this.mime = content.mimeType?.takeUnless { it == "application/octet-stream" } ?: mime
        val value =
            AVURLAsset(
                uRL = NSURL.URLWithString("mobile-media://content/${uuid()}")!!,
                options = null,
            )
        asset = value
        value.resourceLoader.setDelegate(this, dispatch_get_main_queue())
        return AVPlayerItem.playerItemWithAsset(value)
    }

    fun close() {
        asset?.resourceLoader?.setDelegate(null, null)
        asset = null
        content = null
        val requests = pending.toMap()
        pending.clear()
        requests.forEach { (request, job) ->
            job.cancel()
            finish(request, "operation_cancelled")
        }
    }

    @ObjCSignatureOverride
    override fun resourceLoader(
        resourceLoader: AVAssetResourceLoader,
        shouldWaitForLoadingOfRequestedResource: AVAssetResourceLoadingRequest,
    ): Boolean {
        if (resourceLoader != asset?.resourceLoader) return false
        val source = content ?: return false
        val request = shouldWaitForLoadingOfRequestedResource
        val declaredMime = mime
        val task =
            scope.launch(start = CoroutineStart.LAZY) {
                var reader: BinaryReader? = null
                try {
                    request.contentInformationRequest?.apply {
                        contentType =
                            (UTType.typeWithMIMEType(declaredMime) ?: UTTypeData).identifier
                        contentLength = source.sizeBytes
                        byteRangeAccessSupported = true
                    }
                    request.dataRequest?.let { data ->
                        val start = data.requestedOffset
                        if (start < 0 || start > source.sizeBytes || data.requestedLength < 0)
                            fail("invalid_range")
                        // Clamp before adding to avoid overflow on requests extending beyond EOF.
                        val end =
                            if (data.requestsAllDataToEndOfResource) source.sizeBytes
                            else start + minOf(data.requestedLength, source.sizeBytes - start)
                        var cursor = maxOf(start, data.currentOffset)
                        if (cursor < end) {
                            val input = source.source.open(cursor)
                            reader = input
                            while (cursor < end) {
                                currentCoroutineContext().ensureActive()
                                val limit = minOf(65_536L, end - cursor).toInt()
                                val bytes = input.read(limit) ?: fail("content_truncated")
                                if (bytes.isEmpty() || bytes.size > limit) fail("content_truncated")
                                currentCoroutineContext().ensureActive()
                                if (request.cancelled)
                                    throw CancellationException("operation_cancelled")
                                data.respondWithData(bytes.data())
                                cursor += bytes.size
                            }
                        }
                    }
                    currentCoroutineContext().ensureActive()
                    if (!request.cancelled && !request.finished) request.finishLoading()
                } catch (error: Exception) {
                    val code =
                        if (error is CancellationException) "operation_cancelled"
                        else (error as? ClientException)?.code ?: "stream_failed"
                    if (error !is CancellationException)
                        logs.event("fs.playback.failed", "WARN", mapOf("code" to code))
                    finish(request, code)
                } finally {
                    pending.remove(request)
                    withContext(NonCancellable) { runCatching { reader?.close() } }
                }
            }
        pending[request] = task
        task.start()
        return true
    }

    @ObjCSignatureOverride
    override fun resourceLoader(
        resourceLoader: AVAssetResourceLoader,
        didCancelLoadingRequest: AVAssetResourceLoadingRequest,
    ) {
        pending.remove(didCancelLoadingRequest)?.cancel()
    }

    private fun finish(request: AVAssetResourceLoadingRequest, code: String) {
        if (!request.cancelled && !request.finished)
            request.finishLoadingWithError(
                NSError(
                    domain = "MobileClient.Fs",
                    code = 1,
                    userInfo = mapOf(NSLocalizedDescriptionKey to code),
                )
            )
    }
}
