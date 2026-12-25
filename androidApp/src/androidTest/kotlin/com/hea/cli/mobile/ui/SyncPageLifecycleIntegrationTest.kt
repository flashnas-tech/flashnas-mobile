package com.hea.cli.mobile.ui

import android.os.Environment
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.miniapp.androidSyncHost
import com.hea.cli.mobile.testhost.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.URI

/** Two OS processes, with one isolated NAS serving a new file in each phase. */
@RunWith(AndroidJUnit4::class)
class SyncPageLifecycleIntegrationTest {
    @Test fun syncWhileViewingFiles(): Unit = runBlocking {
        val phase = InstrumentationRegistry.getArguments().getString("syncPagePhase")
        assumeTrue(phase in listOf("leave", "cold", "background", "outage", "locked"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        require(context.packageName == "tech.flashnas.test.syncacceptance")
        val fixture = File(context.noBackupFilesDir, "page-lifecycle")
        val config = JSONObject(File(fixture, "sync-ui.json").readText())
        val folder = config.getString("folderId")
        require(folder.matches(Regex("[a-zA-Z0-9_-]{1,128}")))
        val files = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "flashnas-page-test-$folder")
        val device = UiDevice.getInstance(instrumentation)
        fun click(label: String) = requireNotNull(device.wait(Until.findObject(By.text(label)), 15_000)) { label }.click()
        suspend fun until(test: () -> Boolean) = withTimeout(150_000) { while (!test()) delay(200) }
        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            lateinit var model: AppModel
            activity.onActivity { model = ViewModelProvider(it)[AppModel::class.java] }
            until { model.state.value.legalReady && !model.restoringAccount }
            if (phase in listOf("leave", "background", "locked")) {
                if (!model.state.value.consentAccepted) click(context.getString(R.string.mobile_agree_continue))
                until { model.state.value.consentAccepted && !model.state.value.busy }
                val port = URI(config.getString("url")).port.toString()
                activity.onActivity { model.prepareConnection("10.0.2.2", port, false, config.getString("deviceId")) }
                until { model.state.value.connectionSetup != null && !model.state.value.busy }
                activity.onActivity { model.connectAddress("10.0.2.2", port, false, config.getString("deviceId"),
                    config.getString("user"), config.getString("password"), null, null) }
                until { model.state.value.activeSession != null && !model.state.value.busy }
                click(context.getString(R.string.mobile_more))
                click(context.getString(R.string.mini_sync))
                until { device.hasObject(By.clazz("android.webkit.WebView")) }
                check(files.mkdir())
                val host = androidSyncHost((context.applicationContext as AndroidClientApplication).client)
                host.invoke("rpc", buildJsonObject {
                    put("method","sync.localSetLocation"); put("folderId",folder)
                    put("path",files.canonicalPath); put("acceptExistingFiles",false)
                })
                host.invoke("rpc", buildJsonObject { put("method","sync.localJoin"); put("folderId",folder) })
                until { File(files,"initial.txt").readTextOrNull() == "initial" }
                device.pressBack()
                click(context.getString(R.string.mobile_files))
            }
            until { model.state.value.activeSession != null && !device.hasObject(By.clazz("android.webkit.WebView")) &&
                device.hasObject(By.text(context.getString(R.string.mobile_files))) }
            if (phase == "outage") {
                model.openMiniResources("sync")
                val before = model.state.value
                check(File(fixture,"outage.ready").createNewFile())
                until { model.state.value.cachedSession }
                check(model.state.value.activeSession == before.activeSession)
                check(model.state.value.activeRoute == null)
                check(model.state.value.directory == before.directory)
                click(context.getString(R.string.mobile_more))
                click(context.getString(R.string.mini_sync))
                check(device.wait(Until.hasObject(By.clazz("android.webkit.WebView")), 5_000))
                val sync = model.syncHost()
                val error = withTimeout(1_000) { runCatching { sync.invoke("rpc", buildJsonObject {
                    put("method", "sync.capability")
                }) }.exceptionOrNull() }
                check(error?.message == "online_required") { "Offline RPC returned ${error?.message}" }
                device.pressBack()
                click(context.getString(R.string.mobile_files))

                check(File(fixture,"cached.ready").createNewFile())
                until { File(fixture,"refresh").exists() }
                activity.onActivity { model.refreshContent(true) }
                until { !model.state.value.cachedSession }
                check(model.state.value.directory == before.directory)
                check(model.state.value.activeSession == before.activeSession)
                until { !model.state.value.busy && !model.state.value.refreshing }
                return@use
            }
            if (phase == "background") check(device.pressHome())
            if (phase == "locked") device.sleep()
            try {
                check(File(fixture,"$phase.ready").createNewFile())
                until { File(files,"$phase.txt").readTextOrNull() == phase }
                if (phase == "locked") check(!device.isScreenOn)
            } finally {
                if (phase == "locked") device.wakeUp()
            }
        }
    }
    private fun File.readTextOrNull() = try { readText() } catch (_: java.io.FileNotFoundException) { null }
}
