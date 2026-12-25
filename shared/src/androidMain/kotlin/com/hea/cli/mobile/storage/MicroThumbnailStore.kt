package com.hea.cli.mobile.storage

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.mobile.client.MicroThumbnailKey
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.zip.CRC32

/**
 * Account-private, disposable pixel data. Two generations bound both disk use and the resident index.
 * The caller serializes access with bucket cleanup. No descriptor survives a batch or a rotation.
 */
internal class MicroThumbnailStore(
    directory: File, private val scope: AccountScope,
    // A single surviving segment covers two unfolded screens even at 4 B/px.
    private val segmentBytes: Long = 32L * 1024 * 1024,
) {
    internal class Digest(val bytes: ByteArray) {
        init { require(bytes.size == HASH_BYTES) }
        companion object {
            private val sha = ThreadLocal.withInitial { MessageDigest.getInstance("SHA-256") }
            fun of(value: String) = Digest(sha.get()!!.digest(value.toByteArray()))
        }
        override fun equals(other: Any?) = other is Digest && bytes.contentEquals(other.bytes)
        override fun hashCode() = bytes.contentHashCode()
    }
    private class Entry(val path: Digest, val parents: ByteArray, val offset: Long, val length: Int, val check: Int) {
        val payloadOffset get() = offset + ENTRY + parents.size
        val end get() = payloadOffset + length
        fun belongsTo(roots: Set<Digest>): Boolean {
            if (path in roots || parents.isEmpty()) return true
            for (index in parents.indices step HASH_BYTES) {
                if (Digest(parents.copyOfRange(index, index + HASH_BYTES)) in roots) return true
            }
            return false
        }
    }
    private class Segment(val file: File) {
        val index = HashMap<Digest, Entry>()
        var sequence = 0L
        var end = HEADER.toLong()
        var pixelBytes = 0L
        var length = -1L
        var modified = -1L
        fun reset() {
            index.clear()
            sequence = 0
            end = HEADER.toLong()
            pixelBytes = 0
            length = -1
        }
        fun observe() {
            length = file.length()
            modified = file.lastModified()
        }
    }
    private val segments = Array(2) { Segment(File(directory, "micro-v1-$it.bin")) }
    private fun digest(value: String) = Digest.of(value)
    // Hash complete path components. /photos/1 and /photos/10 share only /photos.
    private fun parents(path: String): ByteArray {
        val result = java.io.ByteArrayOutputStream()
        result.write(digest("/").bytes)
        path.forEachIndexed { index, c ->
            if (index > 0 && c == '/') result.write(digest(path.substring(0, index)).bytes)
        }
        return result.toByteArray()
    }
    private fun checksum(key: Digest, path: Digest, parents: ByteArray, bytes: ByteArray) = CRC32().run {
        update(key.bytes); update(path.bytes); update(parents); update(bytes); value.toInt()
    }
    private fun load(segment: Segment): Unit = with(segment) {
        if (length == file.length() && modified == file.lastModified()) return@with
        reset()
        if (file.isFile && file.length() in HEADER.toLong()..segmentBytes) {
            // Scan headers once per segment. The payload stays on disk until requested.
            val size = file.length()
            DataInputStream(file.inputStream().buffered(64 * 1024)).use { input ->
                val header = ByteArray(ENTRY)
                if (input.readInt() != MAGIC) return@use
                val serial = input.readLong()
                if (serial !in 1 until Long.MAX_VALUE) return@use
                sequence = serial
                while (end + ENTRY <= size && index.size < MAX_ENTRIES) {
                    input.readFully(header)
                    val fields = ByteBuffer.wrap(header)
                    val sizes = fields.int
                    val n = sizes and 0xffff
                    val ancestry = sizes ushr 16
                    if (n !in 1..MAX_PAYLOAD || ancestry % HASH_BYTES != 0 || end + ENTRY + ancestry + n > size) break
                    val key = Digest(ByteArray(HASH_BYTES).also { fields.get(it) })
                    val path = Digest(ByteArray(HASH_BYTES).also { fields.get(it) })
                    val parents = ByteArray(ancestry).also { input.readFully(it) }
                    if (input.skipBytes(n) != n) break
                    if (key.bytes.any { it != 0.toByte() }) {
                        index[key] = Entry(path, parents, end, n, fields.int)
                    }
                    if (n >= OPAQUE_PIXELS) pixelBytes += n
                    end += ENTRY + ancestry + n
                }
            }
        }
        observe()
    }

    fun read(keys: List<MicroThumbnailKey>): Map<MicroThumbnailKey, ByteArray> {
        val requested = keys.mapNotNull { key -> key.identity(scope)?.let { digest(it) to key } }.toMap()
        return readIds(requested.keys).mapKeys { requested.getValue(it.key) }
    }

    fun readIds(ids: Collection<Digest>): Map<Digest, ByteArray> = safe(emptyMap()) {
        val pending = ids.toMutableSet()
        if (pending.isEmpty()) return@safe emptyMap()
        segments.forEach(::load)
        val found = mutableMapOf<Digest, ByteArray>()
        for (segment in segments.sortedByDescending { it.sequence }) {
            val matches = pending.mapNotNull { id -> segment.index[id]?.let { id to it } }.sortedBy { it.second.offset }
            if (matches.isEmpty()) continue
            RandomAccessFile(segment.file, "r").use { input ->
                // Read nearby records in one bounded range. Sparse requests never pull in a whole segment.
                var i = 0
                while (i < matches.size) {
                    val first = matches[i].second.payloadOffset
                    var end = matches[i].second.end
                    var next = i + 1
                    while (next < matches.size) {
                        val following = matches[next].second
                        if (following.payloadOffset - end > 2048 || following.end - first > 128 * 1024) break
                        end = following.end
                        next++
                    }
                    input.seek(first)
                    val range = ByteArray((end - first).toInt()).also { input.readFully(it) }
                    while (i < next) {
                        val (id, entry) = matches[i++]
                        val from = (entry.payloadOffset - first).toInt()
                        val data = if (entry.length == range.size) range else range.copyOfRange(from, from + entry.length)
                        pending.remove(id)
                        if (checksum(id, entry.path, entry.parents, data) == entry.check) found[id] = data
                        else segment.index.remove(id)
                    }
                }
            }
        }
        found
    }

    // A saturated writer may skip encoding a few opaque tiles. Count large payloads
    // (including earlier raw tiles and alpha) even after reopening or erasing a record:
    // only a rotation recovers those bytes. Keep at least 7/8 free of this fast path.
    fun rawAllowance(): Int = safe(0) {
        segments.forEach(::load)
        val used = segments.maxBy { it.sequence }.pixelBytes
        ((segmentBytes / 8 - used).coerceAtLeast(0) / OPAQUE_PIXELS).toInt()
    }

    fun write(key: MicroThumbnailKey, bytes: ByteArray) = writeBatch(listOf(key to bytes)) == 1

    /** Caller owns the account cache lock. Reuse the append handle, including across duplicates. */
    fun writeBatch(entries: List<Pair<MicroThumbnailKey, ByteArray>>): Int = safe(0) {
        if (entries.isEmpty()) return@safe 0
        segments.forEach(::load)
        var current: Segment? = null
        var file: RandomAccessFile? = null
        var count = 0
        try {
            for ((key, bytes) in entries) {
                val id = key.identity(scope)?.let(::digest) ?: continue
                if (bytes.size !in 1..MAX_PAYLOAD || key.path.count { it == '/' } >= 0xffff / HASH_BYTES) continue
                val parents = parents(key.path)
                val length = ENTRY + parents.size + bytes.size
                if (HEADER + length > segmentBytes) continue
                val newest = segments.maxBy { it.sequence }
                val rotate = newest.sequence == 0L || newest.end + length > segmentBytes || newest.index.size >= MAX_ENTRIES
                val target = if (rotate) segments.minBy { it.sequence } else newest
                if (target !== current) {
                    file?.close()
                    current?.observe()
                    target.file.parentFile?.mkdirs()
                    file = RandomAccessFile(target.file, "rw")
                    current = target
                    if (rotate) {
                        val serial = newest.sequence + 1
                        target.reset()
                        file.setLength(0)
                        file.writeInt(MAGIC)
                        file.writeLong(serial)
                        target.sequence = serial
                    }
                    // A prior interrupted append is not part of the index.
                    if (file.length() != target.end) file.setLength(target.end)
                }
                val output = checkNotNull(file)
                val path = digest(key.path)
                val crc = checksum(id, path, parents, bytes)
                val record = ByteBuffer.allocate(length).putInt((parents.size shl 16) or bytes.size).put(id.bytes)
                    .put(path.bytes).putInt(crc).put(parents).put(bytes).array()
                output.seek(target.end)
                output.write(record)
                // A second crop must not resurrect an erased copy after restart.
                target.index[id]?.let { previous -> output.erase(previous) }
                target.index[id] = Entry(path, parents, target.end, bytes.size, crc)
                if (bytes.size >= OPAQUE_PIXELS) target.pixelBytes += bytes.size
                target.end += record.size
                count++
            }
        } finally {
            file?.close()
            current?.observe()
        }
        count
    }

    /** A deleted preview cannot reappear from either generation, even after process restart. */
    fun remove(path: String): Boolean {
        val exact = digest(path)
        return eraseMatching { it.path == exact }
    }

    fun removeSubtrees(paths: Collection<String>): Boolean {
        if (paths.isEmpty()) return true
        val roots = paths.mapTo(hashSetOf()) { digest(it.trimEnd('/').ifEmpty { "/" }) }
        return eraseMatching { it.belongsTo(roots) }
    }

    private fun RandomAccessFile.erase(entry: Entry) {
        seek(entry.offset + Int.SIZE_BYTES)
        write(ByteArray((entry.end - filePointer).toInt()))
    }

    private fun eraseMatching(matches: (Entry) -> Boolean): Boolean = safe(false) {
        for (segment in segments) {
            load(segment)
            val records = segment.index.filterValues(matches)
            if (records.isEmpty()) continue
            RandomAccessFile(segment.file, "rw").use { out ->
                for ((id, entry) in records) {
                    out.erase(entry)
                    segment.index.remove(id)
                }
                segment.observe()
            }
        }
        true
    }

    fun clear() {
        for (segment in segments) {
            segment.reset()
            segment.file.delete()
        }
    }
    private inline fun <T> safe(miss: T, action: () -> T): T = try { action() }
        catch (_: IOException) { segments.forEach { it.reset() }; miss }
        catch (_: SecurityException) { segments.forEach { it.reset() }; miss }

    private companion object {
        const val MAGIC = 0x46544d31 // FTM1
        const val HEADER = 12
        const val HASH_BYTES = 32
        const val ENTRY = 4 + HASH_BYTES * 2 + 4
        const val OPAQUE_PIXELS = 2 + MicroThumbnailKey.EDGE * MicroThumbnailKey.EDGE * 2
        const val MAX_PAYLOAD = 2 + MicroThumbnailKey.EDGE * MicroThumbnailKey.EDGE * 4
        // The byte limit is unchanged. An opaque 40px block takes 802 bytes plus the record header.
        const val MAX_ENTRIES = 32 * 1024
    }
}
