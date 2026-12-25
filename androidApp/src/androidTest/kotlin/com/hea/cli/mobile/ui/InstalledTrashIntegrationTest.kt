package com.hea.cli.mobile.ui

import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.fs.AccessPath
import com.hea.cli.fs.FsResult
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.client.*
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileInputStream
import java.util.UUID

/** Product model -> KMP -> installed server -> actual managed/OS trash. UUID fixtures only. */
@RunWith(AndroidJUnit4::class)
class InstalledTrashIntegrationTest {
    @Test fun originalRestorationAgainstInstalledServer(): Unit = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        fun input(name: String) = instrumentation.uiAutomation.executeShellCommand("cat /data/local/tmp/$name").use {
            JSONObject(FileInputStream(it.fileDescriptor).bufferedReader().readText())
        }
        val credentials = input("acceptance-login.json")
        val fixture = input("acceptance-trash-fixture.json")
        val prefix = fixture.getString("prefix")
        check(prefix.startsWith("phone-trash-")); UUID.fromString(prefix.removePrefix("phone-trash-"))
        val root = fixture.getString("root")
        val parent = "$root/${fixture.getString("parent")}"
        check(parent.startsWith("$root/$prefix/"))
        val native = fixture.getString("nativePath")
        check(native.endsWith("/$prefix/native.txt"))
        val runtime = (context.applicationContext as AndroidClientApplication).client
        check(runtime.currentAccount() == null && runtime.registry.selected().valueOrThrow() == null) { "Do not replace user selection" }
        val report = JSONObject().put("passed", false).put("prefix", prefix)
        val trace = File(context.getExternalFilesDir(null), "$prefix.txt")
        fun step(value: String) { trace.appendText("${android.os.SystemClock.elapsedRealtime()} $value\n") }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var model: AppModel
                scenario.onActivity { model = ViewModelProvider(it)[AppModel::class.java] }
                suspend fun ready() = withTimeout(30000) {
                    while(!model.state.value.legalReady || (model.state.value.busy || model.state.value.trashBusy) || model.restoringAccount || model.state.value.filesLoading) delay(20)
                }
                ready()
                if(!model.state.value.consentAccepted) { scenario.onActivity { model.acceptConsent {} }; ready() }
                scenario.onActivity { model.connectAddress("127.0.0.1", "39090", false, fixture.getString("deviceId"),
                    credentials.getString("userA"), credentials.getString("passwordA"), null, null) }
                ready(); assertNull(model.state.value.error)
                assertEquals(fixture.getString("userId"), model.state.value.account?.scope?.userId)
                step("signed_in")
                val resources = requireNotNull(runtime.currentAccount())
                val api = AndroidServerClient(runtime).fileOperations()
                scenario.onActivity { model.files(parent) }; ready()
                assertEquals(setOf("permanent.txt", "restorable.txt"), model.state.value.files.map { it.name }.toSet())
                val permanent = requireNotNull(model.removalSelection(model.state.value.files.single { it.name == "permanent.txt" }))
                scenario.onActivity { model.remove(permanent, true) }; ready(); assertNull(model.state.value.error)
                assertFalse(model.state.value.files.any { it.name == "permanent.txt" })
                step("permanent_removed")
                val original = requireNotNull(model.removalSelection(model.state.value.files.single { it.name == "restorable.txt" }))
                scenario.onActivity { model.remove(original, false) }; ready(); assertNull(model.state.value.error)
                scenario.onActivity { check(model.beginTrash(model.state.value) { true }); model.trash() }; ready()
                val trashed = model.state.value.trash.single { it.path == "${fixture.getString("parent")}/restorable.txt" }
                assertFalse(model.state.value.trash.any { it.path == "${fixture.getString("parent")}/permanent.txt" })
                // Only the fixture's now-empty original ancestors. The restorable bytes remain in managed trash.
                api.removeFile("$root/$prefix/original", permanent = true)
                scenario.onActivity { model.files("$root/$prefix") }; ready()
                assertFalse(model.state.value.files.any { it.name == "original" })
                scenario.onActivity { check(model.beginTrash(model.state.value) { true }); model.trash() }; ready()
                scenario.onActivity { model.restoreTrash(trashed.id, resources.session) }; ready(); assertNull(model.state.value.error)
                assertEquals("$parent/restorable.txt", model.state.value.restoredPath)
                report.put("personalRestored", model.state.value.restoredPath)
                scenario.onActivity { model.dismissRestoredPath(); model.files(parent) }; ready()
                assertEquals(listOf("restorable.txt"), model.state.value.files.map { it.name })
                step("personal_original_ancestors_restored")
                // Direct path is a fresh fixture outside personal space; only its OS trash handle is operated.
                val direct = (resources.fileSystem().stat(AccessPath(native)) as FsResult.Success).value.value
                scenario.onActivity { model.remove(requireNotNull(model.removalSelection(direct)), false) }; ready(); assertNull(model.state.value.error)
                scenario.onActivity { check(model.beginTrash(model.state.value) { true }); model.trash() }; ready()
                scenario.onActivity { model.selectTrash(true) }; ready(); assertNull(model.state.value.error)
                var entry = model.state.value.systemTrash.find { it.originalPath == fixture.getString("nativePhysical") }
                while(entry == null && model.state.value.trashMore) {
                    scenario.onActivity { model.trash(true) }; ready(); assertNull(model.state.value.error)
                    entry = model.state.value.systemTrash.find { it.originalPath == fixture.getString("nativePhysical") }
                }
                val selected = requireNotNull(entry) { "Generated OS item missing trusted original path" }
                scenario.onActivity { model.restoreSystemTrash(selected, resources.session) }; ready(); assertNull(model.state.value.error)
                assertEquals(native, model.state.value.restoredPath)
                assertFalse(model.state.value.systemTrash.any { it.id == selected.id })
                report.put("nativeRestored", model.state.value.restoredPath).put("passed", true)
                step("native_original_restored")
                scenario.onActivity { model.dismissRestoredPath() }
                // Close local runtime only. Preserve actual server account and every task/cache/log.
                runtime.close(resources.session).valueOrThrow()
                runtime.registry.select(null).valueOrThrow()
            }
        } catch(error: Throwable) { step("failed:${error.javaClass.simpleName}:${error.message}"); throw error }
        finally { File(context.getExternalFilesDir(null), "$prefix.json").writeText(report.toString(2)) }
    }
}
