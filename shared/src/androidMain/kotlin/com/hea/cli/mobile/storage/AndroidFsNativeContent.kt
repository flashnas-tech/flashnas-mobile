package com.hea.cli.mobile.storage

import com.hea.cli.fs.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID

/** Network/staging run outside account DB locks. Fs owns lookup, ordering and retention policy. */
internal class AndroidFsNativeContent(
    private val local: AndroidFsLocalStore,
    private val remote: FsRemoteSource,
    private val content: AndroidContentAccess,
    private val caches: AndroidCacheManager,
    private val checkOpen: () -> Unit,
    private val checkPublication: suspend () -> Unit = {},
) : FsNativeContentAccess {
    override val scope = local.scope
    private val downloads = Semaphore(NETWORK_SLOTS)
    private data class Entry(val file: File, val lease: AutoCloseable, val version: Long, val ticket: com.hea.cli.common.storage.StagedContent? = null, var readers: Int = 1, var retained: Boolean = false)
    private val entries = mutableMapOf<ContentRef, Entry>()
    override suspend fun acquireRetained(ref: ContentRef): Boolean = synchronized(entries) {
            entries[ref]?.let { it.readers++; return@synchronized true }
            val file = content.privateFile(ref) ?: return@synchronized false
            val lease = try { caches.protect(file) } catch (_: IOException) { return@synchronized false }
            entries[ref] = Entry(file, lease, 0, retained = true)
            true
    }
    override suspend fun fetchNative(path: AccessPath, variant: FsContentVariant): FsResult<FsNativeContent> = downloads.withPermit {
        val (version, directory) = local.nativeDestination(path, variant)
        val fetched = when (val result = remote.read(path, variant)) {
            is FsResult.Failure -> return@withPermit result
            is FsResult.Success -> {
                if (!result.value.complete) {
                    withContext(NonCancellable) { result.value.value.source.open().close() }
                    return@withPermit FsResult.Failure(FsError.LocalContentMissing)
                }
                result.value.value
            }
        }
        val reader = fetched.source.open()
        var delivered: ContentRef? = null
        try { withContext(Dispatchers.IO) {
            val file = File(directory, UUID.randomUUID().toString() + ".blob")
            val temporary = File(file.parentFile, file.name + ".part")
            val ticket = local.stageContent(file, listOf(temporary, file))
            var handedOff = false
            try {
                checkOpen()
                if (fetched.sizeBytes < 0 || fetched.source.sizeBytes != fetched.sizeBytes) throw IOException("invalid_content_length")
                val stagingLease = caches.withCacheFileLock {
                    if (!temporary.createNewFile()) throw IOException("staging_file_exists")
                    caches.protect(temporary)
                }
                stagingLease.use {
                    FileOutputStream(temporary).use { output ->
                        var count = 0L
                        while (true) {
                            currentCoroutineContext().ensureActive(); checkOpen()
                            val bytes = reader.read(READ_CHUNK_BYTES) ?: break
                            if (bytes.isEmpty() || bytes.size > READ_CHUNK_BYTES || count + bytes.size > fetched.sizeBytes) throw IOException("invalid_content_length")
                            output.write(bytes); count += bytes.size
                        }
                        if (count != fetched.sizeBytes) throw IOException("incomplete_content")
                        output.fd.sync()
                    }
                    checkOpen(); currentCoroutineContext().ensureActive()
                    val lease = caches.withCacheFileLock {
                        if (!temporary.renameTo(file)) throw IOException("content_publication_failed")
                        caches.protect(file)
                    }
                    val ref = content.reference(file)
                    synchronized(entries) { entries[ref] = Entry(file, lease, version, ticket) }
                    delivered = ref
                    handedOff = true
                    FsResult.Success(FsNativeContent(ref, fetched.sizeBytes, fetched.mimeType, fetched.revision))
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: IOException) { FsResult.Failure(FsError.LocalContentMissing) }
            finally { temporary.delete(); if (!handedOff) local.staging.discard(ticket) }
        } } catch (error: Throwable) {
            // withContext may cancel while handing the staged handle back to its caller.
            withContext(NonCancellable) { delivered?.let { releaseNative(it) } }
            throw error
        } finally { withContext(NonCancellable) { reader.close() } }
    }
    override suspend fun retainNative(path: AccessPath, variant: FsContentVariant, content: FsNativeContent): FsResult<Unit> {
        val entry = synchronized(entries) { entries[content.ref] } ?: return FsResult.Failure(FsError.LocalContentMissing)
        return withContext(NonCancellable) {
            try { checkPublication() }
            catch (_: com.hea.cli.common.session.AuthorizationRequired) {
                return@withContext FsResult.Failure(FsError.RemoteFailure("unauthenticated"))
            }
            val result = local.retainNative(path, variant, content, entry.version)
            if (result is FsResult.Success) {
                synchronized(entries) { entry.retained = true }
                entry.ticket?.let { local.staging.published(it) }
            }
            result
        }
    }
    override suspend fun releaseNative(ref: ContentRef): Unit = withContext(NonCancellable + Dispatchers.IO) {
        val removed = synchronized(entries) {
            val entry = entries[ref] ?: return@synchronized null
            if (--entry.readers == 0) { entries.remove(ref); entry } else null
        }
        removed?.let { entry ->
            entry.lease.close()
            if (!entry.retained) {
                // A caller may still hold a source lease. Retirement keeps its existing semantics;
                // the journal remains until restart if deletion is deferred by an active lease.
                caches.retire(entry.file)
                if (!entry.file.exists()) entry.ticket?.let { local.staging.discard(it) }
            }
        }
    }
    private companion object {
        const val NETWORK_SLOTS = 4
        const val READ_CHUNK_BYTES = 64 * 1024
    }
}
