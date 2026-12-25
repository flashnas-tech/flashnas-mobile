package com.hea.cli.mobile.ui

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.client.AndroidServerClient
import com.hea.cli.mobile.client.valueOrThrow
import com.hea.cli.mobile.interaction.AndroidDownloadDestinations
import com.hea.cli.mobile.storage.AccountDatabase
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import com.hea.cli.protocol.filecenter.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.JsonObject
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.URL
import java.util.UUID

/** Real product login + OS queue + CoreTaskExecutor + HTTP + MediaStore. No injected executor. */
@RunWith(AndroidJUnit4::class)
class AuthorizationTransferIntegrationTest {
    @Test fun peer401ClosesUploadAndDownloadSocketsAndPreservesConfirmedOffsets(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val runtime = (context.applicationContext as AndroidClientApplication).client
        check(runtime.currentAccount() == null && runtime.registry.selected().valueOrThrow() == null)
        val port = InstrumentationRegistry.getArguments().getString("fixturePort")!!.toInt()
        require(port in 1024..65535)
        suspend fun control(path: String): JSONObject = withContext(Dispatchers.IO) {
            JSONObject(URL("http://127.0.0.1:$port/$path").openConnection().apply {
                connectTimeout = 2_000; readTimeout = 2_000
            }.getInputStream().bufferedReader().use { it.readText() })
        }
        check(control("stats").getInt("uploadOpened") == 0)
        control("allow")
        val report = JSONObject().put("passed", false)
        var stage = "login"
        var scope: AccountScope? = null
        var database: AccountDatabase? = null
        var downloadRef: TaskRef? = null
        try {
            val client = AndroidServerClient(runtime)
            assertFalse(client.login("http://127.0.0.1:$port", "fixture-user", "fixture-password"))
            val account = runtime.currentAccount()!!
            scope = account.session.account.scope
            check(scope.server.deviceId.startsWith("ios-auth-"))
            val locations = runtime.storage.locate(scope).valueOrThrow()
            database = AccountDatabase.open(context, locations)
            val store = AndroidTaskStore(scope, database, {})
            val source = File(locations.offline.value, "auth-upload-${UUID.randomUUID()}.bin")
            source.outputStream().use { output -> repeat(32) { output.write(ByteArray(65536) { 7 }) } }
            val limits = TransferLimits(maxConcurrentJobs = 2, allowMeteredNetwork = true)
            val upload = store.insert(TaskRequest(scope, TaskPayload.Upload(account.content.reference(source),
                RemotePath("/spaces/sp_a1b2c3/files"), source.name, sourceMetadata = JsonObject(emptyMap())), "auth-upload", limits = limits)).valueOrThrow()
            val download = store.insert(TaskRequest(scope, TaskPayload.Download(DownloadRequest(DownloadSource.File(
                RemotePath("/spaces/sp_a1b2c3/files/auth-download.bin"))), null, null), "auth-download", limits = limits)).valueOrThrow()
            downloadRef = download.ref
            AndroidTaskScheduler(context).wake(scope).valueOrThrow()
            stage = "wait_transfer_checkpoints"
            withTimeout(15_000) {
                while (true) {
                    val stats = control("stats")
                    val row = store.get(download.ref).valueOrThrow()!!
                    if (stats.getInt("uploadBytes") > 65536 && (row.checkpoint?.completedBytes ?: 0) >= 1048576) break
                    delay(20)
                }
            }
            val uploadBefore = store.get(upload.ref).valueOrThrow()!!
            val downloadBefore = store.get(download.ref).valueOrThrow()!!
            assertEquals(TaskState.RUNNING, uploadBefore.state)
            assertEquals(TaskState.RUNNING, downloadBefore.state)
            assertEquals(0L, uploadBefore.checkpoint!!.completedBytes) // Sent but never acknowledged.
            assertEquals(0, control("stats").getInt("uploadClosed"))
            assertEquals(0, control("stats").getInt("downloadClosed"))
            stage = "peer401"
            control("reject")
            val started = System.nanoTime()
            val peer = runCatching { client.refreshContext() }
            assertTrue(peer.isFailure)
            withTimeout(5_000) {
                while (runtime.currentAccount() != null) delay(10)
                while (control("stats").let { it.getInt("uploadClosed") != 1 || it.getInt("downloadClosed") != 1 }) delay(10)
            }
            report.put("stopAndSocketCloseMillis", (System.nanoTime() - started) / 1_000_000)
            stage = "assert_checkpoints"
            val stopped = listOf(upload.ref, download.ref).map { store.get(it).valueOrThrow()!! }
            stopped.forEach { row ->
                assertEquals(TaskState.WAITING_AUTHENTICATION, row.state)
                assertEquals(0, row.attempts)
                assertTrue(runtime.openTaskEnvironment(row.ref) is Outcome.Failure)
            }
            val up = stopped[0].checkpoint!!; val down = stopped[1].checkpoint!!
            assertEquals(0L, up.completedBytes)
            assertEquals(uploadBefore.checkpoint!!.sourceMetadata, up.sourceMetadata)
            assertEquals(downloadBefore.checkpoint!!.transferId, down.transferId)
            assertTrue(down.completedBytes >= downloadBefore.checkpoint!!.completedBytes)
            val physical = AndroidDownloadDestinations(context, database, {}).resume(down.transferId!!).valueOrThrow()
            assertEquals(down.completedBytes, physical.completedBytes)
            assertFalse(physical.committed)
            assertNull(runtime.sessions.load(scope).valueOrThrow()!!.credential)
            report.put("uploadConfirmedBytes", up.completedBytes).put("downloadConfirmedBytes", down.completedBytes)
                .put("pendingMediaStorePreserved", true).put("stats", control("stats")).put("passed", true)
        } finally {
            report.put("lastStage", stage)
            File(context.getExternalFilesDir(null), "auth-transfer-${UUID.randomUUID()}.json").writeText(report.toString(2))
            control("allow")
            withTimeoutOrNull(5_000) {
                scope?.let { s ->
                    AndroidTaskScheduler(context).cancelAccount(s)
                    runtime.currentAccount()?.let { runtime.close(it.session) }
                    if (report.getBoolean("passed")) {
                        database?.let { db -> downloadRef?.let { ref ->
                            AndroidTaskStore(s, db, {}).get(ref).valueOrThrow()?.checkpoint?.transferId?.let {
                                AndroidDownloadDestinations(context, db, {}).cancel(it).valueOrThrow()
                            }
                        } }
                        runtime.credentials.remove(s); runtime.sessions.remove(s); runtime.registry.removeAccount(s)
                    }
                }
            }
            database?.close()
        }
    }
}
