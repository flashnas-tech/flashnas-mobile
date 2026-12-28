package com.hea.cli.mobile.miniapp

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class RemovalSyncLinksTest {
    private val link = RemovalSyncLink("photos", "mine", "nas-key", 7)
    private val other = RemovalSyncLink("books", "second", "nas-key", 1)

    private fun status(vararg members: String, revision: Long = 8, folder: String = "photos") = buildJsonObject {
        put("folderId", folder)
        put("available", true)
        put("location", buildJsonObject { put("spaceId","files"); put("path",folder) })
        put("state", "waiting")
        put("revision", revision)
        put("devices", buildJsonArray { members.forEach { add(buildJsonObject { put("enrollmentId", it) }) } })
    }
    private fun list(vararg folders: JsonObject) = buildJsonObject {
        put("available", true); put("folders", JsonArray(folders.toList()))
    }

    @Test fun revokeOnlyThisSessionAndKeepOtherPhonesAndFolders() = runTest {
        val calls = mutableListOf<String>()
        val wire = AccessWire { method, request, mutation ->
            calls += method
            assertEquals(method == "sync.revoke", mutation)
            when (method) {
                "sync.list" -> list(status("mine", "other"), status("another",folder="books"))
                "sync.status" -> {
                    assertEquals(JsonObject(link.receipt() - "revision"), request)
                    status("mine")
                }
                "sync.revoke" -> {
                    assertEquals(buildJsonObject {
                        put("operationId", "op"); put("folderId", "photos")
                        put("enrollmentId", "mine"); put("expectedRevision", 8)
                    }, request)
                    status("other",revision=9)
                }
                else -> error("Unexpected operation")
            }
        }
        wire.disconnectRemovalLinks(setOf(link)) { "op" }
        assertEquals(listOf("sync.list", "sync.status", "sync.revoke"), calls)
    }

    @Test fun lostResponseCanRetryWithoutTouchingAReplacementEnrollment() = runTest {
        var revoked = false
        var writes = 0
        val wire = AccessWire { method, _, _ -> when (method) {
            "sync.list" -> if (revoked) list(status("replacement",revision=9)) else list(status("mine"))
            "sync.status" -> status("mine")
            "sync.revoke" -> { writes++; revoked = true; error("reply lost") }
            else -> error("unexpected")
        } }
        assertFails { wire.disconnectRemovalLinks(setOf(link)) { "first" } }
        wire.disconnectRemovalLinks(setOf(link)) { error("unexpected replay") }
        assertEquals(1, writes)
    }

    @Test fun noWritesOnOfflineStaleWrongSessionOrAmbiguousStatus() = runTest {
        for (reply in listOf(buildJsonObject { put("available",false); put("folders",JsonArray(emptyList())) },
            list(status("mine", revision=6)), list(status("mine","mine")), list(status("mine")),
            list(status("mine"), status("second",folder="books")))) {
            var writes = 0
            val wire = AccessWire { method, params, mutation ->
                if (mutation) writes++
                if (method == "sync.list") reply else if (params["folderId"] == JsonPrimitive("photos") &&
                    reply.getValue("folders").jsonArray.size == 2) status("mine") else status("other")
            }
            assertFails { wire.disconnectRemovalLinks(setOf(link, other)) { "op" } }
            assertEquals(0, writes)
        }
    }

    @Test fun rejectUnconfirmedOrStaleRevokeAcknowledgement() = runTest {
        for (reply in listOf(status("mine",revision=9), status("other",revision=8),status("other",revision=9,folder="books"))) {
            val wire = AccessWire { method, _, _ -> when (method) {
                "sync.list" -> list(status("mine"))
                "sync.status" -> status("mine")
                else -> reply
            } }
            assertFails { wire.disconnectRemovalLinks(setOf(link)) { "op" } }
        }
    }

    @Test fun localReceiptsCoverPausedAndLegacyButNeverGuessFromFolderOrPendingJoin() = runTest {
        val saved = buildJsonObject { put("enrollment",link.receipt()); put("paused",true) }
        assertEquals(link, removalSyncLink(saved, null))
        assertEquals(link, removalSyncLink(saved, link.folder))
        assertFails { removalSyncLink(saved, "other") }
        assertFails { removalSyncLink(buildJsonObject { put("pending",link.receipt()) },link.folder) }
        assertEquals(link, removalSyncLink(buildJsonObject {
            put("pending",buildJsonObject { put("folderId",link.folder); put("expectedRevision",6) })
            put("phoneReceipt",link.receipt())
        },link.folder))
        assertNull(removalSyncLink(buildJsonObject { put("paused",true) },link.folder))
        val wire = AccessWire { _, _, _ -> error("unexpected call") }
        wire.disconnectRemovalLinks(emptySet()) { error("unexpected write") }
    }
}
