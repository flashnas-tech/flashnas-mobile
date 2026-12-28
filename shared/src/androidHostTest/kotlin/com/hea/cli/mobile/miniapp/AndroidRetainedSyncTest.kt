package com.hea.cli.mobile.miniapp

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.mobile.storage.erasePrivateTree
import com.hea.cli.mobile.storage.storageKey
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import kotlinx.serialization.json.*
import kotlin.test.*

class AndroidRetainedSyncTest {
    private val original = AccountScope(ServerIdentity("server-a"), "123456")
    private val peer = AccountScope(ServerIdentity("server-b"), "123456")
    private val certificate = storageKey("fixture certificate")

    private inner class Fixture(val root: File) {
        val source = root.resolve("account/sync")
        val peerRoot = root.resolve("other/sync")
        val retained = retainedSyncRoot(root, certificate)
        fun key(folder: String) = syncLocationKey(source.path, folder)
        fun other(folder: String) = syncLocationKey(peerRoot.path, folder)
        val transfer get() = AndroidRetainedSync(root, source, original) { check(it == peer); "peer-phone" }

        fun file(path: String, text: String) = source.resolve(path).apply {
            parentFile.mkdirs()
            writeText(text)
        }

        init {
            file("config/cert.pem", "fixture certificate")
            file("config/key.pem", "fixture key")
            file("config/config.xml", "old account peers")
            file("database/index", "one index")
            file("folders/private/files/pending", "not shared")
            root.resolve("external").writeText("original")
        }

        fun row(folder: String, legacy: Boolean = false): JsonObject {
            val prefix = if (legacy) "" else "folders/$folder/"
            file(prefix + "root-binding.json", """{"identity":"volume:x:1","marker":"proof","initialized":true}""")
            file(prefix + "state.json", """{"paused":true}""")
            fun member(scope: AccountScope) = buildJsonObject {
                put("device", scope.server.deviceId); put("user", scope.userId); put("grant", "grant-${scope.server.deviceId}")
            }
            return buildJsonObject {
                put("anchor",key(folder)); put("folderId",folder); put("certificate",certificate)
                put("identity","volume:x:1"); put("marker","proof"); put("path",root.resolve("external").path)
                put("members",buildJsonObject { put(key(folder),member(original)); put(other(folder),member(peer)) })
            }
        }

        fun plan(rows: JsonObject, operation: AndroidRetainedSync) =
            checkNotNull(releaseLocalBindings(rows, original, emptySet(), operation::retain, ::key))
    }

    private fun fixture(block: Fixture.() -> Unit) {
        val root = Files.createTempDirectory("retained-sync-").toFile().canonicalFile
        try { Fixture(root).block() } finally { erasePrivateTree(root) }
    }

    @Test fun reviewIsReadOnlyAndConfirmedRemovalPreservesOnlySharedEngine() = fixture {
        val rows = buildJsonObject {
            put(key("one"), row("one", legacy = true))
            put(key("two"), row("two"))
            put("unrelated", buildJsonObject { put("path", "untouched") })
        }
        val preview = plan(rows, transfer)
        assertFalse(retained.exists())
        assertEquals("one index", source.resolve("database/index").readText())
        val op = transfer
        val next = plan(rows, op)
        assertEquals(preview, next)
        op.publish(rows, next) { assertEquals(next, it) }
        assertEquals(rows["unrelated"], next["unrelated"])
        assertFalse(next.toString().contains("server-a"))
        assertFalse(source.resolve("database").exists())
        assertEquals("not shared", source.resolve("folders/private/files/pending").readText())
        assertEquals("one index", retained.resolve("database/index").readText())
        assertEquals("fixture key", retained.resolve("config/key.pem").readText())
        assertFalse(retained.resolve("config/config.xml").exists())
        for (folder in listOf("one","two")) {
            assertTrue(retained.resolve("folders/$folder/root-binding.json").isFile)
            assertFalse(retained.resolve("folders/$folder/state.json").exists())
            val group = next.getValue(syncLocationKey(retained.path, folder)).jsonObject
            val member = group.getValue("members").jsonObject.getValue(other(folder)).jsonObject
            assertEquals("grant-server-b", member.getValue("grant").jsonPrimitive.content)
            assertEquals(guestMobileId("peer-phone", original), member.getValue("mobileId").jsonPrimitive.content)
        }
        assertEquals(next, releaseLocalBindings(next, original, setOf("one", "two"), key = ::key))
        val last = checkNotNull(releaseLocalBindings(next, peer, emptySet(), key = ::other))
        AndroidRetainedSync(root, peerRoot, peer) { null }.publish(next, last) {}
        assertEquals(setOf("unrelated"), last.keys)
        assertFalse(retained.exists())
        assertEquals("original", root.resolve("external").readText())
    }

    @Test fun registryFailureRestoresIndexAndRetryDoesNotOverwriteIt() = fixture {
        val rows = buildJsonObject { put(key("one"),row("one")) }
        val first = transfer
        val next = plan(rows, first)
        assertFails { first.publish(rows, next) { error("storage full") } }
        assertEquals("one index", source.resolve("database/index").readText())
        assertFalse(retained.exists())
        val retry = transfer
        retry.publish(rows, plan(rows, retry)) {}
        assertEquals("one index", retained.resolve("database/index").readText())
        assertEquals("original", root.resolve("external").readText())
    }

    @Test fun activeEngineOrChangedProofCannotRemoveAccount() = fixture {
        val rows = buildJsonObject { put(key("one"),row("one")) }
        val first = transfer
        val next = plan(rows, first)
        var published = false
        RandomAccessFile(source.resolve("engine.lock"), "rw").use { file ->
            file.channel.lock().use { assertFails { first.publish(rows, next) { published = true } } }
        }
        assertFalse(published)
        assertFalse(retained.exists())
        file("folders/one/root-binding.json", """{"marker":"other","initialized":true}""")
        assertFails { plan(rows, transfer) }
        file("config/cert.pem", "other certificate")
        assertFails { plan(rows, transfer) }
        assertEquals("one index", source.resolve("database/index").readText())
    }

    @Test fun interruptedTransferResumesWithoutRecreatingAnEmptyIndex() = fixture {
        val rows = buildJsonObject { put(key("one"), row("one")) }
        retained.mkdirs()
        Files.move(source.resolve("database").toPath(), retained.resolve("database").toPath())
        assertFails { plan(rows, transfer) }
        retained.resolve("config").mkdirs()
        for (file in listOf("cert.pem", "key.pem"))
            source.resolve("config/$file").copyTo(retained.resolve("config/$file"))
        val op = transfer
        op.publish(rows, plan(rows, op)) {}
        assertEquals("one index", retained.resolve("database/index").readText())
        file("database/index", "conflicting index")
        assertFails { plan(rows, transfer) }
        assertEquals("one index", retained.resolve("database/index").readText())
    }

    @Test fun publishedIndexSurvivesAnUncertainReadBackAndLastMemberWaitsForEngine() = fixture {
        val rows = buildJsonObject { put(key("one"),row("one")) }
        val op = transfer
        val next = plan(rows, op)
        assertFails { op.publish(rows, next, canRollBack = { false }) { error("read-back unavailable") } }
        assertFalse(source.resolve("database").exists())
        assertEquals("one index", retained.resolve("database/index").readText())
        val last = checkNotNull(releaseLocalBindings(next, peer, emptySet(), key = ::other))
        val remove = AndroidRetainedSync(root, peerRoot, peer) { null }
        var committed = false
        RandomAccessFile(retained.resolve("engine.lock"), "rw").use { file ->
            file.channel.lock().use { assertFails { remove.publish(next, last) { committed = true } } }
        }
        assertFalse(committed)
        assertTrue(retained.exists())
        remove.publish(next, last) { committed = true }
        assertTrue(committed)
        assertFalse(retained.exists())
        assertEquals("original", root.resolve("external").readText())
    }
}
