package com.hea.cli.mobile.ui

import android.net.Uri
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import com.hea.cli.protocol.filecenter.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/** Two invocations separated by an actual host force-stop. Production HTTP, Room and MediaStore. */
@RunWith(AndroidJUnit4::class)
class DownloadResumeIntegrationTest {
    @Test fun originalRangeAndDirectoryRestart(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val phase = requireNotNull(args.getString("acceptanceDownloadPhase"))
        val base = requireNotNull(args.getString("acceptanceDownloadRoot"))
        val expectedHash = requireNotNull(args.getString("acceptanceDownloadSha256"))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val runtime = (context.applicationContext as AndroidClientApplication).client
        val output = File(context.getExternalFilesDir(null), "download-resume.json")
        val report = if (phase == "prepare") JSONObject().put("passed", false) else JSONObject(output.readText())
        fun save() = output.writeText(report.toString(2))
        fun digest(input: java.io.InputStream): String {
            val md = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(65536)
            while (true) { val n = input.read(buffer); if (n < 0) break; md.update(buffer, 0, n) }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            val account = withTimeout(60000) {
                while (runtime.currentAccount() == null) delay(100)
                requireNotNull(runtime.currentAccount())
            }
            val expectedUser = requireNotNull(args.getString("acceptanceUser"))
            assertEquals(expectedUser, account.session.account.user.userName)
            suspend fun read(ref: TaskRef) = requireNotNull((account.tasks.get(ref) as Outcome.Success).value)
            for (kind in listOf("original", "zip")) {
                if (phase == "prepare") {
                    val request = if (kind == "original") DownloadRequest(DownloadSource.File(RemotePath("$base/transfer-random-8m.bin")))
                        else DownloadRequest(DownloadSource.Directory(RemotePath(base)), ArchiveOptions(fileName = "transfer-resume.zip"))
                    val task = (account.taskCenter.enqueue(TaskRequest(account.session.account.scope,
                        TaskPayload.Download(request, null, null), "resume-$kind-${System.currentTimeMillis()}",
                        limits = TransferLimits(maxBytesPerSecond = 524288, allowMeteredNetwork = true)), true) as Outcome.Success).value
                    withTimeout(90000) { while ((read(task.ref).checkpoint?.completedBytes ?: 0) < 1048576) delay(100) }
                    assertTrue(account.taskCenter.pause(task.ref) is Outcome.Success)
                    val paused = read(task.ref)
                    assertEquals(TaskState.PAUSED, paused.state)
                    delay(2000)
                    assertEquals(paused.checkpoint, read(task.ref).checkpoint)
                    val pausedCp = requireNotNull(paused.checkpoint)
                    report.put(kind, JSONObject().put("taskId", task.ref.id)
                        .put("beforeId", pausedCp.transferId).put("beforeBytes", pausedCp.completedBytes))
                    save()
                } else {
                    val evidence = report.getJSONObject(kind)
                    val ref = TaskRef(account.session.account.scope, evidence.getString("taskId"))
                    var restored = read(ref)
                    if (phase == "verifyPending" && kind == "zip" && restored.state == TaskState.FAILED) {
                        assertEquals("retry_exhausted", restored.failureCode)
                        evidence.put("explicitRetryAfterProcessBoundaries", true)
                        evidence.put("failedAttempts", restored.attempts)
                        val previousTransfer = restored.checkpoint?.transferId
                        assertTrue(account.taskCenter.retry(ref) is Outcome.Success)
                        restored = withTimeout(90000) {
                            while (true) {
                                val current = read(ref)
                                if (current.checkpoint?.transferId != previousTransfer) return@withTimeout current
                                delay(20)
                            }
                            error("unreachable")
                        }
                        evidence.put("retryFirstBytes", restored.checkpoint?.completedBytes)
                        assertTrue(requireNotNull(restored.checkpoint).completedBytes < evidence.getLong("beforeBytes"))
                        save()
                    }
                    val oldCp = requireNotNull(restored.checkpoint)
                    val resumeStarted = android.os.SystemClock.elapsedRealtime()
                    // A previous observation may time out while WorkManager keeps running.
                    // Reuse its saved resume evidence; never recreate the transfer or conceal the failed run.
                    val observeCompleted = phase == "verifyPending" &&
                        restored.state in setOf(TaskState.SUCCEEDED, TaskState.RUNNING, TaskState.QUEUED, TaskState.RETRY_SCHEDULED)
                    if (observeCompleted) {
                        evidence.put("followupObservedState", restored.state.name)
                        evidence.put("followupObservedId", oldCp.transferId)
                        if (kind == "original") {
                            assertEquals(evidence.getString("afterId"), oldCp.transferId)
                            assertEquals(evidence.getString("beforeId"), evidence.getString("afterId"))
                            assertTrue(evidence.getLong("firstResumeBytes") > evidence.getLong("beforeBytes"))
                        } else {
                            assertNotEquals(evidence.getString("beforeId"), evidence.getString("afterId"))
                            assertNotEquals(evidence.getString("beforeId"), oldCp.transferId)
                            assertTrue(evidence.getLong("firstResumeBytes") < evidence.getLong("beforeBytes"))
                            assertTrue(account.downloads.resume(evidence.getString("beforeId")) is Outcome.Failure)
                        }
                        evidence.put("completedAfterObservationTimeout", true)
                    } else {
                    assertEquals(TaskState.PAUSED, restored.state)
                    assertEquals(evidence.getLong("beforeBytes"), oldCp.completedBytes)
                    assertEquals(evidence.getString("beforeId"), oldCp.transferId)
                    assertTrue(account.taskCenter.resume(ref) is Outcome.Success)
                    val first = withTimeout(90000) {
                        while (true) {
                            val current = read(ref)
                            val currentCp = current.checkpoint
                            if (currentCp != null && (if (kind == "zip") currentCp.transferId != oldCp.transferId
                                    else currentCp.completedBytes > oldCp.completedBytes)) return@withTimeout current
                            delay(20)
                        }
                        error("unreachable")
                    }
                    val firstCp = requireNotNull(first.checkpoint)
                    evidence.put("firstResumeBytes", firstCp.completedBytes).put("afterId", firstCp.transferId)
                    if (kind == "zip") {
                        assertNotEquals(oldCp.transferId, firstCp.transferId)
                        assertTrue(firstCp.completedBytes < oldCp.completedBytes)
                        assertTrue(account.downloads.resume(oldCp.transferId!!) is Outcome.Failure)
                    } else assertEquals(oldCp.transferId, firstCp.transferId)
                    save()
                    }
                    val completed = withTimeout(if (phase == "verifyPending") 600000L else 180000L) {
                        while (read(ref).state !in setOf(TaskState.SUCCEEDED, TaskState.FAILED)) delay(200)
                        read(ref)
                    }
                    assertEquals(TaskState.SUCCEEDED, completed.state)
                    val resumeElapsed = android.os.SystemClock.elapsedRealtime()-resumeStarted
                    evidence.put("resumeElapsedMs",resumeElapsed)
                    if (phase == "resume") {
                        val bytes = requireNotNull(completed.checkpoint).completedBytes - if(kind=="original") oldCp.completedBytes else 0L
                        val expectedMs = bytes * 1000 / 524288
                        evidence.put("expectedRateDurationMs",expectedMs)
                        assertTrue("Rate must not be bypassed", resumeElapsed >= expectedMs*8/10)
                        assertTrue("Short reads must not discard granted bytes", resumeElapsed <= expectedMs*3+10000)
                    }
                    val cp = requireNotNull(completed.checkpoint)
                    val content = (account.downloads.commit(cp.transferId!!, cp.completedBytes) as Outcome.Success).value
                    context.contentResolver.openInputStream(Uri.parse(content.id))!!.use { stream ->
                        if (kind == "original") assertEquals(expectedHash, digest(stream))
                        else ZipInputStream(stream).use { zip ->
                            var files = 0
                            while (true) {
                                val entry = zip.nextEntry ?: break
                                if (!entry.isDirectory) {
                                    assertTrue(entry.name.endsWith("transfer-random-8m.bin"))
                                    assertEquals(expectedHash, digest(zip)); files++
                                }
                                zip.closeEntry()
                            }
                            assertEquals(1, files)
                        }
                    }
                    evidence.put("hashVerified", true).put("completedBytes", cp.completedBytes)
                        .put("completedTransferId", cp.transferId)
                    save()
                }
            }
            report.put(if (phase == "prepare") "prepared" else "passed", true); save()
        }
    }
}
