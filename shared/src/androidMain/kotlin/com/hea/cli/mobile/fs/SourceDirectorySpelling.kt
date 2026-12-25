package com.hea.cli.mobile.fs

import com.hea.cli.mobile.backup.androidBackupDirectory
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.util.concurrent.CancellationException

/** One bounded media query owns this cache. Never persist aliases across scans. */
internal class SourceDirectorySpelling(private val checkRead: () -> Unit = {}) {
    private data class Stamp(val identity: Any, val modified: FileTime, val created: FileTime)
    private data class Entry(val parent: Stamp, val name: String, val identity: Any)
    private val entries = object : LinkedHashMap<Pair<Path, String>, Entry>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<Path, String>, Entry>?) = size > 128
    }

    fun resolve(root: File, volume: String, relative: String): List<String> {
        val segments = androidBackupDirectory(volume, relative)
        var parent = root.toPath()
        directory(parent)
        return segments.map { requestedName ->
            checkCancellation()
            val before = stamp(directory(parent))
            val requested = parent.resolve(requestedName)
            val identity = identity(directory(requested))
            val key = parent to requestedName
            val cached = entries[key]?.takeIf {
                it.parent == before && it.identity == identity &&
                    identity(directory(parent.resolve(it.name))) == identity
            }
            val actualName = cached?.name ?: findName(parent, requestedName, identity)
            // Do not publish a result from an enumeration invalidated by a rename/remount.
            if (stamp(directory(parent)) != before || identity(directory(requested)) != identity ||
                identity(directory(parent.resolve(actualName))) != identity) {
                entries.remove(key)
                throw IOException("media_directory_changed")
            }
            entries[key] = Entry(before, actualName, identity)
            parent = parent.resolve(actualName)
            actualName
        }
    }

    private fun findName(parent: Path, requested: String, expected: Any): String {
        var found: String? = null
        Files.newDirectoryStream(parent).use { children ->
            for (child in children) {
                checkCancellation()
                val name = child.fileName.toString()
                // Exact spelling remains distinct on case-sensitive volumes. For aliases,
                // compare filesystem identities, not Unicode/locale case-fold guesses.
                if (name == requested) {
                    if (identity(directory(child)) != expected) throw IOException("media_directory_changed")
                    return name
                }
                val attributes = try {
                    Files.readAttributes(child, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                } catch (_: IOException) { continue }
                catch (_: SecurityException) { continue }
                if (!attributes.isDirectory || attributes.isSymbolicLink || attributes.fileKey() != expected) continue
                if (found != null) throw IOException("media_directory_ambiguous")
                found = name
            }
        }
        return found ?: throw IOException("media_directory_not_visible")
    }

    private fun directory(path: Path): BasicFileAttributes =
        Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS).also {
            if (!it.isDirectory || it.isSymbolicLink) throw IOException("media_directory_unavailable")
        }

    private fun identity(attributes: BasicFileAttributes): Any =
        attributes.fileKey() ?: throw IOException("media_directory_identity_unavailable")

    private fun stamp(attributes: BasicFileAttributes) = Stamp(identity(attributes), attributes.lastModifiedTime(), attributes.creationTime())

    private fun checkCancellation() {
        checkRead()
        if (Thread.currentThread().isInterrupted) throw CancellationException("media directory read interrupted")
    }
}
