package com.hea.cli.mobile.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import com.hea.cli.mobile.app.AndroidAccountResources
import com.hea.cli.fs.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

data class DecodedFileImage(val bitmap: Bitmap, val offlineAvailable: Boolean)

class ImageResourceException(val failure: FsError) : Exception("image_resource_unavailable")

/** Platform decoder; FS owns cache/leases. No private URLs or network clients in UI. */
class AndroidFileImages(private val context: Context) {
    private val decodeSlots = Semaphore(DECODE_SLOTS)
    suspend fun decode(resources: AndroidAccountResources, node: FsNode, thumbnail: Boolean): Bitmap? {
        return decode(resources.fileSystem(), resources.content, node, thumbnail)
    }
    suspend fun decode(fs: FileSystem, content: com.hea.cli.mobile.storage.AndroidContentAccess, node: FsNode, thumbnail: Boolean): Bitmap? {
        return decodeWithMetadata(fs, content, node, if (thumbnail) FsContentVariant.THUMBNAIL else FsContentVariant.ORIGINAL)?.bitmap
    }
    suspend fun decodeWithMetadata(resources: AndroidAccountResources, node: FsNode, thumbnail: Boolean): DecodedFileImage? {
        return decodeWithMetadata(resources.fileSystem(), resources.content, node, if (thumbnail) FsContentVariant.THUMBNAIL else FsContentVariant.ORIGINAL)
    }
    suspend fun preview(resources: AndroidAccountResources, node: FsNode): Bitmap? =
        decodeWithMetadata(resources.fileSystem(), resources.content, node, FsContentVariant.PREVIEW)?.bitmap

    suspend fun cachedImage(resources: AndroidAccountResources, node: FsNode, thumbnailOnly: Boolean, gridImage: Bitmap? = null): Bitmap? =
        cachedImage(resources.fileSystem(), resources.content, node, thumbnailOnly, gridImage)

    suspend fun cachedImage(fs: FileSystem, content: com.hea.cli.mobile.storage.AndroidContentAccess,
                            node: FsNode, thumbnailOnly: Boolean, gridImage: Bitmap? = null): Bitmap? {
        val target = if (thumbnailOnly) FsContentVariant.THUMBNAIL else FsContentVariant.PREVIEW
        // Only still images can use the original bytes as an image source (a video needs its poster).
        val variants = when {
            node.mimeType?.startsWith("image/") != true -> listOf(FsContentVariant.THUMBNAIL)
            thumbnailOnly -> listOf(FsContentVariant.THUMBNAIL, FsContentVariant.PREVIEW, FsContentVariant.ORIGINAL)
            else -> listOf(FsContentVariant.PREVIEW, FsContentVariant.ORIGINAL, FsContentVariant.THUMBNAIL)
        }
        for (variant in variants) {
            if (variant == FsContentVariant.THUMBNAIL && gridImage != null) return gridImage
            try {
                decodeWithMetadata(fs, content, node, variant, ReadPolicy.LOCAL_ONLY, target)?.let { return it.bitmap }
            } catch (e: ImageResourceException) {
                if (e.failure != FsError.OfflineNotCached && e.failure != FsError.LocalContentMissing) throw e
            }
        }
        return null
    }

    internal suspend fun decodeWithMetadata(fs: FileSystem, content: com.hea.cli.mobile.storage.AndroidContentAccess, node: FsNode, variant: FsContentVariant, policy: ReadPolicy = ReadPolicy.LOCAL_THEN_ONLINE, target: FsContentVariant = variant): DecodedFileImage? {
        val result = if (variant == FsContentVariant.ORIGINAL)
            fs.previewOriginal(node.path, PreviewFiles.version(node), policy)
        else if (variant == FsContentVariant.THUMBNAIL) fs.thumbnail(node, policy)
        else fs.resource(node.path, variant, policy)
        val lease = when(result) {
            is FsResult.Success -> result.value
            is FsResult.Failure -> throw ImageResourceException(result.error)
        }
        val decoded = try {
            val bitmap = decodeSlots.withPermit { withContext(Dispatchers.IO) {
            val edge = when (target) { FsContentVariant.THUMBNAIL -> 320; FsContentVariant.PREVIEW -> com.hea.cli.mobile.client.ServerContract.PREVIEW_EDGE; FsContentVariant.ORIGINAL -> 1920 }
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                val file = content.privateFile(lease.ref)
                val source = if(file != null) android.graphics.ImageDecoder.createSource(file)
                    else android.graphics.ImageDecoder.createSource(context.contentResolver, content.uri(lease.ref))
                android.graphics.ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    decoder.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                    val scale = minOf(1.0, edge.toDouble() / maxOf(info.size.width, info.size.height))
                    decoder.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1), (info.size.height * scale).toInt().coerceAtLeast(1))
                }
            } else {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                content.openStream(lease.ref).use { BitmapFactory.decodeStream(it, null, bounds) }
                var sample = 1
                while(maxOf(bounds.outWidth, bounds.outHeight) / sample > edge * 2) sample *= 2
                val bitmap = content.openStream(lease.ref).use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) } ?: return@withContext null
                val orientation = runCatching { content.openStream(lease.ref).use { android.media.ExifInterface(it).getAttributeInt("Orientation", 1) } }.getOrDefault(1)
                val matrix = Matrix().apply { when(orientation) {
                    2 -> setScale(-1f, 1f); 3 -> setRotate(180f); 4 -> setScale(1f, -1f)
                    5 -> { setRotate(90f); postScale(-1f, 1f) }; 6 -> setRotate(90f)
                    7 -> { setRotate(-90f); postScale(-1f, 1f) }; 8 -> setRotate(-90f)
                } }
                val oriented = if(orientation in 2..8) Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true).also { if(it !== bitmap) bitmap.recycle() } else bitmap
                val ratio = minOf(1.0, edge.toDouble() / maxOf(oriented.width, oriented.height))
                if (ratio < 1) Bitmap.createScaledBitmap(oriented, (oriented.width * ratio).toInt().coerceAtLeast(1),
                    (oriented.height * ratio).toInt().coerceAtLeast(1), true).also { if(it !== oriented) oriented.recycle() } else oriented
            }
        } }
            bitmap?.let { DecodedFileImage(it, lease.offlineAvailable) }
        } finally { withContext(NonCancellable) { fs.releaseResource(lease) } }
        currentCoroutineContext().ensureActive()
        return decoded
    }

    /** The caller holds the Fs lease and a visible-source slot. Crop after EXIF orientation
     * at the requested output size, without first allocating a normal 320px thumbnail. */
    @androidx.annotation.RequiresApi(28)
    internal fun localTile(file: java.io.File): Bitmap {
        val edge = com.hea.cli.mobile.client.MicroThumbnailKey.EDGE
        return android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(file)) { decoder, info, _ ->
            decoder.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
            val w = info.size.width
            val h = info.size.height
            val ratio = minOf(1.0, edge.toDouble() / minOf(w, h), 320.0 / maxOf(w, h))
            val width = (w * ratio).toInt().coerceAtLeast(1)
            val height = (h * ratio).toInt().coerceAtLeast(1)
            decoder.setTargetSize(width, height)
            val side = minOf(width, height)
            val left = (width - side) / 2
            val top = (height - side) / 2
            decoder.crop = android.graphics.Rect(left, top, left + side, top + side)
            decoder.memorySizePolicy = android.graphics.ImageDecoder.MEMORY_POLICY_LOW_RAM
        }
    }

    private companion object { const val DECODE_SLOTS = 4 }
}
