package com.hea.cli.mobile.ui

import android.graphics.Bitmap
import android.graphics.Color
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.hea.cli.common.scope.*
import com.hea.cli.common.session.*
import com.hea.cli.fs.*
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.backup.BackupTrigger
import com.hea.cli.mobile.client.valueOrThrow
import com.hea.cli.mobile.task.*
import com.hea.cli.mobile.testhost.R
import com.hea.cli.protocol.common.*
import com.hea.cli.protocol.filecenter.*
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

/** Prepare then force-stop then verify: production UI + durable Room/content, no user account/network. */
@RunWith(AndroidJUnit4::class)
class OfflineCachePresentationTest {
    @Test fun revokedAccountCanExplicitlyReadOnlyItsPersistedContent() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val runtime = (context.applicationContext as AndroidClientApplication).client
        val args = InstrumentationRegistry.getArguments()
        val id = UUID.fromString(args.getString("fixtureId")).toString()
        val phase = args.getString("restartPhase")
        check(phase in setOf("prepare", "verify", "cleanup"))
        val scope = AccountScope(ServerIdentity("offline-ui-$id"), "a1b2c3")
        val other = scope.copy(userId = "d4e5f6")
        val reportFile = File(context.getExternalFilesDir(null), "offline-ui-$id.json")
        val root = AccessPath("/spaces/sp_${scope.userId}/files")
        val image = FsNode("cached", null, "Cached photo.png", AccessPath("${root.value}/cached.png"), FsNodeKind.FILE, mimeType = "image/png", revision = "1")
        val folder = FsNode("uncached", null, "Uncached folder", AccessPath("${root.value}/uncached"), FsNodeKind.DIRECTORY)
        suspend fun cleanup() {
            check(runtime.registry.selected().valueOrThrow().let { it == null || it in listOf(scope, other) })
                { "Never clear a user selection" }
            runtime.currentAccount()?.let { check(it.session.account.scope in listOf(scope, other)); runtime.close(it.session).valueOrThrow() }
            for (target in listOf(scope, other)) {
                AndroidTaskScheduler(context).cancelAccount(target).valueOrThrow()
                runtime.credentials.remove(target).valueOrThrow()
                runtime.sessions.remove(target).valueOrThrow()
                runtime.registry.removeAccount(target).valueOrThrow()
                // Preserve fixture files/logs for diagnosis; only remove fixture login selection.
            }
            runtime.registry.select(null).valueOrThrow()
            assertNull(runtime.currentAccount())
            assertNull(runtime.registry.selected().valueOrThrow())
            for (target in listOf(scope, other)) {
                assertNull(runtime.sessions.load(target).valueOrThrow())
                assertTrue(runtime.registry.accounts(target.server).valueOrThrow().none { it.scope == target })
            }
            // The fixture created this exact display record; leave all other server records untouched.
            withContext(Dispatchers.IO) {
                val file = android.util.AtomicFile(File(context.noBackupFilesDir, "mobile-client/app/servers.json"))
                val index = JSONObject(file.openRead().bufferedReader().use { it.readText() })
                val rows = index.getJSONArray("servers")
                index.put("servers", org.json.JSONArray((0 until rows.length()).map { rows.getJSONObject(it) }
                    .filterNot { it.getString("device") == scope.server.deviceId }))
                val output = file.startWrite()
                try { output.write(index.toString().toByteArray()); file.finishWrite(output) }
                catch (error: Exception) { file.failWrite(output); throw error }
                val saved = JSONObject(file.openRead().bufferedReader().use { it.readText() }).getJSONArray("servers")
                assertTrue((0 until saved.length()).none { saved.getJSONObject(it).getString("device") == scope.server.deviceId })
            }
        }
        if (phase == "cleanup") { cleanup(); return@runBlocking }
        if (phase == "prepare") {
            check(!reportFile.exists())
            check(runtime.registry.selected().valueOrThrow() == null && runtime.currentAccount() == null)
            for (target in listOf(scope, other)) {
                val identity = AccountRecord(target, UserIdentity(target.userId, "Same display name"))
                runtime.registry.saveServer(ServerRecord(target.server, null, "Offline fixture")).valueOrThrow()
                runtime.registry.saveAccount(identity).valueOrThrow()
                runtime.sessions.save(SavedSession(identity, null, 0, AuthorizationState.LOGIN_REQUIRED)).valueOrThrow()
            }
            runtime.openOffline(scope).valueOrThrow()
            val resources = runtime.currentAccount()!!
            assertTrue(resources.localFiles.saveDirectory(FsRead(FsDirectory(root, listOf(image, folder)), FsSource.REMOTE,
                System.currentTimeMillis(), false), FsListOptions(pageSize = 100)) is FsResult.Success)
            val bytes = ByteArrayOutputStream().use { stream ->
                val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(Color.rgb(31, 177, 73)); bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
                bitmap.recycle(); stream.toByteArray()
            }
            val source = object : BinarySource {
                override val sizeBytes = bytes.size.toLong()
                override suspend fun open(offset: Long) = object : BinaryReader {
                    var position = offset.toInt()
                    override suspend fun read(maxBytes: Int): ByteArray? {
                        if (position == bytes.size) return null
                        val end = minOf(position + maxBytes, bytes.size)
                        return bytes.copyOfRange(position, end).also { position = end }
                    }
                    override suspend fun close() {}
                }
            }
            for (variant in listOf(FsContentVariant.THUMBNAIL, FsContentVariant.PREVIEW)) {
                assertTrue(resources.localFiles.saveContent(image.path, variant,
                    RemoteContent(source, bytes.size.toLong(), "image/png", "1"), offline = false) is FsResult.Success)
            }
            val task = resources.tasks.insert(TaskRequest(scope, TaskPayload.Download(
                DownloadRequest(DownloadSource.File(RemotePath(image.path.value)), null), image.id, image.revision), "offline-task")).valueOrThrow()
            resources.tasks.update(task.copy(state = TaskState.WAITING_AUTHENTICATION,
                checkpoint = TaskCheckpoint(123, "fixture-transfer"), revision = task.revision + 1), task.revision).valueOrThrow()
            runtime.close(resources.session).valueOrThrow()
            runtime.registry.select(scope).valueOrThrow()
            reportFile.writeText(JSONObject().put("passed", false).put("phase", "prepared")
                .put("preparePid", android.os.Process.myPid()).toString(2))
            return@runBlocking
        }
        val report = JSONObject(reportFile.readText())
        var latestModel: AppModel? = null
        fun stage(value: String) { report.put("stage", value); reportFile.writeText(report.toString(2)); println("OFFLINE_UI $value") }
        assertNotEquals(report.getInt("preparePid"), android.os.Process.myPid())
        assertEquals(scope, runtime.registry.selected().valueOrThrow())
        assertTrue(runtime.authorization.states.value.isEmpty())
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var model: AppModel
                scenario.onActivity { model = ViewModelProvider(it)[AppModel::class.java]; latestModel = model }
                stage("waiting_login")
                withTimeout(10_000) { while (model.state.value.offlineAccount?.scope != scope || model.state.value.busy) delay(20) }
                assertNull(model.state.value.account)
                assertTrue(model.state.value.authenticationNavigation > 0)
                val device = UiDevice.getInstance(instrumentation)
                val button = By.text(context.getString(R.string.mobile_browse_cached))
                val visible = device.wait(Until.hasObject(button), 5_000)
                device.dumpWindowHierarchy(File(context.getExternalFilesDir(null), "offline-ui-$id-login.xml"))
                assertTrue("Real login UI must expose cached content", visible)
                // Stale UI cannot silently switch from a newly selected account.
                stage("stale_selection")
                runtime.registry.select(other).valueOrThrow()
                device.findObject(button).click()
                withTimeout(5_000) { while (model.state.value.error != "authentication_required" || model.state.value.busy) delay(20) }
                assertNull(runtime.currentAccount())
                stage("opening_offline")
                runtime.registry.select(scope).valueOrThrow()
                device.findObject(button).click()
                withTimeout(10_000) { while (model.state.value.account?.scope != scope || model.state.value.busy || model.state.value.filesLoading) delay(20) }
                assertTrue(model.state.value.offlineBrowsing)
                assertEquals(listOf(image.id, folder.id), model.state.value.files.map { it.id })
                val resources = runtime.currentAccount()!!
                assertEquals(SessionMode.OFFLINE, resources.session.mode)
                assertTrue(resources.fileSystem() is LocalOnlyFileSystem)
                assertTrue(runtime.endpoints.list(scope.server).valueOrThrow().isEmpty())
                assertNull(runtime.sessions.load(scope).valueOrThrow()!!.credential)
                assertTrue(runtime.runBackup(scope, BackupTrigger.MANUAL) is Outcome.Failure)
                val tasks = resources.tasks.list(PageRequest(perPage = 10), emptySet()).valueOrThrow().items
                assertEquals(1, tasks.size)
                assertEquals(123L, tasks.single().checkpoint?.completedBytes)
                assertTrue(runtime.openTaskEnvironment(tasks.single().ref) is Outcome.Failure)
                assertTrue(runtime.backupPlanning.value.isEmpty())
                stage("reading_thumbnail")
                val thumbnail = withTimeout(5_000) { model.thumbnail(image) }
                assertTrue(thumbnail is ThumbnailResult.Ready)
                assertEquals(Color.rgb(31, 177, 73), (thumbnail as ThumbnailResult.Ready).bitmap.getPixel(10, 10))
                assertTrue(device.wait(Until.hasObject(By.text(image.name)), 5_000))
                stage("opening_preview")
                device.findObject(By.text(image.name)).click()
                withTimeout(5_000) { while (model.state.value.previewImage == null) delay(20) }
                assertEquals(image.id, model.state.value.preview?.id)
                stage("waiting_screen_pixels")
                device.takeScreenshot(File(context.getExternalFilesDir(null), "offline-ui-$id-before-pixels.png"))
                withTimeout(5_000) {
                    while (true) {
                        val pixels = CompletableDeferred<Bitmap>()
                        scenario.onActivity { activity ->
                            val view = activity.window.decorView
                            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                            android.view.PixelCopy.request(activity.window, bitmap, { result ->
                                if (result == android.view.PixelCopy.SUCCESS) pixels.complete(bitmap)
                                else { bitmap.recycle(); pixels.completeExceptionally(IllegalStateException("pixel_copy_$result")) }
                            }, android.os.Handler(android.os.Looper.getMainLooper()))
                        }
                        val screen = pixels.await()
                        val matches = (0 until screen.width step 8).sumOf { x ->
                            (0 until screen.height step 8).count { y -> screen.getPixel(x, y) == Color.rgb(31, 177, 73) }
                        }
                        screen.recycle()
                        report.put("screenColorSamples", matches)
                        if (matches >= 100) break
                        delay(30)
                    }
                }
                device.takeScreenshot(File(context.getExternalFilesDir(null), "offline-ui-$id-preview.png"))
                scenario.onActivity { model.closePreview() }
                assertTrue(device.wait(Until.hasObject(By.text(folder.name)), 5_000))
                stage("opening_uncached_folder")
                device.findObject(By.text(folder.name)).click()
                withTimeout(5_000) { while (model.state.value.directory != folder.path.value || model.state.value.busy || !model.state.value.fileLoadFailed) delay(20) }
                assertTrue(model.state.value.files.isEmpty())
                assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.mobile_no_offline_content))), 5_000))
                device.dumpWindowHierarchy(File(context.getExternalFilesDir(null), "offline-ui-$id-uncached.xml"))
                scenario.recreate()
                assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.mobile_no_offline_content))), 5_000))
                assertEquals(scope, runtime.currentAccount()!!.session.account.scope)
                report.put("passed", true).put("phase", "verified").put("verifyPid", android.os.Process.myPid())
                    .put("cachedDirectoryAndPreview", true).put("uncachedExplicit", true).put("staleSelectionRejected", true)
                    .put("noCredentialOrNetworkRoute", true).put("scanAndTaskBlocked", true).put("checkpointBytes", 123)
            }
        } catch (error: Throwable) {
            report.put("failure", error.javaClass.simpleName + ": " + error.message)
            latestModel?.state?.value?.let { state -> report.put("state", JSONObject().put("account", state.account?.scope.toString())
                .put("busy", state.busy).put("error", state.error).put("directory", state.directory)
                .put("preview", state.preview?.id).put("previewImage", state.previewImage != null)) }
            throw error
        } finally {
            try { cleanup() }
            catch (error: Throwable) { report.put("passed", false).put("cleanupFailure", error.javaClass.simpleName); throw error }
            finally { reportFile.writeText(report.toString(2)) }
        }
    }
}
