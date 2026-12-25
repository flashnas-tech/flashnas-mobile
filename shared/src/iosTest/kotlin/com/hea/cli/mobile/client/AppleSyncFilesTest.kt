@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hea.cli.mobile.client

import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import platform.Foundation.*
import kotlin.test.*

class AppleSyncFilesTest {
    @Test fun coordinatedListingHidesEngineFilesAndRejectsEscapesAndDirectoryRemoval() = runBlocking {
        val root = NSTemporaryDirectory().trimEnd('/') + "/sync-files-${uuid()}"
        AppleIO.mkdir("$root/files/sub")
        val grants = AppleSyncDirectoryGrants("$root/private", "test", { true }, {})
        val lease = grants.selected(NSURL.fileURLWithPath("$root/files"))
        var valid = true
        val access = AppleSyncFiles(lease) { check(valid) { "session_closed" } }
        try {
            for (i in 0..54) assertTrue("payload".encodeToByteArray().data().writeToFile("$root/files/file-${i.toString().padStart(2, '0')}.md", true))
            AppleIO.mkdir("$root/files/.stfolder")
            assertTrue("private".encodeToByteArray().data().writeToFile("$root/files/.syncthing.tmp.tmp", true))
            assertTrue(AppleIO.fm.createSymbolicLinkAtPath("$root/files/escape", root, null))
            val first = access.list("", 1)
            val entries = first.getValue("files").jsonArray
            assertEquals(50, entries.size); assertTrue(first.getValue("hasMore").jsonPrimitive.boolean)
            assertEquals("sub", entries.first().jsonObject.getValue("name").jsonPrimitive.content)
            val second = access.list("", 2)
            assertEquals(6, second.getValue("files").jsonArray.size)
            assertFalse(second.getValue("hasMore").jsonPrimitive.boolean)
            assertFailsWith<IllegalArgumentException> { access.list("../", 1) }
            assertFailsWith<IllegalStateException> { access.list("escape", 1) }
            assertFailsWith<IllegalStateException> { access.remove("sub") }
            assertTrue(access.remove("file-00.md").getValue("removed").jsonPrimitive.boolean)
            assertFalse(AppleIO.fm.fileExistsAtPath("$root/files/file-00.md"))
            assertTrue(AppleIO.fm.fileExistsAtPath("$root/files/sub"))
            valid = false
            assertFailsWith<IllegalStateException> { access.remove("file-01.md") }
            assertTrue(AppleIO.regular("$root/files/file-01.md"))
        } finally { lease.close(); AppleIO.remove(root) }
    }
}
