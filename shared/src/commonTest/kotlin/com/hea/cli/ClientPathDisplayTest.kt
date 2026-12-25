package com.hea.cli

import com.hea.cli.mobile.client.*
import kotlin.test.*

class ClientPathDisplayTest {
    @Test fun posixRootAndDescendantsHaveOneSeparator() {
        assertEquals("/", ClientPathDisplay.format("/", emptyList(), true))
        assertEquals("/Users/test/文档", ClientPathDisplay.format("/", listOf("Users", "test", "文档"), true))
        assertEquals("/Volumes/Disk/照片", ClientPathDisplay.format("/Volumes/Disk", listOf("照片"), true))
    }

    @Test fun windowsRootsUseServerSpellingRegardlessOfPhone() {
        for (root in listOf("C:", "C:\\", "\\\\?\\C:\\"))
            assertEquals("C:\\Users\\中文", ClientPathDisplay.format(root, listOf("Users", "中文"), true))
        assertEquals("D:/Data/图片", ClientPathDisplay.format("D:/", listOf("Data", "图片"), true))
        for (root in listOf("\\\\NAS\\Share", "\\\\NAS\\Share\\", "\\\\?\\UNC\\NAS\\Share"))
            assertEquals("\\\\NAS\\Share\\相册", ClientPathDisplay.format(root, listOf("相册"), true))
        assertEquals("\\\\NAS\\Share", ClientPathDisplay.format("\\\\?\\UNC\\NAS\\Share", emptyList(), true))
    }

    @Test fun semanticSpacesAndNamedVolumesRemainLabels() {
        assertEquals("个人空间 / 文档", ClientPathDisplay.format("个人空间", listOf("文档"), false))
        assertEquals("Public space", ClientPathDisplay.format("Public space", emptyList(), false))
        assertEquals("数据盘 / 文档", ClientPathDisplay.format("数据盘", listOf("文档"), true))
        assertEquals("/标签 / 文档", ClientPathDisplay.format("/标签", listOf("文档"), false))
        assertEquals("C:label / 文档", ClientPathDisplay.format("C:label", listOf("文档"), true))
    }

    @Test fun literalNamesAreNotNormalizedOrDecoded() {
        val names = listOf(" 前后空格 ", "100%20", "中文\\名称", "#?+")
        assertEquals("/ 前后空格 /100%20/中文\\名称/#?+", ClientPathDisplay.format("/", names, true))
        assertEquals("卷名  /  前后空格  / 100%20 / 中文\\名称 / #?+", ClientPathDisplay.format("卷名 ", names, true))
    }

    @Test fun locationBoundaryAndPickerShareFormattingWithoutChangingNavigation() {
        val base = "/spaces/sp_host_root/files"
        val location = ClientFileLocation(ClientSpaceKind.DIRECT, "/", listOf("Users", "test"),
            "$base/Users/test", "$base/Users")
        val target = ClientAuthorizedPath(location.kind, location.spaceName, location.directoryPath, location.authorizedRoot)
        assertEquals("/Users/test", ClientPathDisplay.location(location, "/"))
        assertEquals("/Users/test", ClientPathDisplay.boundary(target, "/", listOf("test")))
        assertEquals("/Users/test/photo.jpg", ClientPathDisplay.boundary(target, "/", listOf("test", "photo.jpg")))
        assertEquals("$base/Users/test", location.directoryPath)
        assertEquals("$base/Users", target.authorizedRoot)
        val roots = ClientSpaceCatalog(listOf(ClientSpaceDescriptor("sp_host_root", "/", ClientSpaceKind.DIRECT,
            true, listOf("", "Users/test")))).roots()
        assertEquals(listOf("/", "/Users/test"), roots.map { it.name })
        assertEquals(listOf(base, "$base/Users/test"), roots.map { it.path })
    }
}
