@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hea.cli.mobile.client

import platform.Foundation.*
import kotlin.test.*

class AppleSyncRootTest {
    private fun isolated(block: (String, AppleSyncDirectoryGrants.Lease, AppleSyncRoot) -> Unit) {
        val root = NSTemporaryDirectory().trimEnd('/') + "/sync-root-" + uuid()
        AppleIO.mkdir("$root/files")
        val grants = AppleSyncDirectoryGrants("$root/private", "nas/user", { true }, {})
        val lease = grants.selected(NSURL.fileURLWithPath("$root/files"))
        try {
            grants.bind("notes", lease, false)
            block(root, lease, AppleSyncRoot("$root/private/account", grants))
        } finally { lease.close(); AppleIO.remove(root) }
    }

    @Test fun establishedMarkerMissingOrChangedNeverRecreated() = isolated { root, lease, guard ->
        assertFailsWith<IllegalStateException> { guard.ensure("notes", lease, false) }
        guard.ensure("notes", lease, true)
        val markerPath = "$root/files/.stfolder/flashnas-root"
        val marker = NSData.dataWithContentsOfFile(markerPath)!!
        guard.ensure("notes", lease, false)
        AppleIO.remove(markerPath)
        assertFailsWith<IllegalStateException> { guard.ensure("notes", lease, true) }
        assertFalse(AppleIO.fm.fileExistsAtPath(markerPath))
        assertTrue(uuid().encodeToByteArray().data().writeToFile(markerPath, true))
        assertFailsWith<IllegalStateException> { guard.ensure("notes", lease, false) }
        assertTrue(marker.writeToFile(markerPath, true))
        guard.ensure("notes", lease, false)
    }

    @Test fun pendingIntentFinishesOnlyItsOwnMarkerAndPreservesUserFiles() = isolated { root, lease, guard ->
        val journal = "$root/private/account/folders/notes/root-binding.plist"
        AppleIO.mkdir("$root/private/account/folders/notes")
        val expected = uuid()
        AppleIO.writePlist(journal, mapOf("marker" to expected, "initialized" to false))
        assertTrue("hello".encodeToByteArray().data().writeToFile("$root/files/user.md", true))
        guard.ensure("notes", lease, false)
        assertEquals(expected, NSData.dataWithContentsOfFile("$root/files/.stfolder/flashnas-root")!!.bytesArray().decodeToString())
        assertEquals("hello", NSData.dataWithContentsOfFile("$root/files/user.md")!!.bytesArray().decodeToString())
        assertTrue(AppleIO.readPlist(journal)!!.bool("initialized"))
        // Private journal loss cannot turn an existing root into a new root.
        AppleIO.remove(journal)
        assertFailsWith<IllegalStateException> { guard.ensure("notes", lease, true) }
        assertFalse(AppleIO.fm.fileExistsAtPath(journal))
    }

    @Test fun foreignMarkerAndRedirectedMarkerDoNotGetReplaced() = isolated { root, lease, guard ->
        AppleIO.mkdir("$root/files/.stfolder")
        assertFailsWith<IllegalStateException> { guard.ensure("notes", lease, true) }
        AppleIO.remove("$root/files/.stfolder")
        guard.ensure("notes", lease, true)
        AppleIO.move("$root/files/.stfolder", "$root/original-marker")
        assertTrue(AppleIO.fm.createSymbolicLinkAtPath("$root/files/.stfolder", "$root/original-marker", null))
        assertFailsWith<IllegalStateException> { guard.ensure("notes", lease, false) }
        assertTrue(AppleIO.regular("$root/original-marker/flashnas-root"))
    }
}
