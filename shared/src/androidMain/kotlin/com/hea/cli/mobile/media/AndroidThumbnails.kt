package com.hea.cli.mobile.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.os.Build
import android.util.Size
import com.hea.cli.common.storage.CacheKind
import com.hea.cli.fs.ContentRef
import com.hea.cli.mobile.storage.*
import java.io.File
import java.util.UUID

class AndroidThumbnails(context: Context, private val content: AndroidContentAccess, private val caches: AndroidCacheManager) {
    private val context = context.applicationContext
    suspend fun get(source: ContentRef, revision: String, width: Int = 512, height: Int = 512, mimeType: String? = null) = androidIo {
        require(width in 1..1024 && height in 1..1024 && revision.isNotBlank())
        val root = caches.directory(File(content.locations.cache.value), CacheKind.THUMBNAILS)
        val destination = File(root, storageKey(source.id + "\u0000" + revision + ":$width:$height") + ".jpg")
        if (destination.isFile) { destination.setLastModified(System.currentTimeMillis()); return@androidIo content.reference(destination) }
        val uri = content.uri(source)
        val bitmap: Bitmap = if (uri.scheme == "content" && Build.VERSION.SDK_INT >= 29) {
            context.contentResolver.loadThumbnail(uri, Size(width, height), null)
        } else if ((mimeType ?: context.contentResolver.getType(uri))?.startsWith("video/") == true) {
            val retriever = MediaMetadataRetriever()
            try { content.lease(source).use { retriever.setDataSource(context, uri); retriever.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, width, height) ?: throw java.io.IOException("video thumbnail unavailable") } }
            finally { retriever.release() }
        } else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            content.openStream(source).use { BitmapFactory.decodeStream(it, null, bounds) }
            require(bounds.outWidth > 0 && bounds.outHeight > 0)
            var sample = 1
            while (bounds.outWidth / sample > width * 2 || bounds.outHeight / sample > height * 2) sample *= 2
            content.openStream(source).use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
                ?: throw java.io.IOException("image thumbnail unavailable")
        }
        val temporary = File(content.locations.temporary.value, UUID.randomUUID().toString() + ".jpg.part")
        try {
            val scale = minOf(1.0, width.toDouble() / bitmap.width, height.toDouble() / bitmap.height)
            val sized = if (scale < 1) Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt().coerceAtLeast(1), (bitmap.height * scale).toInt().coerceAtLeast(1), true) else bitmap
            try { temporary.outputStream().use { if (!sized.compress(Bitmap.CompressFormat.JPEG, 85, it)) throw java.io.IOException("thumbnail encode failed") } }
            finally { if (sized !== bitmap) sized.recycle() }
            if (!temporary.renameTo(destination) && !destination.isFile) {
                throw java.io.IOException("thumbnail publication failed")
            }
            content.reference(destination)
        } finally { bitmap.recycle(); temporary.delete() }
    }
}
