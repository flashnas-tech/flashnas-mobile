@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hea.cli.mobile.client

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.fs.*
import com.hea.cli.mobile.app.IosPlatformStorage
import kotlinx.coroutines.runBlocking
import platform.Foundation.*
import kotlin.test.*

class AppleLocalRemovalTest {
    private val owner = AccountScope(ServerIdentity("one"), "user-a")

    private fun fixture(block: suspend (IosPlatformStorage) -> Unit) = runBlocking {
        val storage = IosPlatformStorage("removal-${uuid()}")
        try {
            block(storage)
        } finally {
            for (root in listOf(storage.durable, storage.cache, storage.temporary)) AppleIO.remove(root)
        }
    }

    @Test fun reviewCapturesOnlyThisPhonesExactEnrollmentWithoutWriting() = fixture { storage ->
        val store = AppleFsStore(owner, storage.durable)
        store.reserveStage()
        val root = "${storage.durable}/accounts/${owner.appleKey()}/sync/folders/photos"
        AppleIO.mkdir(root)
        val state = """{"paused":true,"enrollment":{"folderId":"photos","enrollmentId":"mine","serverDeviceId":"nas","revision":4}}"""
        assertTrue(state.encodeToByteArray().data().writeToFile("$root/state.json", true))
        val review = AppleLocalRemoval(storage).inspect(owner, AppleRemovalCopies())
        assertEquals("mine", review.syncLinks.single().enrollment)
        assertEquals("photos", review.syncLinks.single().folder)
        assertEquals(state, NSData.dataWithContentsOfFile("$root/state.json")!!.bytesArray().decodeToString())
    }

    @Test fun cachedContentBecomesProtectedWhenRetainedOffline() = fixture { storage ->
        val store = AppleFsStore(owner, storage.durable)
        val path = AccessPath("/spaces/sp_fixture/files/original.bin")
        val reservation = store.reserveStage()
        val bytes = byteArrayOf(1, 2, 3)
        assertTrue(bytes.data().writeToFile(reservation.file, true))
        val staged = store.stage(reservation, AppleNetwork.Metadata(3, "application/octet-stream", null))
        assertIs<FsResult.Success<Unit>>(store.retain(path, FsContentVariant.ORIGINAL, staged))
        store.release(staged.ref)
        val removal = AppleLocalRemoval(storage)
        val copies = AppleRemovalCopies()
        assertNull(removal.inspect(owner, copies).blocker(stopPending = true))
        assertIs<FsResult.Success<Unit>>(store.retainOffline(path, FsContentVariant.ORIGINAL))
        val review = removal.inspect(owner, copies)
        assertEquals(LocalRemovalIssue.UNCOMMITTED_FILES, review.blocker(stopPending = true))
        assertEquals(1, review.counts(owner).offline)
        assertEquals("original.bin", review.originals.single().displayName)
        assertContentEquals(bytes, NSData.dataWithContentsOfFile(store.file(staged.ref))!!.bytesArray())
    }

    @Test fun erasedPathsBelongToTheExactDeviceAndUser() = fixture { storage ->
        val sibling = AccountScope(owner.server, "user-b")
        val elsewhere = AccountScope(ServerIdentity("two"), owner.userId)
        val roots = listOf(storage.durable, storage.cache, storage.temporary)
        for (scope in listOf(owner, sibling, elsewhere)) {
            AppleFsStore(scope, storage.durable)
            for (base in roots) {
                val root = "$base/accounts/${scope.appleKey()}"
                AppleIO.mkdir(root)
                assertTrue(byteArrayOf(7).data().writeToFile("$root/test", true))
            }
        }
        val index = "${storage.durable}/last-verified-account.plist"
        AppleIO.writePlist(index, mapOf("deviceID" to owner.server.deviceId, "userID" to sibling.userId))
        val removal = AppleLocalRemoval(storage)
        removal.erase(owner)
        for (base in roots) {
            assertFalse(AppleIO.fm.fileExistsAtPath("$base/accounts/${owner.appleKey()}"))
            for (other in listOf(sibling, elsewhere)) {
                assertTrue(AppleIO.regular("$base/accounts/${other.appleKey()}/test"))
            }
        }
        assertTrue(AppleIO.regular(index))
        removal.erase(sibling)
        assertFalse(AppleIO.fm.fileExistsAtPath(index))
        assertTrue(AppleIO.regular("${storage.durable}/accounts/${elsewhere.appleKey()}/test"))
    }

    @Test fun filesVolumeAliasDoesNotPermitRedirectionOrOverwrite() = fixture { storage ->
        val root = storage.temporary
        AppleIO.mkdir("$root/out")
        val bytes = byteArrayOf(1, 5, 9)
        assertTrue(bytes.data().writeToFile("$root/source", true))
        val source = NSURL.fileURLWithPath(NSURL.fileURLWithPath("$root/source").checkedRemovalPath())
        val out = NSURL.fileURLWithPath("$root/out").checkedRemovalPath()
        if (out.startsWith("/var/") || out.startsWith("/private/var/")) {
            val other = if (out.startsWith("/private/")) out.removePrefix("/private") else "/private$out"
            assertEquals(out, NSURL.fileURLWithPath(other).checkedRemovalPath())
        }
        assertTrue(AppleIO.fm.createSymbolicLinkAtPath("$root/link", out, null))
        assertFailsWith<IllegalStateException> { NSURL.fileURLWithPath("$root/link").checkedRemovalPath() }
        val destination = NSURL.fileURLWithPath(out)
        assertTrue(AppleSyncCopy.copy(source, destination, "copy.bin") {})
        assertTrue(byteArrayOf(0).data().writeToFile("$root/source", true))
        assertFailsWith<IllegalStateException> { AppleSyncCopy.copy(source, destination, "copy.bin") {} }
        assertFailsWith<IllegalArgumentException> { AppleSyncCopy.copy(source, destination, "../escape") {} }
        assertEquals(listOf("copy.bin"), AppleIO.names(out))
        assertContentEquals(bytes, NSData.dataWithContentsOfFile("$out/copy.bin")!!.bytesArray())
        assertFalse(AppleIO.fm.fileExistsAtPath("$root/escape"))
    }
}
