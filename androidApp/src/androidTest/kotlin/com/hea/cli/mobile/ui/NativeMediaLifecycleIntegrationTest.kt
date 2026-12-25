package com.hea.cli.mobile.ui

import android.content.Intent
import androidx.lifecycle.ViewModelProvider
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
import org.json.JSONObject
import java.io.File

@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
@RunWith(AndroidJUnit4::class)
class NativeMediaLifecycleIntegrationTest {
    @Test fun heicOriginalAndVideoRotationBackgroundEnd(): Unit = runBlocking {
        require(InstrumentationRegistry.getArguments().getString("acceptanceMedia") == "1")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        val context = instrumentation.targetContext
        val runtime = (context.applicationContext as AndroidClientApplication).client
        fun click(text: String) {
            device.waitForIdle()
            instrumentation.uiAutomation.clearCache()
            requireNotNull(device.wait(Until.findObject(By.text(text)), 45000)).click()
        }
        fun query(name: String) {
            requireNotNull(device.wait(Until.findObject(By.clazz("android.widget.EditText")), 15000)).text = name
            requireNotNull(device.findObject(By.desc("Search"))).click()
            requireNotNull(device.wait(Until.findObject(By.clazz("android.widget.TextView").text(name)), 30000)).click()
        }
        val report = JSONObject().put("passed", false)
        val output = File(context.getExternalFilesDir(null), "native-media-lifecycle.json")
        try {
            device.setOrientationNatural()
            val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            try {
                lateinit var model: AppModel
                instrumentation.runOnMainSync { model = ViewModelProvider(activity)[AppModel::class.java] }
                withTimeout(60000) { while (model.state.value.busy || runtime.currentAccount() == null) delay(100) }
                instrumentation.uiAutomation.clearCache()
                assertTrue(device.wait(Until.hasObject(By.text("Personal space")), 15000))
                requireNotNull(device.wait(Until.findObject(By.desc("Search")), 15000)).click()
                if (InstrumentationRegistry.getArguments().getString("acceptanceSkipHeic") != "1") {
                query("Acceptance-HEIC.HEIC")
                withTimeout(30000) { while (model.state.value.previewImage == null) delay(100) }
                requireNotNull(device.wait(Until.findObject(By.textStartsWith("View original")), 15000)).click()
                withTimeout(60000) { while (!model.state.value.previewOriginal || model.state.value.busy) delay(100) }
                val image = requireNotNull(model.state.value.previewImage)
                assertTrue(image.width > 320 && image.height > 320)
                val colors = (1..8).map { image.getPixel(image.width * it / 9, image.height * it / 9) }.toSet()
                assertTrue("Original must contain decoded image pixels", colors.size > 1)
                val originalId = model.state.value.preview?.id
                device.setOrientationLeft()
                assertEquals(originalId, model.state.value.preview?.id)
                assertTrue(model.state.value.previewOriginal)
                device.takeScreenshot(File(context.getExternalFilesDir(null), "native-heic-original.png"))
                report.put("heicWidth", image.width).put("heicHeight", image.height).put("originalRotationPreserved", true)
                device.setOrientationNatural(); device.pressBack()
                } else report.put("heicSkipped", true)
                query("07.mp4")
                val account = requireNotNull(runtime.currentAccount())
                withTimeout(45000) { while (account.activePlayback()?.state?.value?.playing != true) delay(100) }
                val player = requireNotNull(account.activePlayback())
                withTimeout(15000) { while (player.state.value.positionMillis < 500) delay(100) }
                requireNotNull(device.wait(Until.findObject(By.desc(context.getString(com.hea.cli.mobile.testhost.R.string.mobile_force_landscape))),10000)).click()
                withTimeout(15000) { while(activity.resources.configuration.orientation != android.content.res.Configuration.ORIENTATION_LANDSCAPE) delay(100) }
                instrumentation.runOnMainSync { assertEquals(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,activity.requestedOrientation) }
                assertSame(player, account.activePlayback())
                requireNotNull(device.wait(Until.findObject(By.desc(context.getString(com.hea.cli.mobile.testhost.R.string.mobile_auto_rotate))),5000)).click()
                device.waitForIdle()
                instrumentation.runOnMainSync { assertEquals(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_FULL_USER,activity.requestedOrientation) }
                report.put("forcedLandscapePreservesPlayer",true).put("automaticRotationRestored",true)
                device.pressHome(); delay(2500)
                context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
                assertTrue(device.wait(Until.hasObject(By.text("07.mp4")), 30000))
                assertSame(player, account.activePlayback())
                assertNotEquals(PlaybackPhase.FAILED, player.state.value.phase)
                withTimeout(30000) { while (player.state.value.phase != PlaybackPhase.ENDED) delay(100) }
                var frames = 0
                instrumentation.runOnMainSync { frames = player.nativePlayer().videoDecoderCounters?.renderedOutputBufferCount ?: 0 }
                assertTrue(frames > 0)
                report.put("videoRenderedFrames", frames).put("videoEnded", true).put("samePlayerAfterRotationAndBackground", true)
                device.takeScreenshot(File(context.getExternalFilesDir(null), "native-video-ended.png"))
                device.setOrientationNatural(); device.pressBack(); click("Cancel")
                report.put("passed", true)
            } finally { instrumentation.runOnMainSync { activity.finish() } }
        } finally { output.writeText(report.toString(2)); device.unfreezeRotation() }
    }
}
