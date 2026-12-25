package com.hea.cli.mobile.storage

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.mobile.client.LocalOriginal
import com.hea.cli.mobile.client.LocalOriginalKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking

import java.io.File
import java.nio.file.Files
import kotlin.test.*

class AndroidLocalRemovalTest {
    private fun fixture(test: (File) -> Unit) {
        val area = File("build/tmp/local-removal").apply { mkdirs() }
        val root = Files.createTempDirectory(area.toPath(), "scope-").toFile()
        try { test(root) } finally { erasePrivateTree(root) }
    }

    private fun File.writeSample(name: String): File = resolve(name).also {
        requireNotNull(it.parentFile).mkdirs()
        it.writeText(name)
    }

    @Test fun proofsRequireTheActualBytesAndStayInOneAccount() = fixture { area ->
        val root = area.canonicalFile
        val one = AccountScope(ServerIdentity("device"), "123456")
        val two = AccountScope(one.server, "654321")
        val source = root.writeSample("original")
        val original = LocalOriginal("ref", LocalOriginalKind.OFFLINE, source.length(), source.lastModified(), "item")
        val destination = root.resolve("public")
        val copies = RemovalCopies { destination.inputStream() }
        runBlocking {
            destination.writeText("different")
            assertNull(copies.verify(one, original, source, "export"))
            destination.writeBytes(source.readBytes())
            assertEquals("export", copies.verify(one, original, source, "export"))
            assertNull(copies.verify(two, original, source))
            destination.writeText("wrong123")
            assertNull(copies.verify(one, original, source))
            destination.writeBytes(source.readBytes())
            assertEquals("export", copies.verify(one, original, source))
            destination.delete()
            assertNull(copies.verify(one, original, source))
            destination.writeBytes(source.readBytes())
            copies.clear(one)
            assertNull(copies.verify(one, original, source))
            val cancelled = RemovalCopies { throw CancellationException() }
            assertFailsWith<CancellationException> { cancelled.verify(one, original, source, "other") }
        }
    }

    @Test fun partialExportNeverCoversAnotherFileOrAReplacedSource() = fixture { area ->
        val root = area.canonicalFile
        val scope = AccountScope(ServerIdentity("device"), "123456")
        val source = root.writeSample("source")
        val original = LocalOriginal("ref", LocalOriginalKind.UPLOAD, source.length(), source.lastModified(), "item")
        val destination = root.resolve("public").apply { writeBytes(source.readBytes()) }
        val copies = RemovalCopies { destination.inputStream() }
        runBlocking {
            assertNotNull(copies.verify(scope, original, source, "export"))
            assertNull(copies.verify(scope, original.copy(id = "another"), source))
            source.writeText("edited")
            assertTrue(source.setLastModified(original.modified))
            destination.writeBytes(source.readBytes())
            assertNull(copies.verify(scope, original, source))
        }
    }

    @Test fun checksEveryHiddenOriginalButDoesNotFollowLinksOrCountMarker() = fixture { area ->
        val root = area.canonicalFile
        val files = root.resolve("files")
        assertTrue(localFilesUnder(root, files, LocalOriginalKind.SYNC).isEmpty())
        val marker = root.writeSample("files/.stfolder/flashnas-root")
        marker.writeText(java.util.UUID.randomUUID().toString())
        val hidden = root.writeSample("files/.nested/.original")
        assertEquals(listOf(hidden), localFilesUnder(root, files, LocalOriginalKind.SYNC))
        val inside = root.writeSample("files/.stfolder/private.txt")
        marker.writeText("unexpected")
        assertEquals(setOf(hidden, inside, marker), localFilesUnder(root, files, LocalOriginalKind.SYNC).toSet())
        assertFailsWith<CancellationException> {
            localFilesUnder(root, files, LocalOriginalKind.SYNC) { throw CancellationException() }
        }
        Files.createSymbolicLink(files.resolve("link").toPath(), root.toPath())
        assertFails { localFilesUnder(root, files, LocalOriginalKind.SYNC) }
    }

    @Test fun accountRemovalAndDeviceRemovalKeepUnattributedLegacySharesAndOtherDevices() = fixture { root ->
        val first = AccountScope(ServerIdentity("one"), "123456")
        val peer = AccountScope(first.server, "123457")
        val other = AccountScope(ServerIdentity("two"), "123456")
        val old = root.writeSample("mobile-client/share/${java.util.UUID.randomUUID()}/old.jpg")
        val zip = root.writeSample("mobile-client/share/diagnostics-legacy.zip")
        val external = root.resolve("external")
        for (base in listOf(root, external)) {
            fun tree(scope: AccountScope) = if (base == root) accountShareRoot(base, scope)
                else File(base, "mobile-client/servers/${storageKey(scope.server.deviceId)}/accounts/${storageKey(scope.userId)}")
            val original = tree(first).writeSample("work/file")
            val second = tree(peer).writeSample("work/file")
            val keep = tree(other).writeSample("work/file")
            eraseAccountTree(tree(first))
            assertFalse(original.exists())
            assertTrue(second.isFile && keep.isFile)
            eraseAccountTree(tree(first))
            eraseAccountTree(tree(peer))
            assertFalse(tree(first).parentFile!!.parentFile!!.exists())
            assertTrue(keep.isFile && old.isFile && zip.isFile)
        }
    }

    @Test fun scopedDeletionRejectsAliasInParent() = fixture { root ->
        val outside = root.writeSample("keep/accounts/id/offline/only")
        val servers = root.resolve("servers").apply { mkdir() }
        Files.createSymbolicLink(servers.resolve("alias").toPath(), root.resolve("keep").toPath().toAbsolutePath())
        assertFails { eraseAccountTree(servers.resolve("alias/accounts/id")) }
        assertTrue(outside.isFile)
    }

    @Test fun privateDeletionDoesNotFollowUserFolderLinksOrTouchOtherAccounts() = fixture { root ->
        val account = root.resolve("servers/a/accounts/user")
        val other = root.writeSample("servers/a/accounts/peer/identity.json")
        val external = root.writeSample("phone/old/photo.jpg")
        val marker = root.writeSample("phone/old/.stfolder/flashnas-root")
        val unrelated = root.writeSample("servers/b/accounts/user/identity.json")
        account.writeSample("identity.json")
        account.writeSample("metadata/credentials/grant.json")
        account.writeSample("database/client.db")
        account.writeSample("offline/private.dat")
        Files.createSymbolicLink(account.resolve("link").toPath(), requireNotNull(external.parentFile).toPath().toAbsolutePath())
        erasePrivateTree(account, keepIdentityUntilLast = true)
        pruneAccountContainers(account)
        assertFalse(account.exists())
        for (file in listOf(external,marker,other,unrelated)) assertEquals(file.relativeTo(root).path, file.readText())
    }

    @Test fun retryCleansEmptyDeviceContainersAndPreservesAllOtherRoots() = fixture { root ->
        val account = root.resolve("servers/a/accounts/last")
        val server = root.resolve("servers/a")
        val other = root.writeSample("servers/b/accounts/last/cache/item")
        account.writeSample("work/tmp")
        repeat(2) {
            erasePrivateTree(account.resolve("work"))
            pruneAccountContainers(account)
            assertFalse(server.exists())
            assertEquals("servers/b/accounts/last/cache/item", other.readText())
        }
    }
}
