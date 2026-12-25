@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hea.cli.mobile.client

import platform.Foundation.*
import kotlin.test.*

/** Real Foundation bookmarks and files; injected scope callbacks do not prove picker authorization. */
class AppleSyncDirectoryGrantsTest {
    private fun isolated(block: (String) -> Unit) {
        val root = NSTemporaryDirectory().trimEnd('/') + "/sync-grants-" + uuid()
        AppleIO.mkdir(root)
        try { block(root) } finally { AppleIO.remove(root) }
    }

    @Test fun standaloneMarkerMustBeOneUnchangedUuid() = isolated { root ->
        val dir = "$root/.stfolder"
        val file = "$dir/flashnas-root"
        assertNull(AppleSyncRoot.previousMarker(root))
        AppleIO.mkdir(dir)
        assertFails { AppleSyncRoot.previousMarker(root) }
        fun put(name: String, value: String) = assertTrue(value.encodeToByteArray().data().writeToFile(name, true))
        put(file, "a".repeat(36))
        assertFails { AppleSyncRoot.previousMarker(root) }
        val id = uuid()
        put(file, id)
        assertEquals(id, AppleSyncRoot.previousMarker(root))
        val grants = AppleSyncDirectoryGrants("$root/private", "owner", { true }, {})
        val lease = grants.selected(NSURL.fileURLWithPath(root))
        try {
            assertFails { grants.bind("notes", lease, true) }
            put(file, uuid())
            assertFails { grants.bind("notes", lease, false, id) }
            put(file, id)
            put("$dir/foreign", "extra")
            assertFails { AppleSyncRoot.previousMarker(root) }
            assertNull(grants.boundPath("notes"))
        } finally { lease.close() }
    }

    @Test fun removingOriginalOwnerRetainsIndexOnlyForOtherMembers() = isolated { root ->
        val path = "$root/notes"
        val marker = uuid()
        val source = "a".repeat(64)
        val target = "b".repeat(64)
        val a = AppleSyncDirectoryGrants(root, source, { true }, {})
        val b = AppleSyncDirectoryGrants(root, target, { true }, {})
        val folder = "notes"
        val engine = a.engineRoot(source)
        fun put(name: String) = assertTrue("fixture".encodeToByteArray().data().writeToFile(name, true))
        AppleIO.mkdir("$engine/config"); AppleIO.mkdir("$engine/data"); AppleIO.mkdir(path)
        put("$engine/config/cert.pem"); put("$engine/config/key.pem"); put("$engine/data/index")
        val url = NSURL.fileURLWithPath(path)
        val original = a.selected(url)
        try { a.bind(folder, original, false) } finally { original.close() }
        AppleIO.mkdir("$path/.stfolder")
        assertTrue(marker.encodeToByteArray().data().writeToFile("$path/.stfolder/flashnas-root", true))
        val lease = b.selected(url)
        try {
            val (identity, keys) = b.inspect(lease)
            val info = AppleSyncDirectoryGrants.Member(source, folder, source, identity, path, marker,
                sha256("fixture".encodeToByteArray()), "c".repeat(64))
            assertFails { b.share(lease, info, "d".repeat(64), emptySet()) }
            b.share(lease, info, "d".repeat(64), keys)
        } finally { lease.close() }
        a.releaseOwner(listOf(folder), false)
        assertTrue(AppleIO.regular("$engine/data/index"))
        a.releaseOwner(listOf(folder), true)
        assertNull(a.member(folder))
        val detached = b.engineRoot(assertNotNull(b.member(folder)).group)
        assertNotEquals(engine, detached)
        assertTrue(AppleIO.regular("$detached/data/index"))
        b.restore(folder).close()
        b.releaseOwner(listOf(folder), true)
        assertFalse(AppleIO.fm.fileExistsAtPath(detached))
        assertEquals(marker, AppleSyncRoot.previousMarker(path))
    }

    @Test fun pickerAliasAndChildAreCheckedSeparately() = isolated { root ->
        val grants = AppleSyncDirectoryGrants("$root/private", "owner", { true }, {})
        val fm = AppleIO.fm
        val path = "$root/Parent"
        AppleIO.mkdir(path)
        val canonical = NSURL.fileURLWithPath(path).URLByResolvingSymlinksInPath!!.path!!
        val raw = if (canonical.startsWith("/var/")) "/private$canonical" else canonical
        val parent = grants.selected(NSURL.fileURLWithPath(raw))
        try {
            assertEquals(canonical, parent.path)
            assertEquals(parent.identity, grants.inspect(parent).first)
            for (invalid in listOf("", " ", ".", "..", "a/b", ".stfolder", "a:b", "a\\b", "x".repeat(129))) {
                assertFails { grants.createChild(parent, invalid) {} }
            }
            assertFails { grants.createChild(parent, "Cancelled") { error("session_closed") } }
            assertFalse(fm.fileExistsAtPath("$path/Cancelled"))
            val (url, expected) = grants.createChild(parent, "子目录") {}
            val child = grants.selected(url)
            try {
                assertEquals(expected, child.identity)
                assertEquals("$canonical/子目录", child.path)
                assertNull(grants.boundPath("test"))
                grants.bind("test", child, false)
                assertEquals(child.path, grants.boundPath("test"))
                assertFails { grants.createChild(child, "Nested") {} }
                assertFalse(fm.fileExistsAtPath("$path/子目录/Nested"))
            } finally { child.close() }
            grants.createChild(parent, "Sibling") {}
            assertEquals("sync_file_exists", assertFails { grants.createChild(parent, "Sibling") {} }.message)
            assertTrue(fm.createSymbolicLinkAtPath("$path/Alias", "$path/Sibling", null))
            assertFails { grants.selected(NSURL.fileURLWithPath("$path/Alias")) }
            assertTrue(fm.moveItemAtPath(path, "$root/Previous", null))
            AppleIO.mkdir(path)
            assertFails { grants.inspect(parent) }
            assertFails { grants.createChild(parent, "Changed") {} }
            assertFalse(fm.fileExistsAtPath("$path/Changed"))
        } finally { parent.close() }
    }

    @Test fun bookmarkRestoresAndRejectsOverlappingAccountDirectories() = isolated { root ->
        val folder = "$root/documents"; AppleIO.mkdir(folder)
        var starts = 0; var stops = 0
        fun grants(owner: String) = AppleSyncDirectoryGrants(root, owner, { starts++; true }, { stops++ })
        val a = grants("nas-a/user-a")
        val selected = a.selected(NSURL.fileURLWithPath(folder))
        assertNull(a.boundPath("folder-a"))
        a.bind("folder-a", selected, false); selected.close(); selected.close()
        val reopened = grants("nas-a/user-a").restore("folder-a")
        assertEquals(NSURL.fileURLWithPath(folder).URLByResolvingSymlinksInPath?.path, reopened.url.URLByResolvingSymlinksInPath?.path)
        reopened.close()
        val b = grants("nas-a/user-b")
        val same = b.selected(NSURL.fileURLWithPath(folder))
        try { assertFailsWith<IllegalStateException> { b.bind("folder-b", same, true) } } finally { same.close() }
        AppleIO.mkdir("$folder/child")
        val child = b.selected(NSURL.fileURLWithPath("$folder/child"))
        try { assertFailsWith<IllegalStateException> { b.bind("folder-c", child, false) } } finally { child.close() }
        val parent = b.selected(NSURL.fileURLWithPath(root))
        try { assertFailsWith<IllegalStateException> { b.bind("folder-d", parent, true) } } finally { parent.close() }
        assertEquals(starts, stops)
    }

    @Test fun nonemptyNeedsConfirmationAndClosedLeaseCannotBind() = isolated { root ->
        val folder = "$root/documents"; AppleIO.mkdir(folder)
        assertTrue("keep".encodeToByteArray().data().writeToFile("$folder/note.md", true))
        val a = AppleSyncDirectoryGrants(root, "nas/user", { true }, {})
        val selected = a.selected(NSURL.fileURLWithPath(folder))
        assertFailsWith<IllegalStateException> { a.bind("notes", selected, false) }
        assertNull(a.boundPath("notes"))
        a.bind("notes", selected, true)
        selected.close()
        assertFailsWith<IllegalStateException> { a.bind("notes", selected, true) }
        assertEquals("keep", NSData.dataWithContentsOfFile("$folder/note.md")!!.bytesArray().decodeToString())
    }

    @Test fun deniedAuthorizationAndInvalidRegistryDoNotEraseBindings() = isolated { root ->
        val folder = "$root/documents"; AppleIO.mkdir(folder)
        var stops = 0
        val denied = AppleSyncDirectoryGrants(root, "nas/user", { false }, { stops++ })
        assertFailsWith<IllegalStateException> { denied.selected(NSURL.fileURLWithPath(folder)) }
        assertEquals(0, stops)
        val a = AppleSyncDirectoryGrants(root, "nas/user", { true }, { stops++ })
        val selected = a.selected(NSURL.fileURLWithPath(folder))
        a.bind("notes", selected, false); selected.close()
        val registry = "$root/sync-grants/locations.plist"
        val original = NSData.dataWithContentsOfFile(registry)!!
        val invalid = "invalid".encodeToByteArray().data()
        assertTrue(invalid.writeToFile(registry, true))
        val other = a.selected(NSURL.fileURLWithPath(folder))
        try { assertFailsWith<IllegalStateException> { a.bind("other", other, false) } } finally { other.close() }
        assertTrue(invalid.bytesArray().contentEquals(NSData.dataWithContentsOfFile(registry)!!.bytesArray()))
        assertTrue(original.writeToFile(registry, true))
        val restored = a.restore("notes"); restored.close()
        assertEquals(3, stops)
    }

    @Test fun replacedRootAndMissingRootCannotReuseCachedIdentity() = isolated { root ->
        val folder = "$root/documents"; AppleIO.mkdir(folder)
        val a = AppleSyncDirectoryGrants(root, "nas/user", { true }, {})
        val lease = a.selected(NSURL.fileURLWithPath(folder))
        try {
            a.bind("notes", lease, false)
            a.verify("notes", lease)
            // Keep the old inode allocated, so a replacement cannot accidentally reuse it.
            AppleIO.move(folder, "$root/original")
            AppleIO.mkdir(folder)
            assertFailsWith<IllegalStateException> { a.verify("notes", lease) }
            AppleIO.remove(folder)
            assertFailsWith<IllegalStateException> { a.verify("notes", lease) }
            assertFalse(AppleIO.fm.fileExistsAtPath(folder))
            assertNotNull(a.boundPath("notes"))
            AppleIO.move("$root/original", folder)
            a.verify("notes", lease)
        } finally { lease.close() }
    }

    @Test fun registrySymlinkIsRejectedAndProtectedFileSurvivesRestore() = isolated { root ->
        val folder = "$root/documents"; AppleIO.mkdir(folder)
        val a = AppleSyncDirectoryGrants(root, "nas/user", { true }, {})
        val lease = a.selected(NSURL.fileURLWithPath(folder))
        a.bind("notes", lease, false); lease.close()
        val registry = "$root/sync-grants/locations.plist"
        val attributes = AppleIO.fm.attributesOfItemAtPath(registry, null)!!
        assertEquals(NSFileProtectionCompleteUntilFirstUserAuthentication, attributes[NSFileProtectionKey])
        val flags = NSURL.fileURLWithPath("$root/sync-grants").resourceValuesForKeys(listOf(NSURLIsExcludedFromBackupKey), null)!!
        assertEquals(true, flags[NSURLIsExcludedFromBackupKey])
        AppleIO.move(registry, "$root/preserved.plist")
        assertTrue(AppleIO.fm.createSymbolicLinkAtPath(registry, "$root/preserved.plist", null))
        assertFailsWith<IllegalStateException> { a.restore("notes") }
        assertTrue(AppleIO.regular("$root/preserved.plist"))
    }

    @Test fun renamedOtherAccountDirectoryCannotHideParentChildOverlap() = isolated { root ->
        AppleIO.mkdir("$root/original")
        val a = AppleSyncDirectoryGrants(root, "nas/user-a", { true }, {})
        val first = a.selected(NSURL.fileURLWithPath("$root/original"))
        a.bind("notes", first, false); first.close()
        AppleIO.move("$root/original", "$root/renamed")
        AppleIO.mkdir("$root/renamed/child")
        val b = AppleSyncDirectoryGrants(root, "nas/user-b", { true }, {})
        val child = b.selected(NSURL.fileURLWithPath("$root/renamed/child"))
        try { assertFailsWith<IllegalStateException> { b.bind("other", child, false) } } finally { child.close() }
        assertNull(b.boundPath("other"))
        val restored = a.restore("notes")
        try { assertTrue(restored.path.endsWith("/renamed")) } finally { restored.close() }
    }

    @Test fun deletedBookmarkTargetDoesNotBlockUnrelatedFolder() = isolated { root ->
        val grants = AppleSyncDirectoryGrants(root, "nas/user", { true }, {})
        val old = "$root/old"
        val fresh = "$root/fresh"
        AppleIO.mkdir(old); AppleIO.mkdir(fresh)
        grants.selected(NSURL.fileURLWithPath(old)).also { grants.bind("old", it, false); it.close() }
        AppleIO.remove(old)
        grants.selected(NSURL.fileURLWithPath(fresh)).also { grants.bind("fresh", it, false); it.close() }
        grants.restore("fresh").close()
        assertFailsWith<IllegalStateException> { grants.restore("old") }
        assertNotNull(grants.boundPath("old"))
    }

    @Test fun changedOtherAccountIdentityDoesNotBlockUnrelatedDirectory() = isolated { root ->
        val oldPath = "$root/original"; AppleIO.mkdir(oldPath)
        val a = AppleSyncDirectoryGrants(root, "nas/user-a", { true }, {})
        a.selected(NSURL.fileURLWithPath(oldPath)).also { a.bind("notes", it, false); it.close() }
        // Deterministic stale identity; keep the real bookmark resolving and all files intact.
        val registry = "$root/sync-grants/locations.plist"
        val stored = AppleIO.readPlist(registry)!!
        val rows = stored["bindings"] as Map<*, *>
        val staleRows = rows.mapValues { (_, value) -> (value as Map<*, *>) + ("identity" to "stale-identity") }
        val bytes = com.hea.cli.mobile.app.binaryPropertyList(mapOf("version" to 1, "bindings" to staleRows))!!
        assertTrue(bytes.writeToFile(registry, true))
        assertFailsWith<IllegalStateException> { a.restore("notes") }
        val b = AppleSyncDirectoryGrants(root, "nas/user-b", { true }, {})
        val newPath = "$root/unrelated"; AppleIO.mkdir(newPath)
        b.selected(NSURL.fileURLWithPath(newPath)).also { b.bind("other", it, false); it.close() }
        b.restore("other").close()
        AppleIO.mkdir("$oldPath/child")
        b.selected(NSURL.fileURLWithPath("$oldPath/child")).also {
            try { assertFailsWith<IllegalStateException> { b.bind("overlap", it, false) } } finally { it.close() }
        }
        assertEquals(NSURL.fileURLWithPath(oldPath).URLByResolvingSymlinksInPath?.path, a.boundPath("notes"))
        assertFailsWith<IllegalStateException> { a.restore("notes") }
    }
}
