package com.hea.cli.mobile.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.common.logging.Logger
import com.hea.cli.fs.*
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.backup.*
import com.hea.cli.mobile.client.AndroidServerClient
import com.hea.cli.mobile.media.*
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.FileInputStream

/** Real originals only. A bounded reader stops admission; all planning/execution is production. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class RealSmallBackupIntegrationTest {
    /** Real provider facts, with deliberately stale expected identities; originals remain read-only. */
    @Test fun realMotionSourceIdentityRejectsStalePairingFacts(): Unit = runBlocking {
        val ins=InstrumentationRegistry.getInstrumentation()
        require(InstrumentationRegistry.getArguments().getString("acceptanceRealSmall")=="motion-identity")
        require(!Build.MODEL.contains("sdk") && !Build.FINGERPRINT.contains("generic"))
        val context=ins.targetContext
        val runtime=(context.applicationContext as AndroidClientApplication).client
        val activity=ins.startActivitySync(Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val model=withContext(Dispatchers.Main) { ViewModelProvider(activity)[AppModel::class.java] }
        withTimeout(ACCOUNT_WAIT_MS) { while(model.restoringAccount || model.state.value.busy || runtime.currentAccount()==null) delay(100) }
        val account=requireNotNull(runtime.currentAccount())
        val manifest=ins.uiAutomation.executeShellCommand("cat /data/local/tmp/acceptance-real-motion-sources.json").use {
            JSONArray(FileInputStream(it.fileDescriptor).bufferedReader().readText())
        }
        val report=JSONObject().put("passed",false).put("providerWrites",0).put("queuedTasks",0)
        val output=File(context.getExternalFilesDir(null),"real-motion-identity-${System.currentTimeMillis()}.json")
        var checked=0
        try {
            assertEquals(MOTION_SAMPLES,manifest.length())
            for(i in 0 until manifest.length()) {
                val uri=Uri.parse(manifest.getJSONObject(i).getString("source"))
                val media=requireNotNull(account.photos.selectedMedia(uri)).media
                val candidate=requireNotNull(media.motionCandidate)
                val source=MotionPhotoSource(candidate.part,sourceLayout=MotionPhotoSourceLayout.ANDROID_EMBEDDED_FILE,
                    detectionEvidence=MotionPhotoDetectionEvidence.ANDROID_EMBEDDED_METADATA)
                assertTrue(account.motionSources.validate(source) is Outcome.Success)
                val generation=if(Build.VERSION.SDK_INT>=30) context.contentResolver.query(uri,
                    arrayOf(android.provider.MediaStore.MediaColumns.GENERATION_MODIFIED),null,null,null)!!.use {
                    assertTrue(it.moveToFirst()); ":${it.getLong(0)}"
                } else ""
                val fileRevision=requireNotNull(media.sourceRevision)+generation
                assertEquals(candidate.part.sourceRevision,motionPhotoCandidateRevision(fileRevision,candidate.matchingKey,
                    candidate.capturedAtEpochSeconds,candidate.durationSeconds))
                // Same bytes and generation, stale capture facts: this was the failing branch.
                val stale=motionPhotoCandidateRevision(fileRevision,candidate.matchingKey,
                    requireNotNull(candidate.capturedAtEpochSeconds)+1,candidate.durationSeconds)
                assertEquals(Outcome.Failure(ProtocolFailure.Conflict),
                    account.motionSources.validate(source.copy(image=source.image.copy(sourceRevision=stale))))
                // Explicit provider associations can still use ordinary file revisions.
                assertTrue(account.motionSources.validate(source.copy(image=source.image.copy(sourceRevision=media.sourceRevision))) is Outcome.Success)
                checked++
            }
            report.put("checkedRealSources",checked).put("passed",true)
        } finally { output.writeText(report.toString(2)) }
    }
    /** Read-only availability audit: never imports media, queues work or edits provider metadata. */
    @Test fun readOnlyRealMotionInventory(): Unit = runBlocking {
        val ins=InstrumentationRegistry.getInstrumentation()
        require(InstrumentationRegistry.getArguments().getString("acceptanceRealSmall")=="motion-inventory")
        require(!Build.MODEL.contains("sdk") && !Build.FINGERPRINT.contains("generic"))
        val context=ins.targetContext
        val runtime=(context.applicationContext as AndroidClientApplication).client
        val activity=ins.startActivitySync(Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val model=withContext(Dispatchers.Main) { ViewModelProvider(activity)[AppModel::class.java] }
        withTimeout(ACCOUNT_WAIT_MS) { while(model.restoringAccount || model.state.value.busy || runtime.currentAccount()==null) delay(100) }
        val account=requireNotNull(runtime.currentAccount())
        val before=account.tasks.changes().first().associateBy { it.ref.id }
        val report=JSONObject().put("passed",false).put("readOnly",true).put("importedMedia",0).put("queuedTasks",0)
        val output=File(context.getExternalFilesDir(null),"real-motion-inventory-${System.currentTimeMillis()}.json")
        val started=SystemClock.elapsedRealtime()
        val found=JSONArray()
        try {
            val albums=account.localMedia.listAlbums().filter { it.name.equals("WeiXin",true) || it.name.equals("Camera",true) }
            assertTrue(albums.any { it.name.equals("WeiXin",true) })
            for(album in albums) {
                var page=1;var count=0
                val candidatePairs=mutableSetOf<String>();val separatePairs=mutableSetOf<String>()
                while(true) {
                    val media=account.localMedia.listMedia(album.id,page++,INVENTORY_PAGE_SIZE)
                    count+=media.size
                    val candidates=account.photos.motionNeighbors(album.id,media)
                    resolveMotionPhotoPairs(candidates).pairs.forEach { candidatePairs+=it.compositeRevision() }
                    val actual=(account.motionSources.resolve(album.id,media) as Outcome.Success).value
                    actual.forEach { separatePairs+=it.compositeRevision() }
                    if(media.size<INVENTORY_PAGE_SIZE) break
                }
                assertEquals("Provider count changed during audit",album.imageCount+album.videoCount,count)
                found.put(JSONObject().put("album",album.name).put("items",count)
                    .put("candidatePairs",candidatePairs.size).put("separatePairs",separatePairs.size))
            }
            assertEquals("Read-only audit must preserve all task state",before,account.tasks.changes().first().associateBy { it.ref.id })
            report.put("albums",found).put("passed",true)
        } catch(error:Throwable) { report.put("failure",error.toString());throw error }
        finally { report.put("elapsedMs",SystemClock.elapsedRealtime()-started);output.writeText(report.toString(2)) }
    }
    @Test fun twentyRealItemsBeforeBulk(): Unit = runBlocking {
        val ins = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        require(args.getString("acceptanceRealSmall") == "1")
        require(!Build.MODEL.contains("sdk") && !Build.FINGERPRINT.contains("generic"))
        val context = ins.targetContext
        val runtime = (context.applicationContext as AndroidClientApplication).client
        val run = System.currentTimeMillis()
        val output = File(context.getExternalFilesDir(null), "real-small-backup-$run.json")
        val report = JSONObject().put("passed",false).put("run",run).put("device",Build.MODEL)
            .put("importedMedia",0).put("deletedOriginals",0).put("stage","login")
        fun save() { report.put("atUtcMs",System.currentTimeMillis());output.writeText(report.toString(2)) }
        save()
        val activity = ins.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val model = withContext(Dispatchers.Main) { ViewModelProvider(activity)[AppModel::class.java] }
        withTimeout(ACCOUNT_WAIT_MS) { while(model.restoringAccount || model.state.value.busy) delay(100) }
        val credentials = ins.uiAutomation.executeShellCommand("cat /data/local/tmp/acceptance-login.json").use {
            JSONObject(FileInputStream(it.fileDescriptor).bufferedReader().readText())
        }
        try {
            AndroidServerClient(runtime).login("http://${requireNotNull(args.getString("acceptanceHost"))}:39090",
                credentials.getString("userA"),credentials.getString("passwordA"),expectedDeviceId=requireNotNull(args.getString("acceptanceDeviceId")))
        } catch(error: Throwable) {
            report.put("failure",error.toString()).put("stoppedBeforeBulk",true);save();throw error
        }
        val account = requireNotNull(runtime.currentAccount())
        val scope = account.session.account.scope
        var desired: BackupPolicy? = null
        var failureWatch: Job? = null
        var firstFailure: TaskRecord? = null
        try {
            assertTrue(runtime.controlBackup(scope,"pause") is Outcome.Success)
            val before = account.tasks.changes().first().associateBy { it.ref.id }
            report.put("historicalStates",JSONObject(before.values.groupingBy { it.state.name }.eachCount()))
            val albums = account.localMedia.listAlbums()
            val weixin = albums.single { it.name.equals("WeiXin",ignoreCase=true) }
            val root = (runtime.initializeBackupRoot() as Outcome.Success).value.root!!
            desired = PhotoBackupSettings(setOf(weixin.id),wifiOnly=true,automatic=false).policy(scope,account.backupRootPath(root))
            val selected = linkedMapOf<String,MutableList<BackupItem>>()
            // Already observed real Motion Photos are independently known positives.
            val knownSources = before.values.asSequence().filter { it.state == TaskState.SUCCEEDED && it.request.payload is TaskPayload.Backup &&
                it.checkpoint?.sourceMetadata?.let { m -> JSONObject(m.toString()).optJSONObject("fileMetadata")?.optJSONObject("media")?.optJSONObject("motionPhoto") != null } == true }.takeLastList(MOTION_SAMPLES).map {
                (it.request.payload as TaskPayload.Backup).source.id
            }
            val motionSources = if(knownSources.isNotEmpty()) knownSources else {
                val manifest = ins.uiAutomation.executeShellCommand("cat /data/local/tmp/acceptance-real-motion-sources.json").use {
                    JSONArray(FileInputStream(it.fileDescriptor).bufferedReader().readText())
                }
                (0 until manifest.length()).map { manifest.getJSONObject(it).getString("source") }
            }
            for (source in motionSources.take(MOTION_SAMPLES)) {
                val media = requireNotNull(account.photos.selectedMedia(Uri.parse(source))) { "Known real source unavailable" }
                val raw = BackupItem(ContentRef(requireNotNull(media.media.sourceRef)),requireNotNull(media.media.sourceRevision),media.media.name,media.media.sizeBytes,
                    sourceTime=media.media.uploadTime,sourceFileTimes=media.media.sourceFileTimes)
                val pairs = (account.motionSources.resolve(media.albumId,listOf(media.media)) as Outcome.Success).value
                selected.getOrPut(media.albumId) { mutableListOf() }.addAll(collapseMotionPhotoBackupItems(listOf(raw),pairs))
            }
            val knownMotionIds = selected.values.flatten().map { it.source.id }.toSet()
            assertEquals("Fresh install must retain real Motion Photo coverage",MOTION_SAMPLES,knownMotionIds.size)
            var cursor: PageRequest? = PageRequest(1,SMALL_ITEMS)
            while(selected.values.sumOf { it.size } < SMALL_ITEMS && cursor != null) {
                val page = (account.backupSources.scan(BackupSource.MediaAlbum(weixin.id),cursor) as Outcome.Success).value
                val remaining = SMALL_ITEMS-selected.values.sumOf { it.size }
                selected.getOrPut(weixin.id) { mutableListOf() }.addAll(page.items.filter { it.source.id !in knownMotionIds }.take(remaining))
                cursor = page.nextPage
            }
            val items = selected.values.flatten()
            assertEquals(SMALL_ITEMS,items.size)
            assertEquals(SMALL_ITEMS,items.map { it.source.id }.toSet().size)
            report.put("selectedItems",items.size).put("knownRealMotions",knownMotionIds.size)
                .put("automaticSeparatePairs",items.count { it.motionPhoto != null })
                .put("sourceBytes",items.sumOf { it.sizeBytes ?: 0L }).put("stage","admission");save()
            // Keep old paused tasks paused. Empty automatic policy releases the
            // persisted scan hold without allowing a full album scan to race this gate.
            for(policy in (account.backupPolicies.list() as Outcome.Success).value)
                assertTrue(runtime.saveBackupPolicy(policy.copy(enabled=false)) is Outcome.Success)
            assertTrue(runtime.triggerBackup(BackupTrigger.MANUAL) is Outcome.Success)
            val gatePolicy = desired.copy(id="phone-small-$run",sources=selected.keys.map { BackupSource.MediaAlbum(it) })
            val policies = object : BackupPolicyStore {
                override val scope = account.session.account.scope
                override suspend fun list() = Outcome.Success(listOf(gatePolicy))
                override suspend fun save(policy: BackupPolicy): Outcome<Unit> = error("read-only test admission")
                override suspend fun remove(policyId: String): Outcome<Unit> = error("read-only test admission")
            }
            val bounded = object : BackupSourceReader {
                override suspend fun scan(source: BackupSource,page: PageRequest): Outcome<BackupScanPage> {
                    require(page.page==1)
                    return Outcome.Success(BackupScanPage(selected.getValue((source as BackupSource.MediaAlbum).albumId),null))
                }
            }
            failureWatch = launch {
                while(isActive) {
                    var failurePage=1
                    do {
                        val rows=(account.tasks.list(PageRequest(failurePage++,FAILURE_PAGE_SIZE),STOP_STATES) as Outcome.Success).value.items
                        val failed=rows.firstOrNull { (it.request.payload as? TaskPayload.Backup)?.policyId==gatePolicy.id }
                        if(failed!=null) {
                            firstFailure=failed
                            report.put("firstFailure",JSONObject().put("taskId",failed.ref.id).put("state",failed.state.name)
                                .put("code",failed.failureCode).put("atUtcMs",System.currentTimeMillis()));save()
                            runtime.controlBackup(scope,"pause")
                            return@launch
                        }
                        if(rows.size<FAILURE_PAGE_SIZE) break
                    } while(true)
                    delay(FAILURE_SAMPLE_MS)
                }
            }
            val started = SystemClock.elapsedRealtime()
            val coordinator = AndroidBackupCoordinator(scope,policies,bounded,account.backupPlanner,account.taskCenter,
                account.backupCatalog,Logger("acceptance.small",account.logs),account::checkOpen,
                allowed=AndroidBackupConditions(context,account.networks)::allows,
                verifyLocation={account.verifyBackupDestination(it.destination)})
            val planned = coordinator.run(BackupTrigger.MANUAL,requireNotNull(account.backupRemoteProbe()))
            check(firstFailure==null) { "small_gate:${firstFailure?.state}:${firstFailure?.failureCode}" }
            check(planned is Outcome.Success) { "small_gate_planning:$planned" }
            val summary = planned.value
            val active = account.tasks.changes().first().filter { (it.request.payload as? TaskPayload.Backup)?.policyId == gatePolicy.id }
            report.put("queued",summary.queued).put("skipped",summary.skipped).put("taskIds",JSONArray(active.map { it.ref.id }))
                .put("admissionMs",SystemClock.elapsedRealtime()-started).put("stage","upload");save()
            assertTrue("Gate must exercise at least ten real transfers",active.size >= MIN_TRANSFERS)
            assertEquals(SMALL_ITEMS.toLong(),summary.queued+summary.skipped)
            var final = active
            var peak = 0
            withTimeout(SMALL_TIMEOUT_MS) {
                while(true) {
                    final = active.map { requireNotNull((account.tasks.get(it.ref) as Outcome.Success).value) }
                    peak=maxOf(peak,final.count { it.state==TaskState.RUNNING })
                    report.put("states",JSONObject(final.groupingBy { it.state.name }.eachCount()))
                        .put("elapsedMs",SystemClock.elapsedRealtime()-started).put("observedPeakRunning",peak)
                        .put("confirmedBytes",final.sumOf { it.checkpoint?.completedBytes ?: 0L });save()
                    val failure=final.firstOrNull { it.state in STOP_STATES }
                    check(failure==null) { "small_gate:${failure?.state}:${failure?.failureCode}" }
                    if(final.all { it.state==TaskState.SUCCEEDED }) break
                    delay(SAMPLE_MS)
                }
            }
            report.put("transferWallMs",SystemClock.elapsedRealtime()-started).put("stage","verify");save()
            val verified=JSONArray()
            for(task in final) {
                val payload=task.request.payload as TaskPayload.Backup
                val cp=requireNotNull(task.checkpoint)
                val mapping=(account.backupCatalog.find(gatePolicy.id,payload.source) as Outcome.Success).value!!
                val node=(account.fileSystem().stat(AccessPath(requireNotNull(cp.remotePath)),ReadPolicy.ONLINE_ONLY) as FsResult.Success).value.value
                assertEquals(mapping.remoteFileId,node.id);assertEquals(mapping.publishedSizeBytes,node.sizeBytes)
                assertEquals(cp.publication?.sizeBytes,node.sizeBytes)
                if(payload.source.id in knownMotionIds) assertTrue("Known real Motion Photo must stay dynamic",node.motionPhoto)
                val row=JSONObject().put("taskId",task.ref.id).put("itemId",node.id).put("bytes",node.sizeBytes)
                    .put("motion",node.motionPhoto).put("attempts",task.attempts)
                if(node.motionPhoto) {
                    withTimeout(ACCOUNT_WAIT_MS) { while(model.state.value.busy) delay(100) }
                    ins.runOnMainSync { model.preview(node,PreviewOrigin.SEARCH) }
                    withTimeout(PREVIEW_WAIT_MS) { while(model.state.value.player==null) { check(model.state.value.error==null);delay(100) } }
                    val player=requireNotNull(model.state.value.player)
                    var frames=0
                    withTimeout(PREVIEW_WAIT_MS) { while(frames<2) {
                        check(player.state.value.phase!=PlaybackPhase.FAILED)
                        ins.runOnMainSync { val counters=player.nativePlayer().videoDecoderCounters;counters?.ensureUpdated();frames=counters?.renderedOutputBufferCount ?: 0 }
                        delay(100)
                    } }
                    row.put("renderedFrames",frames);ins.runOnMainSync { model.closePreview() }
                }
                verified.put(row);report.put("verified",verified);save()
            }
            val repeatedAt=SystemClock.elapsedRealtime()
            val repeat=(account.backupPlanner.plan(gatePolicy,items,requireNotNull(account.backupRemoteProbe())) as Outcome.Success).value
            assertTrue(repeat.tasks.isEmpty());assertEquals(SMALL_ITEMS,repeat.skipped)
            report.put("repeatVerificationMs",SystemClock.elapsedRealtime()-repeatedAt).put("repeatNewTasks",0)
            val after=account.tasks.changes().first().associateBy { it.ref.id }
            for((id,old) in before) {
                val kept=after.getValue(id)
                assertEquals(old.state,kept.state);assertEquals(old.attempts,kept.attempts);assertEquals(old.checkpoint,kept.checkpoint)
            }
            report.put("historicalTasksPreserved",true).put("passed",true).put("stage","complete")
        } catch(error: Throwable) {
            report.put("failure",error.toString()).put("stoppedBeforeBulk",true)
            throw error
        } finally {
            withContext(NonCancellable) {
                failureWatch?.cancelAndJoin()
                runtime.controlBackup(scope,"pause")
                desired?.let { runtime.saveBackupPolicy(it) }
                save()
                ins.runOnMainSync { model.closePreview() }
            }
        }
    }
    /** Expanded gate: real WeiXin only, after a persisted successful small gate. */
    @Test fun weixinAfterSmallGate(): Unit = runBlocking {
        val ins=InstrumentationRegistry.getInstrumentation()
        require(InstrumentationRegistry.getArguments().getString("acceptanceRealSmall")=="weixin")
        require(!Build.MODEL.contains("sdk") && !Build.FINGERPRINT.contains("generic"))
        val context=ins.targetContext
        val evidence=context.getExternalFilesDir(null)!!
        val gate=evidence.listFiles()!!.filter { it.name.startsWith("real-small-backup-") }.maxBy { it.lastModified() }
        assertTrue("Small gate required",JSONObject(gate.readText()).getBoolean("passed"))
        val runtime=(context.applicationContext as AndroidClientApplication).client
        val activity=ins.startActivitySync(Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val model=withContext(Dispatchers.Main) { ViewModelProvider(activity)[AppModel::class.java] }
        withTimeout(ACCOUNT_WAIT_MS) { while(model.restoringAccount || model.state.value.busy || runtime.currentAccount()==null) delay(100) }
        val account=requireNotNull(runtime.currentAccount());val scope=account.session.account.scope
        val report=JSONObject().put("passed",false).put("stage","inventory").put("device",Build.MODEL)
            .put("importedMedia",0).put("deletedOriginals",0)
        val output=File(evidence,"real-weixin-${System.currentTimeMillis()}.json")
        val started=SystemClock.elapsedRealtime()
        fun save() { report.put("elapsedMs",SystemClock.elapsedRealtime()-started).put("atUtcMs",System.currentTimeMillis());output.writeText(report.toString(2)) }
        var watch:Job?=null
        var firstFailure:TaskRecord?=null
        try {
            val album=account.localMedia.listAlbums().single { it.name.equals("WeiXin",true) }
            val root=(runtime.initializeBackupRoot() as Outcome.Success).value.root!!
            val policy=PhotoBackupSettings(setOf(album.id),wifiOnly=true,automatic=false).policy(scope,account.backupRootPath(root))
            val expected=mutableListOf<BackupItem>();var cursor:PageRequest?=PageRequest(1,INVENTORY_PAGE_SIZE)
            while(cursor!=null) {
                val page=(account.backupSources.scan(BackupSource.MediaAlbum(album.id),cursor) as Outcome.Success).value
                expected+=page.items;cursor=page.nextPage
            }
            assertEquals(expected.size,expected.map { it.source.id }.toSet().size)
            report.put("rawMediaCount",album.imageCount+album.videoCount).put("expectedLogicalItems",expected.size)
                .put("automaticSeparatePairs",expected.count { it.motionPhoto!=null }).put("sourceBytes",expected.sumOf { it.sizeBytes ?: 0 })
                .put("inventoryMs",SystemClock.elapsedRealtime()-started);save()
            assertTrue(runtime.saveBackupPolicy(policy) is Outcome.Success)
            val baseline=account.tasks.changes().first().associateBy { it.ref.id }
            watch=launch {
                while(isActive) {
                    val failures=(account.tasks.list(PageRequest(1,FAILURE_PAGE_SIZE),STOP_STATES) as Outcome.Success).value.items
                    failures.firstOrNull { (it.request.payload as? TaskPayload.Backup)?.policyId==policy.id }?.let {
                        firstFailure=it
                        report.put("firstFailure",JSONObject().put("state",it.state.name).put("code",it.failureCode));save()
                        runtime.controlBackup(scope,"pause");return@launch
                    }
                    delay(FAILURE_SAMPLE_MS)
                }
            }
            val transferStarted=SystemClock.elapsedRealtime()
            assertTrue(runtime.triggerBackup(BackupTrigger.MANUAL) is Outcome.Success)
            report.put("stage","backup");save()
            var completedMappings=emptyList<BackupMapping>()
            withTimeout(BULK_TIMEOUT_MS) {
                while(true) {
                    check(firstFailure==null) { "weixin_gate:${firstFailure?.state}:${firstFailure?.failureCode}" }
                    val rows=account.tasks.changes().first().filter { (it.request.payload as? TaskPayload.Backup)?.policyId==policy.id }
                    val scanning=scope in runtime.backupPlanning.value.values
                    report.put("states",JSONObject(rows.groupingBy { it.state.name }.eachCount())).put("scanRunning",scanning)
                        .put("confirmedBytes",rows.sumOf { it.checkpoint?.completedBytes ?: 0 })
                        .put("peakRunning",maxOf(report.optInt("peakRunning"),rows.count { it.state==TaskState.RUNNING }))
                        .put("transferMs",SystemClock.elapsedRealtime()-transferStarted);save()
                    if(!scanning && rows.isNotEmpty() && rows.all { it.state==TaskState.SUCCEEDED }) {
                        val mapped=mutableListOf<BackupMapping>();var page=1
                        do {
                            val batch=(account.backupCatalog.list(policy.id,PageRequest(page++,INVENTORY_PAGE_SIZE)) as Outcome.Success).value.items
                            mapped+=batch;if(batch.size<INVENTORY_PAGE_SIZE) break
                        } while(true)
                        val identities=mapped.map { it.source.id to it.sourceRevision }.toSet()
                        if(expected.all { (it.source.id to it.revision) in identities }) { completedMappings=mapped;break }
                    }
                    delay(BULK_SAMPLE_MS)
                }
            }
            report.put("transferWallMs",SystemClock.elapsedRealtime()-transferStarted).put("mappedItems",completedMappings.size).put("stage","repeat");save()
            val beforeRepeat=account.tasks.changes().first().associateBy { it.ref.id }
            val repeatStarted=SystemClock.elapsedRealtime()
            val repeated=(runtime.runBackup(scope,BackupTrigger.MANUAL) as Outcome.Success).value
            assertEquals(0L,repeated.queued);assertEquals(expected.size.toLong(),repeated.skipped)
            val after=account.tasks.changes().first().associateBy { it.ref.id }
            assertEquals(beforeRepeat.keys,after.keys)
            for((id,old) in baseline) { assertEquals(old.state,after.getValue(id).state);assertEquals(old.attempts,after.getValue(id).attempts) }
            assertEquals("No duplicate logical source tasks",after.size,after.values.map { it.request.idempotencyKey }.toSet().size)
            report.put("repeatVerificationMs",SystemClock.elapsedRealtime()-repeatStarted).put("repeatNewTasks",repeated.queued)
                .put("repeatSkipped",repeated.skipped).put("passed",true).put("stage","complete")
        } catch(error:Throwable) { report.put("failure",error.toString()).put("stoppedBeforeFurtherWork",true);throw error }
        finally { withContext(NonCancellable) { watch?.cancelAndJoin();runtime.controlBackup(scope,"pause");save() } }
    }
    /** Deletes only the backed-up NAS album, never its files or phone originals. */
    @Test fun deletedAlbumAutomaticStopsManualRepairs(): Unit = runBlocking {
        val ins=InstrumentationRegistry.getInstrumentation()
        require(InstrumentationRegistry.getArguments().getString("acceptanceRealSmall")=="source-recovery")
        val context=ins.targetContext;val runtime=(context.applicationContext as AndroidClientApplication).client
        val activity=ins.startActivitySync(Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val model=withContext(Dispatchers.Main) { ViewModelProvider(activity)[AppModel::class.java] }
        withTimeout(ACCOUNT_WAIT_MS) { while(model.restoringAccount || model.state.value.busy || runtime.currentAccount()==null) delay(100) }
        val account=requireNotNull(runtime.currentAccount());val scope=account.session.account.scope
        val server=AndroidServerClient(runtime)
        val policy=(account.backupPolicies.list() as Outcome.Success).value.single { it.id=="phone-photos" }
        val report=JSONObject().put("passed",false).put("deletedOriginals",0)
        val output=File(context.getExternalFilesDir(null),"source-album-recovery-${System.currentTimeMillis()}.json")
        fun save() { output.writeText(report.toString(2)) }
        try {
            val gate=context.getExternalFilesDir(null)!!.listFiles()!!.filter { it.name.startsWith("real-weixin-") }.maxBy { it.lastModified() }
            val expected=JSONObject(gate.readText()).also { assertTrue(it.getBoolean("passed")) }.getInt("expectedLogicalItems")
            assertTrue(runtime.saveBackupPolicy(policy.copy(enabled=false)) is Outcome.Success)
            assertTrue(runtime.triggerBackup(BackupTrigger.MANUAL) is Outcome.Success)
            val work=androidx.work.WorkManager.getInstance(context)
            val name=AndroidTaskScheduler.scopeTag(scope)+"-backup-MANUAL"
            withTimeout(ACCOUNT_WAIT_MS) { while(work.getWorkInfosForUniqueWork(name).get().any { !it.state.isFinished }) delay(100) }
            val automatic=policy.copy(conditions=policy.conditions.copy(triggers=setOf(BackupTrigger.MANUAL,BackupTrigger.SYSTEM_BACKGROUND)))
            assertTrue(runtime.saveBackupPolicy(automatic) is Outcome.Success)
            val baseline=account.tasks.changes().first().associateBy { it.ref.id }
            val old=server.albums(1).items.single { it.name.equals("WeiXin",true) }
            assertEquals(expected,old.count)
            server.removeAlbum(old.id)
            report.put("removedAlbumId",old.id).put("expectedMedia",expected).put("stage","automatic");save()
            val background=runtime.runBackup(scope,BackupTrigger.SYSTEM_BACKGROUND)
            assertEquals(Outcome.Failure(ProtocolFailure.Remote("1003")),background)
            assertFalse(server.albums(1).items.any { it.id==old.id || it.name.equals("WeiXin",true) })
            assertEquals(baseline,account.tasks.changes().first().associateBy { it.ref.id })
            assertFalse(scope in runtime.backupPlanning.value.values)
            val manager=context.getSystemService(android.app.NotificationManager::class.java)
            val failedText=activity.getString(com.hea.cli.mobile.shared.R.string.hea_failed)
            withTimeout(PREVIEW_WAIT_MS) { while(manager.activeNotifications.none {
                it.notification.extras.getCharSequence(android.app.Notification.EXTRA_TEXT)?.contains(failedText)==true
            }) delay(100) }
            report.put("automaticStopped",true).put("failureNoticeVisible",true).put("automaticNewTasks",0).put("stage","manual");save()
            val start=SystemClock.elapsedRealtime()
            val manual=(runtime.runBackup(scope,BackupTrigger.MANUAL) as Outcome.Success).value
            assertEquals(0L,manual.queued);assertEquals(expected.toLong(),manual.skipped)
            val replacement=server.albums(1).items.single { it.name.equals("WeiXin",true) }
            assertNotEquals(old.id,replacement.id);assertEquals(expected,replacement.count)
            assertEquals(baseline,account.tasks.changes().first().associateBy { it.ref.id })
            report.put("replacementAlbumId",replacement.id).put("replacementMembers",replacement.count)
                .put("manualNewTasks",manual.queued).put("manualSkipped",manual.skipped)
                .put("manualRecoveryMs",SystemClock.elapsedRealtime()-start).put("passed",true).put("stage","complete")
        } catch(error:Throwable) { report.put("failure",error.toString());throw error }
        finally { withContext(NonCancellable) { runtime.controlBackup(scope,"pause");runtime.saveBackupPolicy(policy);save() } }
    }
    /** Existing deleted source binding is a real regression fixture, not a fake 404. */
    @Test fun deletedSourceStopsBeforeTaskAdmission(): Unit = runBlocking {
        val ins = InstrumentationRegistry.getInstrumentation()
        require(InstrumentationRegistry.getArguments().getString("acceptanceRealSmall") == "deleted-source")
        val context = ins.targetContext
        val runtime = (context.applicationContext as AndroidClientApplication).client
        val activity = ins.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val model = withContext(Dispatchers.Main) { ViewModelProvider(activity)[AppModel::class.java] }
        withTimeout(ACCOUNT_WAIT_MS) { while(runtime.currentAccount()==null || model.restoringAccount || model.state.value.busy) delay(100) }
        val account = requireNotNull(runtime.currentAccount())
        val before = (account.tasks.list(PageRequest(1,1)) as Outcome.Success).value.totalItems
        val result = account.backupCoordinator.run(BackupTrigger.MANUAL,requireNotNull(account.backupRemoteProbe()))
        val after = (account.tasks.list(PageRequest(1,1)) as Outcome.Success).value.totalItems
        val output = File(context.getExternalFilesDir(null), "real-deleted-source-${System.currentTimeMillis()}.json")
        val report=JSONObject().put("passed",false).put("beforeTasks",before).put("afterTasks",after).put("outcome",result.toString())
        try {
            assertEquals(Outcome.Failure(ProtocolFailure.Remote("1003")),result)
            assertEquals(before,after)
            report.put("passed",true)
        } finally { output.writeText(report.toString(2)) }
    }
    private fun <T> Sequence<T>.takeLastList(count:Int):List<T> = toList().takeLast(count)
    companion object {
        private const val BULK_TIMEOUT_MS=30*60_000L
        private const val BULK_SAMPLE_MS=2_000L
        private const val INVENTORY_PAGE_SIZE=100
        private const val SMALL_ITEMS=20
        private const val MIN_TRANSFERS=10
        private const val MOTION_SAMPLES=2
        private const val ACCOUNT_WAIT_MS=90_000L
        private const val PREVIEW_WAIT_MS=30_000L
        private const val SMALL_TIMEOUT_MS=5*60_000L
        private const val SAMPLE_MS=500L
        private const val FAILURE_SAMPLE_MS=100L
        private const val FAILURE_PAGE_SIZE=100
        private val STOP_STATES=setOf(TaskState.FAILED,TaskState.RETRY_SCHEDULED,TaskState.ORPHANED,TaskState.RECONCILIATION_REQUIRED,
            TaskState.WAITING_PERMISSION,TaskState.WAITING_AUTHENTICATION,TaskState.CANCELLED)
    }
}
