package com.hea.cli

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.fs.AccessPath
import com.hea.cli.fs.FsNode
import com.hea.cli.fs.FsNodeKind
import com.hea.cli.mobile.client.MicroThumbnailKey
import com.hea.cli.mobile.storage.MicroThumbnailStore
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import kotlin.test.*

class MicroThumbnailStoreTest {
    private val scope = AccountScope(ServerIdentity("device-a"), "user-a")
    private val photo = FsNode("id1", null, "a.jpg", AccessPath("/sp_public/a.jpg"), FsNodeKind.FILE,
        sizeBytes = 100, modifiedAt = "77", revision = "v1")
    private val key = MicroThumbnailKey.from(photo)
    private val pixel = ByteArray(3202) { (it % 251).toByte() }
    private fun temp(block: (File) -> Unit) {
        val path = Files.createTempDirectory("micro-thumbnail-").toFile()
        try { block(path) } finally { path.deleteRecursively() }
    }

    @Test fun rawWriterCountsOldPayloadsAfterReopenEraseAndRotation() = temp { dir ->
        val bytes = 8L * pixel.size * 2
        fun open() = MicroThumbnailStore(dir, scope, bytes)
        val store = open()
        assertEquals(2, store.rawAllowance())
        assertTrue(store.write(key, pixel))
        assertEquals(1, open().rawAllowance())
        assertTrue(store.remove(key.path))
        assertEquals(1, open().rawAllowance())
        // The on-disk alpha payload is larger than one opaque slot.
        assertTrue(store.write(key.copy(id = "alpha"), ByteArray(6402)))
        assertEquals(0, open().rawAllowance())
        val compact = ByteArray(802)
        for (i in 0..50) assertTrue(store.write(key.copy(id = "texture-$i"), compact))
        assertEquals(2, open().rawAllowance())
        assertContentEquals(compact, open().read(listOf(key.copy(id = "texture-50"))).values.single())
        assertTrue(dir.listFiles()!!.all { it.length() <= bytes })
    }

    @Test fun retainedDenseRowsFitAfterPressureWritesAndReopen() = temp { dir ->
        val store = MicroThumbnailStore(dir, scope)
        val compact = ByteArray(802) { (it % 233).toByte() }
        val keys = (0 until 50_000).map { key.copy(id = "photo-$it", path = "/a/b/c/d/$it.jpg") }
        var rawCount = 0
        for (row in keys.chunked(12)) {
            val allowance = store.rawAllowance()
            assertEquals(row.size, store.writeBatch(row.mapIndexed { i, photo ->
                photo to if (i < allowance) { rawCount++; pixel } else compact
            }))
        }
        assertTrue(rawCount in 1..(2 * 4 * 1024 * 1024 / pixel.size))
        val reopened = MicroThumbnailStore(dir, scope)
        for (row in keys.asReversed().chunked(49)) {
            val hits = reopened.read(row)
            assertEquals(row.size, hits.size)
            row.forEach { item ->
                val payload = hits.getValue(item)
                assertTrue(payload.contentEquals(pixel) || payload.contentEquals(compact))
            }
        }
        assertTrue(dir.listFiles()!!.sumOf { it.length() } <= 64L * 1024 * 1024)
    }

    @Test fun membershipDoesNotChangeIdentityButAccountOrSourceChangesDo() = temp { dir ->
        val store = MicroThumbnailStore(dir, scope)
        assertTrue(store.write(key, pixel))
        val same = MicroThumbnailKey.from(photo.copy(path = AccessPath(photo.path.value + "/"), favorite = true))
        assertEquals(key, same)
        assertContentEquals(pixel, MicroThumbnailStore(dir, scope).read(listOf(same))[same])
        val other = listOf(key.copy(id = "2"), key.copy(size = 3333), key.copy(revision = "v2"),
            key.copy(path = "/other/path"), key.copy(modified = "78"))
        assertTrue(store.read(other).isEmpty())
        assertFalse(store.write(key.copy(modified = null, revision = null), pixel))
        assertTrue(MicroThumbnailStore(dir, scope.copy(userId = "user-b")).read(listOf(key)).isEmpty())
        assertTrue(MicroThumbnailStore(dir, scope.copy(server = ServerIdentity("device-b"))).read(listOf(key)).isEmpty())
        assertFalse(dir.listFiles()!!.single().readBytes().decodeToString().contains(photo.path.value))
    }

    @Test fun unfoldedYearRoundTripAfterMemoryEviction() = temp { dir ->
        val store = MicroThumbnailStore(dir, scope)
        val keys = (0 until 2 * 49 * 43).map { key.copy(id = "$it", path = "/album/$it") }
        for ((rank, identity) in keys.withIndex()) {
            pixel[10] = (rank % 251).toByte()
            assertTrue(store.write(identity, pixel))
        }
        val reopened = MicroThumbnailStore(dir, scope)
        for (row in keys.chunked(49).asReversed()) {
            val hits = reopened.read(row)
            assertEquals(49, hits.size)
            for (item in row) assertEquals((item.id.toInt() % 251).toByte(), hits.getValue(item)[10])
        }
    }

    @Test fun twoScreensSurviveRotationWithAlphaAndLongPaths() = temp { dir ->
        val store = MicroThumbnailStore(dir, scope)
        val pixels = ByteArray(6402)
        // Exceed both 32 MiB segments by byte size, independent of the entry limit.
        val keys = (0 until 10_700).map { key.copy(id = "$it", path = "/album/photos/2026/12/23/$it") }
        for ((rank, identity) in keys.withIndex()) {
            pixels[10] = (rank % 251).toByte()
            assertTrue(store.write(identity, pixels))
        }
        val reopened = MicroThumbnailStore(dir, scope)
        assertTrue(reopened.read(keys.take(192)).isEmpty())
        val recent = keys.takeLast(2 * 49 * 43).reversed()
        val hits = recent.chunked(192).flatMap { reopened.read(it).entries }
        assertEquals(recent.size, hits.size)
        for ((identity, bytes) in hits) assertEquals((identity.id.toInt() % 251).toByte(), bytes[10])
        assertTrue(dir.listFiles()!!.sumOf { it.length() } <= 64L * 1024 * 1024)
    }

    @Test fun thousandTilesReopenInRowBatchesAndClearWithoutOpeningAnOldHandle() = temp { dir ->
        val store = MicroThumbnailStore(dir, scope)
        val keys = (1..1331).map { key.copy(id = it.toString(), path = "/$it") }
        for ((i, k) in keys.withIndex()) {
            pixel[10] = (i % 251).toByte()
            assertTrue(store.write(k, pixel))
        }
        val reopen = MicroThumbnailStore(dir, scope)
        var index = 0
        for (row in keys.chunked(31)) {
            val result = reopen.read(row.reversed())
            assertEquals(row.size, result.size)
            for (k in row) assertEquals((index++ % 251).toByte(), result.getValue(k)[10])
        }
        assertEquals(1331, index)
        assertTrue(store.remove(keys[10].path))
        assertFalse(reopen.read(keys).containsKey(keys[10]))
        assertEquals(1330, MicroThumbnailStore(dir, scope).read(keys).size)
        dir.listFiles()!!.forEach { assertTrue(it.delete()) }
        assertTrue(reopen.read(keys).isEmpty())
        assertTrue(reopen.write(key, pixel))
        reopen.clear()
        assertTrue(MicroThumbnailStore(dir, scope).read(listOf(key)).isEmpty())
    }

    @Test fun twoSegmentsRotateAndPreviewRemovalCannotResurrectOlderVersions() = temp { dir ->
        val size = 6650L
        val store = MicroThumbnailStore(dir, scope, size)
        val keys = (0..4).map { key.copy(id = it.toString(), path = "/$it") }
        for (k in keys.take(4)) assertTrue(store.write(k, pixel))
        assertEquals(4, store.read(keys).size)
        assertTrue(store.write(keys.last(), pixel))
        assertEquals(keys.drop(2).toSet(), MicroThumbnailStore(dir, scope, size).read(keys).keys)
        assertEquals(2, dir.listFiles()!!.size)
        assertTrue(dir.listFiles()!!.sumOf { it.length() } <= 2 * size)
        assertTrue(store.write(keys[2].copy(revision = "other"), pixel))
        assertTrue(store.remove(keys[2].path))
        val reopened = MicroThumbnailStore(dir, scope, size)
        assertEquals(setOf(keys[3], keys[4]), reopened.read(keys + keys[2].copy(revision = "other")).keys)
    }

    @Test fun fileAndSubtreeInvalidationKeepSimilarSiblingsAcrossBothSegments() = temp { dir ->
        val size = 10_400L
        val store = MicroThumbnailStore(dir, scope, size)
        val one = key.copy(path = "/family/1/a.jpg")
        val old = one.copy(revision = "old")
        val child = key.copy(path = "/family/1/trips/b.jpg")
        val sibling = key.copy(path = "/family/10/a.jpg")
        val nested = key.copy(path = "/family/1/trips/2026/c.jpg")
        val other = key.copy(path = "/other/a.jpg")
        val keys = listOf(old, child, sibling, one, nested, other)
        for (k in keys) assertTrue(store.write(k, pixel))
        assertEquals(2, dir.listFiles()!!.size)
        assertEquals(keys.toSet(), store.read(keys).keys)
        assertFalse(dir.listFiles()!!.any { it.readBytes().decodeToString().contains("family") })
        fun reopen() = MicroThumbnailStore(dir, scope, size)
        assertTrue(reopen().removeSubtrees(listOf(one.path)))
        assertEquals(setOf(child, sibling, nested, other), reopen().read(keys).keys)
        assertTrue(reopen().removeSubtrees(listOf("/family/1/", "/missing")))
        assertEquals(setOf(sibling, other), reopen().read(keys).keys)
        assertTrue(reopen().removeSubtrees(listOf("/")))
        assertTrue(reopen().read(keys).isEmpty())
    }

    @Test fun overwritingThenRemovingDoesNotRevealAnOlderDuplicateAfterRestart() = temp { dir ->
        val store = MicroThumbnailStore(dir, scope)
        assertTrue(store.write(key, pixel))
        assertTrue(store.write(key, pixel.reversedArray()))
        assertContentEquals(pixel.reversedArray(), MicroThumbnailStore(dir, scope).read(listOf(key))[key])
        assertTrue(store.remove(key.path))
        assertTrue(MicroThumbnailStore(dir, scope).read(listOf(key)).isEmpty())
    }

    @Test fun corruptAndInterruptedRecordsMissWithoutLosingEarlierCompleteTiles() = temp { dir ->
        val next = key.copy(id = "b", path = "/b")
        val store = MicroThumbnailStore(dir, scope)
        assertTrue(store.write(key, pixel))
        assertTrue(store.write(next, pixel))
        val file = dir.listFiles()!!.single()
        RandomAccessFile(file, "rw").use { it.seek(it.length() - 1); it.write(7) }
        val reopened = MicroThumbnailStore(dir, scope)
        assertEquals(setOf(key), reopened.read(listOf(key, next)).keys)
        RandomAccessFile(file, "rw").use { it.setLength(it.length() - 25) }
        assertEquals(setOf(key), reopened.read(listOf(key, next)).keys)
        assertTrue(reopened.write(next, pixel))
        assertEquals(2, MicroThumbnailStore(dir, scope).read(listOf(key, next)).size)
        RandomAccessFile(file, "rw").use { it.writeInt(0) }
        assertTrue(MicroThumbnailStore(dir, scope).read(listOf(key)).isEmpty())
    }

    @Test fun unavailableStorageAndOversizeNeverBreakTheReadPath() = temp { dir ->
        val unavailable = File(dir, "full").apply { writeText("occupied") }
        val store = MicroThumbnailStore(unavailable, scope)
        assertFalse(store.write(key, pixel))
        assertTrue(store.read(listOf(key)).isEmpty())
        assertFalse(MicroThumbnailStore(dir, scope, 100).write(key, pixel))
        assertFalse(MicroThumbnailStore(dir, scope).write(key, ByteArray(10_000)))
        assertEquals("occupied", unavailable.readText())
    }

    @Test fun batchedRotationAndPartialCorruptionPreserveTheOtherTiles() = temp { dir ->
        val store = MicroThumbnailStore(dir, scope, 3600L)
        val tiles = (0..8).map { key.copy(id = it.toString(), path = "/f/$it") }
        val invalid = key.copy(revision = null, modified = null)
        fun bytes(id: Int) = ByteArray(802) { id.toByte() }
        assertEquals(9, store.writeBatch(tiles.mapIndexed { index, k -> k to bytes(index) } +
            listOf(invalid to bytes(0), key to ByteArray(0))))
        val reopen = MicroThumbnailStore(dir, scope, 3600L)
        val expected = tiles.takeLast(6)
        val hits = reopen.read(tiles.reversed())
        assertEquals(expected.toSet(), hits.keys)
        expected.forEach { assertContentEquals(bytes(it.id.toInt()), hits[it]) }
        val latest = dir.listFiles()!!.maxBy { file ->
            RandomAccessFile(file, "r").use { it.seek(4); it.readLong() }
        }
        RandomAccessFile(latest, "rw").use { it.seek(it.length() - 1); it.write(0x7f) }
        val recovered = MicroThumbnailStore(dir, scope, 3600L)
        assertEquals(expected.dropLast(1).toSet(), recovered.read(tiles).keys)
        assertEquals(1, recovered.writeBatch(listOf(tiles.last() to bytes(8))))
        assertTrue(recovered.removeSubtrees(listOf("/f")))
        assertTrue(MicroThumbnailStore(dir, scope, 3600L).read(tiles).isEmpty())
    }

    @Test fun digestLookupPreservesTenantAndVersionAcrossLargeBatches() = temp { dir ->
        val tiles = (0..409).map { key.copy(id = it.toString(), path = "/f/$it") }
        val store = MicroThumbnailStore(dir, scope)
        assertEquals(tiles.size, store.writeBatch(tiles.mapIndexed { i, k -> k to ByteArray(802) { (i % 251).toByte() } }))
        val reopen = MicroThumbnailStore(dir, scope)
        fun digest(k: MicroThumbnailKey, owner: AccountScope = scope) =
            MicroThumbnailStore.Digest.of(checkNotNull(k.identity(owner)))
        val ids = tiles.reversed().map { digest(it) }
        val misses = listOf(digest(tiles[0].copy(revision = "changed")), digest(tiles[0], scope.copy(userId = "other")))
        val hits = reopen.readIds(ids + ids.take(15) + misses)
        assertEquals(ids.toSet(), hits.keys)
        tiles.forEachIndexed { i, k -> assertEquals((i % 251).toByte(), hits.getValue(digest(k))[0]) }
        assertTrue(reopen.remove(tiles[5].path))
        assertFalse(reopen.readIds(ids).containsKey(digest(tiles[5])))
        reopen.clear()
        assertTrue(reopen.readIds(ids).isEmpty())
    }
}
