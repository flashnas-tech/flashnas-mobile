package com.hea.cli.mobile.ui

import android.Manifest
import android.media.MediaScannerConnection
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Explicit fixture import only. No account, backup, deletion or real NAS operation. */
@RunWith(AndroidJUnit4::class)
class MediaSeedTest {
    @Test fun scanImportedFilesAndVerifyMediaStore() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val folder = requireNotNull(context.getExternalFilesDir(null))
        val manifest = JSONObject(File(folder,"media-seed-manifest.json").readText())
        val entries = manifest.getJSONArray("files")
        val paths = (0 until entries.length()).map { entries.getJSONObject(it).getString("destination") }
        require(paths.isNotEmpty() && paths.distinct().size == paths.size)
        require(paths.all { path -> path.startsWith("/storage/emulated/0/DCIM/") || path.startsWith("/storage/emulated/0/Pictures/") || path.startsWith("/storage/emulated/0/Movies/") || path.startsWith("/storage/emulated/0/Documents/") })
        // Use the target application media grants, matching real app access.
        try {
            val failures = Collections.synchronizedList(mutableListOf<String>())
            paths.chunked(128).forEachIndexed { index, batch ->
                val latch=CountDownLatch(batch.size)
                MediaScannerConnection.scanFile(context,batch.toTypedArray(),null) { path,uri ->
                    if(uri == null) failures.add(path)
                    latch.countDown()
                }
                assertTrue("Media scanner batch timed out: $index",latch.await(120,TimeUnit.SECONDS))
                android.util.Log.i("MediaSeed", "scanned ${minOf((index+1)*128,paths.size)}/${paths.size}; rejected=${failures.size}")
            }
            val expected=paths.toSet()
            val found=mutableSetOf<String>()
            val albums=mutableMapOf<String,Int>()
            val mimeCounts=mutableMapOf<String,Int>()
            val invalidDimensions=mutableListOf<String>()
            var imageCount=0;var videoCount=0;var documentCount=0;var withTaken=0
            context.contentResolver.query(MediaStore.Files.getContentUri("external"),arrayOf("_data","media_type","mime_type","width","height","datetaken","bucket_display_name","_size"),null,null,null)!!.use { cursor ->
                while(cursor.moveToNext()) {
                    val path=cursor.getString(0) ?: continue
                    if(path !in expected)continue
                    found.add(path)
                    val kind=cursor.getInt(1)
                    when(kind) { 1 -> imageCount++; 3 -> videoCount++; else -> documentCount++ }
                    val mime=cursor.getString(2) ?: "unknown";mimeCounts[mime]=(mimeCounts[mime] ?: 0)+1
                    if(kind==1 || kind==3) {
                        val album=cursor.getString(6) ?: File(path).parentFile!!.name
                        albums[album]=(albums[album] ?: 0)+1
                        if(cursor.getInt(3)<=0 || cursor.getInt(4)<=0)invalidDimensions.add(path)
                        if(cursor.getLong(5)>0)withTaken++
                    }
                }
            }
            val report=JSONObject().put("expected",paths.size).put("indexed",found.size).put("images",imageCount).put("videos",videoCount)
                .put("documents",documentCount).put("withDateTaken",withTaken).put("albums",JSONObject(albums as Map<*,*>))
                .put("mimeTypes",JSONObject(mimeCounts as Map<*,*>)).put("scannerRejected",JSONArray(failures))
                .put("missing",JSONArray((expected-found).toList())).put("invalidDimensions",JSONArray(invalidDimensions))
            File(folder,"media-seed-report.json").writeText(report.toString(2))
            assertEquals("Scanner rejected files",0,failures.size)
            assertEquals("Missing MediaStore entries",paths.size,found.size)
            assertEquals("Undecodable media dimensions",0,invalidDimensions.size)
            assertTrue("Photo count target",imageCount >= manifest.getInt("minimumImages"))
        } finally { instrumentation.uiAutomation.dropShellPermissionIdentity() }
    }
}
