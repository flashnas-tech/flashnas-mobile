@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hea.cli.mobile.client

import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.cinterop.*
import kotlinx.coroutines.*
import platform.AVFoundation.*
import platform.CoreFoundation.*
import platform.CoreGraphics.*
import platform.Foundation.*
import platform.ImageIO.*
import platform.Photos.*
import platform.UIKit.*
import platform.UniformTypeIdentifiers.*
import platform.Vision.*

/**
 * Apple acquisition and decoding stay in iosMain; Swift only presents the returned native object.
 */
object IosMediaPresentation {
    @Throws(Exception::class)
    suspend fun recognizeQR(url: NSURL): String =
        withContext(Dispatchers.Default) {
            currentCoroutineContext().ensureActive()
            fun qrRequest() = VNDetectBarcodesRequest().apply { symbologies = listOf(VNBarcodeSymbologyQR) }
            val handler = VNImageRequestHandler(uRL = url, options = emptyMap<Any?, Any>())
            var request = qrRequest()
            if (!handler.performRequests(listOf(request), null)) {
                currentCoroutineContext().ensureActive()
                if (request.revision == VNDetectBarcodesRequestRevision1) fail("invalid_qr")
                request = qrRequest().apply { revision = VNDetectBarcodesRequestRevision1 }
                if (!handler.performRequests(listOf(request), null)) fail("invalid_qr")
            }
            currentCoroutineContext().ensureActive()
            val codes =
                request.results
                    .orEmpty()
                    .filterIsInstance<VNBarcodeObservation>()
                    .mapNotNull { it.payloadStringValue }
                    .toSet()
            codes.singleOrNull() ?: fail("invalid_qr")
        }

    @Throws(Exception::class)
    suspend fun decodeImage(url: NSURL, maxPixels: Int): UIImage =
        withContext(Dispatchers.Default) {
            val context = currentCoroutineContext()
            decodeImageFile(url, maxPixels) { context.ensureActive() }
        }

    internal fun decodeImageFile(url: NSURL, maxPixels: Int, checkActive: () -> Unit): UIImage {
        if (maxPixels <= 0) fail("invalid_request")
        checkActive()
        val nativeURL = CFBridgingRetain(url) ?: fail("media_unavailable")
        return try {
            val source =
                CGImageSourceCreateWithURL(nativeURL.reinterpret(), null)
                    ?: fail("media_unavailable")
            try {
                fun key(value: CFStringRef?): String =
                    CFBridgingRelease(CFRetain(value)) as String
                val options =
                    CFBridgingRetain(
                        mapOf(
                            key(kCGImageSourceCreateThumbnailFromImageAlways) to true,
                            key(kCGImageSourceCreateThumbnailWithTransform) to true,
                            key(kCGImageSourceShouldCacheImmediately) to true,
                            key(kCGImageSourceThumbnailMaxPixelSize) to maxPixels,
                        )
                    ) ?: fail("media_unavailable")
                try {
                    val image =
                        CGImageSourceCreateThumbnailAtIndex(source, 0u, options.reinterpret())
                            ?: fail("media_unavailable")
                    try {
                        checkActive()
                        UIImage.imageWithCGImage(image)
                    } finally {
                        CGImageRelease(image)
                    }
                } finally {
                    CFRelease(options)
                }
            } finally {
                CFRelease(source)
            }
        } finally {
            CFRelease(nativeURL)
        }
    }

    fun localImage(url: NSURL): Boolean =
        UTType.typeWithFilenameExtension(url.pathExtension.orEmpty())
            ?.conformsToType(UTTypeImage) == true

    @Throws(Exception::class)
    suspend fun photoImage(id: String, original: Boolean): UIImage {
        IosPhotoBrowser.requireAccess()
        val asset =
            PHAsset.fetchAssetsWithLocalIdentifiers(listOf(id), null).firstObject as? PHAsset
                ?: fail("library_changed")
        return photoRequest { ticket ->
            val options =
                PHImageRequestOptions().apply {
                    networkAccessAllowed = original
                    deliveryMode = PHImageRequestOptionsDeliveryModeHighQualityFormat
                    resizeMode = PHImageRequestOptionsResizeModeFast
                }
            val pixels = if (original) 4096.0 else 240.0
            PHImageManager.defaultManager().requestImageForAsset(
                asset,
                CGSizeMake(pixels, pixels),
                PHImageContentModeAspectFit,
                options,
            ) { image, info ->
                if (
                    info?.bool(PHImageCancelledKey) == true ||
                        info?.get(PHImageErrorKey) != null ||
                        info?.bool(PHImageResultIsDegradedKey) != true
                )
                    ticket.finish(image, info)
            }
        }
    }

    @Throws(Exception::class)
    suspend fun photoVideo(id: String): AVPlayerItem {
        IosPhotoBrowser.requireAccess()
        val asset =
            PHAsset.fetchAssetsWithLocalIdentifiers(listOf(id), null).firstObject as? PHAsset
                ?: fail("library_changed")
        return photoRequest { ticket ->
            val options = PHVideoRequestOptions().apply { networkAccessAllowed = true }
            PHImageManager.defaultManager().requestPlayerItemForVideo(asset, options) { item, info
                ->
                ticket.finish(item, info)
            }
        }
    }

    private suspend fun <T : Any> photoRequest(start: (PhotoTicket<T>) -> Int): T =
        suspendCancellableCoroutine { continuation ->
            val ticket = PhotoTicket(continuation)
            continuation.invokeOnCancellation { ticket.cancel() }
            ticket.install(start(ticket))
        }
}

/**
 * Handles synchronous callbacks, repeated callbacks and cancellation before request-id assignment.
 */
private class PhotoTicket<T : Any>(private val continuation: CancellableContinuation<T>) {
    private val lock = NSLock()
    private var id: Int? = null
    private var cancelled = false
    private var finished = false

    fun install(value: Int) {
        lock.lock()
        val stop =
            try {
                id = value
                cancelled
            } finally {
                lock.unlock()
            }
        if (stop) PHImageManager.defaultManager().cancelImageRequest(value)
    }

    fun finish(value: T?, info: Map<*, *>?) {
        lock.lock()
        try {
            if (finished || cancelled) return
            finished = true
        } finally {
            lock.unlock()
        }
        when {
            info?.bool(PHImageCancelledKey) == true ->
                continuation.cancel(CancellationException("operation_cancelled"))
            value != null -> continuation.resume(value)
            else -> continuation.resumeWithException(ClientException("media_unavailable"))
        }
    }

    fun cancel() {
        lock.lock()
        val request =
            try {
                cancelled = true
                id
            } finally {
                lock.unlock()
            }
        request?.let { PHImageManager.defaultManager().cancelImageRequest(it) }
    }
}
