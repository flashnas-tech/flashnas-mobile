package com.hea.cli.mobile.ui

import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.hea.cli.mobile.testhost.R
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class MediaReanalysisTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private fun label(id: Int) = By.text(instrumentation.targetContext.getString(id))
    private fun tap(id: Int) = requireNotNull(device.wait(Until.findObject(label(id)), 5000)).click()
    private val folder = ReanalysisTarget("Mixed", reference = "/spaces/sp_test/items/target", folder = true)
    private val album = ReanalysisTarget("Family", albumId = "album1")

    private fun show(target: ReanalysisTarget, check: (LinkedBlockingQueue<Pair<String, Boolean>>) -> Unit) {
        val actions = LinkedBlockingQueue<Pair<String, Boolean>>()
        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            activity.onActivity { host ->
                host.setContent {
                    MaterialTheme {
                        MediaReanalysisForm(target, false, { actions.add("cancel" to false) }) { type, recursive ->
                            actions.add(type to recursive)
                        }
                    }
                }
            }
            assertTrue(device.wait(Until.hasObject(By.text(target.name)), 8000))
            check(actions)
        }
    }

    @Test fun folderStartsWithAllAndIncludesSubfolders() = show(folder) {
        tap(R.string.mobile_reanalyze)
        assertEquals("all" to true, it.poll(3, TimeUnit.SECONDS))
    }
    @Test fun folderVideoSelectionAndRecursionAreIndependent() = show(folder) {
        tap(R.string.mobile_reanalyze_videos)
        tap(R.string.mobile_reanalyze_recursive)
        tap(R.string.mobile_reanalyze)
        assertEquals("videos" to false, it.poll(3, TimeUnit.SECONDS))
    }
    @Test fun albumDoesNotOfferAudioOrSubfolders() = show(album) {
        assertFalse(device.hasObject(label(R.string.mobile_reanalyze_audio)))
        assertFalse(device.hasObject(label(R.string.mobile_reanalyze_recursive)))
        assertTrue(device.hasObject(label(R.string.mobile_reanalyze_album_all)))
        tap(R.string.mobile_reanalyze_images)
        tap(R.string.mobile_reanalyze)
        assertEquals("images" to false, it.poll(3, TimeUnit.SECONDS))
    }
    @Test fun singleFileCancelNeverSubmits() = show(folder.copy(folder = false, name = "Sintel.mp4")) {
        assertFalse(device.hasObject(label(R.string.mobile_reanalyze_videos)))
        tap(R.string.mobile_cancel)
        assertEquals("cancel" to false, it.poll(3, TimeUnit.SECONDS))
        assertTrue(it.isEmpty())
    }
}
