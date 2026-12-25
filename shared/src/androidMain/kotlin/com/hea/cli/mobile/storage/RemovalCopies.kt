package com.hea.cli.mobile.storage

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.mobile.client.LocalOriginal
import com.hea.cli.mobile.client.LocalOriginalKind
import com.hea.cli.mobile.miniapp.AndroidSyncLocations
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.security.MessageDigest

/** The app may remove an original only after an independently readable copy
 * was checked, including another comparison at final removal. No persistent grant. */
internal class RemovalCopies(private val openPublic: (String) -> InputStream) {
    private data class Proof(val uri: String, val digest: ByteArray)
    private val copies = mutableMapOf<Pair<AccountScope, String>, Proof>()

    private suspend fun fingerprint(stream: InputStream, expected: Long): ByteArray = stream.use {
        val hash = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        var count = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val size = it.read(buffer)
            if (size < 0) break
            count += size
            check(size > 0 && count <= expected)
            hash.update(buffer, 0, size)
        }
        check(count == expected)
        hash.digest()
    }

    suspend fun verify(scope: AccountScope, original: LocalOriginal, file: File, destination: String? = null): String? {
        val key = scope to original.id
        val known = copies[key]
        val uri = destination ?: known?.uri ?: return null
        return try {
            check(file.canonicalFile == file.absoluteFile && file.isFile)
            val source = fingerprint(file.inputStream(), original.size)
            check(destination != null || source.contentEquals(known?.digest))
            check(source.contentEquals(fingerprint(openPublic(uri), original.size)))
            check(file.length() == original.size && file.lastModified() == original.modified)
            copies[key] = Proof(uri, source)
            uri
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { null }
    }

    fun clear(scope: AccountScope) { copies.keys.removeAll { it.first == scope } }
}

/** A link in any parent is as unsafe as a link in the leaf itself. */
internal fun localFilesUnder(root: File, folder: File, kind: LocalOriginalKind, checkActive: () -> Unit = {}): List<File> {
    require(folder.absoluteFile.toPath().normalize().startsWith(root.absoluteFile.toPath()))
    if (Files.notExists(folder.toPath(), NOFOLLOW_LINKS)) return emptyList()
    check(folder.canonicalFile == folder.absoluteFile && folder.isDirectory)
    val result = mutableListOf<File>()
    val dirs = ArrayDeque<File>()
    dirs.add(folder)
    while (dirs.isNotEmpty()) {
        val dir = dirs.removeLast()
        for (entry in checkNotNull(dir.listFiles())) {
            checkActive()
            check(!Files.isSymbolicLink(entry.toPath()))
            if (entry.isDirectory) dirs.add(entry) else {
                check(Files.isRegularFile(entry.toPath(), NOFOLLOW_LINKS))
                if (kind == LocalOriginalKind.SYNC && dir == File(folder, ".stfolder") &&
                    entry.name == "flashnas-root" && entry.length() == 36L &&
                    AndroidSyncLocations.uuid.matches(entry.readText(Charsets.US_ASCII))) continue
                result.add(entry)
            }
        }
    }
    return result
}
