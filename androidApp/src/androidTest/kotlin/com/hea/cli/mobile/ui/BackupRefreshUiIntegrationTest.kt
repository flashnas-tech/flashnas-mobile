package com.hea.cli.mobile.ui

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.hea.cli.mobile.testhost.R
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** Actual product BackupPage and AppModel, existing account/media, real NAS read requests.
 * Calls the same refresh entry used by task completions; no fabricated transfer or imported photo. */
@RunWith(AndroidJUnit4::class)
class BackupRefreshUiIntegrationTest {
    @Test fun automaticContentRefreshDoesNotDisableBackupAndUserActionWins(): Unit = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val report = JSONObject().put("passed", false)
        val observations = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var model: AppModel
                scenario.onActivity { model = ViewModelProvider(it)[AppModel::class.java] }
                withTimeout(60000) { while(model.state.value.account == null || model.state.value.busy) delay(50) }
                scenario.onActivity { model.backupSettings() }
                withTimeout(60000) { while(!model.state.value.backupReady || model.state.value.busy) delay(50) }
                assertTrue("Use existing selected real albums", model.state.value.policy?.sources?.isNotEmpty() == true)
                val scope = model.state.value.account!!.scope
                val originalPolicy = model.state.value.policy
                scenario.onActivity { activity -> activity.setContent {
                    val state by model.state.collectAsState()
                    MaterialTheme { Box(Modifier.safeDrawingPadding()) { BackupPage(state, model, {}) } }
                } }
                var labelContext: android.content.Context = context
                scenario.onActivity { labelContext = it }
                fun primary(): UiObject2 {
                    val presentation = backupPresentation(model.state.value.tasks, model.state.value.backupScanning)
                    val label = labelContext.getString(when { presentation.active -> R.string.mobile_pause; presentation.paused -> R.string.mobile_resume; else -> R.string.mobile_backup_now })
                    instrumentation.uiAutomation.clearCache()
                    val text = device.wait(Until.findObject(By.text(label)), 5000)
                    if (text == null) {
                        device.dumpWindowHierarchy(File(context.getExternalFilesDir(null), "backup-refresh-missing.xml"))
                        error("Primary button not found: $label")
                    }
                    var node = text
                    while (!node.isClickable && node.parent != null) node = node.parent
                    return node
                }
                device.waitForIdle()
                assertTrue(primary().isEnabled)
                val busyPulses = AtomicInteger()
                val loadingStarts = AtomicInteger()
                val observed = observations.launch(start = CoroutineStart.UNDISPATCHED) {
                    var previousLoading = false
                    model.state.collect {
                        if(it.busy) busyPulses.incrementAndGet()
                        val loading = it.filesLoading || it.mediaLoading
                        if(loading && !previousLoading) loadingStarts.incrementAndGet()
                        previousLoading = loading
                    }
                }
                scenario.onActivity { model.visibleContent(AppModel.ContentView.FILES) }
                repeat(3) {
                    var accepted = false
                    scenario.onActivity { accepted = model.refreshAfterTaskCompletion() }
                    assertTrue("Refresh $it must enter production read path", accepted)
                    assertFalse(model.state.value.busy)
                    assertTrue("Button disabled during automatic refresh $it", primary().isEnabled)
                    withTimeout(60000) { while(model.automaticRefreshRunning) delay(20) }
                    assertFalse(model.state.value.fileLoadFailed)
                    assertFalse(model.state.value.mediaLoadFailed)
                    assertTrue(primary().isEnabled)
                }
                observed.cancelAndJoin()
                assertEquals("No global busy pulses from automatic completion reads", 0, busyPulses.get())
                assertEquals("Silent refresh must not pulse list loading", 0, loadingStarts.get())
                scenario.onActivity { model.visibleContent(null) }
                scenario.onActivity { model.refreshAfterTaskCompletion() }
                assertFalse("Hidden content must not start a reader", model.automaticRefreshRunning)
                // User read action arrives in the same main-loop turn as automatic refresh admission.
                // The real operation must execute, rather than being rejected by an automatic busy flag.
                scenario.onActivity {
                    assertTrue(model.refreshAfterTaskCompletion())
                    model.backupSettings()
                    assertTrue("Explicit operation accepted", model.state.value.busy)
                }
                withTimeout(60000) { while(model.state.value.busy || !model.state.value.backupReady) delay(20) }
                assertEquals(scope, model.state.value.account?.scope)
                assertEquals(originalPolicy, model.state.value.policy)
                assertNull(model.state.value.error)
                assertTrue(primary().isEnabled)
                // Loaded media pages survive a silent update; an open album keeps its scope.
                scenario.onActivity { model.media() }
                withTimeout(60000) { while(model.state.value.busy) delay(20) }
                assertTrue(model.state.value.mediaMore)
                scenario.onActivity { model.media(more = true) }
                withTimeout(60000) { while(model.state.value.busy) delay(20) }
                val pages = model.state.value.mediaPage
                val mediaIds = model.state.value.media.map { it.id }
                assertTrue(pages >= 2)
                scenario.onActivity { model.visibleContent(AppModel.ContentView.MEDIA); model.refreshAfterTaskCompletion() }
                withTimeout(60000) { while(model.automaticRefreshRunning) delay(20) }
                assertEquals(pages, model.state.value.mediaPage)
                assertEquals(mediaIds, model.state.value.media.map { it.id })
                scenario.onActivity { model.albums() }
                withTimeout(60000) { while(model.state.value.busy) delay(20) }
                val album = model.state.value.albums.first()
                scenario.onActivity { model.media(album) }
                withTimeout(60000) { while(model.state.value.busy) delay(20) }
                val albumIds = model.state.value.media.map { it.id }
                assertTrue(albumIds.isNotEmpty())
                scenario.onActivity { model.refreshAfterTaskCompletion() }
                withTimeout(60000) { while(model.automaticRefreshRunning) delay(20) }
                assertEquals(album.id, model.state.value.album?.id)
                assertEquals(albumIds, model.state.value.media.map { it.id })
                report.put("loadedMediaPagesPreserved", pages).put("openAlbumScopePreserved", true)
                report.put("refreshes", 3).put("busyPulses", busyPulses.get()).put("loadingStarts", loadingStarts.get())
                    .put("userOperationAccepted", true).put("policyPreserved", true).put("passed", true)
                // No screenshots of the user's album names are needed for this machine assertion.
            }
        } finally {
            observations.cancel()
            File(context.getExternalFilesDir(null), "backup-refresh-ui.json").writeText(report.toString(2))
        }
    }
}
