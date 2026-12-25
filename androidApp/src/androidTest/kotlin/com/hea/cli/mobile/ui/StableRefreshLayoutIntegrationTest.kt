package com.hea.cli.mobile.ui

import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.hea.cli.mobile.testhost.R
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileInputStream

/** Real retained account and NAS reads; only emulator connectivity is interrupted.
 * Toolbar states are presentation injection, not claimed as real server permission failures. */
@RunWith(AndroidJUnit4::class)
class StableRefreshLayoutIntegrationTest {
    @Test fun toolbarStableAndFailedRefreshPreservesContentAndRetries(): Unit = runBlocking {
        val ins = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(ins)
        val context = ins.targetContext
        fun shell(command: String) = ins.uiAutomation.executeShellCommand(command).use {
            FileInputStream(it.fileDescriptor).bufferedReader().readText()
        }
        require(shell("getprop ro.kernel.qemu").trim() == "1") { "Emulator only" }
        val wifi = shell("settings get global wifi_on").trim() == "1"
        val data = shell("settings get global mobile_data").trim() == "1"
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var model: AppModel
                lateinit var activity: MainActivity
                scenario.onActivity { activity = it; model = ViewModelProvider(it)[AppModel::class.java] }
                withTimeout(30000) { while(model.state.value.account == null || model.state.value.busy || model.state.value.filesLoading) delay(50) }
                val account = model.state.value.account!!.scope
                fun desc(id: Int) = By.desc(activity.getString(id))
                fun text(id: Int) = By.text(activity.getString(id))
                fun node(selector: BySelector) = requireNotNull(device.wait(Until.findObject(selector), 5000)) { "Missing $selector" }
                fun bounds() = listOf(text(R.string.mobile_sort), text(R.string.mobile_favorites), desc(R.string.mobile_recycle_bin), desc(R.string.mobile_layout))
                    .map { android.graphics.Rect(node(it).visibleBounds) }
                val baseline = bounds()
                @Suppress("UNCHECKED_CAST")
                val state = AppModel::class.java.getDeclaredField("mutable").apply { isAccessible = true }.get(model) as MutableStateFlow<AppModel.State>
                val original = state.value
                try {
                    for (loading in listOf(true, false)) {
                        scenario.onActivity { state.value = state.value.copy(roleLoading = loading, navigationLoading = loading, roleFailed = !loading, navigationFailed = !loading) }
                        delay(300); ins.uiAutomation.clearCache()
                        assertEquals("Toolbar must not move with loading/failure", baseline, bounds())
                    }
                } finally { scenario.onActivity { state.value = state.value.copy(roleLoading = original.roleLoading, navigationLoading = original.navigationLoading, roleFailed = original.roleFailed, navigationFailed = original.navigationFailed) } }
                val before = state.value.refreshCompleted
                scenario.onActivity { model.refreshContent(files = true) }
                withTimeout(30000) { while(state.value.refreshCompleted == before || state.value.busy || state.value.refreshing) delay(50) }
                assertFalse(state.value.refreshFailed)
                assertFalse(device.hasObject(text(R.string.mobile_refresh_failed)))
                val files = state.value.files.map { it.id }
                assertTrue("Real NAS must have content", files.isNotEmpty())
                device.takeScreenshot(File(context.getExternalFilesDir(null), "stable-refresh-online.png"))
                val next = state.value.refreshCompleted
                shell("svc wifi disable"); shell("svc data disable"); delay(2000)
                scenario.onActivity { model.refreshContent(files = true) }
                withTimeout(60000) { while(state.value.refreshCompleted == next || state.value.busy || state.value.refreshing) delay(50) }
                assertTrue("Offline refresh must report failure", state.value.refreshFailed)
                assertEquals(files, state.value.files.map { it.id })
                assertEquals(account, state.value.account?.scope)
                node(text(R.string.mobile_refresh_failed))
                delay(300) // Snackbar entrance transition must finish before measuring bounds.
                ins.uiAutomation.clearCache()
                val failure = node(text(R.string.mobile_refresh_failed)).parent.parent.visibleBounds
                val nav = node(text(R.string.mobile_files)).parent.parent.visibleBounds
                val add = node(desc(R.string.mobile_add)).visibleBounds
                device.takeScreenshot(File(context.getExternalFilesDir(null), "stable-refresh-failed.png"))
                device.dumpWindowHierarchy(File(context.getExternalFilesDir(null), "stable-refresh-failed.xml"))
                assertTrue("Failure above bottom navigation", failure.bottom <= nav.top)
                val maxGap = (24 * activity.resources.displayMetrics.density).toInt()
                assertTrue("Failure close to navigation, not above FAB: message=$failure nav=$nav fab=$add", nav.top - failure.bottom in 0..maxGap)
                assertTrue("FAB must move above message", add.bottom < failure.top)
                // Keep the actionable Snackbar while restoring connectivity; accessibility action timeout is unchanged.
                if(wifi) shell("svc wifi enable")
                if(data) shell("svc data enable")
                delay(1000)
                val failedEvent = state.value.refreshCompleted
                node(text(R.string.mobile_retry)).click()
                withTimeout(30000) { while(state.value.refreshCompleted == failedEvent || state.value.busy || state.value.refreshing) delay(50) }
                assertFalse("Retry must read the real NAS", state.value.refreshFailed)
                assertEquals(files, state.value.files.map { it.id })
                assertEquals(baseline, bounds())
                scenario.recreate(); delay(1000)
                assertFalse("Recreation must not replay old failure", device.hasObject(text(R.string.mobile_refresh_failed)))
            }
        } finally {
            shell("svc wifi ${if(wifi) "enable" else "disable"}")
            shell("svc data ${if(data) "enable" else "disable"}")
        }
    }
}
