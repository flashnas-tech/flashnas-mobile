package com.hea.cli.mobile.ui

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.common.scope.*
import com.hea.cli.common.storage.*
import com.hea.cli.fs.*
import com.hea.cli.mobile.storage.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import org.junit.Assert.*
import com.hea.cli.mobile.task.*

/** Two separate OS processes. The harness force-stops after prepare, without graceful cleanup. */
@RunWith(AndroidJUnit4::class)
class StagingRecoveryIntegrationTest {
    private inline fun <reified T> assertIs(value: Any?): T { assertTrue(value is T); return value as T }
    @Test fun interruptedWritesRecoverWithoutTouchingPublishedTasksOrUnknownFiles(): Unit = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val phase = InstrumentationRegistry.getArguments().getString("stagingPhase")!!
        require(phase == "prepare" || phase == "recover")
        val marker = File(context.getExternalFilesDir(null), "staging-crash-fixture.json")
        val evidence = if (phase == "prepare") {
            check(!marker.exists())
            JSONObject().put("device", "staging-crash-${UUID.randomUUID()}").put("pid", android.os.Process.myPid())
        } else JSONObject(marker.readText())
        val scope = AccountScope(ServerIdentity(evidence.getString("device")), "fixture")
        val locations = assertIs<Outcome.Success<AccountStorage>>(AndroidPlatformStorage(context).locate(scope)).value
        val db = AccountDatabase.open(context, locations)
        val caches = AndroidCacheManager(AndroidPlatformStorage(context))
        val access = AndroidContentAccess(context, locations, protect = caches::protect)
        val local = AndroidFsLocalStore(locations, db, access, caches, checkOpen = {})
        val offline = File(locations.offline.value)
        if (phase == "prepare") {
            val unknown = File(offline, "unknown-old.partial").also { it.writeText("keep-unknown") }
            evidence.put("unknown", unknown.absolutePath)
            val stalled = CompletableDeferred<Unit>()
            val remote = object : FsRemoteSource {
                override val scope = scope
                override suspend fun directory(path: AccessPath, options: FsListOptions): FsResult<FsRead<FsDirectory>> = error("unused")
                override suspend fun delete(paths: List<AccessPath>, permanent: Boolean): FsResult<FsMutationReceipt> = error("unused")
                override suspend fun restore(paths: List<AccessPath>, overwrite: Boolean): FsResult<FsMutationReceipt> = error("unused")
                override suspend fun stat(path: AccessPath): FsResult<FsRead<FsNode>> = error("unused")
                override suspend fun read(path: AccessPath, variant: FsContentVariant): FsResult<FsRead<RemoteContent>> {
                    val hanging = path.value == "/partial"
                    val source = object : BinarySource {
                        override val sizeBytes = 4L
                        override suspend fun open(offset: Long): BinaryReader = object : BinaryReader {
                            var read = false
                            override suspend fun read(maxBytes: Int): ByteArray? {
                                if (read) { if (hanging) { stalled.complete(Unit); awaitCancellation() }; return null }
                                read = true; return if (hanging) byteArrayOf(1, 2) else byteArrayOf(1, 2, 3, 4)
                            }
                            override suspend fun close() = Unit
                        }
                    }
                    return FsResult.Success(FsRead(RemoteContent(source, 4, "application/octet-stream", "v1"), FsSource.REMOTE, 1, false))
                }
            }
            val native = local.nativeContent(remote)
            // Deliberately survives instrumentation return until the external force-stop.
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { native.fetchNative(AccessPath("/partial"), FsContentVariant.ORIGINAL) }
            withTimeout(5_000) { stalled.await() }
            for (label in listOf("orphan", "task", "published")) {
                val value = assertIs<FsResult.Success<FsNativeContent>>(native.fetchNative(AccessPath("/$label"), FsContentVariant.ORIGINAL)).value
                evidence.put(label, access.privateFile(value.ref)!!.absolutePath)
                if (label == "task") {
                    val tasks = AndroidTaskStore(scope, db, {})
                    val inserted = assertIs<Outcome.Success<TaskRecord>>(tasks.insert(TaskRequest(scope,
                        TaskPayload.Upload(value.ref, RemotePath("/spaces/sp_fixture/files"), "fixture.bin"), "fixture-task"))).value
                    assertIs<Outcome.Success<Unit>>(tasks.update(inserted.copy(state = TaskState.PAUSED, revision = 1,
                        checkpoint = TaskCheckpoint(2, workContent = value.ref)), 0))
                    evidence.put("taskId", inserted.ref.id)
                }
                if (label == "published") {
                    val ticket = db.records().page("content-staging", 20, 0).single {
                        StagedContentCodec.decode(it.json, scope).ref == value.ref.id
                    }
                    assertIs<FsResult.Success<Unit>>(native.retainNative(AccessPath("/published"), FsContentVariant.ORIGINAL, value))
                    // Fault window: cache index committed, journal forget did not finish.
                    db.records().put(ticket)
                }
            }
            val partial = File(locations.cache.value, "buckets/file_content").listFiles()!!.single { it.name.endsWith(".blob.part") }
            assertEquals(2L, partial.length())
            evidence.put("partial", partial.absolutePath)
            assertEquals(4L, db.records().count("content-staging"))
            // Reopening resources within the same live process cannot reclaim active ownership.
            local.recoverStaging()
            assertTrue(partial.exists()); assertTrue(File(evidence.getString("orphan")).exists())
            marker.writeText(evidence.toString(2))
        } else {
            assertNotEquals(evidence.getInt("pid"), android.os.Process.myPid())
            val savedIndex = db.records().page("content", 20, 0).single()
            db.records().put(savedIndex.copy(json = "{}"))
            local.recoverStaging()
            assertTrue(File(evidence.getString("partial")).exists())
            assertTrue(File(evidence.getString("orphan")).exists())
            assertEquals(4L, db.records().count("content-staging"))
            db.records().put(savedIndex)
            val started = android.os.SystemClock.elapsedRealtime()
            AndroidFsLocalStore(locations, db, access, caches, checkOpen = {}).recoverStaging()
            assertFalse(File(evidence.getString("partial")).exists())
            assertFalse(File(evidence.getString("orphan")).exists())
            assertArrayEquals(byteArrayOf(1, 2, 3, 4), File(evidence.getString("task")).readBytes())
            assertNotNull(db.tasks().get(evidence.getString("taskId")))
            assertEquals("keep-unknown", File(evidence.getString("unknown")).readText())
            val published = requireNotNull(local.retainedContent(AccessPath("/published"), FsContentVariant.ORIGINAL))
            assertIs<FsResult.Success<FsRead<ContentRef>>>(published)
            assertArrayEquals(byteArrayOf(1, 2, 3, 4), File(evidence.getString("published")).readBytes())
            assertEquals(0L, db.records().count("content-staging"))
            evidence.put("recoveryMillis", android.os.SystemClock.elapsedRealtime() - started)
                .put("recoveredPid", android.os.Process.myPid()).put("corruptIndexPreservesAll", true).put("passed", true)
            File(context.getExternalFilesDir(null), "staging-crash-result.json").writeText(evidence.toString(2))
            db.close()
        }
    }
}
