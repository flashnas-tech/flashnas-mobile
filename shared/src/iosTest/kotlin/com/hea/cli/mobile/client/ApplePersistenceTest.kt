@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hea.cli.mobile.client

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.fs.*
import com.hea.cli.mobile.app.IosPlatformStorage
import com.hea.cli.mobile.app.IosPreferences
import com.hea.cli.mobile.app.ConsentState
import com.hea.cli.mobile.app.LegalDocument
import kotlinx.coroutines.test.runTest
import platform.Foundation.*
import kotlin.test.*

class ApplePersistenceTest {
    @Test fun localSquaresAreBatchedIsolatedAndInvalidatedByExactAncestor() {
        val scope = AccountScope(ServerIdentity("nas"), "member")
        val path = NSTemporaryDirectory() + "tiles-" + uuid()
        AppleIO.mkdir(path)
        try {
            val store = AppleMicroTiles(path, scope)
            val keys = (0..392).map { rank ->
                MicroThumbnailKey("/album/${if (rank < 192) "1" else "10"}/$rank.jpg", "$rank", 50, "1", null)
            }
            val pixels = ByteArray(40 * 40 * 4) { index -> if (index % 4 == 3) (-1).toByte() else 0 }
            for ((rank, key) in keys.withIndex()) {
                pixels[0] = rank.toByte()
                store.write(key, pixels)
            }
            val reopened = AppleMicroTiles(path, scope)
            val found = reopened.read(keys.reversed())
            assertEquals(keys.size, found.size)
            for ((rank, key) in keys.withIndex()) assertEquals(rank.toByte(), found.getValue(key)[0])
            assertContentEquals(pixels, AppleMicroTiles.crop(assertNotNull(AppleMicroTiles.image(pixels))))
            assertNull(AppleMicroTiles.image(ByteArray(2)))
            assertTrue(AppleMicroTiles(path, scope.copy(userId = "other")).read(keys).isEmpty())
            assertTrue(AppleMicroTiles(path, scope.copy(server = ServerIdentity("other"))).read(keys).isEmpty())
            assertTrue(reopened.read(listOf(keys.first().copy(modified = "2"), keys.last().copy(id = "b"))).isEmpty())
            reopened.remove("/album/1/", subtree = true)
            assertEquals(keys.drop(192).toSet(), reopened.read(keys).keys)
            reopened.remove(keys.last().path)
            assertEquals(keys.drop(192).dropLast(1).toSet(), store.read(keys).keys)
            assertFalse(NSData.dataWithContentsOfFile("$path/${AppleMicroTiles.FILE}")!!.bytesArray().decodeToString().contains("/album/"))
        } finally { AppleIO.remove(path) }
    }

    @Test fun nestedMetadataAndLargeIntegersRoundTrip() {
        val path = NSTemporaryDirectory() + "plist-regression-${uuid()}.plist"
        val name = "照片 🏠.jpg"
        AppleIO.writePlist(path, mapOf(
            "name" to name, "favorite" to true, "size" to 9_007_199_254_740_993L,
            "nodes" to listOf(mapOf("name" to name, "favorite" to false, "width" to 1280)),
        ))
        val saved = assertNotNull(AppleIO.readPlist(path), "Published plist must be readable")
        assertEquals(name, saved.text("name"))
        assertTrue(saved.bool("favorite"))
        assertEquals(9_007_199_254_740_993L, saved.long("size"))
        val child = ((saved["nodes"] as List<*>).single() as Map<*, *>)
        assertEquals(name, child.text("name"))
        assertFalse(child.bool("favorite"))
        assertEquals(1280L, child.long("width"))
    }

    @Test fun preferencesSurviveNewStorageInstance() {
        val namespace = "plist-regression-${uuid()}"
        val storage = IosPlatformStorage(namespace)
        val expected = IosPreferences("zh-Hans", true, 1792829848L)
        assertTrue(storage.writePreferences(expected))
        assertEquals(expected, IosPlatformStorage(namespace).readPreferences())
    }

    @Test fun consentTimestampsSurviveFoundationNumberBridging() {
        val namespace = "consent-regression-${uuid()}"
        val state = ConsentState("20261120-1", true)
        val expected = IosPreferences("zh-Hans", true, 2, state)
        assertTrue(IosPlatformStorage(namespace).writePreferences(expected))
        assertEquals(expected, IosPlatformStorage(namespace).readPreferences())
    }

    @Test fun directoryAndNativeContentSurviveReleaseAndReopen() = runTest {
        val durable = NSTemporaryDirectory() + "fs-regression-${uuid()}"
        val scope = AccountScope(ServerIdentity("regression-server"), "regression-user")
        val store = AppleFsStore(scope, durable)
        val path = AccessPath("/spaces/sp_regression/files/照片.jpg")
        val node = FsNode("test-node", null, "照片.jpg", path, FsNodeKind.FILE,
            sizeBytes = 3, mimeType = "image/jpeg", revision = "1792829848000",
            modifiedAt = "1792829848000", width = 1280, height = 1707)
        val directory = FsDirectory(AccessPath("/spaces/sp_regression/files"), listOf(node))
        assertIs<FsResult.Success<Unit>>(store.saveDirectory(FsRead(directory, FsSource.REMOTE, 100, false)))
        val reservation = store.reserveStage()
        val source = reservation.file
        val bytes = byteArrayOf(1, 2, 3)
        assertTrue(bytes.data().writeToFile(source, true))
        val staged = store.stage(reservation, AppleNetwork.Metadata(3, "image/jpeg", null))
        assertIs<FsResult.Success<Unit>>(store.retain(path, FsContentVariant.ORIGINAL, staged))
        store.release(staged.ref)
        val reopened = AppleFsStore(scope, durable)
        val cached = assertNotNull(reopened.content(path, FsContentVariant.ORIGINAL))
        assertEquals(staged.ref, cached.value)
        assertContentEquals(bytes, NSData.dataWithContentsOfFile(reopened.file(cached.value))!!.bytesArray())
        assertEquals(node, reopened.stat(path)?.value)
        assertEquals(directory, reopened.directory(directory.path, FsListOptions())?.value)
        assertNull(AppleFsStore(AccountScope(scope.server, "another-user"), durable).content(path, FsContentVariant.ORIGINAL))
    }
}
