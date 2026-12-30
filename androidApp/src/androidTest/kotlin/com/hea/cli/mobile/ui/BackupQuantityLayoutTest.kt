package com.hea.cli.mobile.ui

import android.content.res.Configuration
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import java.util.concurrent.atomic.AtomicReference
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.mobile.task.BackupProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import com.hea.cli.mobile.task.TaskState

/** Product summary geometry, no fabricated uploads and no writes to a NAS. */
@RunWith(AndroidJUnit4::class)
class BackupQuantityLayoutTest {
    private data class Frame(val progress: BackupProgress, val loaded: Boolean, val scanning: Boolean)

    @Test fun knownQueueSurvivesNetworkWaitAndResumesCounting() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            var frame by mutableStateOf(Frame(BackupProgress.fromStates(emptyList()), true, true))
            scenario.onActivity { activity ->
                activity.setContent {
                    MaterialTheme { Column(Modifier.padding(top = 100.dp)) { BackupQuantitySummary(frame.progress, frame.loaded, frame.scanning, null) } }
                }
            }
            fun expectRemaining(expected: String) {
                val deadline = android.os.SystemClock.elapsedRealtime() + 5000
                while (android.os.SystemClock.elapsedRealtime() < deadline) {
                    instrumentation.uiAutomation.clearCache()
                    if (device.findObjects(By.pkg(instrumentation.targetContext.packageName)).any { it.text == expected }) return
                    android.os.SystemClock.sleep(80)
                }
                error("Missing remaining quantity $expected")
            }
            expectRemaining("…")
            for ((state, scanning, expected) in listOf(
                Triple(TaskState.WAITING_NETWORK, true, "≥2"),
                Triple(TaskState.RUNNING, true, "≥2"),
                Triple(TaskState.RUNNING, false, "2"),
                Triple(TaskState.SUCCEEDED, false, "0")
            )) {
                scenario.onActivity {
                    frame = Frame(BackupProgress.fromStates(listOf(TaskState.SUCCEEDED, state, state)), true, scanning)
                }
                instrumentation.waitForIdleSync()
                expectRemaining(expected)
            }
        }
    }

    @Test fun unknownScanningDigitsAndFailuresKeepFollowingContentInPlace() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val measured = AtomicReference<Pair<String, Int>?>(null)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            for (language in listOf("en", "zh", "de")) for (scale in listOf(1f, 2f)) {
                var frame by mutableStateOf(Frame(BackupProgress(0, 0, 0, 0, 0), false, false))
                scenario.onActivity { activity ->
                    val configuration = Configuration(activity.resources.configuration).apply { setLocale(Locale.forLanguageTag(language)); fontScale = scale }
                    val localized = activity.createConfigurationContext(configuration)
                    activity.setContent {
                        CompositionLocalProvider(LocalContext provides localized, LocalConfiguration provides configuration,
                            LocalDensity provides Density(activity.resources.displayMetrics.density, scale)) {
                            MaterialTheme {
                                Column(Modifier.width(320.dp)) {
                                    BackupQuantitySummary(frame.progress, frame.loaded, frame.scanning, null)
                                    val displayed = "$language-$scale-$frame"
                                    key(displayed) { Text("following-content", Modifier.onGloballyPositioned {
                                        measured.set(displayed to it.positionInRoot().y.toInt())
                                    }) }
                                }
                            }
                        }
                    }
                }
                fun measuredTop(): Int {
                    val wanted = "$language-$scale-$frame"
                    val deadline = android.os.SystemClock.elapsedRealtime() + 5000
                    while (android.os.SystemClock.elapsedRealtime() < deadline) {
                        measured.get()?.takeIf { it.first == wanted }?.let { return it.second }
                        android.os.SystemClock.sleep(20)
                    }
                    error("Layout not measured for $wanted; last=${measured.get()}")
                }
                val baseline = measuredTop()
                assertTrue("Summary must be measured", baseline > 0)
                for (next in listOf(
                    Frame(BackupProgress(10, 9, 0, 1, 0), true, false),
                    Frame(BackupProgress(10, 10, 0, 0, 0), true, true),
                    Frame(BackupProgress(1000, 999, 1, 0, 0), true, false),
                    Frame(BackupProgress(1000, 1000, 0, 0, 0), true, false))) {
                    scenario.onActivity { frame = next }
                    assertEquals("$language/$scale: quantity/state must not push content", baseline, measuredTop())
                }
            }
        }
    }
}
