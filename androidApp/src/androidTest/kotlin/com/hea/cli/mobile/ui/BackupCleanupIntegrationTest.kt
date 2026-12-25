package com.hea.cli.mobile.ui

import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.client.AndroidServerClient
import com.hea.cli.mobile.testhost.R
import com.hea.cli.protocol.common.Outcome
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Destructive opt-in: only acceptance account backup roots, through product operations. */
@RunWith(AndroidJUnit4::class)
class BackupCleanupIntegrationTest {
    @Test fun productTrashThenEmptyAndVerify(): Unit = runBlocking {
        val ins = InstrumentationRegistry.getInstrumentation()
        require(InstrumentationRegistry.getArguments().getString("acceptanceCleanup") == "backup-roots")
        val context = ins.targetContext
        val runtime = (context.applicationContext as AndroidClientApplication).client
        val device = UiDevice.getInstance(ins)
        val report = JSONObject().put("passed", false)
        val output = File(context.getExternalFilesDir(null), "backup-cleanup.json")
        fun save() { output.writeText(report.toString(2)) }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var model: AppModel
                lateinit var activity: MainActivity
                scenario.onActivity { activity = it; model = ViewModelProvider(it)[AppModel::class.java] }
                suspend fun settled() {
                    withTimeout(120000) { while(model.state.value.busy || model.restoringAccount) delay(50) }
                    assertNull(model.state.value.error)
                }
                withTimeout(60000) { while(model.state.value.account == null) delay(100) }; settled()
                val account = requireNotNull(runtime.currentAccount())
                assertEquals("24xx6z", account.session.account.scope.userId)
                assertTrue(runtime.controlBackup(account.session.account.scope, "pause") is Outcome.Success)
                val server = AndroidServerClient(runtime)
                val root = model.state.value.root
                assertEquals(com.hea.cli.mobile.client.SpacePaths.personalRoot("24xx6z"), root)
                scenario.onActivity { model.files(root) }; settled()
                assertFalse(model.state.value.fileMore)
                val targets = model.state.value.files.filter { it.name == "MobileBackup" || it.name.startsWith("queue-real-") || it.name.startsWith("queue-phase-") }
                report.put("rootNames", JSONArray(targets.map { it.name })).put("stage", "trash"); save()
                val sample = server.media(null, 1).items.take(3).map { it.name }
                // Open each real product context menu and use its Move to trash action.
                fun findText(n: android.view.accessibility.AccessibilityNodeInfo, text: String): android.view.accessibility.AccessibilityNodeInfo? {
                    if(n.text?.toString() == text) return n
                    for(i in 0 until n.childCount) n.getChild(i)?.let { findText(it,text)?.let { found -> return found } }
                    return null
                }
                fun clickText(text: String) {
                    ins.uiAutomation.clearCache()
                    requireNotNull(device.wait(Until.findObject(By.text(text)), 10000)) { "Missing UI: $text" }
                    var node = requireNotNull(findText(ins.uiAutomation.rootInActiveWindow,text))
                    while (!node.isClickable && node.parent != null) node = node.parent
                    assertTrue("UI action rejected: $text", node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
                }
                for(node in targets) {
                    device.waitForIdle(); ins.uiAutomation.clearCache()
                    var label = device.findObject(By.text(node.name))
                    var scrolls = 0
                    while(label == null && scrolls++ < 8) {
                        device.swipe(device.displayWidth/2, device.displayHeight*3/4, device.displayWidth/2, device.displayHeight/3, 12)
                        device.waitForIdle(); ins.uiAutomation.clearCache(); label = device.findObject(By.text(node.name))
                    }
                    var row = requireNotNull(label) { "Missing target ${node.name}" }
                    var more: UiObject2? = null
                    repeat(5) {
                        if(more == null) more = row.findObject(By.desc(activity.getString(R.string.mobile_more)))
                        if(more == null && row.parent != null) row = row.parent
                    }
                    requireNotNull(more)
                    // Invoke the actual accessibility click action. OEM floating navigation
                    // can intercept coordinate injection and emit BACK instead of a click.
                    var accessibleRow = requireNotNull(findText(ins.uiAutomation.rootInActiveWindow,node.name))
                    fun findMore(n: android.view.accessibility.AccessibilityNodeInfo): android.view.accessibility.AccessibilityNodeInfo? {
                        if(n.contentDescription?.toString() == activity.getString(R.string.mobile_more)) return n
                        for(i in 0 until n.childCount) n.getChild(i)?.let { findMore(it)?.let { found -> return found } }
                        return null
                    }
                    var button = findMore(accessibleRow)
                    repeat(5) { if(button == null && accessibleRow.parent != null) { accessibleRow = accessibleRow.parent; button = findMore(accessibleRow) } }
                    var clickable = requireNotNull(button)
                    while(!clickable.isClickable && clickable.parent != null) clickable = clickable.parent
                    assertTrue(clickable.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
                    clickText(activity.getString(R.string.mobile_trash)); settled()
                    assertFalse(model.state.value.files.any { it.id == node.id })
                }
                clickText(activity.getString(R.string.mobile_recycle_bin)); settled()
                val snapshot = server.trashDeletionSnapshot("sp_24xx6z")
                assertTrue(targets.all { node -> snapshot.any { it.name == node.name && it.deletedAt != null && it.deletedBy.userId.isNotBlank() && it.deletedBy.userName.isNotBlank() } })
                assertTrue("Do not erase unrelated trash", snapshot.all { it.path == "MobileBackup" || it.path.startsWith("MobileBackup/") || it.path.startsWith("queue-real-") || it.path.startsWith("queue-phase-") })
                report.put("trashEntries", snapshot.size).put("stage", "emptyConfirmation"); save()
                device.dumpWindowHierarchy(File(context.getExternalFilesDir(null), "backup-trash-before.xml"))
                if(snapshot.isNotEmpty()) {
                    clickText(activity.getString(R.string.mobile_empty_trash)); settled()
                    assertEquals(snapshot.map { it.id }.toSet(), model.state.value.trashDeletion!!.map { it.id }.toSet())
                    clickText(activity.getString(R.string.mobile_cancel)); settled()
                    assertEquals(snapshot.size, server.trashDeletionSnapshot("sp_24xx6z").size)
                    clickText(activity.getString(R.string.mobile_empty_trash)); settled()
                    clickText(activity.getString(R.string.mobile_confirm)); settled()
                }
                assertTrue(model.state.value.trash.isEmpty()); assertFalse(model.state.value.trashMore)
                assertTrue(server.trashDeletionSnapshot("sp_24xx6z").isEmpty())
                device.dumpWindowHierarchy(File(context.getExternalFilesDir(null), "backup-trash-empty.xml"))
                // Deleting an album preserves files; here files have already been recycled and purged.
                val albums = mutableListOf<com.hea.cli.mobile.client.ClientAlbum>()
                var page = 1
                do { val result = server.albums(page++); albums += result.items; if(!result.hasMore) break } while(true)
                report.put("albumCountBeforeRemoval", albums.size); save()
                for(album in albums) {
                    assertEquals("Unrelated album is not authorized", 0, album.count)
                    scenario.onActivity { model.removeAlbum(album) }; settled()
                }
                assertTrue(server.albums(1).items.isEmpty())
                assertTrue(server.media(null, 1).items.isEmpty())
                for(name in sample) assertTrue("Deleted name remains searchable", server.searchNames(name, root, null).isEmpty())
                report.put("sampleSearches", sample.size).put("passed", true).put("stage", "clean")
            }
        } finally { save() }
    }
}
