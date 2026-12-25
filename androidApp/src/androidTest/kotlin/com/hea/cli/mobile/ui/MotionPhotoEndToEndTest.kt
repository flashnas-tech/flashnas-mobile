package com.hea.cli.mobile.ui

import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.hea.cli.fs.*
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.client.AndroidServerClient
import com.hea.cli.mobile.media.*
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileInputStream
import java.util.UUID

/** Real MediaStore inputs -> product task executor -> installed Server -> product preview. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
@RunWith(AndroidJUnit4::class)
class MotionPhotoEndToEndTest {
    @Test fun uploadMergeAndPreview(): Unit = runBlocking {
        val ins = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        require(args.getString("acceptanceMotion") == "1")
        val context = ins.targetContext
        val device = UiDevice.getInstance(ins)
        fun shellText(command: String) = ins.uiAutomation.executeShellCommand(command).use {
            FileInputStream(it.fileDescriptor).bufferedReader().readText()
        }
        val credentials = JSONObject(shellText("cat /data/local/tmp/acceptance-login.json"))
        val manifest = JSONObject(shellText("cat /data/local/tmp/motion-manifest.json"))
        val runtime = (context.applicationContext as AndroidClientApplication).client
        AndroidServerClient(runtime).login("http://10.0.2.2:39090", credentials.getString("userA"), credentials.getString("passwordA"))
        val account = requireNotNull(runtime.currentAccount())
        val root = "/spaces/sp_${account.session.account.scope.userId}/files/motion-app-${System.currentTimeMillis()}"
        val report = JSONObject().put("passed", false).put("destination", root)
        val rows = JSONArray();report.put("cases", rows)
        val output = File(context.getExternalFilesDir(null), "motion-e2e.json")
        context.startActivity(Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        var resumed: MainActivity? = null
        withTimeout(30000) {
            while(resumed == null) {
                ins.runOnMainSync { resumed = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).filterIsInstance<MainActivity>().firstOrNull() }
                delay(100)
            }
        }
        val activity = requireNotNull(resumed)
        lateinit var model: AppModel
        ins.runOnMainSync { model = ViewModelProvider(activity)[AppModel::class.java] }
        suspend fun scan(path: String): Uri {
            val result = CompletableDeferred<Uri>()
            MediaScannerConnection.scanFile(context,arrayOf(path),null) { _, uri ->
                if(uri == null) result.completeExceptionally(IllegalStateException("media_scan_failed:$path")) else result.complete(uri)
            }
            return withTimeout(30000) { result.await() }
        }
        suspend fun complete(task: TaskRecord): TaskRecord = withTimeout(120000) {
            while(true) {
                val row = requireNotNull((account.tasks.get(task.ref) as Outcome.Success).value)
                check(row.state !in setOf(TaskState.FAILED,TaskState.CANCELLED,TaskState.WAITING_AUTHENTICATION)) { "${row.state}:${row.failureCode}" }
                if(row.state == TaskState.SUCCEEDED) return@withTimeout row
                delay(100)
            }
            error("unreachable")
        }
        suspend fun verify(task: TaskRecord, expected: Boolean, row: JSONObject) {
            row.put("stage","upload")
            val done = complete(task)
            val checkpoint = requireNotNull(done.checkpoint)
            val metadata = JSONObject(requireNotNull(checkpoint.sourceMetadata).toString())
            val facts = metadata.getJSONObject("fileMetadata")
            val motion = facts.optJSONObject("media")?.optJSONObject("motionPhoto")
            row.put("taskId",task.ref.id).put("checkpointMotion",motion).put("checkpointParseSource",facts.optString("parseSource"))
            assertEquals("Client recognition",expected,motion != null)
            val path = AccessPath(requireNotNull(checkpoint.remotePath))
            row.put("remotePath",path.value)
            val node = (account.fileSystem().stat(path,ReadPolicy.ONLINE_ONLY) as FsResult.Success).value.value
            assertEquals("Wire motion flag",expected,node.motionPhoto)
            row.put("itemId",node.id).put("stage","preview")
            withTimeout(30000) { while(model.state.value.busy) delay(50) }
            ins.runOnMainSync { model.preview(node,PreviewOrigin.SEARCH) }
            if(expected) {
                withTimeout(30000) {
                    while(model.state.value.player == null) { check(model.state.value.error == null);delay(50) }
                }
                val player = requireNotNull(model.state.value.player)
                var frames = 0
                withTimeout(30000) {
                    while(frames < 2) {
                        check(player.state.value.phase != PlaybackPhase.FAILED) { "playback:${player.state.value.failureCode}" }
                        ins.runOnMainSync {
                            val native = player.nativePlayer(); val counters = native.videoDecoderCounters
                            counters?.ensureUpdated(); frames = counters?.renderedOutputBufferCount ?: 0
                            row.put("player",JSONObject().put("phase",player.state.value.phase).put("position",native.currentPosition)
                                .put("playing",native.isPlaying).put("playWhenReady",native.playWhenReady).put("suppression",native.playbackSuppressionReason)
                                .put("frames",frames).put("skipped",counters?.skippedOutputBufferCount).put("dropped",counters?.droppedBufferCount))
                        }
                        delay(100)
                    }
                }
                row.put("renderedFrames",frames)
                if (args.getString("acceptanceControls") == "1") {
                    device.setOrientationLeft()
                    delay(500)
                    assertSame(player,model.state.value.player)
                    device.setOrientationNatural()
                    ins.runOnMainSync { model.originalPreview() }
                    withTimeout(30000) { while(model.state.value.busy || model.state.value.previewImage == null) delay(100) }
                    assertNull(model.state.value.player)
                    assertEquals(PlaybackPhase.CLOSED,player.state.value.phase)
                    assertTrue(requireNotNull(model.state.value.previewImage).width > 0)
                    val button = requireNotNull(device.wait(androidx.test.uiautomator.Until.findObject(
                        androidx.test.uiautomator.By.desc(context.getString(com.hea.cli.mobile.testhost.R.string.mobile_play_motion))),10000))
                    button.click()
                    withTimeout(30000) { while(model.state.value.player == null) delay(100) }
                    val replay = requireNotNull(model.state.value.player)
                    var replayFrames = 0
                    withTimeout(30000) {
                        while(replayFrames < 2) {
                            ins.runOnMainSync { val counters=replay.nativePlayer().videoDecoderCounters;counters?.ensureUpdated();replayFrames=counters?.renderedOutputBufferCount ?: 0 }
                            check(replay.state.value.phase != PlaybackPhase.FAILED);delay(100)
                        }
                    }
                    row.put("samePlayerAfterRotation",true).put("staticOriginalDecoded",true).put("replayRenderedFrames",replayFrames)
                }

                device.takeScreenshot(File(context.getExternalFilesDir(null),"motion-preview-${row.getString("name")}.png"))
            } else withTimeout(30000) { while(model.state.value.previewImage == null) delay(100) }
            ins.runOnMainSync { model.closePreview() }
            row.put("status","PASS")
        }
        try {
            withTimeout(30000) { while(model.state.value.busy) delay(100) }
            val files=manifest.getJSONArray("files")
            for(i in 0 until files.length()) {
                val input=files.getJSONObject(i);val name=File(input.getString("destination")).name
                if(args.getString("acceptanceOnly")?.let { !name.contains(it) } == true) continue
                val row=JSONObject().put("name",name).put("status","FAIL");rows.put(row)
                try {
                    val uri=scan(input.getString("destination"));row.put("contentUri",uri.toString())
                    context.contentResolver.query(uri,arrayOf("_size","mime_type"),null,null,null)!!.use {
                        assertTrue(it.moveToFirst());assertEquals(input.getLong("bytes"),it.getLong(0));assertTrue(it.getString(1).startsWith("image/"))
                    }
                    val task=(account.enqueueUpload(uri,RemotePath(root),null) as Outcome.Success).value
                    verify(task,input.getBoolean("expectMotion"),row)
                } catch(e: Exception) { row.put("error",e.toString()) }
                catch(e: AssertionError) { row.put("error",e.toString()) }
                output.writeText(report.toString(2))
            }
            if(args.getString("acceptanceOnly")==null || args.getString("acceptanceOnly")=="paired") for(extension in listOf("JPG","HEIC")) {
                val name="paired.$extension";val row=JSONObject().put("name",name).put("status","FAIL").put("entry","explicit-pair-business-integration");rows.put(row)
                try {
                    val image=scan("/storage/emulated/0/Pictures/Motion-Pair-Test/IMG_0466.$extension")
                    val video=scan("/storage/emulated/0/Pictures/Motion-Pair-Test/IMG_0466.mov")
                    fun sourcePart(uri: Uri, kind: MotionPhotoPart, mime: String): MotionPhotoPartRef {
                        val media = requireNotNull(account.photos.selectedMedia(uri)).media
                        return media.motionCandidate?.part ?: MotionPhotoPartRef(kind,ContentRef(requireNotNull(media.sourceRef)),
                            mime,media.sizeBytes,media.sourceRevision)
                    }
                    val source=MotionPhotoSource(sourcePart(image,MotionPhotoPart.PRIMARY_IMAGE,if(extension=="JPG") "image/jpeg" else "image/heic"),
                        sourcePart(video,MotionPhotoPart.MOTION_VIDEO,"video/quicktime"),
                        MotionPhotoSourceLayout.ANDROID_SEPARATE_MEDIASTORE_PAIR,MotionPhotoDetectionEvidence.ANDROID_COMPANION_HEURISTIC)
                    val task=(account.taskCenter.enqueue(TaskRequest(account.session.account.scope,
                        TaskPayload.Upload(source.image.content,RemotePath(root),name,motionPhoto=MotionPhotoUpload(source)),
                        UUID.randomUUID().toString(),limits=TransferLimits(allowMeteredNetwork=true)),userInitiated=true) as Outcome.Success).value
                    verify(task,true,row)
                } catch(e: Exception) { row.put("error",e.toString()) }
                catch(e: AssertionError) { row.put("error",e.toString()) }
                output.writeText(report.toString(2))
            }
            assertTrue(report.toString(),(0 until rows.length()).all { rows.getJSONObject(it).getString("status")=="PASS" })
            report.put("passed",true)
        } finally { output.writeText(report.toString(2));ins.runOnMainSync { activity.finish() };device.unfreezeRotation() }
    }
}
