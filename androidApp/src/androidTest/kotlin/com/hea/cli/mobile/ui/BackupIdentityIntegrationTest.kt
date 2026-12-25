package com.hea.cli.mobile.ui

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.backup.*
import com.hea.cli.mobile.client.AndroidServerClient
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject
import java.io.File

/** Real Room mapping and Server album FileStat; local fact variants do not modify source media. */
@RunWith(AndroidJUnit4::class)
class BackupIdentityIntegrationTest {
    @Test fun identityRevisionSizeAndRemoteRenameUseLiveFileFacts(): Unit = runBlocking {
        require(InstrumentationRegistry.getArguments().getString("acceptanceBackup") == "1012")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val runtime = (context.applicationContext as AndroidClientApplication).client
        val report = JSONObject().put("passed", false)
        val output = File(context.getExternalFilesDir(null), "backup-identity-report.json")
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                val account = withTimeout(60000) {
                    while (runtime.currentAccount() == null) delay(100)
                    requireNotNull(runtime.currentAccount())
                }
                val scope = account.session.account.scope
                assertTrue(runtime.controlBackup(scope, "pause") is Outcome.Success)
                val policy = (account.backupPolicies.list() as Outcome.Success).value.single()
                val source = policy.sources.filterIsInstance<BackupSource.MediaAlbum>().first()
                val item = (account.backupSources.scan(source, PageRequest(1, 100)) as Outcome.Success).value.items.first()
                val mapping = requireNotNull((account.backupCatalog.find(policy.id, item.source) as Outcome.Success).value)
                val withoutMapping = policy.copy(id = "identity-probe-${System.nanoTime()}")
                assertNull((account.backupCatalog.find(withoutMapping.id, item.source) as Outcome.Success).value)
                val planner = DefaultBackupPlanner(scope)
                suspend fun check(name: String, selected: BackupPolicy, local: BackupItem, skipped: Int) {
                    val result = planner.plan(selected, listOf(local), requireNotNull(account.backupRemoteProbe()))
                    assertTrue("$name: $result", result is Outcome.Success)
                    val plan = (result as Outcome.Success).value
                    assertEquals(name, skipped, plan.skipped)
                    assertEquals(name, 1 - skipped, plan.tasks.size)
                    report.put(name, true)
                    output.writeText(report.toString(2))
                }
                check("mappedComplete", policy, item, 1)
                check("missingMappingSameFile", withoutMapping, item, 1)
                check("changedRevisionSameSize", policy, item.copy(revision = item.revision + "-changed"), 1)
                check("differentSizeNeedsTransfer", policy, item.copy(sizeBytes = requireNotNull(item.sizeBytes) + 1), 0)
                check("sameSizeDifferentNameNeedsTransfer", withoutMapping,
                    item.copy(fileName = "absent-${System.nanoTime()}-${item.fileName}"), 0)
                val otherSource = policy.sources.filterIsInstance<BackupSource.MediaAlbum>().last { it != source }
                val other = (account.backupSources.scan(otherSource, PageRequest(1, 100)) as Outcome.Success).value.items.first()
                // Same target directory/name/size from a different source album is not identity.
                val foreignPolicy = withoutMapping.copy(destination = RemotePath(mapping.remotePath.value.substringBeforeLast('/')))
                check("otherAlbumSameNameAndSizeNeedsTransfer", foreignPolicy,
                    other.copy(fileName = mapping.remotePath.value.substringAfterLast('/'), sizeBytes = item.sizeBytes), 0)
                val client = AndroidServerClient(runtime)
                val oldPath = mapping.remotePath.value
                val renamed = "identity-${System.nanoTime()}-${item.fileName}"
                client.rename(oldPath, renamed)
                try {
                    check("mappedIdSurvivesRemoteRename", policy, item, 1)
                    check("missingOldPathDoesNotMatchSizeOnly", withoutMapping, item, 0)
                } finally {
                    client.rename(oldPath.substringBeforeLast('/') + "/" + renamed, oldPath.substringAfterLast('/'))
                }
                check("restoredRemoteName", policy, item, 1)
                report.put("passed", true)
            }
        } finally { output.writeText(report.toString(2)) }
    }
}
