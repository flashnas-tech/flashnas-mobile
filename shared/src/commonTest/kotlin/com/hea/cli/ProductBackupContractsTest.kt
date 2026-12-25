package com.hea.cli

import com.hea.cli.common.scope.*
import com.hea.cli.mobile.backup.*
import com.hea.cli.mobile.client.*
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.RemotePath
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class ProductBackupContractsTest {
    @Test fun addressFormRetainsDiscoveryPortAndIpv6() {
        assertEquals("http://192.168.1.3:39090", DirectServerAddress.origin("192.168.1.3", "39090", false))
        assertEquals("https://[fd00::12]:38443", DirectServerAddress.origin("[fd00::12]", "38443", true))
        for(host in listOf("nas/path", "me@nas", "nas?token=x", "", "nas name"))
            assertFailsWith<IllegalArgumentException> { DirectServerAddress.origin(host, "39090", false) }
        for(port in listOf("0", "65536", "x"))
            assertFailsWith<IllegalArgumentException> { DirectServerAddress.origin("nas.local", port, false) }
    }
    @Test fun backupSettingsKeepScopeAndExactDestination() {
        val scope = AccountScope(ServerIdentity("nas"), "u12345")
        val destination = RemotePath("/spaces/u12345/files/A/B/C")
        val manual = PhotoBackupSettings(setOf("external:42")).policy(scope, destination)
        assertEquals(scope, manual.scope)
        assertEquals(destination, manual.destination)
        assertEquals(setOf(BackupTrigger.MANUAL), manual.conditions.triggers)
        assertEquals(NetworkRequirement.WIFI_ONLY, manual.conditions.network)
        assertTrue(PhotoBackupSettings(setOf("external:42"), automatic = true).policy(scope, destination).conditions.triggers.contains(BackupTrigger.SYSTEM_BACKGROUND))
        assertFailsWith<IllegalArgumentException> { PhotoBackupSettings(emptySet()).policy(scope, destination) }
    }
    @Test fun sourceAlbumPreservesOriginalFactsAndCrossPlatformIdentity() = runTest {
        val calls = mutableListOf<Pair<String, JsonObject>>()
        val api = ServerAccountApi { method, params, _ -> calls += method to params; fields("albumId" to "nas-album") }
        val a = SourceAlbum.android("phone", "external_primary", "42", "微信", "Pictures/WeChat/")
        val b = SourceAlbum.android("phone", "removable", "42", "微信", "Pictures/WeChat/")
        assertNotEquals(a.sourceAlbumId, b.sourceAlbumId)
        val id = api.syncSource(a.json(), "/spaces/sp_u/files/备份")
        api.ensureAlbumMember(id, "sp_u", "file-id")
        assertEquals(a.json(), calls[0].second["source"])
        assertEquals("备份", calls[0].second.obj("uploadDirectory").text("path"))
        assertEquals("nas-album", calls[1].second.text("albumId"))
        val ios = SourceAlbum("iphone", "ios", "photo-kit-id", "旅行").json()
        assertFalse(ios.containsKey("bucketId"))
        assertEquals("photo-kit-id", ios.text("sourceAlbumId"))
    }
    @Test fun sourceTimesAndMediaTimeAreIndependentOnRead() {
        val node = decodeServerNode(fields("itemId" to "f", "location" to fields("spaceId" to "sp_u", "path" to "a.jpg"),
            "name" to "a.jpg", "kind" to "file", "times" to fields("modifiedAt" to 1600000000000L, "createdAt" to 1800000000000L),
            "media" to fields("capturedAt" to 1500000000000L)))
        assertEquals("1500000000000", node.takenAt)
        assertEquals("1600000000000", node.modifiedAt)
        assertEquals("1800000000000", node.createdAt)
    }
}
