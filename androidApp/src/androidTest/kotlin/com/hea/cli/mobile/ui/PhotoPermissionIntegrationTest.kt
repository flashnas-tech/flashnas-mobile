package com.hea.cli.mobile.ui

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.backup.BackupSource
import com.hea.cli.mobile.fs.PhotoAccessState
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Grants are changed externally through Android's actual permission UI/pm, never mocked. */
@RunWith(AndroidJUnit4::class)
class PhotoPermissionIntegrationTest {
    @Test fun scanOnlyGrantedMedia(): Unit = runBlocking {
        val mode = requireNotNull(InstrumentationRegistry.getArguments().getString("acceptancePhotoPermission"))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val runtime = (context.applicationContext as AndroidClientApplication).client
        val report = JSONObject().put("mode", mode).put("passed", false)
        try {
            val activity = InstrumentationRegistry.getInstrumentation().startActivitySync(Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            try {
                val account = withTimeout(60000) { while (runtime.currentAccount() == null) delay(100); requireNotNull(runtime.currentAccount()) }
                val access = account.photos.permissionState()
                report.put("actualPermission", access.name)
                if (mode == "denied" || mode == "revoked") {
                    assertEquals(PhotoAccessState.DENIED, access)
                    val policies = (account.backupPolicies.list() as Outcome.Success).value
                    val source = policies.flatMap { it.sources }.filterIsInstance<BackupSource.MediaAlbum>().first()
                    val result = account.backupSources.scan(source, PageRequest())
                    assertTrue(result is Outcome.Failure && result.reason == ProtocolFailure.PermissionDenied)
                    report.put("backupSourceDenied", true)
                } else {
                    assertEquals(if (mode == "selected") PhotoAccessState.SELECTED else PhotoAccessState.FULL, access)
                    val albums = withContext(Dispatchers.IO) { account.localMedia.listAlbums() }
                    val count = albums.sumOf { it.imageCount + it.videoCount }
                    report.put("visibleCount", count).put("albums", JSONArray(albums.map { JSONObject()
                        .put("name", it.name).put("images", it.imageCount).put("videos", it.videoCount) }))
                    if (mode == "selected") {
                        // Android always exposes media owned by this app as well as the one explicitly selected video.
                        assertEquals(2, count)
                        assertEquals(mapOf("Videos-Test" to 1, "RecalQuera" to 1), albums.associate { it.name to it.imageCount + it.videoCount })
                    } else assertTrue(count >= 1014)
                    var scanned = 0
                    for (album in albums) {
                        val page = account.backupSources.scan(BackupSource.MediaAlbum(album.id), PageRequest(1, 1000))
                        assertTrue(page is Outcome.Success)
                        scanned += (page as Outcome.Success).value.items.size
                    }
                    assertEquals(count, scanned)
                    report.put("backupSourceCount", scanned)
                }
                report.put("passed", true)
            } finally { InstrumentationRegistry.getInstrumentation().runOnMainSync { activity.finish() } }
        } finally { File(context.getExternalFilesDir(null), "photo-permission-$mode.json").writeText(report.toString(2)) }
    }
}
