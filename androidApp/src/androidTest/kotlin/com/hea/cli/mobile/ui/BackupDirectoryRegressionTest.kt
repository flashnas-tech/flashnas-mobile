package com.hea.cli.mobile.ui

import android.content.ContentValues
import android.graphics.Bitmap
import android.provider.MediaStore
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.backup.*
import com.hea.cli.mobile.client.*
import com.hea.cli.mobile.task.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.FileInputStream

/** Real MediaStore -> production planner/queue/upload -> isolated NAS, with AppModel refresh. */
class BackupDirectoryRegressionTest {
    @Test fun sourceDirectoriesAndForegroundRefreshDuringBackup(): Unit = runBlocking {
        val ins = InstrumentationRegistry.getInstrumentation()
        val context = ins.targetContext
        check(android.os.Build.FINGERPRINT.contains("generic") || android.os.Build.MODEL.startsWith("sdk_")) { "Emulator fixture only" }
        val args = InstrumentationRegistry.getArguments()
        require(args.getString("backupRegression") == "20261105")
        val credentials = ins.uiAutomation.executeShellCommand("cat /data/local/tmp/backup-regression-login.json").use {
            JSONObject(FileInputStream(it.fileDescriptor).bufferedReader().readText())
        }
        val runtime = (context.applicationContext as AndroidClientApplication).client
        val report = JSONObject().put("passed", false)
        val output = File(context.getExternalFilesDir(null), "backup-directory-regression.json")
        val started = android.os.SystemClock.elapsedRealtime()
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var model: AppModel
                scenario.onActivity { model = ViewModelProvider(it)[AppModel::class.java] }
                suspend fun idle() { withTimeout(60000) { while (model.state.value.busy || model.restoringAccount) delay(50) }; assertNull(model.state.value.error) }
                withTimeout(30000) { while (!model.state.value.legalReady) delay(50) }
                if (!model.state.value.consentAccepted) {
                    scenario.onActivity { model.acceptConsent {} }
                    withTimeout(30000) { while (!model.state.value.consentAccepted) delay(50) }
                }
                idle()
                if (model.state.value.account == null) {
                    scenario.onActivity { model.prepareConnection("10.0.2.2", "39290", false, null) }; idle()
                    scenario.onActivity { model.updateConfirmPassword(credentials.getString("password")); model.connect("backupqa", credentials.getString("password")) }; idle()
                }
                if (model.state.value.personalRoot == null) {
                    scenario.onActivity { model.initializeAccount(credentials.getString("parent"), "backupqa", "Backup QA") }; idle()
                }
                val account = requireNotNull(runtime.currentAccount())
                val prefix = "ABF-${System.currentTimeMillis()}"
                val directories = listOf("DCIM/$prefix/Camera/", "Pictures/$prefix/Camera/")
                val expected = mutableSetOf<String>()
                repeat(48) { index ->
                    val directory = directories[index % directories.size]
                    val name = "photo-${index / 2}.png" // Same names in different folders must remain separate.
                    val uri = requireNotNull(context.contentResolver.insert(MediaStore.Images.Media.getContentUri("external_primary"), ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, name); put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                        put(MediaStore.MediaColumns.RELATIVE_PATH, directory); put(MediaStore.MediaColumns.IS_PENDING, 1)
                    }))
                    val bitmap = Bitmap.createBitmap(128,128,Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(android.graphics.Color.rgb(index * 3, 100, 160))
                    context.contentResolver.openOutputStream(uri)!!.use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it)) }; bitmap.recycle()
                    context.contentResolver.update(uri,ContentValues().apply {put(MediaStore.MediaColumns.IS_PENDING,0)},null,null)
                    expected += directory + name
                }
                for (directory in directories) {
                    val uri = requireNotNull(context.contentResolver.insert(MediaStore.Video.Media.getContentUri("external_primary"),ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME,"standalone-video.mp4");put(MediaStore.MediaColumns.MIME_TYPE,"video/mp4")
                        put(MediaStore.MediaColumns.RELATIVE_PATH,directory);put(MediaStore.MediaColumns.IS_PENDING,1)
                    }))
                    ins.uiAutomation.executeShellCommand("cat /data/local/tmp/pair-clip.mp4").use { fd ->
                        FileInputStream(fd.fileDescriptor).use { input -> context.contentResolver.openOutputStream(uri)!!.use {input.copyTo(it)} }
                    }
                    context.contentResolver.update(uri,ContentValues().apply {put(MediaStore.MediaColumns.IS_PENDING,0)},null,null)
                    expected += directory + "standalone-video.mp4"
                }
                val albums = account.localMedia.listAlbums().filter { album ->
                    account.localMedia.listMedia(album.id,1,1).firstOrNull()?.backupDirectory?.contains(prefix) == true
                }
                assertEquals(2, albums.size)
                val scanned = albums.flatMap { album -> account.backupSources.scan(BackupSource.MediaAlbum(album.id), com.hea.cli.protocol.common.PageRequest(1,100)).valueOrThrow().items }
                assertEquals(expected, scanned.map { it.relativeDirectory.joinToString("/") + "/" + it.fileName }.toSet())
                scenario.onActivity { model.backupSettings() }; idle()
                val root = model.state.value.backupRoot ?: model.state.value.suggestedRoot
                scenario.onActivity { model.saveBackup(root,PhotoBackupSettings(albums.map {it.id}.toSet(),wifiOnly=false,automatic=false)) }; idle()
                scenario.onActivity { model.media(); model.visibleContent(AppModel.ContentView.MEDIA) }; idle()
                val before = account.tasks.changes().first().map { it.ref.id }.toSet()
                scenario.onActivity { model.backupNow() }; idle()
                var refreshes = 0
                var overlappingRefreshes = 0
                withTimeout(180000) {
                    while (true) {
                        val tasks = account.tasks.changes().first().filter {it.ref.id !in before}
                        assertFalse(tasks.any {it.state == TaskState.FAILED})
                        if(tasks.size == expected.size && tasks.all {it.state == TaskState.SUCCEEDED}) break
                        if(tasks.any {it.state == TaskState.RUNNING}) overlappingRefreshes++
                        scenario.onActivity { model.refreshContent(false) }; idle()
                        assertFalse("Backup must not turn refresh into an error",model.state.value.refreshFailed)
                        refreshes++;delay(100)
                    }
                }
                scenario.onActivity { model.refreshContent(false) }; idle()
                assertFalse(model.state.value.refreshFailed)
                assertTrue(model.state.value.media.isNotEmpty())
                val tasks = account.tasks.changes().first().filter {it.ref.id !in before}
                val actual = tasks.map { row ->
                    val payload = row.request.payload as TaskPayload.Backup
                    payload.destination.value.substringAfter("$root/") + "/" + payload.fileName
                }.toSet()
                assertEquals(expected,actual)
                val api=ServerAccountApi(account.queryTransport(QueryReadPolicy.REFRESH))
                val remoteAlbums=api.albums(1).items.filter {it.uploadDirectory?.contains(prefix)==true}
                assertEquals(2,remoteAlbums.size)
                for(album in remoteAlbums) {
                    val media=api.media(album.id,1).items
                    assertEquals(25,media.size)
                    assertTrue(media.all {it.path.value.substringBeforeLast('/')==album.uploadDirectory})
                }
                assertTrue("Must exercise a refresh while uploads are running",overlappingRefreshes>0)
                report.put("files",expected.size).put("images",48).put("videos",2).put("sourceDirectories",2).put("root",root).put("refreshes",refreshes)
                    .put("overlappingRefreshes",overlappingRefreshes).put("prefix",prefix).put("passed",true)
            }
        } catch(error:Throwable) { report.put("failureType",error.javaClass.simpleName).put("failure",error.message); throw error }
        finally {report.put("elapsedMs",android.os.SystemClock.elapsedRealtime()-started);output.writeText(report.toString(2))}
    }
}
