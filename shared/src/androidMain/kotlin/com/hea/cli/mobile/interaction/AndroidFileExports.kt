package com.hea.cli.mobile.interaction

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.hea.cli.fs.ContentRef
import com.hea.cli.mobile.storage.AndroidContentAccess
import com.hea.cli.mobile.storage.accountShareRoot
import com.hea.cli.mobile.storage.erasePrivateTree
import com.hea.cli.mobile.storage.androidIo
import com.hea.cli.protocol.common.Outcome
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.OutputStream
import java.util.UUID

/** Public files are user exports, outside cache/account deletion. All copies are streamed. */
class AndroidFileExports(context: Context, private val content: AndroidContentAccess, private val publicFolder: String) {
    private val context = context.applicationContext
    private val resolver = this.context.contentResolver
    init { validName(publicFolder) }

    suspend fun download(source: ContentRef, name: String, mime: String): Outcome<ContentRef> = export(source, name, mime, "download", publicFolder)
    suspend fun media(source: ContentRef, name: String, mime: String, album: String? = null): Outcome<ContentRef> {
        require(mime.startsWith("image/") || mime.startsWith("video/"))
        return export(source, name, mime, if (mime.startsWith("image/")) "image" else "video", album ?: publicFolder)
    }
    private suspend fun export(source: ContentRef, name: String, mime: String, kind: String, folder: String): Outcome<ContentRef> = androidIo {
        validName(name); validName(folder)
        val directory = when (kind) { "image" -> Environment.DIRECTORY_PICTURES; "video" -> Environment.DIRECTORY_MOVIES; else -> Environment.DIRECTORY_DOWNLOADS }
        if (Build.VERSION.SDK_INT >= 29) {
            val collection = when (kind) {
                "image" -> MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                "video" -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                else -> MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name); put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "$directory/$folder/"); put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(collection, values) ?: throw java.io.IOException("media insert unavailable")
            try {
                (resolver.openOutputStream(uri, "w") ?: throw java.io.IOException("media output unavailable")).use { copy(source, it) }
                currentCoroutineContext().ensureActive()
                if (resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) != 1) throw java.io.IOException("media commit failed")
                ContentRef(uri.toString())
            } catch (error: Exception) { resolver.delete(uri, null, null); throw error }
        } else {
            if (context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) throw SecurityException("legacy export requires permission")
            @Suppress("DEPRECATION") val root = File(Environment.getExternalStoragePublicDirectory(directory), folder)
            if (!root.isDirectory && !root.mkdirs()) throw java.io.IOException("public folder unavailable")
            val file = File(root, UUID.randomUUID().toString().take(8) + "-" + name)
            if (!file.createNewFile()) throw java.io.IOException("public file already exists")
            try {
                file.outputStream().use { copy(source, it) }
                val uri = kotlinx.coroutines.suspendCancellableCoroutine<Uri> { continuation ->
                    MediaScannerConnection.scanFile(context, arrayOf(file.absolutePath), arrayOf(mime)) { _, scanned ->
                        if (continuation.isActive) {
                            if (scanned == null) continuation.resumeWith(Result.failure(java.io.IOException("media scan failed")))
                            else continuation.resumeWith(Result.success(scanned))
                        }
                    }
                }
                ContentRef(uri.toString())
            } catch (error: Exception) { file.delete(); throw error }
        }
    }
    suspend fun toDocument(source: ContentRef, destination: Uri): Outcome<Unit> = androidIo {
        require(destination.scheme == "content")
        (resolver.openOutputStream(destination, "wt") ?: throw java.io.IOException("document output unavailable")).use { copy(source, it) }
    }
    /** Native host starts this intent on an explicit share/open action. */
    suspend fun share(source: ContentRef, name: String, mime: String, open: Boolean = false): Outcome<Intent> = androidIo {
        validName(name)
        val directory = File(accountShareRoot(context.cacheDir, content.locations.scope), UUID.randomUUID().toString())
        if (!directory.mkdirs()) throw java.io.IOException("share staging unavailable")
        val file = File(directory, name)
        try { file.outputStream().use { copy(source, it) } } catch (error: Exception) { directory.deleteRecursively(); throw error }
        val uri = FileProvider.getUriForFile(context, context.packageName + ".hea.files", file)
        val intent = if (open) Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime) else Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
        if (!open) intent.putExtra(Intent.EXTRA_TITLE, name)
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply {
            clipData = android.content.ClipData.newUri(resolver, name, uri)
        }
    }
    suspend fun clearShareStaging(olderThanMillis: Long = 24 * 60 * 60_000L): Outcome<Unit> = androidIo {
        require(olderThanMillis >= 0)
        val now = System.currentTimeMillis()
        val scoped = accountShareRoot(context.cacheDir, content.locations.scope)
        // Legacy anonymous staging cannot be attributed to this account.
        scoped.listFiles().orEmpty().filter { now - it.lastModified() > olderThanMillis }
            .forEach { erasePrivateTree(it) }
    }
    private suspend fun copy(source: ContentRef, output: OutputStream) {
        content.openStream(source).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) { currentCoroutineContext().ensureActive(); val count = input.read(buffer); if (count < 0) break; output.write(buffer, 0, count) }
            output.flush()
        }
    }
    private fun validName(value: String) { require(value.isNotBlank() && value != "." && value != ".." && '/' !in value && '\\' !in value && '\u0000' !in value) }
}
