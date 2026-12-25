package com.hea.cli

import com.hea.cli.mobile.client.*
import kotlin.test.*

class SpacePathsTest {
    @Test fun logicalDirectoryContainmentPreservesBoundaries() {
        val root = "/spaces/sp_host_c/files/A/盘 "
        for (path in listOf(root, "$root/中文", "$root/100%20/%2520/file")) assertTrue(SpacePaths.withinDirectory(path, root))
        for (path in listOf("/spaces/sp_host_c/files/A/盘", "$root-other/file", "/spaces/sp_host_d/files/A/盘 /file",
            "/spaces/sp_host_c/items/item1", "$root/../file", "$root/")) assertFalse(SpacePaths.withinDirectory(path, root))
        for (invalid in listOf("/spaces/sp_host_c/items/item1", "$root/..", "$root/")) assertFalse(SpacePaths.withinDirectory(root, invalid))
        assertTrue(SpacePaths.withinDirectory(root, "/spaces/sp_host_c/files"))
        assertFalse(SpacePaths.withinDirectory("/spaces/sp_host_c/files", root))
    }

    @Test fun navigationBoundaryNeverWidensOnRevalidation() {
        val base = "/spaces/sp_host_c/files"
        val entry = "$base/中文%20 "
        val child = "$entry/%2520/child"
        fun catalog(vararg grants: String) = ClientSpaceCatalog(listOf(
            ClientSpaceDescriptor("sp_host_c", "Original C", ClientSpaceKind.DIRECT, false, grants.toList())))
        val wide = catalog("")
        assertEquals(ClientAuthorizedPath(ClientSpaceKind.DIRECT, "Original C", entry, entry),
            SpacePaths.navigationPath(entry, entry, wide))
        assertEquals(entry, assertNotNull(SpacePaths.navigationPath(child, entry, wide)).authorizedRoot)
        val narrow = catalog("中文%20 /%2520")
        assertEquals("$entry/%2520", assertNotNull(SpacePaths.navigationPath(child, entry, narrow)).authorizedRoot)
        assertNull(SpacePaths.navigationPath(entry, entry, narrow))
        for (boundary in listOf("$base/中文%20", "$base/other", "/spaces/sp_host_d/files", "/spaces/sp_host_c/items/id"))
            assertNull(SpacePaths.navigationPath(child, boundary, wide))
        for (spaces in listOf(emptyList(), wide.spaces + wide.spaces, wide.spaces.map { it.copy(kind = null) }))
            assertNull(SpacePaths.navigationPath(child, entry, ClientSpaceCatalog(spaces)))
    }

    @Test fun navigationEntriesKeepOriginalScopeAndNames() {
        for(kind in ClientSpaceKind.entries) {
            val id = when(kind) { ClientSpaceKind.PERSONAL -> "sp_user"; ClientSpaceKind.PUBLIC -> "sp_public"; ClientSpaceKind.DIRECT -> "sp_host_d" }
            val entry = "/spaces/$id/files/A/B"
            val catalog = ClientSpaceCatalog(listOf(ClientSpaceDescriptor(id, "卷 / 中文%20%2520 ", kind, false, listOf("A", "A/B/deep"))))
            assertEquals(ClientAuthorizedPath(kind, "卷 / 中文%20%2520 ", entry, entry), SpacePaths.navigationPath(entry, entry, catalog))
            assertEquals(SpacePaths.navigationPath(entry, entry, catalog), SpacePaths.navigationPath(entry, entry,
                ClientSpaceCatalog(catalog.spaces.map { it.copy(writable = true) })))
            assertNull(SpacePaths.navigationPath("/spaces/$id/items/object", entry, catalog))
        }
    }

    @Test fun authorizedEntryKeepsSelfButHasNoContainingParent() {
        val root = "/spaces/sp_host_c/files/A/B"
        val catalog = ClientSpaceCatalog(listOf(ClientSpaceDescriptor("sp_host_c", "C", ClientSpaceKind.DIRECT, false, listOf("A/B"))))
        assertEquals(ClientAuthorizedPath(ClientSpaceKind.DIRECT, "C", root, root), SpacePaths.authorizedPath(root, catalog))
        assertNull(SpacePaths.containingLocation(root, catalog))
        assertEquals(root + "/C", assertNotNull(SpacePaths.authorizedPath(root + "/C", catalog)).path)
        assertEquals(root, assertNotNull(SpacePaths.containingLocation(root + "/C", catalog)).directoryPath)
        assertNull(SpacePaths.authorizedPath("/spaces/sp_host_c/files/A/BB", catalog))
    }

    @Test fun authorizedSpaceRootDiffersFromNoRoots() {
        for ((id, kind) in listOf("sp_user" to ClientSpaceKind.PERSONAL, "sp_public" to ClientSpaceKind.PUBLIC, "sp_host_root" to ClientSpaceKind.DIRECT)) {
            val space = ClientSpaceDescriptor(id, "Root", kind, false, listOf(""))
            val path = SpacePaths.root(id)
            val catalog = ClientSpaceCatalog(listOf(space))
            assertEquals(ClientAuthorizedPath(kind, "Root", path, path), SpacePaths.authorizedPath(path, catalog))
            assertNull(SpacePaths.containingLocation(path, catalog))
            assertNull(SpacePaths.authorizedPath(path, ClientSpaceCatalog(listOf(space.copy(roots = emptyList())))))
        }
    }

    @Test fun authorizedPathUsesLongestSegmentGrant() {
        val space = ClientSpaceDescriptor("sp_host_c", "C", ClientSpaceKind.DIRECT, true, listOf("A/B", "A/B/deep", "A/B"))
        val root = "/spaces/sp_host_c/files/A/B/deep"
        val catalog = ClientSpaceCatalog(listOf(space))
        val expected = assertNotNull(SpacePaths.authorizedPath(root + "/child", catalog))
        assertEquals(root, expected.authorizedRoot)
        assertEquals(expected, SpacePaths.authorizedPath(root + "/child", ClientSpaceCatalog(listOf(space.copy(roots = listOf("A/B/deep", "A/B"))))))
        assertEquals(root, assertNotNull(SpacePaths.authorizedPath(root, catalog)).path)
        assertNull(SpacePaths.containingLocation(root, catalog)) // Do not use the wider grant's parent.
        for (relative in listOf("A/BB/child", "a/B/child"))
            assertNull(SpacePaths.authorizedPath("/spaces/sp_host_c/files/$relative", catalog))
    }

    @Test fun authorizedPathRejectsUntrustedFacts() {
        val space = ClientSpaceDescriptor("sp_host_c", "C", ClientSpaceKind.DIRECT, true, listOf(""))
        val path = "/spaces/sp_host_c/files/A"
        for (spaces in listOf(emptyList(), listOf(space, space), listOf(space.copy(kind = null)),
            listOf(space.copy(name = "  ")), listOf(space.copy(roots = listOf("", "../bad"))))) {
            assertNull(SpacePaths.authorizedPath(path, ClientSpaceCatalog(spaces)))
        }
        for (invalid in listOf("/spaces/sp_host_c/items/item1", "/spaces/sp_host_c/files/A/../B", "/spaces/sp_host_c/files/A/", "/spaces/sp_host_d/files/A", "C:\\A"))
            assertNull(SpacePaths.authorizedPath(invalid, ClientSpaceCatalog(listOf(space))))
    }

    @Test fun authorizedPathsPreserveLiteralNamesAndReadonly() {
        val space = ClientSpaceDescriptor("sp_host_root", "Mac", ClientSpaceKind.DIRECT, false, listOf("Volumes/盘 "))
        val root = "/spaces/sp_host_root/files/Volumes/盘 "
        val path = root + "/中文/100%20/%2520/末尾 "
        val result = assertNotNull(SpacePaths.authorizedPath(path, ClientSpaceCatalog(listOf(space))))
        assertEquals(path, result.path)
        assertEquals(root, result.authorizedRoot)
        assertEquals(result, SpacePaths.authorizedPath(path, ClientSpaceCatalog(listOf(space.copy(writable = true)))))
        assertNull(SpacePaths.authorizedPath(path.replace("盘 ", "盘"), ClientSpaceCatalog(listOf(space))))
    }

    @Test fun containingLocationsPreserveScopesAndReadOnlyFacts() {
        val spaces = listOf(
            ClientSpaceDescriptor("sp_user", "User", ClientSpaceKind.PERSONAL, true, listOf("")),
            ClientSpaceDescriptor("sp_public", "Shared", ClientSpaceKind.PUBLIC, false, listOf("")),
            ClientSpaceDescriptor("sp_host_c", "Archive C", ClientSpaceKind.DIRECT, false, listOf("A")),
            ClientSpaceDescriptor("sp_host_d", "Archive D", ClientSpaceKind.DIRECT, true, listOf("A")))
        val catalog = ClientSpaceCatalog(spaces)
        for (space in spaces) {
            val result = assertNotNull(SpacePaths.containingLocation("/spaces/${space.spaceId}/files/A/B/photo.jpg", catalog))
            assertEquals(space.kind, result.kind)
            assertEquals(space.name, result.spaceName)
            assertEquals(listOf("A", "B"), result.directorySegments)
            assertEquals("/spaces/${space.spaceId}/files/A/B", result.directoryPath)
        }
        val mac = ClientSpaceCatalog(listOf(ClientSpaceDescriptor("sp_host_root", "Mac", ClientSpaceKind.DIRECT, false, listOf("Volumes/外置盘"))))
        assertEquals(listOf("Volumes", "外置盘", "Docs"), assertNotNull(SpacePaths.containingLocation("/spaces/sp_host_root/files/Volumes/外置盘/Docs/a.jpg", mac)).directorySegments)
    }

    @Test fun containingLocationHonorsLongestSegmentBoundaryWithoutDecodingNames() {
        val path = "/spaces/sp_host_c/files/A/B/deep/个人空间/100%20/%2520/照片.jpg"
        val root = ClientSpaceDescriptor("sp_host_c", "C", ClientSpaceKind.DIRECT, false, listOf("A/B", "A/B/deep", "A/B"))
        val location = assertNotNull(SpacePaths.containingLocation(path, ClientSpaceCatalog(listOf(root))))
        assertEquals(listOf("A", "B", "deep", "个人空间", "100%20", "%2520"), location.directorySegments)
        assertEquals("/spaces/sp_host_c/files/A/B/deep", location.authorizedRoot)
        assertEquals("/spaces/sp_host_c/files/A/B/deep/个人空间/100%20/%2520", location.directoryPath)
        val reordered = root.copy(roots=listOf("A/B/deep", "A/B", "A/B"))
        assertEquals(location, SpacePaths.containingLocation(path, ClientSpaceCatalog(listOf(reordered))))
        for (relative in listOf("A/BB/a.jpg", "a/B/a.jpg", "A/B", "A/B/deep"))
            assertNull(SpacePaths.containingLocation("/spaces/sp_host_c/files/$relative", ClientSpaceCatalog(listOf(root))))
        assertEquals("/spaces/sp_host_c/files/A/B", assertNotNull(SpacePaths.containingLocation("/spaces/sp_host_c/files/A/B/child.jpg", ClientSpaceCatalog(listOf(root)))).directoryPath)
    }

    @Test fun missingLocationFactsNeverInventAnAccessibleParent() {
        val root = ClientSpaceDescriptor("sp_user", "User", ClientSpaceKind.PERSONAL, true, listOf(""))
        val catalog = ClientSpaceCatalog(listOf(root))
        for (path in listOf("", "/spaces/sp_missing/files/a.jpg", "/spaces/sp_user/items/item1", "/spaces/sp_user/files", "/spaces/sp_user/files/../a.jpg", "C:\\a.jpg"))
            assertNull(SpacePaths.containingLocation(path, catalog))
        val path = "/spaces/sp_user/files/a.jpg"
        assertNull(SpacePaths.containingLocation(path, ClientSpaceCatalog(listOf(root.copy(kind=null)))))
        val noRoots = ClientSpaceCatalog(listOf(root.copy(roots=emptyList())))
        val invalidRoots = ClientSpaceCatalog(listOf(root.copy(roots=listOf("../"))))
        assertNull(SpacePaths.containingLocation(path, noRoots))
        assertNull(SpacePaths.containingLocation(path, invalidRoots))
        assertNull(SpacePaths.containingLocation(path, ClientSpaceCatalog(listOf(root, root))))
        assertEquals(emptyList(), assertNotNull(SpacePaths.containingLocation(path, catalog)).directorySegments)
    }

    @Test fun containingDirectoryPreservesSpaceAndLiteralNames() {
        for (space in listOf("sp_a7k2m9", "sp_public", "sp_host_root")) {
            assertEquals("/spaces/$space/files/旅行/100%20", SpacePaths.parentFile("/spaces/$space/files/旅行/100%20/a.jpg"))
            assertEquals("/spaces/$space/files", SpacePaths.parentFile("/spaces/$space/files/a.jpg"))
            assertNull(SpacePaths.parentFile("/spaces/$space/files"))
            assertNull(SpacePaths.parentFile("/spaces/$space/items/item1"))
        }
        assertNull(SpacePaths.parentFile("/spaces/sp_a7k2m9/files/../other/a.jpg"))
    }
    @Test fun identitiesRemainSeparate() {
        assertEquals("sp_a7k2m9", SpacePaths.personalId("a7k2m9"))
        assertEquals("/spaces/sp_a7k2m9/files", SpacePaths.personalRoot("a7k2m9"))
        assertEquals("/spaces/sp_public/files", SpacePaths.root("sp_public"))
        assertFailsWith<ClientException> { ServerContract.target("/spaces/a7k2m9/files") }
    }
    @Test fun resourceUrlsAreNotDisplayPaths() {
        assertEquals("/Pictures/旅行/100%20 #1.jpg", SpacePaths.relativeDisplay("/spaces/sp_a7k2m9/files/Pictures/旅行/100%20 #1.jpg"))
        assertEquals("/", SpacePaths.relativeDisplay("/spaces/sp_public/files"))
        assertEquals("", SpacePaths.relativeDisplay("/spaces/sp_host_c/items/item123"))
        assertEquals("MobileBackup/Camera", SpacePaths.relativeDisplay("MobileBackup/Camera"))
    }
    @Test fun nativePathsKeepServerSpelling() {
        assertEquals("D:\\MySpace", SpacePaths.nativeDisplay("\\\\?\\D:\\MySpace"))
        assertEquals("\\\\NAS\\Share", SpacePaths.nativeDisplay("\\\\?\\UNC\\NAS\\Share"))
        for (path in listOf("D:\\MySpace\\旅行\\a.jpg", "\\\\NAS\\Share\\a.jpg", "/Users/dev/旅行/100%20.jpg")) {
            assertEquals(path, SpacePaths.nativeDisplay(path))
        }
    }

    @Test fun nativeDisplayOnlyStripsCompleteDriveOrUncPrefixes() {
        assertEquals("c:\\ 旅行\\100%20 ", SpacePaths.nativeDisplay("\\\\?\\c:\\ 旅行\\100%20 "))
        assertEquals("\\\\NAS\\Share\\照片", SpacePaths.nativeDisplay("\\\\?\\unc\\NAS\\Share\\照片"))
        for (path in listOf("\\\\?\\UNC\\NAS", "\\\\?\\UNC\\NAS\\", "\\\\?\\UNC\\\\Share",
            "\\\\?\\Volume{123}\\", "\\\\.\\PhysicalDrive0", "\\\\?\\é:\\data", "\\\\?\\C:relative",
            "/Users/test/\\\\?\\literal", "前后空格 %20 ")) {
            assertEquals(path, SpacePaths.nativeDisplay(path))
        }
    }
}
