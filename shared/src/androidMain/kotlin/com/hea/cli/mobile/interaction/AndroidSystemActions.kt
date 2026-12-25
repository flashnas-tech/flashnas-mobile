package com.hea.cli.mobile.interaction

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import com.google.zxing.*
import com.google.zxing.common.HybridBinarizer
import com.hea.cli.fs.ContentRef
import com.hea.cli.mobile.storage.AndroidContentAccess
import com.hea.cli.mobile.storage.accountShareRoot
import com.hea.cli.mobile.storage.androidIo
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/** Native shell launches returned intents on explicit user actions; no product UI dependency. */
class AndroidSystemActions(context: Context, private val content: AndroidContentAccess) {
    private val context = context.applicationContext
    suspend fun copyText(label: String, text: String): Outcome<Unit> = withContext(Dispatchers.Main.immediate) {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, text))
        Outcome.Success(Unit)
    }
    fun openWeb(address: String): Outcome<Intent> {
        val uri = Uri.parse(address)
        if (uri.scheme != "https" || uri.host.isNullOrBlank() || uri.userInfo != null) return Outcome.Failure(ProtocolFailure.InvalidInput)
        return Outcome.Success(Intent(Intent.ACTION_VIEW, uri))
    }
    fun appMarket(): Intent = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${context.packageName}"))
    suspend fun captureTarget(): Outcome<Pair<ContentRef, Uri>> = androidIo {
        val root = File(accountShareRoot(context.cacheDir, content.locations.scope), UUID.randomUUID().toString())
        if (!root.mkdirs()) throw java.io.IOException("capture destination unavailable")
        val file = File(root, "capture.jpg")
        if (!file.createNewFile()) throw java.io.IOException("capture destination unavailable")
        // Provider can share only this subtree. Import the result into account work after capture.
        ContentRef(androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".hea.files", file).toString()) to
            androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".hea.files", file)
    }
    /** ZXing core only: bounded bitmap from system capture/CameraX host, no camera UI or native codec bundle. */
    suspend fun decodeQr(bitmap: Bitmap): Outcome<String?> = withContext(Dispatchers.Default) {
        require(bitmap.width in 1..2048 && bitmap.height in 1..2048)
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val reader = MultiFormatReader()
        try {
            val image = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(bitmap.width, bitmap.height, pixels)))
            Outcome.Success(reader.decode(image, mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE))).text)
        } catch (_: NotFoundException) { Outcome.Success(null) }
        catch (_: ChecksumException) { Outcome.Success(null) }
        catch (_: FormatException) { Outcome.Success(null) }
        finally { reader.reset() }
    }
}
