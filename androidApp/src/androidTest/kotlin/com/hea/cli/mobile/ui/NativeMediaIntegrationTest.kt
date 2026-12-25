package com.hea.cli.mobile.ui

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.media.PlaybackPhase
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Live NAS originals from the acceptance manifest, with real MediaCodec rendering. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
@RunWith(AndroidJUnit4::class)
class NativeMediaIntegrationTest {
    @Test fun unsupportedVideoReportsFailureAndSupportedVideoSeeksAndReopens() = runBlocking {
        require(InstrumentationRegistry.getArguments().getString("acceptanceMedia") == "1")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        val runtime = (instrumentation.targetContext.applicationContext as AndroidClientApplication).client
        fun click(text: String) = requireNotNull(device.wait(Until.findObject(By.text(text)), 30000)).click()
        fun visible(text: String) = assertTrue(text, device.wait(Until.hasObject(By.text(text)), 30000))
        fun query(name: String) {
            requireNotNull(device.wait(Until.findObject(By.clazz("android.widget.EditText")), 15000)).text = name
            requireNotNull(device.findObject(By.desc("Search"))).click()
            requireNotNull(device.wait(Until.findObject(By.clazz("android.widget.TextView").text(name)), 30000)).click()
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            visible("Personal space")
            val account = requireNotNull(runtime.currentAccount())
            requireNotNull(device.wait(Until.findObject(By.desc("Search")), 15000)).click()
            query("03.mov")
            withTimeout(45000) { while (account.activePlayback()?.state?.value?.phase != PlaybackPhase.FAILED) delay(100) }
            visible("This video could not be played. Try reopening it.")
            visible("Retry")
            device.takeScreenshot(File(instrumentation.targetContext.getExternalFilesDir(null), "native-playback-failure.png"))
            val failed = account.activePlayback()
            click("Retry")
            withTimeout(45000) { while (account.activePlayback() === failed || account.activePlayback()?.state?.value?.phase != PlaybackPhase.FAILED) delay(100) }
            visible("This video could not be played. Try reopening it.")
            device.pressBack()
            query("07.mp4")
            withTimeout(45000) { while (account.activePlayback()?.state?.value?.playing != true) delay(100) }
            val playing = requireNotNull(account.activePlayback())
            withTimeout(15000) { while (playing.state.value.positionMillis < 1000) delay(100) }
            var frames = 0
            instrumentation.runOnMainSync { frames = playing.nativePlayer().videoDecoderCounters?.renderedOutputBufferCount ?: 0 }
            assertTrue("Real video frames must be decoded", frames > 0)
            device.click(540, 700)
            val seek = requireNotNull(device.wait(Until.findObject(By.clazz("android.widget.SeekBar")), 10000)).visibleBounds
            device.click(seek.left + seek.width() * 3 / 5, seek.centerY())
            withTimeout(10000) { while (playing.state.value.positionMillis < 7000) delay(100) }
            device.takeScreenshot(File(instrumentation.targetContext.getExternalFilesDir(null), "native-video-seek.png"))
            device.pressBack()
            query("07.mp4")
            withTimeout(45000) { while (account.activePlayback() === playing || account.activePlayback()?.state?.value?.playing != true) delay(100) }
            assertEquals(PlaybackPhase.CLOSED, playing.state.value.phase)
            device.pressBack()
            click("Cancel")
            visible("Personal space")
        }
    }
}
