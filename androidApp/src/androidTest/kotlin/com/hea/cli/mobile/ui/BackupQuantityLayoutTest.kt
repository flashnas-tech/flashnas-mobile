package com.hea.cli.mobile.ui

import android.content.res.Configuration
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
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

/** Product summary geometry, no fabricated uploads and no writes to a NAS. */
@RunWith(AndroidJUnit4::class)
class BackupQuantityLayoutTest {
    private data class Frame(val progress: BackupProgress, val loaded: Boolean, val scanning: Boolean)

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
                                    BackupQuantitySummary(frame.progress, frame.loaded, frame.scanning, emptyList())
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
