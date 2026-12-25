package com.hea.cli.mobile

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.common.logging.*
import com.hea.cli.common.scope.*
import com.hea.cli.fs.ContentRef
import com.hea.cli.mobile.backup.*
import com.hea.cli.mobile.storage.*
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** Real Room deduplication, deterministic publication between probe and terminal enqueue. */
@RunWith(AndroidJUnit4::class)
class BackupPlannerRaceIntegrationTest {
    /** Synthetic metadata, real MediaStore + Room; no NAS or user photos. */
    @Test fun completedAlbumReopenFindsOnlyNewMediaIdentity() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        for (permission in listOf("android.permission.READ_MEDIA_IMAGES", "android.permission.READ_MEDIA_VIDEO")) {
            instrumentation.uiAutomation.executeShellCommand("pm grant ${context.packageName} $permission").close()
        }
        val resolver = context.contentResolver
        val directory = "Pictures/backup-completed-${UUID.randomUUID()}/"
        val created = mutableSetOf<android.net.Uri>()
        fun add(name: String, folder: String = directory): android.net.Uri = requireNotNull(resolver.insert(
            android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, android.content.ContentValues().apply {
                put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, folder)
                put(android.provider.MediaStore.MediaColumns.IS_PENDING, 0)
            })).also { created += it }
        val scope = AccountScope(ServerIdentity("completed-${UUID.randomUUID()}"), "owner")
        val location = (AndroidPlatformStorage(context).locate(scope) as Outcome.Success).value
        var db = AccountDatabase.open(context, location)
        try {
            repeat(1832) { add("$it.jpg") }
            val first = created.first()
            val bucket = resolver.query(first, arrayOf(android.provider.MediaStore.Images.ImageColumns.BUCKET_ID), null, null, null)!!.use {
                check(it.moveToFirst()); it.getString(0)
            }
            val album = "external_primary:$bucket"
            val policy = PhotoBackupSettings(setOf(album), automatic = true).policy(scope, RemotePath("/spaces/sp_owner/files/backup"))
            val photos = com.hea.cli.mobile.fs.AndroidPhotoLibrary(context, AndroidDiagnosticLogs(context))
            fun source() = AndroidBackupSourceReader(context, photos, AndroidDocumentGrants(context, db) {})
            assertTrue(AndroidBackupPolicyStore(scope, db) {}.save(policy) is Outcome.Success)
            val catalog = AndroidBackupCatalog(scope, db) {}
            val initial = source()
            var page = PageRequest(1, 100)
            var seeded = 0
            while (true) {
                val batch = (initial.scan(policy.sources.single(), page) as Outcome.Success).value
                for (item in batch.items) {
                    assertTrue(catalog.save(BackupMapping(scope, policy.ledgerId(), item.source, item.revision,
                        "saved-${seeded++}", RemotePath("/backup/${item.fileName}"), 1)) is Outcome.Success)
                }
                page = batch.nextPage ?: break
            }
            assertEquals(1832, seeded)
            assertTrue(catalog.completeBaseline(policy.baselineKey(policy.sources.single())) is Outcome.Success)
            db.close(); db = AccountDatabase.open(context, location)
            val added = add("new-next-day.jpg")
            val outside = add("unselected.jpg", "Pictures/backup-other-${UUID.randomUUID()}/")
            val store = AndroidTaskStore(scope, db, checkOpen = {})
            val scheduler = object : TaskScheduler {
                override suspend fun schedule(record: TaskRecord, userInitiated: Boolean) = Outcome.Success(Unit)
                override suspend fun cancel(ref: TaskRef) = Outcome.Success(Unit)
            }
            val notices = object : TaskNotifications {
                override suspend fun publish(record: TaskRecord) {}
                override suspend fun remove(ref: TaskRef) {}
            }
            val remote = object : BackupRemoteProbe {
                override val scope = scope
                override suspend fun probe(policy: BackupPolicy, item: BackupItem): Outcome<RemoteBackupProbe> = error("local discovery must not query NAS")
            }
            fun coordinator() = AndroidBackupCoordinator(scope, AndroidBackupPolicyStore(scope, db) {}, source(),
                DefaultBackupPlanner(scope), DefaultTaskCenter(store, scheduler, notices), AndroidBackupCatalog(scope, db) {},
                Logger("test", LogSink {}), {}, allowed = { false }, verifyLocation = { error("local discovery must not query NAS") })
            val result = (coordinator().run(BackupTrigger.APP_FOREGROUND, remote) as Outcome.Success).value
            assertEquals(1832L, result.skipped); assertEquals(1L, result.queued)
            val queued = (store.list(PageRequest(1, 100), emptySet()) as Outcome.Success).value.items
            assertEquals(1, queued.size)
            val payload = queued.single().request.payload as TaskPayload.Backup
            assertEquals(added.lastPathSegment, android.net.Uri.parse(payload.source.id).lastPathSegment)
            assertFalse(payload.recoverExisting)
            assertTrue(coordinator().run(BackupTrigger.APP_FOREGROUND, remote) is Outcome.Success)
            assertEquals(1, (store.list(PageRequest(1, 100), emptySet()) as Outcome.Success).value.items.size)
            resolver.delete(first, null, null); created.remove(first)
            add("same-total-new.jpg")
            val unchangedTotal = (coordinator().run(BackupTrigger.APP_FOREGROUND, remote) as Outcome.Success).value
            assertEquals(1831L, unchangedTotal.skipped); assertEquals(2L, unchangedTotal.queued)
            val finalRows = (store.list(PageRequest(1, 100), emptySet()) as Outcome.Success).value.items
            assertEquals(2, finalRows.size)
            assertTrue(finalRows.none { android.net.Uri.parse((it.request.payload as TaskPayload.Backup).source.id).lastPathSegment == outside.lastPathSegment })
        } finally {
            db.close()
            created.forEach { resolver.delete(it, null, null) }
        }
    }

    @Test fun successLedgerAndBaselineSurviveTaskHistoryRemovalAndReopen() = runBlocking {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val scope=AccountScope(ServerIdentity("ledger-${UUID.randomUUID()}"),"owner")
        val location=(AndroidPlatformStorage(context).locate(scope) as Outcome.Success).value
        val policy=PhotoBackupSettings(setOf("album")).policy(scope,RemotePath("/backup"))
        val source=ContentRef("content://fixture/one")
        var db=AccountDatabase.open(context,location)
        try {
            val catalog=AndroidBackupCatalog(scope,db) {}
            assertTrue(catalog.save(BackupMapping(scope,policy.ledgerId(),source,"v1","item",RemotePath("/backup/one.jpg"),1)) is Outcome.Success)
            assertTrue(catalog.completeBaseline(policy.baselineKey(policy.sources.single())) is Outcome.Success)
            val store=AndroidTaskStore(scope,db,checkOpen={})
            val task=(store.insert(TaskRequest(scope,TaskPayload.Backup(BackupKind.PHOTO_BACKUP,policy.id,source,"v1",policy.destination,"one.jpg",backupRoot=policy.destination),"ledger-fixture")) as Outcome.Success).value
            store.remove(task.ref)
            db.close();db=AccountDatabase.open(context,location)
            val reopened=AndroidBackupCatalog(scope,db) {}
            assertEquals("item",(reopened.findBatch(policy.ledgerId(),listOf(source)) as Outcome.Success).value[source]?.remoteFileId)
            assertEquals(true,(reopened.baseline(policy.baselineKey(policy.sources.single())) as Outcome.Success).value)
            assertTrue((reopened.findBatch(policy.copy(destination=RemotePath("/other")).ledgerId(),listOf(source)) as Outcome.Success).value.isEmpty())
        } finally { db.close() }
    }
    @Test fun freshManualPlanningSchedulesEachTaskOnce() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = AccountScope(ServerIdentity("fresh-${UUID.randomUUID()}"), "owner")
        val locations = (AndroidPlatformStorage(context).locate(scope) as Outcome.Success).value
        val db = AccountDatabase.open(context, locations)
        try {
            val policy = PhotoBackupSettings(setOf("album"), wifiOnly = false).policy(scope, RemotePath("/backup"))
            val policies = AndroidBackupPolicyStore(scope, db) {}
            assertTrue(policies.save(policy) is Outcome.Success)
            val store = AndroidTaskStore(scope, db, checkOpen = {})
            val items = (0 until 20).map { BackupItem(ContentRef("content://fixture/$it"), "r1", "$it.bin", 64) }
            val scheduled = mutableListOf<String>()
            val scheduler = object : TaskScheduler {
                override suspend fun schedule(record: TaskRecord, userInitiated: Boolean): Outcome<Unit> {
                    scheduled += record.ref.id
                    return Outcome.Success(Unit)
                }
                override suspend fun cancel(ref: TaskRef) = Outcome.Success(Unit)
            }
            val notices = object : TaskNotifications {
                override suspend fun publish(record: TaskRecord) {}
                override suspend fun remove(ref: TaskRef) {}
            }
            val source = object : BackupSourceReader {
                override suspend fun scan(source: BackupSource, page: PageRequest) = Outcome.Success(BackupScanPage(items, null))
            }
            val remote = object : BackupRemoteProbe {
                override val scope = scope
                override suspend fun probe(policy: BackupPolicy, item: BackupItem) = Outcome.Success(RemoteBackupProbe(false, false))
            }
            val coordinator = AndroidBackupCoordinator(scope, policies, source, DefaultBackupPlanner(scope),
                DefaultTaskCenter(store, scheduler, notices), AndroidBackupCatalog(scope, db) {},
                Logger("test", LogSink {}), {}, allowed = { true }, verifyLocation = { Outcome.Success(Unit) })
            val result = (coordinator.run(BackupTrigger.MANUAL, remote) as Outcome.Success).value
            assertEquals(20L, result.queued)
            assertEquals("enqueue already schedules QUEUED work; no second UIDT/REPLACE", 20, scheduled.size)
            assertEquals(20, scheduled.toSet().size)
        } finally { db.close(); File(locations.root.value).deleteRecursively(); File(locations.cache.value).deleteRecursively() }
    }
    @Test fun explicitFileVerificationReprobesCompletedDuringPlanning() = runBlocking {
        checkRace(published = true)
    }
    @Test fun explicitFileVerificationCanRepairRemotelyDeletedFile() = runBlocking {
        checkRace(published = false)
    }
    private suspend fun checkRace(published: Boolean) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = AccountScope(ServerIdentity("race-${UUID.randomUUID()}"), "owner")
        val locations = (AndroidPlatformStorage(context).locate(scope) as Outcome.Success).value
        val db = AccountDatabase.open(context, locations)
        try {
            val policy = PhotoBackupSettings(setOf("album"), wifiOnly=false).policy(scope,RemotePath("/backup")).copy(kind=BackupKind.FILE_BACKUP)
            val policies = AndroidBackupPolicyStore(scope,db) {}
            assertTrue(policies.save(policy) is Outcome.Success)
            val catalog = AndroidBackupCatalog(scope,db) {}
            val store = AndroidTaskStore(scope, db, checkOpen = {})
            val item = BackupItem(ContentRef("content://fixture/one"),"rev","one.bin",64)
            val planner = DefaultBackupPlanner(scope)
            var probes = 0
            val remote = object : BackupRemoteProbe {
                override val scope = scope
                override suspend fun probe(policy: BackupPolicy,item: BackupItem): Outcome<RemoteBackupProbe> {
                    probes++
                    return Outcome.Success(if(probes >= 2 && published) RemoteBackupProbe(true,true,remoteFileId="remote",remoteSizeBytes=64)
                        else RemoteBackupProbe(false,false))
                }
            }
            val request = (planner.plan(policy,listOf(item),remote) as Outcome.Success).value.tasks.single()
            val queued = (store.insert(request) as Outcome.Success).value
            assertTrue(store.update(queued.copy(state=TaskState.SUCCEEDED,revision=1),0) is Outcome.Success)
            probes=0
            var scheduled=0
            val scheduler = object : TaskScheduler {
                override suspend fun schedule(record:TaskRecord,userInitiated:Boolean):Outcome<Unit> {scheduled++;return Outcome.Success(Unit)}
                override suspend fun cancel(ref:TaskRef)=Outcome.Success(Unit)
            }
            val notifications=object : TaskNotifications {
                override suspend fun publish(record:TaskRecord) {}
                override suspend fun remove(ref:TaskRef) {}
            }
            val source=object : BackupSourceReader {
                override suspend fun scan(source:BackupSource,page:PageRequest)=Outcome.Success(BackupScanPage(listOf(item),null))
            }
            val coordinator=AndroidBackupCoordinator(scope,policies,source,planner,
                DefaultTaskCenter(store,scheduler,notifications),catalog,Logger("test",LogSink {}),{},
                allowed={true},verifyLocation={Outcome.Success(Unit)})
            val result=(coordinator.run(BackupTrigger.MANUAL,remote) as Outcome.Success).value
            assertEquals(2,probes)
            assertEquals(if(published) 0 else 1,scheduled)
            assertEquals(if(published) 1L else 0L,result.skipped)
            assertEquals(if(published) 0L else 1L,result.queued)
            assertEquals(if(published) 1 else 2,(store.list(PageRequest(1,100)) as Outcome.Success).value.items.size)
        } finally {
            db.close();File(locations.root.value).deleteRecursively();File(locations.cache.value).deleteRecursively()
        }
    }
}
