package com.hea.cli.mobile.storage

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.hea.cli.common.storage.AccountStorage
import com.hea.cli.fs.ContentRef
import com.hea.cli.protocol.common.BinaryReader
import com.hea.cli.protocol.common.BinarySink
import com.hea.cli.protocol.common.BinarySource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.RandomAccessFile

/** Resolves only this account's private files or explicit Android provider URIs. */
class AndroidContentAccess(context: Context, val locations: AccountStorage, private val checkOpen: () -> Unit = {}, private val protect: ((File) -> AutoCloseable)? = null) {
    private val application = context.applicationContext
    private val resolver = application.contentResolver
    private val roots = listOf(File(locations.root.value), File(locations.cache.value))
    private val prefix = "hea-private:" + storageKey(locations.scope.server.deviceId + "\u0000" + locations.scope.userId) + ":"

    fun reference(file: File): ContentRef {
        checkOpen()
        val canonical = file.canonicalFile
        val index = roots.indexOfFirst { canonical.toPath().startsWith(it.canonicalFile.toPath()) }
        require(index >= 0)
        val relative = roots[index].canonicalFile.toPath().relativize(canonical.toPath()).toString()
        return ContentRef(prefix + index + ":" + Uri.encode(relative))
    }
    fun privateFile(ref: ContentRef): File? {
        checkOpen()
        if (!ref.id.startsWith("hea-private:")) return null
        require(ref.id.startsWith(prefix)) { "cross-scope content" }
        val encoded = ref.id.removePrefix(prefix)
        val index = encoded.substringBefore(':').toInt()
        require(index in roots.indices)
        val file = File(roots[index], Uri.decode(encoded.substringAfter(':'))).canonicalFile
        require(file.toPath().startsWith(roots[index].canonicalFile.toPath())) { "cross-scope content" }
        return file
    }
    fun uri(ref: ContentRef): Uri {
        privateFile(ref)?.let { return Uri.fromFile(it) }
        val uri = Uri.parse(ref.id)
        require(uri.scheme == "content") { "unsupported local provider" }
        return uri
    }
    fun lease(ref: ContentRef): AutoCloseable = privateFile(ref)?.let { protect?.invoke(it) } ?: AutoCloseable { }
    fun requireOriginalAccess(ref: ContentRef) { checkOpen(); originalMediaUri(application, uri(ref)) }
    fun openStream(ref: ContentRef, requireOriginal: Boolean = false): InputStream {
        val lease = lease(ref)
        try {
            val input = privateFile(ref)?.let(::FileInputStream) ?: resolver.openInputStream(if(requireOriginal) originalMediaUri(application, uri(ref)) else uri(ref)) ?: throw java.io.FileNotFoundException("provider unavailable")
            return object : java.io.FilterInputStream(input) {
                override fun read(): Int { checkOpen(); return super.read() }
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int { checkOpen(); return super.read(buffer, offset, length) }
                override fun close() { try { super.close() } finally { lease.close() } }
            }
        } catch (error: Exception) { lease.close(); throw error }
    }
    /** Provider with unknown/non-seekable length is copied once into protected account work. */
    suspend fun stage(ref: ContentRef, maxBytes: Long? = null): ContentRef = withContext(Dispatchers.IO) {
        require(maxBytes == null || maxBytes > 0)
        val destination = File(locations.uploadWork.value, java.util.UUID.randomUUID().toString() + ".source")
        try {
            openStream(ref, requireOriginal = true).use { input -> java.io.FileOutputStream(destination).use { output ->
                val buffer = ByteArray(64 * 1024); var copied = 0L
                while (true) {
                    currentCoroutineContext().ensureActive(); checkOpen()
                    val count = input.read(buffer); if (count < 0) break
                    if (maxBytes != null && copied > maxBytes - count) throw java.io.IOException("staging byte budget exceeded")
                    output.write(buffer, 0, count); copied += count
                }
                output.fd.sync()
            } }
            reference(destination)
        } catch (error: Exception) { destination.delete(); throw error }
    }

    suspend fun source(ref: ContentRef): BinarySource = withContext(Dispatchers.IO) {
        val file = privateFile(ref)
        if (file != null && !file.isFile) throw java.io.FileNotFoundException()
        val modified = file?.lastModified()
        val size = file?.length() ?: resolver.query(uri(ref), arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null
        } ?: throw java.io.IOException("provider size unknown; stage into protected work before resume")
        object : BinarySource {
            override val sizeBytes = size
            override suspend fun open(offset: Long): BinaryReader = withContext(Dispatchers.IO) {
                require(offset in 0..size)
                if (file != null && (file.length() != size || file.lastModified() != modified)) throw java.io.IOException("source changed before resume")
                val input = openStream(ref, requireOriginal = true)
                try {
                    var remaining = offset
                    while (remaining > 0) {
                        currentCoroutineContext().ensureActive()
                        val skipped = input.skip(remaining)
                        if (skipped > 0) remaining -= skipped else {
                            if (input.read() < 0) throw java.io.EOFException("resume offset beyond source")
                            remaining--
                        }
                    }
                    object : BinaryReader {
                        private var closed = false
                        override suspend fun read(maxBytes: Int): ByteArray? = withContext(Dispatchers.IO) {
                            check(!closed); require(maxBytes in 1..1024 * 1024)
                            checkOpen()
                            currentCoroutineContext().ensureActive()
                            val buffer = ByteArray(maxBytes)
                            val count = input.read(buffer)
                            if (count < 0) null else if (count == buffer.size) buffer else buffer.copyOf(count)
                        }
                        override suspend fun close() = withContext(Dispatchers.IO) { if (!closed) { closed = true; input.close() } }
                    }
                } catch (error: Exception) { input.close(); throw error }
            }
        }
    }

    fun sink(ref: ContentRef): BinarySink {
        val file = requireNotNull(privateFile(ref)) { "resumable sinks must be private work files" }
        return object : BinarySink {
            override suspend fun write(offset: Long, bytes: ByteArray) = withContext(Dispatchers.IO) {
                require(offset >= 0 && bytes.size <= 1024 * 1024)
                checkOpen()
                RandomAccessFile(file, "rw").use {
                    require(offset <= it.length()) { "checkpoint would create a hole" }
                    it.seek(offset); it.write(bytes); it.fd.sync()
                }
            }
        }
    }
}
