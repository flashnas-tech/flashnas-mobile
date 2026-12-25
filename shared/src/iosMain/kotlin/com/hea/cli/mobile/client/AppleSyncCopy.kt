@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hea.cli.mobile.client

import kotlinx.coroutines.*
import platform.Foundation.*
import platform.posix.*

/** Explicit import/export only. Engine file IO has its own provider contract. */
internal object AppleSyncCopy {
    suspend fun fromSelection(source: NSURL, directory: NSURL, checkCurrent: () -> Unit): Boolean =
        selected(source, source, directory, checkCurrent)
    suspend fun toSelection(source: NSURL, directory: NSURL, checkCurrent: () -> Unit): Boolean =
        selected(directory, source, directory, checkCurrent)

    private suspend fun selected(grant: NSURL, source: NSURL, directory: NSURL, checkCurrent: () -> Unit): Boolean {
        checkCurrent()
        check(grant.startAccessingSecurityScopedResource()) { "sync_storage_permission_required" }
        try { return copy(source, directory, checkCurrent) }
        finally { grant.stopAccessingSecurityScopedResource() }
    }

    internal suspend fun copy(source: NSURL, directory: NSURL, checkCurrent: () -> Unit): Boolean =
        copy(source, directory, null, checkCurrent)

    internal suspend fun copy(source: NSURL, directory: NSURL, outputName: String?, checkCurrent: () -> Unit): Boolean {
        checkCurrent()
        val context = currentCoroutineContext()
        // Session state is main-confined. The owned operation's cancellation is the worker guard.
        return withContext(Dispatchers.Default) {
            var result: Result<Boolean>? = null
            NSFileCoordinator(null).coordinateReadingItemAtURL(source, 0u,
                writingItemAtURL = directory, _options = 0u, error = null) { read, write ->
                result = runCatching {
                    context.ensureActive()
                    val from = read?.path ?: error("sync_file_missing")
                    val root = write?.path ?: error("sync_storage_unavailable")
                    if (outputName == null) {
                        check(read.URLByResolvingSymlinksInPath?.path == from && write.URLByResolvingSymlinksInPath?.path == root) { "sync_path_denied" }
                    } else {
                        // A removal copy must use the exact source and external destination reviewed above.
                        check(read.checkedRemovalPath() == source.path && write.checkedRemovalPath() == directory.path) { "sync_path_denied" }
                    }
                    check(AppleIO.regular(from) && AppleIO.fm.attributesOfItemAtPath(root, null)?.get(NSFileType) == NSFileTypeDirectory) { "sync_file_missing" }
                    val name = outputName ?: read.lastPathComponent ?: error("invalid_sync_path")
                    require(name.isNotEmpty() && name.none { it == '/' || it == '\\' || it.code < 32 } && name !in setOf(".", "..", ".stfolder", ".stignore", ".stversions") &&
                        !name.startsWith(".syncthing.") && !name.startsWith("~syncthing~")) { "invalid_sync_path" }
                    val target = "$root/$name"
                    check(!AppleIO.fm.fileExistsAtPath(target)) { "sync_file_exists" }
                    val temporary = "$root/.syncthing.flashnas-${uuid()}.tmp"
                    val fd = open(temporary, O_CREAT or O_EXCL or O_WRONLY, 384)
                    check(fd >= 0) { "sync_storage_unavailable" }
                    platform.posix.close(fd)
                    try {
                        val input = AppleIO.openRead(from)
                        try {
                            val output = NSFileHandle.fileHandleForWritingAtPath(temporary) ?: error("sync_storage_unavailable")
                            try {
                                while (true) {
                                    context.ensureActive()
                                    val bytes = AppleIO.read(input, 65_536)
                                    if (bytes.isEmpty()) break
                                    AppleIO.write(output, bytes)
                                }
                                AppleIO.sync(output)
                            } finally { AppleIO.close(output) }
                        } finally { AppleIO.close(input) }
                        context.ensureActive()
                        // moveItem refuses existing targets; no delete/overwrite fallback.
                        check(AppleIO.fm.moveItemAtPath(temporary, target, null)) { "sync_copy_failed" }
                        true
                    } finally { if (AppleIO.fm.fileExistsAtPath(temporary)) AppleIO.fm.removeItemAtPath(temporary, null) }
                }
            }
            (result ?: error("sync_storage_permission_required")).getOrThrow()
        }.also { checkCurrent() }
    }
}
