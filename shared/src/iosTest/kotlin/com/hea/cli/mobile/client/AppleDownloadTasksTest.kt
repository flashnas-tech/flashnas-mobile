@file:OptIn(
    kotlinx.cinterop.ExperimentalForeignApi::class,
    kotlinx.coroutines.ExperimentalCoroutinesApi::class,
    kotlinx.coroutines.ObsoleteCoroutinesApi::class,
)

package com.hea.cli.mobile.client

import com.hea.cli.common.logging.LogSink
import com.hea.cli.common.scope.*
import com.hea.cli.fs.*
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.Outcome
import com.hea.cli.mobile.app.IosFileSystem
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import platform.Foundation.*

class AppleDownloadTasksTest {
    private class Fixture(
        override val scope: AccountScope = AccountScope(ServerIdentity("download-fixture"), "user"),
        val root: String = NSTemporaryDirectory() + "download-runtime-${uuid()}",
    ) : FsRemoteSource, FsNativeContentAccess, FsNetworkState {
        val content = AppleFsStore(scope, root)
        val bytes = ByteArray(256 * 1024) { (it % 251).toByte() }
        var fetches = 0
        var cancellations = 0
        var notices = 0
        var clears = 0
        var recordingsPublished = 0
        var wait: CompletableDeferred<Unit>? = null
        var failure: String? = null
        var authorized = true
        val filesystem = IosFileSystem(content, this, this, this, LogSink {})

        suspend fun open() =
            AppleDownloadTasks.open(scope, root, filesystem, content, { authorized }, { notices++ }, { clears++ },
                recordingPublished = { recordingsPublished++ })

        override suspend fun isOnline() = true

        override suspend fun fetchNative(
            path: AccessPath,
            variant: FsContentVariant,
        ): FsResult<FsNativeContent> {
            fetches++
            try {
                wait?.await()
            } catch (e: CancellationException) {
                cancellations++
                throw e
            }
            failure?.let {
                return FsResult.Failure(FsError.RemoteFailure(it))
            }
            val reservation = content.reserveStage()
            val file = reservation.file
            bytes.data().writeToFile(file, true)
            return FsResult.Success(
                content.stage(
                    reservation,
                    AppleNetwork.Metadata(bytes.size.toLong(), "application/octet-stream", null),
                )
            )
        }

        override suspend fun retainNative(
            path: AccessPath,
            variant: FsContentVariant,
            content: FsNativeContent,
        ) = this.content.retain(path, variant, content)

        override suspend fun releaseNative(ref: ContentRef) = content.release(ref)

        override suspend fun directory(
            path: AccessPath,
            options: FsListOptions,
        ): FsResult<FsRead<FsDirectory>> = error("unused")

        override suspend fun stat(path: AccessPath): FsResult<FsRead<FsNode>> = error("unused")

        override suspend fun read(
            path: AccessPath,
            variant: FsContentVariant,
        ): FsResult<FsRead<RemoteContent>> {
            fetches++
            try { wait?.await() } catch (e: CancellationException) { cancellations++; throw e }
            failure?.let { return FsResult.Failure(FsError.RemoteFailure(it)) }
            return FsResult.Success(FsRead(RemoteContent(object : com.hea.cli.protocol.common.BinarySource {
                override val sizeBytes = bytes.size.toLong()
                override suspend fun open(offset: Long): com.hea.cli.protocol.common.BinaryReader = object : com.hea.cli.protocol.common.BinaryReader {
                    var position = offset.toInt()
                    override suspend fun read(maxBytes: Int): ByteArray? {
                        if (position == bytes.size) return null
                        val end = minOf(bytes.size, position + maxBytes)
                        return bytes.copyOfRange(position, end).also { position = end }
                    }
                    override suspend fun close() { }
                }
            }, bytes.size.toLong(), revision="fixture-v1"), FsSource.REMOTE, nowMillis(), false))
        }

        override suspend fun delete(
            paths: List<AccessPath>,
            permanent: Boolean,
        ): FsResult<FsMutationReceipt> = error("unused")

        override suspend fun restore(
            paths: List<AccessPath>,
            overwrite: Boolean,
        ): FsResult<FsMutationReceipt> = error("unused")
    }

    private suspend fun onMain(block: suspend () -> Unit) {
        val dispatcher = newSingleThreadContext("download-test-main")
        Dispatchers.setMain(dispatcher)
        try {
            withContext(Dispatchers.Main) { block() }
        } finally {
            Dispatchers.resetMain()
            dispatcher.close()
        }
    }

    private suspend fun waitFor(predicate: suspend () -> Boolean) =
        withTimeout(10_000) { while (!predicate()) delay(15) }

    private val path = "/spaces/sp_user/files/照片.bin"

    @Test
    fun recordingPublicationDoesNotReplaceAnUnresolvedFailureOrReplayWhenCleared() = runTest {
        onMain {
            val fixture = Fixture()
            val runtime = fixture.open()
            try {
                runtime.setForeground(true)
                fixture.failure = "permission_denied"
                val failed = runtime.enqueue(path)
                waitFor { fixture.notices == 1 }
                fixture.failure = null
                val node = FsNode("n", null, "clip.mp4", AccessPath("/spaces/sp_user/files/clip.mp4"),
                    FsNodeKind.FILE, sizeBytes = fixture.bytes.size.toLong(), revision = "fixture-v1")
                runtime.downloadRecording("first", node)
                waitFor { runtime.recordingStates(listOf("first"), false)["first"]?.jsonPrimitive?.content == "SUCCEEDED" }
                // Wait for a subsequent task to leave the queue before clearing the existing failure.
                val unrelated = runtime.enqueue("/spaces/sp_user/files/other.bin")
                waitFor { runtime.page(1, "all").items.any { it.id == unrelated && it.state == "SUCCEEDED" } }
                assertEquals(0, fixture.recordingsPublished)
                runtime.control(failed, "cancel")
                runtime.recordingStates(listOf("first"), true)
                assertEquals(0, fixture.recordingsPublished)
                runtime.downloadRecording("second", node)
                waitFor { fixture.recordingsPublished == 1 }
                assertEquals(1, fixture.notices)
            } finally { runtime.close() }
        }
    }

    @Test
    fun sameMinuteRecordingsOpenByIdWithoutRemoteReadsAcrossReopenAndAccountSwitch() = runTest {
        onMain {
            val fixture = Fixture()
            val copies = mutableMapOf<String, ByteArray>()
            var runtime = fixture.open()
            try {
                runtime.setForeground(true)
                for (id in listOf("segment-1", "segment-10")) {
                    val node = FsNode(
                        id, null, "clip.mp4", AccessPath("/spaces/sp_user/files/$id/clip.mp4"),
                        FsNodeKind.FILE, sizeBytes = fixture.bytes.size.toLong(), revision = "fixture-v1",
                        modifiedAt = "2026-12-19T01:02:03Z",
                    )
                    fixture.bytes[0] = id.length.toByte()
                    copies[id] = fixture.bytes.copyOf()
                    runtime.downloadRecording(id, node)
                    waitFor { runtime.recordingStates(listOf(id), false)[id]?.jsonPrimitive?.content == "SUCCEEDED" }
                }
                assertEquals(2, fixture.fetches)
                runtime.close()
                for (scope in listOf(
                    AccountScope(fixture.scope.server, "other"),
                    AccountScope(ServerIdentity("other-nas"), fixture.scope.userId),
                )) {
                    val other = Fixture(scope, fixture.root).open()
                    try {
                        assertTrue(other.recordingStates(copies.keys.toList(), true).values.all { it == JsonNull })
                        for (id in copies.keys) {
                            val result = other.openRecording(id) { fail("opened another account's copy") }
                            assertEquals("UNAVAILABLE", result["state"]?.jsonPrimitive?.content)
                        }
                    } finally {
                        other.close()
                    }
                }
                fixture.failure = "network_failed"
                runtime = fixture.open()
                val files = runtime.page(1, "all").items.map { assertNotNull(it.file) }.toSet()
                assertEquals(2, files.size)
                val presented = mutableSetOf<String>()
                for ((id, expected) in copies) {
                    val result = runtime.openRecording(id) { file ->
                        assertTrue(file in files && presented.add(file))
                        assertContentEquals(expected, NSData.dataWithContentsOfFile(file)!!.bytesArray())
                        true
                    }
                    assertEquals(buildJsonObject { put("opened", true) }, result)
                }
                assertEquals(files, presented)
                assertEquals(2, fixture.fetches)
            } finally {
                runtime.close()
            }
        }
    }

    @Test
    fun recordingReceiptsResolveOnlyCommittedCopiesAndKeepMissingAttempts() = runTest {
        onMain {
            val fixture = Fixture()
            val node = FsNode(
                "segment", null, "clip.mp4", AccessPath("/spaces/sp_user/files/clip.mp4"),
                FsNodeKind.FILE, sizeBytes = fixture.bytes.size.toLong(), revision = "fixture-v1",
            )
            var runtime = fixture.open()
            val id = "recording-1"
            suspend fun status() = runtime.recordingStates(listOf(id), details = true).getValue(id).jsonObject
            try {
                fixture.wait = CompletableDeferred()
                runtime.setForeground(true)
                runtime.downloadRecording(id, node)
                waitFor { fixture.fetches == 1 }
                runtime.downloadRecording(id, node)
                assertEquals(1, runtime.page(1, "all").items.size)
                assertEquals(0, fixture.recordingsPublished)
                assertEquals("UNAVAILABLE", runtime.openRecording(id) { fail("unfinished") }["state"]?.jsonPrimitive?.content)
                fixture.wait!!.complete(Unit)
                waitFor { status()["state"]?.jsonPrimitive?.content == "SUCCEEDED" }
                waitFor { fixture.recordingsPublished == 1 }
                assertEquals(setOf("state", "inApp"), status().keys)
                assertTrue(status().getValue("inApp").jsonPrimitive.boolean)
                val saved = assertNotNull(runtime.page(1, "all").items.single().file)
                assertEquals("SUCCEEDED", runtime.recordingStates(listOf(id), false)[id]?.jsonPrimitive?.content)
                runtime.close()
                runtime = fixture.open()
                assertEquals(JsonNull, runtime.recordingStates(listOf("recording-2"), true)["recording-2"])
                assertEquals("UNAVAILABLE", runtime.openRecording(saved) { fail("path accepted") }["state"]?.jsonPrimitive?.content)
                val opened = runtime.openRecording(id) { path ->
                    assertEquals(saved, path)
                    assertContentEquals(fixture.bytes, NSData.dataWithContentsOfFile(path)!!.bytesArray())
                    true
                }
                assertEquals(buildJsonObject { put("opened", true) }, opened)
                assertEquals(1, fixture.fetches)
                assertTrue(NSFileManager.defaultManager.moveItemAtPath(saved, "$saved.moved", null))
                assertEquals("MISSING", status().getValue("state").jsonPrimitive.content)
                assertEquals("MISSING", runtime.openRecording(id) { fail("missing file") }["state"]?.jsonPrimitive?.content)
                assertEquals(1, fixture.fetches)
                assertEquals(1, fixture.recordingsPublished, "reopen, status, playback and missing file must not publish again")
                runtime.setForeground(true)
                runtime.downloadRecording(id, node)
                waitFor { status()["state"]?.jsonPrimitive?.content == "SUCCEEDED" }
                assertEquals(2, runtime.page(1, "all").items.size)
                assertEquals(2, fixture.fetches)
                assertTrue(runtime.openRecording(id) { it != saved }.getValue("opened").jsonPrimitive.boolean)
                waitFor { fixture.recordingsPublished == 2 }
            } finally {
                runtime.close()
            }
        }
    }

    @Test
    fun completedFileAndTaskSurviveNewRuntimeWithoutSuccessNotice() = runTest {
        onMain {
            val fixture = Fixture()
            var runtime = fixture.open()
            try {
                runtime.setForeground(true)
                val id = runtime.enqueue(path)
                waitFor {
                    runtime.page(1, "all").items.any { it.id == id && it.state == "SUCCEEDED" }
                }
                val before = runtime.page(1, "all").items.single()
                assertContentEquals(
                    fixture.bytes,
                    NSData.dataWithContentsOfFile(assertNotNull(before.file))!!.bytesArray(),
                )
                assertEquals(0, fixture.notices)
                runtime.close()
                runtime = fixture.open()
                val after = runtime.page(1, "all").items.single()
                assertEquals(id, after.id)
                assertEquals(before.file, after.file)
                assertContentEquals(
                    fixture.bytes,
                    NSData.dataWithContentsOfFile(assertNotNull(after.file))!!.bytesArray(),
                )
                assertEquals(1, fixture.fetches)
            } finally {
                runtime.close()
            }
        }
    }

    @Test
    fun pauseResumeAndCancellationUseSharedPersistentState() = runTest {
        onMain {
            val fixture = Fixture()
            fixture.wait = CompletableDeferred()
            val runtime = fixture.open()
            try {
                runtime.setForeground(true)
                val id = runtime.enqueue(path)
                waitFor { fixture.fetches == 1 }
                runtime.control(id, "pause")
                waitFor { fixture.cancellations == 1 }
                assertEquals("PAUSED", runtime.page(1, "all").items.single().state)
                runtime.control(id, "resume")
                waitFor { fixture.fetches == 2 }
                runtime.control(id, "cancel")
                waitFor { fixture.cancellations == 2 }
                assertEquals("CANCELLED", runtime.page(1, "all").items.single().state)
                assertEquals(0, fixture.notices)
            } finally {
                runtime.close()
            }
        }
    }

    @Test
    fun backgroundYieldsAndLogoutDoesNotAutoResume() = runTest {
        onMain {
            val fixture = Fixture()
            fixture.wait = CompletableDeferred()
            var runtime = fixture.open()
            try {
                runtime.setForeground(true)
                runtime.enqueue(path)
                waitFor { fixture.fetches == 1 }
                runtime.setForeground(false)
                waitFor {
                    fixture.cancellations == 1 &&
                        runtime.page(1, "all").items.single().state == "QUEUED"
                }
                runtime.setForeground(true)
                waitFor { fixture.fetches == 2 }
                runtime.close()
                runtime = fixture.open()
                runtime.setForeground(true)
                delay(80)
                assertEquals("PAUSED", runtime.page(1, "all").items.single().state)
                assertEquals(2, fixture.fetches)
            } finally {
                runtime.close()
            }
        }
    }

    @Test
    fun failureNotifiesOnceAndExplicitRetryCanSucceed() = runTest {
        onMain {
            val fixture = Fixture()
            fixture.failure = "permission_denied"
            val runtime = fixture.open()
            try {
                runtime.setForeground(true)
                val id = runtime.enqueue(path)
                waitFor {
                    runtime.page(1, "all").items.singleOrNull()?.state == "FAILED" &&
                        fixture.notices == 1
                }
                assertEquals(1, fixture.fetches)
                val clearsBefore = fixture.clears
                fixture.failure = null
                runtime.control(id, "retry")
                waitFor { runtime.page(1, "all").items.single().state == "SUCCEEDED" }
                waitFor { fixture.clears > clearsBefore }
                assertEquals(1, fixture.notices)
            } finally {
                runtime.close()
            }
        }
    }

    @Test
    fun cancellingOneFailureKeepsOtherAndColdStartDoesNotRepublish() = runTest {
        onMain {
            val fixture = Fixture()
            fixture.failure = "permission_denied"
            var runtime = fixture.open()
            try {
                runtime.setForeground(true)
                val first = runtime.enqueue(path)
                val second = runtime.enqueue("/spaces/sp_user/files/second.bin")
                waitFor { runtime.page(1, "failed").items.size == 2 && fixture.notices == 2 }
                val before = fixture.clears
                runtime.control(first, "cancel")
                assertEquals(before, fixture.clears)
                runtime.close()
                runtime = fixture.open()
                assertEquals(2, fixture.notices, "cold open must not repost dismissed historical failures")
                assertEquals(before, fixture.clears, "other persisted failure still exists")
                runtime.control(second, "cancel")
                assertEquals(before + 1, fixture.clears)
                runtime.close()
                runtime = fixture.open()
                assertEquals(before + 2, fixture.clears, "new owner withdraws a stale OS notice when no problem remains")
                assertEquals(2, fixture.notices)
            } finally {runtime.close()}
        }
    }

    @Test
    fun authenticationCloseWaitsForTransferAndReopensOnlyAfterAuthorization() = runTest {
        onMain {
            val fixture = Fixture()
            fixture.wait = CompletableDeferred()
            var runtime = fixture.open()
            try {
                runtime.setForeground(true)
                val id = runtime.enqueue(path)
                waitFor { fixture.fetches == 1 }
                fixture.authorized = false
                runtime.close(authentication = true)
                assertEquals(1, fixture.cancellations)
                runtime = fixture.open()
                runtime.setForeground(true)
                assertEquals("WAITING_AUTHENTICATION", runtime.page(1, "all").items.single().state)
                assertFails { runtime.enqueue(path) }
                runtime.close(authentication = true)
                fixture.authorized = true
                fixture.wait = null
                runtime = fixture.open()
                runtime.setForeground(true)
                waitFor { runtime.page(1, "all").items.single().state == "SUCCEEDED" }
                assertEquals(id, runtime.page(1, "all").items.single().id)
                assertEquals(0, fixture.notices)
            } finally {
                runtime.close()
            }
        }
    }

    @Test
    fun enqueueAfterDrainIsNotLostAndTerminalFiltersAreDisjoint() = runTest {
        onMain {
            val fixture = Fixture()
            val runtime = fixture.open()
            try {
                runtime.setForeground(true)
                repeat(8) { index ->
                    runtime.enqueue(path)
                    waitFor { runtime.page(1, "finished").items.size == index + 1 }
                }
                assertTrue(runtime.page(1, "failed").items.isEmpty())
                assertTrue(runtime.page(1, "cancelled").items.isEmpty())
                assertTrue(runtime.page(1, "active").items.isEmpty())
                assertEquals(0, fixture.notices)
            } finally {
                runtime.close()
            }
        }
    }

    @Test
    fun manualUploadOwnsPrivateSourceAcrossPauseAndReopen() = runTest {
        onMain {
            val fixture = Fixture()
            val original = fixture.root + "/original.bin"
            fixture.bytes.data().writeToFile(original, true)
            var runtime = fixture.open()
            try {
                val id = runtime.enqueueUpload(original, "copy.bin", "/spaces/sp_user/files")
                assertTrue(runtime.page(1,"all","download").items.isEmpty())
                assertEquals(id,runtime.page(1,"all","upload").items.single().id)
                runtime.control(id,"pause")
                runtime.close()
                // Changing the provider's original must not change the staged private source.
                byteArrayOf(9).data().writeToFile(original, true)
                runtime = fixture.open()
                assertEquals("PAUSED",runtime.page(1,"all","upload").items.single().state)
                val store = AppleTaskStore.open(fixture.scope, fixture.root)
                val record = try {(store.get(TaskRef(fixture.scope,id)) as Outcome.Success).value!!} finally {store.close()}
                val source = (record.request.payload as TaskPayload.Upload).source.id
                val account = sha256(AppleIO.json(listOf(fixture.scope.server.deviceId,fixture.scope.userId)).bytesArray())
                val privateFile = "${fixture.root}/accounts/$account/uploads/$source/source"
                assertEquals(fixture.bytes.size.toLong(),AppleIO.size(privateFile))
                runtime.control(id,"cancel")
                assertFalse(AppleIO.regular(privateFile))
                assertTrue(AppleIO.regular(original),"cancellation must preserve the provider original")
            } finally {runtime.close()}
        }
    }
}
