package com.hea.cli.mobile.interaction

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.system.Os
import android.system.OsConstants
import com.hea.cli.fs.ContentRef
import com.hea.cli.mobile.storage.*
import com.hea.cli.protocol.common.BinarySink
import com.hea.cli.protocol.common.Outcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.util.UUID

data class AndroidRecordingCopy(val ref: ContentRef, val label: String)

data class AndroidDownloadDestination(val id: String, val completedBytes: Long, val expectedBytes: Long?, val committed: Boolean = false)

/** API29+ writes directly into an app-owned pending Download; API26–28 uses an explicit SAF output.
 * URI and fsynced offset live in the owning account database, never in WorkManager input.
 * Network failures keep the destination. Only verified completion makes a MediaStore file public.
 */
class AndroidDownloadDestinations(context: Context, private val database: AccountDatabase, private val checkOpen: () -> Unit, private val mutex: Mutex = Mutex()) {
    private val context = context.applicationContext
    private val resolver = this.context.contentResolver
    /** Private, account-scoped blocks. Only the task ID reaches the OS scheduler. */
    suspend fun prepareLibrary(
        key: String,
        albums: List<Pair<String,String>>,
        page: suspend (String,Int) -> com.hea.cli.mobile.client.ClientNodes,
        empty: (String) -> Unit,
    ): com.hea.cli.mobile.task.TaskPayload.Download? {
        var blocks = 0
        try {
            return com.hea.cli.mobile.client.prepareAlbumImport(albums,page,store = { index,json ->
                checkOpen()
                blocks = index + 1
                database.records().put(StoredRecord(IMPORTS,com.hea.cli.mobile.client.albumBlockKey(key,index),json,System.currentTimeMillis()))
            }, empty = empty, target = { com.hea.cli.mobile.client.photoAlbumDirectory(it) })
        } catch (error: Throwable) {
            withContext(kotlinx.coroutines.NonCancellable) {
                repeat(blocks) { index -> runCatching {
                    database.records().delete(IMPORTS,com.hea.cli.mobile.client.albumBlockKey(key,index))
                } }
            }
            throw error
        }
    }

    internal suspend fun readLibraryBlock(batch: String, index: Int): String {
        checkOpen()
        return database.records().get(IMPORTS,com.hea.cli.mobile.client.albumBlockKey(batch,index))?.json
            ?: throw IOException("album_manifest_missing")
    }

    internal suspend fun confirmAlbum(id: String, album: String) = withContext(Dispatchers.IO) {
        checkOpen()
        val row = record(id)
        if (!row.getBoolean("committed")) return@withContext false
        val uri = Uri.parse(row.getString("uri"))
        val name = com.hea.cli.mobile.client.photoAlbumDirectory(album)
        if (Build.VERSION.SDK_INT >= 29) {
            val expected = "${Environment.DIRECTORY_PICTURES}/$name"
            resolver.query(uri,arrayOf(MediaStore.MediaColumns.RELATIVE_PATH,MediaStore.MediaColumns.IS_PENDING,
                MediaStore.MediaColumns.SIZE),null,null,null)?.use {
                it.moveToFirst() && it.getString(0)?.trimEnd('/') == expected && !it.isNull(1) && it.getInt(1) == 0 &&
                    !it.isNull(2) && it.getLong(2) == row.getLong("completed")
            } == true
        } else {
            @Suppress("DEPRECATION")
            val expected = java.io.File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),name)
            val file = java.io.File(row.getString("legacyFile"))
            file.parentFile == expected && file.isFile && file.length() == row.getLong("completed") &&
                uri.scheme == "content" && resolver.query(uri,arrayOf(MediaStore.MediaColumns._ID),null,null,null)?.use { it.moveToFirst() } == true
        }
    }

    /** Forget only our private locator, after the parent has durably advanced past this item. */
    internal suspend fun releasePublished(id: String) {
        checkOpen()
        if (record(id).optBoolean("committed")) database.records().delete(KIND,id)
    }

    suspend fun create(name: String, mime: String, folder: String, expectedBytes: Long? = null, document: Uri? = null, mediaAlbum: String? = null, outputTree: Uri? = null): Outcome<AndroidDownloadDestination> = androidIo {
        checkOpen(); validName(name); validName(folder); require(expectedBytes == null || expectedBytes >= 0)
        val legacyMedia = mediaAlbum != null && document == null && Build.VERSION.SDK_INT < 29
        if (legacyMedia && context.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) != android.content.pm.PackageManager.PERMISSION_GRANTED) throw SecurityException("media_permission_required")
        val pending = document == null && outputTree == null && !legacyMedia
        val id = UUID.randomUUID().toString()
        @Suppress("DEPRECATION")
        val legacyFile = if(legacyMedia) java.io.File(java.io.File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),com.hea.cli.mobile.client.photoAlbumDirectory(mediaAlbum!!)),"${id.take(8)}-$name") else null
        if(legacyFile != null) { legacyFile.parentFile?.mkdirs(); require(!legacyFile.exists()) }

        val uri = if (document != null) {
            require(document.scheme == "content")
            val existing = resolver.persistedUriPermissions.firstOrNull { it.uri == document }
            // Resume/recovery validates the provider's physical length through a
            // read descriptor, so a write-only grant is not sufficient. Keep the
            // grant symmetric for the whole lifetime of a resumable destination.
            val requiredFlags = android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            if (existing == null || !existing.isReadPermission || !existing.isWritePermission) {
                resolver.takePersistableUriPermission(document, requiredFlags)
            }
            require(resolver.persistedUriPermissions.any {
                it.uri == document && it.isReadPermission && it.isWritePermission
            }) { "download destination must support persistable read/write permission" }
            document
        } else if (outputTree != null) {
            val parent = android.provider.DocumentsContract.buildDocumentUriUsingTree(outputTree,
                android.provider.DocumentsContract.getTreeDocumentId(outputTree))
            android.provider.DocumentsContract.createDocument(resolver, parent, mime, name)
                ?: throw IOException("download destination unavailable")
        } else if(legacyFile != null) {
            val part = java.io.File(legacyFile.parentFile,".${legacyFile.name}.part")
            require(part.createNewFile())
            Uri.fromFile(part)
        } else {
            require(Build.VERSION.SDK_INT >= 29) { "older Android requires SAF CreateDocument" }
            val collection = when {
                mediaAlbum == null -> MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                mime.startsWith("image/") -> MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                mime.startsWith("video/") -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                else -> throw IOException("unsupported_media")
            }
            resolver.insert(collection, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name); put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, if (mediaAlbum == null) "${Environment.DIRECTORY_DOWNLOADS}/$folder/" else "${Environment.DIRECTORY_PICTURES}/${com.hea.cli.mobile.client.photoAlbumDirectory(mediaAlbum)}/")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }) ?: throw IOException("pending download unavailable")
        }
        try {
            descriptor(uri, "rw")?.use {
                // Probe seekability without reading or buffering content.
                Os.lseek(it.fileDescriptor, 0, OsConstants.SEEK_SET)
                require(Os.fstat(it.fileDescriptor).st_size == 0L) { "SAF destination must be a newly created empty file" }
            } ?: throw IOException("download descriptor unavailable")
            database.records().put(StoredRecord(KIND, id, JSONObject().put("uri", uri.toString()).put("pending", pending).put("ownedDocument", outputTree != null)
                .put("legacyFile",legacyFile?.absolutePath).put("mime",mime).put("expected", expectedBytes).put("completed", 0L).put("committed", false).toString(), System.currentTimeMillis()))
            AndroidDownloadDestination(id, 0, expectedBytes)
        } catch (error: Exception) { if (outputTree != null) android.provider.DocumentsContract.deleteDocument(resolver, uri) else if (pending) resolver.delete(uri, null, null); if(legacyFile!=null) java.io.File(uri.path!!).delete(); throw error }
    }
    suspend fun resume(id: String): Outcome<AndroidDownloadDestination> = androidIo {
        checkOpen()
        val json = record(id)
        var uri = Uri.parse(json.getString("uri"))
        val legacy = json.optString("legacyFile").takeIf { it.isNotEmpty() }
        if(legacy != null && json.optBoolean("publishing") && java.io.File(legacy).exists()) {
            uri=Uri.fromFile(java.io.File(legacy));json.put("uri",uri.toString());save(id,json)
        }
        val physical = descriptor(uri, "r")?.use { Os.fstat(it.fileDescriptor).st_size } ?: throw IOException("download removed")
        val completed = json.getLong("completed")
        if (physical < completed) throw IOException("download checkpoint exceeds persisted file")
        if (json.optBoolean("publishing", false)) {
            if (json.getBoolean("pending")) {
                // A pending MediaStore row is still private and may safely be
                // resumed. A row that is already public must never receive
                // another byte through this checkpoint.
                val stillPending = resolver.query(uri, arrayOf(MediaStore.MediaColumns.IS_PENDING), null, null, null)?.use {
                    if (!it.moveToFirst() || it.isNull(0)) true else it.getInt(0) != 0
                } ?: throw IOException("download disappeared during recovery")
                if (stillPending) {
                    json.put("publishing", false)
                    save(id, json)
                } else {
                    val expected = json.longOrNull("expected")
                    if (expected == null || completed != expected || physical < expected)
                        throw IOException("download was published before completion; manual cleanup required")
                    json.put("committed", true).put("publishing", false)
                    save(id, json)
                }
            } else if(legacy != null) {
                val expected=json.longOrNull("expected")
                if(expected==null || completed!=expected || physical!=expected) throw IOException("incomplete_media")
                if(java.io.File(legacy).exists()) {
                    val scanned=scanLegacy(legacy,json.getString("mime"))
                    json.put("uri",scanned.toString()).put("committed",true).put("publishing",false);save(id,json)
                } else {json.put("publishing",false);save(id,json)}
            } else {
                // SAF documents are visible as soon as bytes are written. We
                // can only recover this marker when the recorded expected size
                // proves that the publication was complete.
                val expected = json.longOrNull("expected")
                if (expected == null || completed != expected || physical < expected)
                    throw IOException("download publication interrupted; manual cleanup required")
                json.put("committed", true).put("publishing", false)
                save(id, json)
            }
        }
        if (json.getBoolean("committed"))
            return@androidIo AndroidDownloadDestination(id, completed, json.longOrNull("expected"), committed = true)
        AndroidDownloadDestination(id, completed, json.longOrNull("expected"))
    }
    fun sink(id: String): BinarySink = object : BinarySink {
        override suspend fun write(offset: Long, bytes: ByteArray) = withContext(Dispatchers.IO) {
            mutex.withLock {
                checkOpen(); currentCoroutineContext().ensureActive()
                require(offset >= 0 && bytes.isNotEmpty() && bytes.size <= 1024 * 1024)
                val json = record(id); require(!json.getBoolean("committed") && !json.optBoolean("publishing", false))
                val completed = json.getLong("completed")
                require(offset <= completed && offset <= Long.MAX_VALUE - bytes.size) { "download hole" }
                val end = offset + bytes.size
                require(json.longOrNull("expected")?.let { end <= it } != false)
                descriptor(Uri.parse(json.getString("uri")), "rw")?.use { descriptor ->
                    if (Os.fstat(descriptor.fileDescriptor).st_size < completed) throw IOException("download truncated")
                    Os.lseek(descriptor.fileDescriptor, offset, OsConstants.SEEK_SET)
                    var written = 0
                    while (written < bytes.size) {
                        currentCoroutineContext().ensureActive()
                        val count = Os.write(descriptor.fileDescriptor, bytes, written, bytes.size - written)
                        if (count <= 0) throw IOException("download write made no progress")
                        written += count
                    }
                    Os.fsync(descriptor.fileDescriptor)
                } ?: throw IOException("download destination unavailable")
                // Bytes durable before checkpoint. A crash in between only replays the same bytes.
                json.put("completed", maxOf(completed, end))
                save(id, json)
            }
        }
    }
    suspend fun commit(id: String, verifiedBytes: Long): Outcome<ContentRef> = androidIo {
        mutex.withLock {
            checkOpen(); require(verifiedBytes >= 0)
            val json = record(id); val uri = Uri.parse(json.getString("uri"))
            require(json.getLong("completed") == verifiedBytes && json.longOrNull("expected")?.let { it == verifiedBytes } != false)
            descriptor(uri, "rw")?.use {
                if (Os.fstat(it.fileDescriptor).st_size < verifiedBytes) throw IOException("incomplete download")
                Os.ftruncate(it.fileDescriptor, verifiedBytes); Os.fsync(it.fileDescriptor)
            } ?: throw IOException("download destination unavailable")
            if (json.getBoolean("committed")) return@withLock ContentRef(uri.toString())
            // Record intent before making a public file visible. A process death must never
            // turn an exposed download into an automatically deletable pending file.
            json.put("expected", verifiedBytes).put("publishing", true); save(id, json)
            val legacy = json.optString("legacyFile").takeIf { it.isNotEmpty() }
            if(legacy != null) {
                val target=java.io.File(legacy)
                if(!target.exists() && !java.io.File(requireNotNull(uri.path)).renameTo(target)) throw IOException("media_publish_failed")
                json.put("uri",Uri.fromFile(target).toString());save(id,json)
                val scanned=scanLegacy(legacy,json.getString("mime"))
                json.put("uri",scanned.toString()).put("committed",true).put("publishing",false);save(id,json)
                return@withLock ContentRef(scanned.toString())
            }
            if (json.getBoolean("pending")) {
                require(Build.VERSION.SDK_INT >= 29)
                // The process can die after the provider commit and before the
                // local `committed` flag is persisted. Treat an already-public
                // row as success so retry is idempotent.
                val stillPending = resolver.query(uri, arrayOf(MediaStore.MediaColumns.IS_PENDING), null, null, null)?.use {
                    if (!it.moveToFirst() || it.isNull(0)) true else it.getInt(0) != 0
                } ?: throw IOException("download disappeared during commit")
                if (stillPending && resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) != 1)
                    throw IOException("download commit failed")
            }
            json.put("committed", true); save(id, json)
            ContentRef(uri.toString())
        }
    }
    /** Ask the provider for the actual display name after duplicate resolution. */
    /** A null result means the published item is gone. Provider and permission
     * errors must remain distinguishable, so they never trigger a new download. */
    suspend fun recordingCopy(id: String): AndroidRecordingCopy? = withContext(Dispatchers.IO) {
        checkOpen()
        val json = record(id)
        require(json.getBoolean("committed"))
        val uri = Uri.parse(json.getString("uri"))
        require(uri.scheme == "content")
        try {
            val label = displayLocation(uri, directoryOnly = true) ?: return@withContext null
            val descriptor = resolver.openFileDescriptor(uri, "r") ?: throw IOException("provider_unavailable")
            descriptor.use {
                val length = it.statSize
                if (length >= 0 && length != json.getLong("completed")) return@withContext null
            }
            checkOpen()
            AndroidRecordingCopy(ContentRef(uri.toString()), label)
        } catch (_: java.io.FileNotFoundException) {
            null
        }
    }

    suspend fun resultLabel(id: String): Outcome<String> = androidIo {
        checkOpen()
        val json = record(id)
        require(json.getBoolean("committed"))
        val uri = Uri.parse(json.getString("uri"))
        require(uri.scheme == "content")
        displayLocation(uri, directoryOnly = false) ?: throw java.io.FileNotFoundException()
    }

    private fun displayLocation(uri: Uri, directoryOnly: Boolean): String? {
        val columns = mutableListOf(android.provider.OpenableColumns.DISPLAY_NAME)
        if (android.os.Build.VERSION.SDK_INT >= 29 && uri.authority == MediaStore.AUTHORITY)
            columns.add(MediaStore.MediaColumns.RELATIVE_PATH)
        val cursor = resolver.query(uri, columns.toTypedArray(), null, null, null)
            ?: throw IOException("provider_unavailable")
        return cursor.use {
            if (!it.moveToFirst()) return@use null
            val name = it.getString(0).orEmpty()
            val directory = if (it.columnCount > 1) it.getString(1).orEmpty().trimEnd('/') else ""
            if (directoryOnly && directory.isNotBlank()) directory
            else listOf(directory, name).filter(String::isNotBlank).joinToString(" / ").also { label ->
                require(label.isNotBlank())
            }
        }
    }
    /** Only a committed output owned by this account may be handed to another app. */
    suspend fun resultIntent(id: String, share: Boolean): Outcome<android.content.Intent> = androidIo {
        checkOpen()
        val json=record(id)
        require(json.getBoolean("committed"))
        val uri=Uri.parse(json.getString("uri"))
        require(uri.scheme=="content")
        resolver.openFileDescriptor(uri,"r")?.use { } ?: throw java.io.FileNotFoundException()
        val name=resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }.orEmpty()
        val mime=com.hea.cli.mobile.client.ExternalDocument.contentType(name, resolver.getType(uri) ?: json.optString("mime"),
            android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()))
        val intent=if(share) android.content.Intent(android.content.Intent.ACTION_SEND).setType(mime).putExtra(android.content.Intent.EXTRA_STREAM,uri)
            else android.content.Intent(android.content.Intent.ACTION_VIEW).setDataAndType(uri,mime)
        intent.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION).apply {clipData=android.content.ClipData.newUri(resolver,name,uri)
            if(share && name.isNotBlank()) putExtra(android.content.Intent.EXTRA_TITLE,name)}
    }
    /** Cancelling never deletes an already committed public file or an arbitrary SAF document. */
    suspend fun cancel(id: String): Outcome<Unit> = androidIo {
        mutex.withLock {
            checkOpen(); val json = record(id)
            if (json.getBoolean("pending") && !json.getBoolean("committed") && !json.optBoolean("publishing", false))
                resolver.delete(Uri.parse(json.getString("uri")), null, null)
            if (json.optBoolean("ownedDocument") && !json.getBoolean("committed") && !json.optBoolean("publishing"))
                android.provider.DocumentsContract.deleteDocument(resolver, Uri.parse(json.getString("uri")))
            if(json.optString("legacyFile").isNotEmpty() && !json.getBoolean("committed") && !json.optBoolean("publishing",false)) {
                val partial=Uri.parse(json.getString("uri"));if(partial.scheme=="file") java.io.File(requireNotNull(partial.path)).delete()
            }
            database.records().delete(KIND, id)
        }
    }
    private fun descriptor(uri: Uri, mode: String): android.os.ParcelFileDescriptor? =
        if(uri.scheme == "file") android.os.ParcelFileDescriptor.open(java.io.File(requireNotNull(uri.path)), if(mode=="r") android.os.ParcelFileDescriptor.MODE_READ_ONLY else android.os.ParcelFileDescriptor.MODE_READ_WRITE)
        else resolver.openFileDescriptor(uri,mode)

    private suspend fun scanLegacy(file: String, mime: String): Uri = kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
        android.media.MediaScannerConnection.scanFile(context,arrayOf(file),arrayOf(mime)) { _, uri ->
            if(continuation.isActive) {
                if(uri==null) continuation.resumeWith(Result.failure(IOException("media_scan_failed")))
                else continuation.resumeWith(Result.success(uri))
            }
        }
    }
    private suspend fun record(id: String) = JSONObject(database.records().get(KIND, id)?.json ?: throw java.io.FileNotFoundException())
    private suspend fun save(id: String, json: JSONObject) = database.records().put(StoredRecord(KIND, id, json.toString(), System.currentTimeMillis()))
    private fun validName(name: String) { require(name.isNotBlank() && name !in setOf(".", "..") && '/' !in name && '\\' !in name && '\u0000' !in name) }
    companion object {
        private const val KIND = "download_destination"
        internal const val IMPORTS = "photo_library_import"
    }
}
