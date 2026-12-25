package com.hea.cli.mobile.ui

import android.content.ContentValues
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.backup.*
import com.hea.cli.mobile.client.AndroidServerClient
import com.hea.cli.mobile.client.valueOrThrow
import com.hea.cli.mobile.storage.AccountDatabase
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.URL
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/** Real MediaStore inventory and runtime scan; a remote-probe barrier controls cancellation timing. */
@RunWith(AndroidJUnit4::class)
class AuthorizationScanIntegrationTest {
    @Test fun peer401StopsBackupPlanningWithoutDisablingPolicyOrEnqueuingLateTasks(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val runtime = (context.applicationContext as AndroidClientApplication).client
        val port = InstrumentationRegistry.getArguments().getString("fixturePort")!!.toInt()
        require(port in 1024..65535)
        suspend fun control(path: String) = withContext(Dispatchers.IO) {
            JSONObject(URL("http://127.0.0.1:$port/$path").openConnection().apply {
                connectTimeout = 2_000; readTimeout = 2_000
            }.getInputStream().bufferedReader().use { it.readText() })
        }
        if (InstrumentationRegistry.getArguments().getString("cleanupFixture") == "true") {
            val selected = runtime.registry.selected().valueOrThrow() ?: return@runBlocking
            check(selected.server.deviceId == control("stats").getString("deviceId"))
            check(selected.server.deviceId.startsWith("ios-auth-"))
            runtime.logout(selected).valueOrThrow()
            runtime.credentials.remove(selected); runtime.sessions.remove(selected); runtime.registry.removeAccount(selected)
            return@runBlocking
        }
        check(runtime.currentAccount() == null && runtime.registry.selected().valueOrThrow() == null)
        control("allow")
        val client = AndroidServerClient(runtime)
        assertFalse(client.login("http://127.0.0.1:$port", "fixture-user", "fixture-password"))
        val account = runtime.currentAccount()!!
        val scope = account.session.account.scope
        check(scope.server.deviceId.startsWith("ios-auth-"))
        val locations = runtime.storage.locate(scope).valueOrThrow()
        val database = AccountDatabase.open(context, locations)
        val report = JSONObject().put("passed", false)
        val uris = mutableListOf<Uri>()
        val previousProbe = runtime.backupRemoteProbe
        var scan: Job? = null
        var stage = "prepare_media"
        try {
            val jpeg = java.io.ByteArrayOutputStream().use { out ->
                val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(android.graphics.Color.BLUE)
                bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out); bitmap.recycle(); out.toByteArray()
            }
            val folder = "Pictures/AuthScan-${UUID.randomUUID()}/"
            withContext(Dispatchers.IO) {
                repeat(MEDIA_COUNT) { n ->
                    val uri = requireNotNull(context.contentResolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, "auth-$n.jpg")
                        put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                        put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    }))
                    uris.add(uri)
                    context.contentResolver.openOutputStream(uri)!!.use { it.write(jpeg) }
                    context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                }
            }
            val bucket = context.contentResolver.query(uris.first(), arrayOf(MediaStore.Images.ImageColumns.BUCKET_ID), null, null, null)!!.use {
                check(it.moveToFirst()); it.getString(0)
            }
            val policy = BackupPolicy(scope, "auth-scan", BackupKind.PHOTO_BACKUP, true,
                listOf(BackupSource.MediaAlbum("external_primary:$bucket")), RemotePath("/spaces/sp_a1b2c3/files/Backup"),
                conditions = BackupConditions(network = NetworkRequirement.ANY, triggers = setOf(BackupTrigger.MANUAL)),
                transferLimits = TransferLimits(allowMeteredNetwork = true), profile = account.backupRoots.profile().valueOrThrow())
            account.backupPolicies.save(policy).valueOrThrow()
            // Inserting generated media emits OS media-change wakeups. Drain those own-scope
            // automatic windows before testing the explicit manual scan's cancellation.
            AndroidTaskScheduler(context).cancelAccount(scope).valueOrThrow()
            withTimeout(5_000) {
                while (withContext(Dispatchers.IO) { androidx.work.WorkManager.getInstance(context)
                    .getWorkInfosByTag(AndroidTaskScheduler.scopeTag(scope)).get().any { !it.state.isFinished } }) delay(20)
            }
            val entered = CompletableDeferred<Unit>()
            val stopped = CompletableDeferred<Unit>()
            val probes = AtomicInteger()
            runtime.backupRemoteProbe = { object : BackupRemoteProbe {
                override val scope = policy.scope
                override suspend fun probe(policy: BackupPolicy, item: BackupItem): Outcome<RemoteBackupProbe> {
                    probes.incrementAndGet(); entered.complete(Unit)
                    try { awaitCancellation() } finally { stopped.complete(Unit) }
                }
            } }
            stage = "scan_first_page"
            scan = launch { runtime.runBackup(scope, BackupTrigger.MANUAL).valueOrThrow() }
            withTimeout(15_000) { entered.await() }
            stage = "peer401"
            control("reject")
            val started = System.nanoTime()
            assertTrue(runCatching { client.refreshContext() }.isFailure)
            withTimeout(5_000) {
                scan.join(); stopped.await()
                while (runtime.currentAccount() != null) delay(10)
            }
            assertTrue(scan.isCancelled)
            assertEquals(1, probes.get())
            assertTrue(AndroidTaskStore(scope, database, {}).list(PageRequest(perPage = 10), emptySet()).valueOrThrow().items.isEmpty())
            assertEquals(policy, AndroidBackupPolicyStore(scope, database, {}).list().valueOrThrow().single())
            assertTrue(runtime.runBackup(scope, BackupTrigger.MANUAL) is Outcome.Failure)
            report.put("stopMillis", (System.nanoTime() - started) / 1_000_000).put("mediaCount", MEDIA_COUNT)
                .put("remoteProbes", probes.get()).put("lateQueuedTasks", 0).put("enabledPolicyPreserved", true).put("passed", true)
        } finally { withContext(NonCancellable) {
            report.put("lastStage", stage)
            File(context.getExternalFilesDir(null), "auth-scan-${UUID.randomUUID()}.json").writeText(report.toString(2))
            scan?.cancelAndJoin()
            runtime.backupRemoteProbe = previousProbe
            control("allow")
            withTimeoutOrNull(5_000) {
                AndroidTaskScheduler(context).cancelAccount(scope)
                runtime.currentAccount()?.let { runtime.close(it.session) }
                runtime.credentials.remove(scope); runtime.sessions.remove(scope); runtime.registry.removeAccount(scope)
            }
            database.close()
            withContext(Dispatchers.IO) { uris.forEach { context.contentResolver.delete(it, null, null) } }
        } }
    }
    private companion object { const val MEDIA_COUNT = 101 }
}
