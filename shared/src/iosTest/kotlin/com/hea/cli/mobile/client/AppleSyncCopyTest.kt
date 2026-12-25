@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package com.hea.cli.mobile.client

import kotlinx.coroutines.*
import platform.Foundation.*
import kotlin.test.*

class AppleSyncCopyTest {
    private fun largeSource(root: String): String {
        AppleIO.mkdir("$root/source"); AppleIO.mkdir("$root/destination")
        val path = "$root/source/payload.bin"
        check(AppleIO.fm.createFileAtPath(path, null, null))
        val handle = NSFileHandle.fileHandleForWritingAtPath(path)!!
        try {
            val block = ByteArray(65_536) { (it * 31).toByte() }
            repeat(1024) { AppleIO.write(handle, block) }
        } finally { AppleIO.close(handle) }
        return path
    }

    private suspend fun awaitPartialCopy(root: String) = withTimeout(20_000) {
        while (true) {
            val names = AppleIO.fm.contentsOfDirectoryAtPath("$root/destination", null).orEmpty().filterIsInstance<String>()
            val partial = names.singleOrNull { it.startsWith(".syncthing.flashnas-") && it.endsWith(".tmp") }
            val size = partial?.let { (AppleIO.fm.attributesOfItemAtPath("$root/destination/$it", null)?.get(NSFileSize) as? NSNumber)?.longLongValue }
            if (size != null && size > 0 && size < 67_108_864L) return@withTimeout
            delay(1)
        }
    }

    @Test fun cancellingDuringCopyRemovesPartialAndNeverPublishesTarget() = runBlocking {
        val root = NSTemporaryDirectory().trimEnd('/') + "/sync-copy-cancel-${uuid()}"
        var pending: Job? = null
        try {
            val source = largeSource(root)
            val copy = async(Dispatchers.Default) {
                AppleSyncCopy.copy(NSURL.fileURLWithPath(source), NSURL.fileURLWithPath("$root/destination")) {}
            }
            pending = copy
            awaitPartialCopy(root)
            copy.cancelAndJoin()
            assertTrue(copy.isCancelled)
            assertEquals(emptyList<Any>(), AppleIO.fm.contentsOfDirectoryAtPath("$root/destination", null))
            assertEquals(67_108_864L, (AppleIO.fm.attributesOfItemAtPath(source, null)!![NSFileSize] as NSNumber).longLongValue)
        } finally {
            withContext(NonCancellable) { pending?.cancelAndJoin() }
            AppleIO.remove(root)
        }
    }

    @Test fun destinationCreatedDuringCopyIsNeverOverwritten() = runBlocking {
        val root = NSTemporaryDirectory().trimEnd('/') + "/sync-copy-collision-${uuid()}"
        var pending: Job? = null
        try {
            val source = largeSource(root)
            val copy = async(Dispatchers.Default) {
                runCatching { AppleSyncCopy.copy(NSURL.fileURLWithPath(source), NSURL.fileURLWithPath("$root/destination")) {} }
            }
            pending = copy
            awaitPartialCopy(root)
            val existing = "Keep the concurrently created file".encodeToByteArray()
            assertTrue(existing.data().writeToFile("$root/destination/payload.bin", true))
            assertIs<IllegalStateException>(copy.await().exceptionOrNull())
            assertContentEquals(existing, NSData.dataWithContentsOfFile("$root/destination/payload.bin")!!.bytesArray())
            assertEquals(listOf("payload.bin"), AppleIO.fm.contentsOfDirectoryAtPath("$root/destination", null))
        } finally {
            withContext(NonCancellable) { pending?.cancelAndJoin() }
            AppleIO.remove(root)
        }
    }

    @Test fun coordinatedCopyPreservesBytesAndNeverOverwritesOrCommitsCancelledWork() = runBlocking {
        val root = NSTemporaryDirectory().trimEnd('/') + "/sync-copy-${uuid()}"
        AppleIO.mkdir("$root/source"); AppleIO.mkdir("$root/destination")
        val source = "$root/source/notes.md"
        val payload = ByteArray(262_177) { (it * 31).toByte() }
        try {
            assertTrue(payload.data().writeToFile(source, true))
            assertTrue(AppleSyncCopy.copy(NSURL.fileURLWithPath(source), NSURL.fileURLWithPath("$root/destination")) {})
            assertContentEquals(payload, NSData.dataWithContentsOfFile("$root/destination/notes.md")!!.bytesArray())
            assertTrue("new content".encodeToByteArray().data().writeToFile(source, true))
            assertFailsWith<IllegalStateException> { AppleSyncCopy.copy(NSURL.fileURLWithPath(source), NSURL.fileURLWithPath("$root/destination")) {} }
            assertContentEquals(payload, NSData.dataWithContentsOfFile("$root/destination/notes.md")!!.bytesArray())
            AppleIO.mkdir("$root/cancelled")
            assertFailsWith<CancellationException> { AppleSyncCopy.copy(NSURL.fileURLWithPath(source), NSURL.fileURLWithPath("$root/cancelled")) { throw CancellationException("session_closed") } }
            assertEquals(emptyList<Any>(), AppleIO.fm.contentsOfDirectoryAtPath("$root/cancelled", null))
            assertTrue(AppleIO.fm.createSymbolicLinkAtPath("$root/source/alias", source, null))
            assertFailsWith<IllegalStateException> { AppleSyncCopy.copy(NSURL.fileURLWithPath("$root/source/alias"), NSURL.fileURLWithPath("$root/cancelled")) {} }
            assertEquals(listOf("notes.md"), AppleIO.fm.contentsOfDirectoryAtPath("$root/destination", null))
        } finally { AppleIO.remove(root) }
    }
}
