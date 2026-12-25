package com.hea.cli.mobile.ui

import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.hea.cli.mobile.testhost.R
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.URI

@RunWith(AndroidJUnit4::class)
class OptionalComponentsIntegrationTest {
    @Test fun explicitlyInstallFromSyncAndDownloadPages(): Unit = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("componentUi") == "1")
        val ins = InstrumentationRegistry.getInstrumentation()
        val context = ins.targetContext
        require(context.packageName == "tech.flashnas.test.syncacceptance")
        val device = UiDevice.getInstance(ins)
        val root = File(context.noBackupFilesDir, "component-ui")
        val config = JSONObject(File(root, "management.json").readText())
        val port = URI(config.getString("url")).port.toString()
        suspend fun waitFor(stage: String, check: () -> Boolean) {
            if (withTimeoutOrNull(120_000) { while (!check()) delay(100); true } != true) {
                device.dumpWindowHierarchy(File(context.getExternalFilesDir(null), "optional-install.xml"))
                fail("Timeout at $stage")
            }
        }
        suspend fun barrier(stage: String) {
            File(root, stage).createNewFile()
            waitFor(stage) { File(root, "$stage.checked").exists() }
        }
        fun button(label: String) = device.wait(Until.findObject(By.text(label)), 15_000)
            ?: error("Missing $label")
        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            lateinit var model: AppModel
            activity.onActivity { model = ViewModelProvider(it)[AppModel::class.java] }
            waitFor("initial state") { model.state.value.legalReady && !model.restoringAccount }
            if (!model.state.value.consentAccepted) button(context.getString(R.string.mobile_agree_continue)).click()
            waitFor("consent") { model.state.value.consentAccepted && !model.state.value.busy }
            activity.onActivity { model.prepareConnection("10.0.2.2", port, false, config.getString("deviceId")) }
            waitFor("bootstrap") { model.state.value.connectionSetup != null && !model.state.value.busy }
            activity.onActivity { model.connectAddress("10.0.2.2", port, false, config.getString("deviceId"),
                config.getString("admin"), config.getString("password"), null, null) }
            waitFor("login") { model.state.value.activeSession != null && !model.state.value.busy }
            button(context.getString(R.string.mobile_more)).click()
            for ((component, title, empty) in listOf(
                Triple("syncthing", R.string.mini_sync, "No sync folders yet"),
                Triple("remote-downloader", R.string.mini_download, "No tasks")
            )) {
                val label = context.getString(title)
                if (!device.wait(Until.hasObject(By.text(label)), 3000))
                    UiScrollable(UiSelector().scrollable(true)).scrollTextIntoView(label)
                button(label).click()
                fun element(text: String): UiObject2? {
                    ins.uiAutomation.clearCache()
                    return device.findObject(By.clazz("android.webkit.WebView"))?.findObject(By.text(text))
                }
                waitFor("$component ready to download") { element("Download")?.isEnabled == true }
                barrier("$component.inspected")
                requireNotNull(element("Download")).click()
                waitFor("$component empty list") { element(empty) != null }
                barrier("$component.downloaded")
                device.pressBack()
            }
        }
    }
}
