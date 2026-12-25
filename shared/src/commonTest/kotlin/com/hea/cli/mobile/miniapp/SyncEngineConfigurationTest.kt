package com.hea.cli.mobile.miniapp

import kotlinx.serialization.json.*
import kotlin.test.*

class SyncEngineConfigurationTest {
    private val own = List(8) { "AAAAAAA" }.joinToString("-")
    private val remote = List(8) { "BBBBBBB" }.joinToString("-")
    private fun enrollment(folder: String, addresses: List<String> = emptyList()) = buildJsonObject {
        put("folderId", folder); put("serverDeviceId", remote)
        put("addresses", JsonArray(addresses.map(::JsonPrimitive)))
    }
    private fun config() = buildJsonObject {
        put("defaults", buildJsonObject {
            put("folder", buildJsonObject { put("rescanIntervalS", 60) })
            put("device", buildJsonObject { put("introducer", true); put("autoAcceptFolders", true) })
        })
        put("folders", JsonArray(emptyList())); put("devices", JsonArray(emptyList()))
        put("options", buildJsonObject { put("relaysEnabled", true) })
    }
    @Test fun sameFolderReconcilesAuthorizedMembersWithoutRemovingOtherFolders() {
        val second = List(8) { "CCCCCCC" }.joinToString("-")
        val mac = SyncEngineConfiguration.Member(enrollment("notes"), "tcp://127.0.0.1:12345")
        val r3s = SyncEngineConfiguration.Member(
            JsonObject(enrollment("notes") + ("serverDeviceId" to JsonPrimitive(second))),
            "tcp://127.0.0.1:23456")
        fun project(value: JsonObject, vararg members: SyncEngineConfiguration.Member) =
            SyncEngineConfiguration.replaceMembers(value, "notes", own, "/notes", members.toList())
        fun notes(value: JsonObject) = value.getValue("folders").jsonArray.single {
            it.jsonObject["id"] == JsonPrimitive("notes")
        }.jsonObject
        fun ids(value: JsonObject) = value.getValue("devices").jsonArray.map {
            it.jsonObject.getValue("deviceID").jsonPrimitive.content
        }
        val first = SyncEngineConfiguration.apply(config(), enrollment("other"), own, "/other", false, null)
        val both = project(project(first, mac), mac, r3s)
        assertEquals(listOf(own, remote, second), ids(notes(both)))
        assertEquals(2, both.getValue("folders").jsonArray.size)
        for (member in listOf(mac, r3s)) {
            val device = both.getValue("devices").jsonArray.single {
                it.jsonObject["deviceID"] == member.enrollment["serverDeviceId"]
            }.jsonObject
            assertEquals(SyncEngineConfiguration.addresses(member.enrollment, member.bridge), device["addresses"])
            assertEquals(JsonPrimitive(false), device["introducer"])
            assertEquals(JsonPrimitive(false), device["autoAcceptFolders"])
        }
        val refreshed = SyncEngineConfiguration.refreshMemberAddresses(both, listOf(mac, r3s.copy(bridge = null)))
        val endpoints = refreshed.getValue("devices").jsonArray.associate {
            it.jsonObject.getValue("deviceID").jsonPrimitive.content to it.jsonObject["addresses"]
        }
        assertEquals(SyncEngineConfiguration.addresses(mac.enrollment, mac.bridge), endpoints[remote])
        assertEquals(SyncEngineConfiguration.addresses(r3s.enrollment, null), endpoints[second])
        val one = project(both, r3s)
        assertEquals(listOf(own, second), ids(notes(one)))
        assertEquals(JsonPrimitive(false), notes(one)["paused"])
        assertTrue(remote in ids(one)) // Still authorized for /other.
        val stopped = project(one)
        assertEquals(listOf(own), ids(notes(stopped)))
        assertEquals(JsonPrimitive(true), notes(stopped)["paused"])
        assertEquals(JsonPrimitive("/notes"), notes(stopped)["path"])
        assertEquals(listOf(own, remote), ids(stopped))
        assertEquals(first.getValue("folders").jsonArray.first(), stopped.getValue("folders").jsonArray.first())
        assertFailsWith<IllegalStateException> { project(first, mac, mac) }
        assertFailsWith<IllegalArgumentException> { project(first, mac.copy(enrollment = enrollment("other"))) }
    }
    @Test fun pausingOneFolderRetainsOtherTrustAndAllRootMarkers() {
        val a = SyncEngineConfiguration.apply(config(), enrollment("a"), own, "/a", false, null)
        val both = SyncEngineConfiguration.apply(a, enrollment("b"), own, "/b", false, null)
        val first = SyncEngineConfiguration.pause(both, "a", own)
        assertEquals(2, first.getValue("devices").jsonArray.size)
        assertEquals(both.getValue("folders").jsonArray[1], first.getValue("folders").jsonArray[1])
        val last = SyncEngineConfiguration.pause(first, "b", own)
        assertEquals(listOf(own), last.getValue("devices").jsonArray.map { it.jsonObject.getValue("deviceID").jsonPrimitive.content })
        for ((index, folder) in last.getValue("folders").jsonArray.withIndex()) {
            assertEquals(both.getValue("folders").jsonArray[index].jsonObject["path"], folder.jsonObject["path"])
            assertEquals(".stfolder", folder.jsonObject.getValue("markerName").jsonPrimitive.content)
            assertTrue(folder.jsonObject.getValue("paused").jsonPrimitive.boolean)
        }
    }
    @Test fun fixedCandidatesStayFixedAndBridgeNeverChangesEnrollment() {
        val e = enrollment("notes", listOf("tcp://192.0.2.1:22000"))
        val original = e.toString()
        val joined = SyncEngineConfiguration.apply(config(), e, own, "/notes", false, "tcp://127.0.0.1:12345")
        val removed = SyncEngineConfiguration.refreshAddresses(joined, listOf(e), null)
        val peer = removed.getValue("devices").jsonArray.single { it.jsonObject["deviceID"]?.jsonPrimitive?.content == remote }.jsonObject
        assertEquals(e["addresses"], peer["addresses"])
        assertFalse(peer.getValue("introducer").jsonPrimitive.boolean)
        assertFalse(peer.getValue("autoAcceptFolders").jsonPrimitive.boolean)
        assertEquals(original, e.toString())
        assertEquals(listOf("dynamic"), SyncEngineConfiguration.addresses(enrollment("empty"), null).map { it.jsonPrimitive.content })
    }
    @Test fun replacingOneFolderPreservesOthersAndRejectsInvalidIdentity() {
        val a = SyncEngineConfiguration.apply(config(), enrollment("a"), own, "/a", false, null)
        val both = SyncEngineConfiguration.apply(a, enrollment("b"), own, "/b", false, null)
        val again = SyncEngineConfiguration.apply(both, enrollment("a"), own, "/a", true, null)
        assertEquals(2, again.getValue("folders").jsonArray.size)
        assertEquals(both["options"], again["options"])
        assertFailsWith<IllegalStateException> { SyncEngineConfiguration.apply(config(), enrollment("a"), remote, "/a", false, null) }
        assertFailsWith<IllegalArgumentException> { SyncEngineConfiguration.apply(config(), enrollment("../a"), own, "/a", false, null) }
    }
}
