package com.hea.cli.mobile.client

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URI
import java.net.URLDecoder
import java.util.Base64

/** Platform URL/image decoding; field semantics are shared with iOS. Never navigates a QR URL. */
class AndroidConnectionQr(context: Context) {
    private val context = context.applicationContext
    fun parse(raw: String): ClientAccessFields {
        if (isNasConnectionLink(raw.trim())) return readImportedFields(raw.trim())
        if (raw.length > 8192) fail("invalid_qr")
        try {
            val uri = URI(raw.trim())
            if (uri.scheme !in listOf("https", "http") || uri.host.isNullOrEmpty() || uri.rawUserInfo != null) fail("invalid_qr")
            val query = uri.rawQuery?.split('&')?.filter { it.isNotEmpty() }?.map {
                URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('=', ""), "UTF-8")
            }.orEmpty()
            val origin = "${uri.scheme}://${uri.rawAuthority}"
            if (query.none { it.first == "d" && it.second.isNotBlank() }) AndroidServerClient.validateOrigin(origin)
            val result = accessFields(query, origin) { encoded ->
                try { String(Base64.getUrlDecoder().decode(encoded), Charsets.UTF_8) }
                catch (_: IllegalArgumentException) { encoded }
            }
            return result
        } catch (e: ClientException) { throw e }
        catch (_: Exception) { fail("invalid_qr") }
    }
    suspend fun readImage(uri: Uri): String = withContext(Dispatchers.IO) {
        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(16384)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (output.size() + count > 20 * 1024 * 1024) fail("qr_image_too_large")
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        } ?: fail("invalid_qr_image")
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) fail("invalid_qr_image")
        var sample = 1
        while ((maxOf(bounds.outWidth, bounds.outHeight) + sample - 1) / sample > 2048) sample *= 2
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: fail("invalid_qr_image")
        try {
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            val source = com.google.zxing.RGBLuminanceSource(bitmap.width, bitmap.height, pixels)
            decodeQrSource(source) ?: decodeQrSource(source, pure = true) ?: fail("qr_not_found")
        } finally { bitmap.recycle() }
    }
}

internal fun decodeQrSource(source: com.google.zxing.LuminanceSource, pure: Boolean = false): String? {
    val hints = mutableMapOf<com.google.zxing.DecodeHintType, Any>(com.google.zxing.DecodeHintType.POSSIBLE_FORMATS to listOf(com.google.zxing.BarcodeFormat.QR_CODE),
        com.google.zxing.DecodeHintType.TRY_HARDER to true)
    if (pure) hints[com.google.zxing.DecodeHintType.PURE_BARCODE] = true
    val reader = com.google.zxing.MultiFormatReader()
    return try {
        reader.decode(com.google.zxing.BinaryBitmap(com.google.zxing.common.HybridBinarizer(source)), hints).text
    } catch (_: com.google.zxing.ReaderException) { null }
    finally { reader.reset() }
}

/** Render the authorized export once, preserving exactly four quiet modules on each edge. */
fun NasSharePreview.qrBitmap(): android.graphics.Bitmap? {
    val matrix = try {
        com.google.zxing.qrcode.QRCodeWriter().encode(
            linkForExport(), com.google.zxing.BarcodeFormat.QR_CODE, 0, 0,
            mapOf(com.google.zxing.EncodeHintType.MARGIN to 4),
        )
    } catch (_: com.google.zxing.WriterException) { return null }
    val size = matrix.width
    val pixels = IntArray(size * size)
    for (y in 0 until size) for (x in 0 until size) {
        pixels[y * size + x] = if (matrix[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE
    }
    // Scale whole modules in the native bitmap pipeline. A fixed canvas adds arbitrary white padding.
    val modules = android.graphics.Bitmap.createBitmap(pixels, size, size, android.graphics.Bitmap.Config.ARGB_8888)
    val side = (768 / size) * size
    return try { android.graphics.Bitmap.createScaledBitmap(modules, side, side, false) }
    finally { modules.recycle() }
}
