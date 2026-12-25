package com.hea.cli.mobile.ui

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Opt-in measurement of existing real backup tasks. No source imports or duplicate enqueue. */
@RunWith(AndroidJUnit4::class)
class RealBackupConcurrencyIntegrationTest {
    @Test fun measureExistingQueue(): Unit = runBlocking {
        require(InstrumentationRegistry.getArguments().getString("acceptanceConcurrency") == "real")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val runtime = (context.applicationContext as AndroidClientApplication).client
        val arguments = InstrumentationRegistry.getArguments()
        val host = requireNotNull(arguments.getString("acceptanceHost"))
        val expectedDevice = requireNotNull(arguments.getString("acceptanceDeviceId"))
        val observation = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val report = JSONObject().put("passed", false).put("stages", JSONArray())
        val output = File(context.getExternalFilesDir(null), "real-concurrency.json")
        fun save() { output.writeText(report.toString(2)) }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var model: AppModel
            scenario.onActivity { model = androidx.lifecycle.ViewModelProvider(it)[AppModel::class.java] }
            withTimeout(ACCOUNT_WAIT_MS) {
                while (!withContext(Dispatchers.Main) { model.state.value.legalReady && !model.restoringAccount && !model.state.value.busy }) delay(100)
            }
            if (runtime.currentAccount() == null) {
                val credentials = InstrumentationRegistry.getInstrumentation().uiAutomation
                    .executeShellCommand("cat /data/local/tmp/acceptance-login.json").use {
                        JSONObject(java.io.FileInputStream(it.fileDescriptor).bufferedReader().readText())
                    }
                com.hea.cli.mobile.client.AndroidServerClient(runtime).login("http://$host:39090",
                    credentials.getString("userA"), credentials.getString("passwordA"), expectedDeviceId = expectedDevice)
            }
            val account = withTimeout(ACCOUNT_WAIT_MS) {
                while (runtime.currentAccount() == null) delay(SAMPLE_MS)
                requireNotNull(runtime.currentAccount())
            }
            assertEquals(expectedDevice, account.session.account.scope.server.deviceId)
            val original = (account.backupPolicies.list() as Outcome.Success).value.single { it.id == "phone-photos" }
            var selected = original.transferLimits.maxConcurrentJobs
            val snapshots = account.tasks.changes().stateIn(observation, SharingStarted.Eagerly, emptyList())
            withTimeout(ACCOUNT_WAIT_MS) { snapshots.first { rows -> rows.any { it.isPhotoBackupTask() } } }
            fun rows() = snapshots.value.filter { it.isPhotoBackupTask() }
            val baseline = rows()
            val completed = baseline.filter { it.state == TaskState.SUCCEEDED }.associateBy { it.ref.id }
            report.put("initialTasks", baseline.size).put("initialCompleted", completed.size)
            suspend fun setLimit(limit: Int) {
                assertTrue(runtime.saveBackupPolicy(original.copy(transferLimits = original.transferLimits.copy(maxConcurrentJobs = limit))) is Outcome.Success)
            }
            suspend fun measure(limit: Int, validation: Boolean): JSONObject {
                val stage = JSONObject().put("requestedConcurrency", limit).put("validation", validation)
                    .put("phase", "settling").put("samples", JSONArray())
                report.getJSONArray("stages").put(stage); save()
                setLimit(limit)
                // Existing workers finish with their own budget. A fixed delay is not proof of handoff.
                val settlingAt = android.os.SystemClock.elapsedRealtime()
                delay(SETTLE_MS)
                withTimeout(HANDOFF_TIMEOUT_MS) {
                    while (rows().any { it.state == TaskState.RUNNING && it.request.limits.maxConcurrentJobs != limit }) delay(SAMPLE_MS)
                }
                stage.put("settlingMs", android.os.SystemClock.elapsedRealtime()-settlingAt)
                val before = rows(); val started = android.os.SystemClock.elapsedRealtime()
                val beforeBytes = before.sumOf { it.checkpoint?.completedBytes ?: 0L }
                val beforeDone = before.count { it.state == TaskState.SUCCEEDED }
                var peak = 0; var runningSum = 0; var samples = 0; var routed = 0; var peakPssKiB = 0
                val cpuBefore = android.os.Process.getElapsedCpuTime()
                stage.put("phase", "measuring"); save()
                while (android.os.SystemClock.elapsedRealtime() - started < MEASURE_MS) {
                    val current = rows(); val running = current.filter { it.state == TaskState.RUNNING }
                    peak = maxOf(peak, running.size); runningSum += running.size; samples++
                    val entries = running.mapNotNull { account.taskRoutes.route(it.ref)?.endpoint?.entry }
                    val kinds = entries.map { it.connectionPath.name }
                    routed += kinds.size
                    assertTrue("Benchmark must use direct routes", kinds.all { it == "DIRECT" })
                    assertTrue("Benchmark must reach the LAN server", entries.all { android.net.Uri.parse(it.address).host == host })
                    stage.getJSONArray("samples").put(JSONObject().put("elapsedMs", android.os.SystemClock.elapsedRealtime()-started)
                        .put("running", running.size).put("states", JSONObject(current.groupingBy { it.state.name }.eachCount()))
                        .put("completedBytes", current.sumOf { it.checkpoint?.completedBytes ?: 0L }).put("routeKinds", JSONArray(kinds.distinct())))
                    if (samples % MEMORY_SAMPLE_EVERY == 0) {
                        val memory = android.os.Debug.MemoryInfo(); android.os.Debug.getMemoryInfo(memory)
                        peakPssKiB = maxOf(peakPssKiB, memory.totalPss)
                    }
                    save(); delay(SAMPLE_MS)
                }
                val after = rows(); val elapsed = android.os.SystemClock.elapsedRealtime()-started
                val bytes = after.sumOf { it.checkpoint?.completedBytes ?: 0L } - beforeBytes
                stage.put("elapsedMs", elapsed).put("confirmedBytesDelta", bytes)
                    .put("bytesPerSecond", bytes * 1000.0 / elapsed).put("completedFiles", after.count { it.state==TaskState.SUCCEEDED }-beforeDone)
                    .put("peakRunning", peak).put("meanRunning", runningSum.toDouble()/samples)
                    .put("directRouteSamples", routed).put("newFailed", after.count { it.state==TaskState.FAILED }-before.count { it.state==TaskState.FAILED })
                    .put("peakPssKiB", peakPssKiB).put("cpuMillis", android.os.Process.getElapsedCpuTime()-cpuBefore)
                    .put("phase", "complete")
                assertTrue("Actual direct transfer evidence required", routed>0 && bytes>0)
                completed.forEach { (id, old) -> val now=after.single { it.ref.id==id }
                    assertEquals(TaskState.SUCCEEDED, now.state); assertEquals(old.attempts, now.attempts) }
                stage.put("requestedConcurrencyReached", peak == limit)
                save()
                assertEquals("Requested concurrency must be exercised, not merely configured", limit, peak)
                return stage
            }
            try {
                if (arguments.getString("acceptanceBackoffOnly") == "1") {
                    selected = BACKOFF_LIMIT
                    val validation = measure(selected, true)
                    assertEquals("No new failures in backed-off run", 0, validation.getInt("newFailed"))
                    report.put("passed", true).put("interpretation", "targeted backoff validation after old budget owners exit")
                    return@use
                }
                var bestRate = 0.0; var bestLimit = original.transferLimits.maxConcurrentJobs
                for (limit in CONCURRENCY_STEPS) {
                    val stage = measure(limit, false)
                    if (stage.getInt("newFailed")>0) { report.put("stopReason", "new_failures"); break }
                    val rate = stage.getDouble("bytesPerSecond")
                    if (rate>bestRate) { bestRate=rate; bestLimit=limit }
                    // Once a higher requested limit makes throughput worse, retain evidence and back off.
                    if (limit>CONCURRENCY_STEPS.first() && rate<bestRate*REGRESSION_RATIO) {
                        report.put("stopReason", "throughput_regression"); break
                    }
                }
                val bestIndex=CONCURRENCY_STEPS.indexOf(bestLimit)
                selected=CONCURRENCY_STEPS[(bestIndex-1).coerceAtLeast(0)]
                report.put("bestMeasuredLimit",bestLimit).put("backoffLimit",selected)
                val validation=measure(selected,true)
                assertEquals("No new failures in backed-off run",0,validation.getInt("newFailed"))
                report.put("passed",true).put("interpretation","heterogeneous real media; measured operating point, not universal maximum")
            } finally {
                withContext(NonCancellable) { setLimit(selected) }
                report.put("retainedLimit",selected);save();observation.cancel()
            }
        }
    }
    private companion object {
        val CONCURRENCY_STEPS = listOf(4,8,12,16,24)
        const val ACCOUNT_WAIT_MS = 60_000L
        const val BACKOFF_LIMIT = 4
        const val HANDOFF_TIMEOUT_MS = 180_000L
        const val SETTLE_MS = 30_000L
        const val MEASURE_MS = 90_000L
        const val MEMORY_SAMPLE_EVERY = 5
        const val SAMPLE_MS = 2_000L
        const val REGRESSION_RATIO = 0.8
    }
}
