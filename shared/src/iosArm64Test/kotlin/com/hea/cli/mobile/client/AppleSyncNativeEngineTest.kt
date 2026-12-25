@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hea.cli.mobile.client

import com.hea.cli.common.scope.*
import com.hea.cli.mobile.app.IosPlatformStorage
import com.hea.cli.mobile.miniapp.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import platform.Foundation.*
import kotlin.test.*

/** Real embedded engine through the product adapter/coordinator; no network peer or picker UI. */
class AppleSyncNativeEngineTest {
    @Test fun actualEngineRestoresFoldersIdentityAndIndependentPause() = runBlocking {
        val storage = IosPlatformStorage("sync-product-native-${uuid()}").also { it.prepare() }
        val peerRoot = "${storage.temporary}/peer"; AppleIO.mkdir(peerRoot)
        val peer = startAppleSyncEngine(peerRoot)
        val peerId = peer.deviceId; peer.close()
        val scope = AccountScope(ServerIdentity("native-test-nas"), "user")
        var chosen: NSURL? = null; var activeGrants = 0
        val grants = AppleSyncDirectoryGrants(storage.durable, "native-test-owner", { activeGrants++; true }, { activeGrants-- })
        val logs = IosDiagnosticLogs(storage, IosConsoleOutput { _, _ -> })
        val interaction = object : AppleSyncInteraction {
            override suspend fun directory() = chosen
            override suspend fun importFile(root: String, checkCurrent: () -> Unit) = false
            override suspend fun exportFile(path: String, checkCurrent: () -> Unit) = false
        }
        var engine: AppleSyncEngine? = null
        fun native() = AppleSyncNative(scope, storage.durable, interaction, {}, logs, grants = grants,
            engineFactory = { root -> startAppleSyncEngine(root).also { engine = it } })
        fun enrollment(id: String) = buildJsonObject {
            put("folderId", id); put("serverDeviceId", peerId); put("enrollmentId", "test-$id")
            put("addresses", JsonArray(listOf(JsonPrimitive("tcp://127.0.0.1:1"))))
        }
        var current = native()
        try {
            var identity: String? = null
            for (id in listOf("a", "b")) {
                val path = "${storage.temporary}/files/$id"; AppleIO.mkdir(path)
                chosen = NSURL.fileURLWithPath(path)
                current.select(id); current.directories("", 1, true); current.setLocation(path, false)
                val started = current.start()
                if (identity == null) identity = started else assertEquals(identity, started)
                current.save(buildJsonObject { put("enrollment", enrollment(id)); put("paused", false) })
                current.apply(enrollment(id), false)
                assertTrue("untouched-$id".encodeToByteArray().data().writeToFile("$path/note.md", true))
                current.scan()
            }
            val wire = AccessWire { _, _, _ -> error("restore must not enroll again") }
            val coordinator = SyncCoordinator(wire, current) {}
            coordinator.folder("a").pause(true)
            val config = engine!!.request("GET", "config")
            assertEquals(2, config.getValue("folders").jsonArray.size)
            assertTrue(config.getValue("folders").jsonArray.single { it.jsonObject["id"]?.jsonPrimitive?.content == "a" }.jsonObject.getValue("paused").jsonPrimitive.boolean)
            coordinator.suspendEngine(); assertEquals(0, activeGrants)
            current = native()
            val restored = SyncCoordinator(wire, current) {}
            restored.resume()
            assertEquals(identity, engine!!.deviceId)
            assertEquals("paused", restored.folder("a").status().getValue("state").jsonPrimitive.content)
            val reopened = engine!!.request("GET", "config")
            assertEquals(2, reopened.getValue("folders").jsonArray.size)
            assertFalse(reopened.getValue("folders").jsonArray.single { it.jsonObject["id"]?.jsonPrimitive?.content == "b" }.jsonObject.getValue("paused").jsonPrimitive.boolean)
            for (id in listOf("a", "b")) {
                assertEquals("untouched-$id", NSData.dataWithContentsOfFile("${storage.temporary}/files/$id/note.md")!!.bytesArray().decodeToString())
            }
            restored.suspendEngine(); assertEquals(0, activeGrants)
            val feedback = IosFeedbackPlatform(storage, logs).diagnosticLines().joinToString("\n")
            assertTrue(feedback.contains("ios.sync.engine"), "engine diagnostics must enter normal feedback")
            assertTrue(feedback.contains("stopped"))
            assertFalse(feedback.contains(storage.durable))
            assertFalse(feedback.contains(storage.temporary))
            assertFalse(feedback.contains(identity!!))
            assertFalse(feedback.contains(peerId))
            assertFalse(feedback.contains("note.md"))
            assertFalse(feedback.contains("127.0.0.1"))
        } finally {
            current.shutdown(); AppleIO.remove(storage.durable); AppleIO.remove(storage.temporary); AppleIO.remove(storage.cache)
        }
    }
}
