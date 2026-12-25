@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hea.cli.mobile.client

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.NativeSQLiteDriver
import com.hea.cli.common.scope.AccountScope
import kotlinx.cinterop.*
import kotlinx.coroutines.CancellationException
import platform.CoreGraphics.*
import platform.UIKit.UIImage

/** Account-local derivative of an authorized thumbnail. All file access is under the same
 * account lock as preview invalidation and reviewed cleanup. No open handle between batches. */
internal class AppleMicroTiles(private val root: String, private val scope: AccountScope) {
    private val path = "$root/$FILE"
    fun id(key: MicroThumbnailKey) = key.identity(scope)?.let { sha256(it.encodeToByteArray()) }

    private fun digest(path: String) = sha256(path.encodeToByteArray())
    private fun ancestors(path: String) = buildString {
        append('|').append(digest("/")).append('|')
        path.forEachIndexed { index, c ->
            if (index > 0 && c == '/') append(digest(path.substring(0, index))).append('|')
        }
    }

    private fun SQLiteConnection.runSql(sql: String) = prepare(sql).use { it.step() }

    private inline fun <T> cached(miss: T, action: () -> T): T = try {
        action()
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: Exception) {
        // A busy disk or failed append must not discard other valid rows.
        miss
    }

    fun read(keys: List<MicroThumbnailKey>): Map<MicroThumbnailKey, ByteArray> = cached(emptyMap()) {
        if (keys.isEmpty() || !AppleIO.regular(path)) return@cached emptyMap()
        val lookup = keys.mapNotNull { key -> id(key)?.let { it to key } }.toMap()
        val hits = mutableMapOf<MicroThumbnailKey, ByteArray>()
        NativeSQLiteDriver().open(path, flags = 1).use { db ->
            for (batch in lookup.keys.chunked(192)) {
                val args = batch.joinToString(",") { "?" }
                db.prepare("SELECT id,pixels,checksum FROM tiles WHERE id IN ($args)").use { rows ->
                    batch.forEachIndexed { i, hash -> rows.bindText(i + 1, hash) }
                    while (rows.step()) {
                        val hash = rows.getText(0)
                        val key = lookup[hash] ?: continue
                        val bytes = rows.getBlob(1)
                        if (bytes.size == BYTES && rows.getText(2) == checksum(hash, bytes)) hits[key] = bytes
                    }
                }
            }
        }
        hits
    }

    fun write(key: MicroThumbnailKey, bytes: ByteArray) = cached(Unit) {
        val hash = id(key) ?: return@cached
        if (bytes.size != BYTES) return@cached
        NativeSQLiteDriver().open(path).use { db ->
            // 8 KiB pages hold one square; leave room for keys and indexes within 64 MiB.
            db.runSql("PRAGMA page_size=8192")
            db.runSql("PRAGMA max_page_count=8192")
            db.runSql("PRAGMA journal_mode=MEMORY")
            db.runSql("CREATE TABLE IF NOT EXISTS tiles (seq INTEGER PRIMARY KEY, id TEXT UNIQUE, pathHash TEXT, parents TEXT, pixels BLOB, checksum TEXT)")
            db.runSql("CREATE INDEX IF NOT EXISTS tile_path ON tiles(pathHash)")
            db.runSql("BEGIN")
            db.prepare("INSERT OR REPLACE INTO tiles(id,pathHash,parents,pixels,checksum) VALUES(?,?,?,?,?)").use { row ->
                row.bindText(1, hash)
                row.bindText(2, digest(key.path))
                row.bindText(3, ancestors(key.path))
                row.bindBlob(4, bytes)
                row.bindText(5, checksum(hash, bytes))
                row.step()
            }
            // Bound the count without scanning the table on each insert.
            db.runSql("DELETE FROM tiles WHERE seq <= last_insert_rowid()-6144")
            db.runSql("COMMIT")
        }
    }

    fun remove(target: String, subtree: Boolean = false) {
        if (!AppleIO.regular(path)) return
        val hash = digest(target.trimEnd('/').ifEmpty { "/" })
        NativeSQLiteDriver().open(path).use { db ->
            db.runSql("PRAGMA journal_mode=MEMORY")
            db.runSql("PRAGMA secure_delete=ON")
            val suffix = if (subtree) " OR instr(parents, ?) > 0" else ""
            db.prepare("DELETE FROM tiles WHERE pathHash=?$suffix").use { row ->
                row.bindText(1, hash)
                if (subtree) row.bindText(2, "|$hash|")
                row.step()
            }
        }
    }

    private fun checksum(hash: String, bytes: ByteArray) = sha256(hash.encodeToByteArray() + bytes)

    companion object {
        const val FILE = "micro-square-v1.sqlite"
        private const val EDGE = MicroThumbnailKey.EDGE
        private const val BYTES = EDGE * EDGE * 4

        // Let Core Graphics own the buffer so a restored UIImage never points into unpinned Kotlin memory.
        private inline fun <T> bitmap(block: (CGContextRef) -> T?): T? {
            val space = CGColorSpaceCreateDeviceRGB() ?: return null
            try {
                val context = CGBitmapContextCreate(null, EDGE.toULong(), EDGE.toULong(), 8uL,
                    (EDGE * 4).toULong(), space, CGImageAlphaInfo.kCGImageAlphaPremultipliedLast.value) ?: return null
                try { return block(context) } finally { CGContextRelease(context) }
            } finally { CGColorSpaceRelease(space) }
        }

        fun crop(image: UIImage): ByteArray? = bitmap { context ->
            val cg = image.CGImage ?: return@bitmap null
            val w = CGImageGetWidth(cg).toDouble()
            val h = CGImageGetHeight(cg).toDouble()
            if (minOf(w, h) <= 0) return@bitmap null
            val scale = EDGE / minOf(w, h)
            CGContextSetBlendMode(context, CGBlendMode.kCGBlendModeCopy)
            CGContextDrawImage(context, CGRectMake((EDGE - w * scale) / 2, (EDGE - h * scale) / 2,
                w * scale, h * scale), cg)
            CGBitmapContextGetData(context)?.reinterpret<ByteVar>()?.readBytes(BYTES)
        }

        fun image(bytes: ByteArray): UIImage? = bitmap { context ->
            if (bytes.size != BYTES) return@bitmap null
            val data = CGBitmapContextGetData(context) ?: return@bitmap null
            bytes.usePinned { platform.posix.memcpy(data, it.addressOf(0), BYTES.toULong()) }
            val cg = CGBitmapContextCreateImage(context) ?: return@bitmap null
            try { UIImage.imageWithCGImage(cg) } finally { CGImageRelease(cg) }
        }
    }
}
