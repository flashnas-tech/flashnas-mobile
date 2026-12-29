package com.hea.cli

import com.hea.cli.common.scope.*
import com.hea.cli.common.logging.*
import com.hea.cli.fs.ContentRef
import com.hea.cli.mobile.backup.BackupScanControl
import com.hea.cli.mobile.backup.effectiveNetwork
import com.hea.cli.mobile.backup.networkBlockReason
import com.hea.cli.mobile.backup.savedPhotoNetwork
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class TaskQueueRunnerTest {
    @Test fun oldPhotoConstraintsDoNotOverrideAccountPreferenceOrAffectOtherTransfers() {
        val old = row("old")
        fun withNetwork(value: NetworkRequirement) = old.copy(request = old.request.copy(
            constraints = TaskConstraints(network = value, chargingOnly = true)))
        val strict = withNetwork(NetworkRequirement.WIFI_ONLY)
        val any = withNetwork(NetworkRequirement.ANY)
        assertEquals(NetworkRequirement.ANY, strict.effectiveNetwork(savedPhotoNetwork("ANY")))
        assertTrue(strict.request.constraints.chargingOnly)
        for (missing in listOf(null, "", "not-a-choice", "WIFI_ONLY"))
            assertEquals(NetworkRequirement.WIFI_ONLY, any.effectiveNetwork(savedPhotoNetwork(missing)))
        assertEquals(NetworkRequirement.WIFI_ONLY, any.effectiveNetwork(null))
        val file = strict.copy(request = strict.request.copy(payload =
            (strict.request.payload as TaskPayload.Backup).copy(kind = BackupKind.FILE_BACKUP)))
        assertEquals(NetworkRequirement.WIFI_ONLY, file.effectiveNetwork(NetworkRequirement.ANY))
        val upload = any.copy(request = any.request.copy(payload = TaskPayload.Upload(ContentRef("x"), RemotePath("/out"), "x")))
        assertEquals(NetworkRequirement.ANY, upload.effectiveNetwork(NetworkRequirement.WIFI_ONLY))
        assertEquals("network_unavailable", networkBlockReason(NetworkRequirement.WIFI_ONLY, false, false, false, true))
        assertEquals("unmetered_required", networkBlockReason(NetworkRequirement.ANY, true, false, true, false))
        assertNull(networkBlockReason(NetworkRequirement.WIFI_ONLY, true, true, false, true))
    }

    @Test fun liveSwitchInterruptsCellularAndReopensTheSameCheckpointWithNoDuplicate() = runTest {
        val initial = row("old")
        val strict = initial.copy(request = initial.request.copy(constraints = TaskConstraints(NetworkRequirement.WIFI_ONLY)))
        val paused = row("paused", TaskState.PAUSED)
        val cancelled = row("cancelled", TaskState.CANCELLED)
        val store = Store(listOf(strict, paused, cancelled))
        val preference = MutableStateFlow(NetworkRequirement.WIFI_ONLY)
        var online = true
        val checkpoint = TaskCheckpoint(80, "existing-session")
        val reached = CompletableDeferred<Unit>()
        val attempts = mutableListOf<TaskRecord>()
        val delegate = host(store) { task, save ->
            attempts += task
            if (attempts.size == 1) {
                save(checkpoint, TransferProgress(80, 300))
                reached.complete(Unit)
                awaitCancellation()
            }
            TaskExecutionResult.Completed
        }
        val network = object : TaskQueueHost {
            override suspend fun open(record: TaskRecord): Outcome<TaskRunEnvironment> {
                val base = delegate.open(record).value
                return Outcome.Success(object : TaskRunEnvironment by base {
                    override val conditionChanges = preference.map { Unit }
                    override val conditionBlockCode get() = networkBlockReason(record.effectiveNetwork(preference.value), online, false, true, true)
                    override suspend fun conditionsMet(record: TaskRecord) = conditionBlockCode == null
                })
            }
        }
        suspend fun drain() {
            val old = store.values.value.getValue("old")
            store.values.value += "old" to old.copy(nextAttemptAtEpochMillis = null)
            assertIs<Outcome.Success<Unit>>(TaskQueueRunner(store, network) { testScheduler.currentTime }.drain())
        }
        drain()
        assertTrue(attempts.isEmpty())
        assertEquals("wifi_required", store.values.value.getValue("old").failureCode)
        preference.value = NetworkRequirement.ANY
        val active = launch { drain() }
        reached.await()
        preference.value = NetworkRequirement.WIFI_ONLY
        active.join()
        val held = store.values.value.getValue("old")
        assertEquals(TaskState.WAITING_NETWORK, held.state)
        assertEquals(checkpoint, held.checkpoint)
        assertEquals(0, held.attempts)
        assertEquals("wifi_required", held.failureCode)
        online = false
        preference.value = NetworkRequirement.ANY
        drain()
        assertEquals("network_unavailable", store.values.value.getValue("old").failureCode)
        online = true
        drain()
        assertEquals(listOf(strict.ref, strict.ref), attempts.map { it.ref })
        assertEquals(checkpoint, attempts.last().checkpoint)
        assertEquals(TaskState.SUCCEEDED, store.values.value.getValue("old").state)
        assertEquals(paused, store.values.value.getValue("paused"))
        assertEquals(cancelled, store.values.value.getValue("cancelled"))
    }

    @Test fun networkWaitKeepsRetryBudgetAndSourceRemovalIsDurable() = runTest {
        val store = Store(listOf(row("offline")))
        val runner = TaskQueueRunner(store, host(store) { _, _ -> TaskExecutionResult.Blocked(TaskState.WAITING_NETWORK, "network_unavailable") }) { testScheduler.currentTime }
        runner.drain()
        val waiting = store.values.value.getValue("offline")
        assertEquals(TaskState.WAITING_NETWORK, waiting.state)
        assertEquals(0, waiting.attempts)
        assertEquals("network_unavailable", waiting.failureCode)
        val removedStore = Store(listOf(row("removed")))
        TaskQueueRunner(removedStore, host(removedStore) { _, _ -> TaskExecutionResult.SourceRemoved }) { testScheduler.currentTime }.drain()
        val removed = removedStore.values.value.getValue("removed")
        assertEquals(TaskState.SUCCEEDED, removed.state)
        assertEquals(BACKUP_SOURCE_REMOVED, TaskRecordCodec.decode(TaskRecordCodec.encode(removed), scope).failureCode)
        assertNull(removed.checkpoint?.publication)
    }
    @Test fun authenticationWaitPreservesCheckpointAndManualControlsAndDoesNotConsumeRetry() = runTest {
        val checkpoint = TaskCheckpoint(123, "upload-id")
        val store = Store(listOf(row("running").copy(checkpoint = checkpoint), row("paused", TaskState.PAUSED), row("cancelled", TaskState.CANCELLED)))
        val executor = host(store) { _, _ -> TaskExecutionResult.Blocked(TaskState.WAITING_AUTHENTICATION, "authentication_required") }
        assertIs<Outcome.Success<Unit>>(TaskQueueRunner(store, executor) { testScheduler.currentTime }.drain())
        val waiting = store.values.value.getValue("running")
        assertEquals(TaskState.WAITING_AUTHENTICATION, waiting.state)
        assertEquals(0, waiting.attempts); assertEquals(checkpoint, waiting.checkpoint)
        assertIs<Outcome.Success<Unit>>(waitForSessionAuthentication(store))
        assertIs<Outcome.Success<Unit>>(resumeSessionAuthentication(store))
        assertEquals(TaskState.QUEUED, store.values.value.getValue("running").state)
        assertEquals(checkpoint, store.values.value.getValue("running").checkpoint)
        assertEquals(TaskState.PAUSED, store.values.value.getValue("paused").state)
        assertEquals(TaskState.CANCELLED, store.values.value.getValue("cancelled").state)
    }
    @Test fun diagnosticsDescribeDurableRetryNotTaskSuccess() = runTest {
        val events = mutableListOf<LogEvent>()
        val logger = Logger("test", LogSink { events += it })
        val store = Store(listOf(row("retry-task")))
        val executor = host(store) { _, checkpoint ->
            checkpoint(TaskCheckpoint(10, phase = TaskPhase.TRANSFERRING), TransferProgress(10, 20))
            TaskExecutionResult.Failed("connection_lost", true)
        }
        TaskQueueRunner(store, executor) { testScheduler.currentTime }.drain(logger)
        val persisted = events.last { it.event == "task.attempt.persisted" }
        assertEquals(TaskState.RETRY_SCHEDULED.name, persisted.fields["state"])
        assertEquals("connection_lost", persisted.fields["code"])
        assertEquals("10", persisted.fields["completedBytes"])
        assertTrue(events.any { it.event == "task.attempt.execution_failed" && it.level == LogLevel.WARN })
        assertFalse(events.any { it.event == "task.attempt.completed" })
        assertEquals("task.attempt.finished", events.last().event)
        assertFalse(events.toString().contains("a.jpg"))
    }
    private val scope = AccountScope(ServerIdentity("stable-device"), "user")
    private fun row(id: String, state: TaskState = TaskState.QUEUED) = TaskRecord(TaskRef(scope,id), TaskRequest(scope,
        TaskPayload.Backup(BackupKind.PHOTO_BACKUP,"policy",ContentRef(id),"version",RemotePath("/spaces/sp_user/backup"),"a.jpg"),id,
        limits = TransferLimits(maxConcurrentJobs = 4)),state,0)
    private inner class Store(rows: List<TaskRecord>) : ObservableTaskStore {
        override val scope = this@TaskQueueRunnerTest.scope
        val values = MutableStateFlow(rows.associateBy { it.ref.id })
        var maxCandidates = 0
        var afterCommit: suspend (TaskRecord) -> Unit = {}
        override suspend fun ready(nowEpochMillis: Long, limit: Int): Outcome<List<TaskRecord>> {
            maxCandidates = maxOf(maxCandidates,limit)
            return Outcome.Success(values.value.values.filter { it.state in TASK_QUEUE_STATES && (it.nextAttemptAtEpochMillis ?: 0)<=nowEpochMillis }.take(limit))
        }
        override suspend fun get(ref: TaskRef) = Outcome.Success(values.value[ref.id])
        override suspend fun list(page: PageRequest, states: Set<TaskState>): Outcome<Page<TaskRecord>> {
            val rows = values.value.values.filter { states.isEmpty() || it.state in states }
            return Outcome.Success(Page(rows.drop((page.page-1)*page.perPage).take(page.perPage),page.page,page.perPage))
        }
        override suspend fun insert(request: TaskRequest): Outcome<TaskRecord> = error("not used")
        override suspend fun update(record: TaskRecord, expectedRevision: Long): Outcome<Unit> {
            if(values.value[record.ref.id]?.revision != expectedRevision) return Outcome.Failure(ProtocolFailure.Conflict)
            values.value = values.value + (record.ref.id to record)
            afterCommit(record)
            return Outcome.Success(Unit)
        }
        override suspend fun remove(ref: TaskRef): Outcome<Unit> { values.value -= ref.id;return Outcome.Success(Unit) }
        override fun changes() = values.map { it.values.toList() }
        override fun observeState(ref: TaskRef) = values.map { it[ref.id]?.state }.distinctUntilChanged()
    }
    private fun host(store: Store, execute: suspend (TaskRecord, suspend (TaskCheckpoint, TransferProgress)->Unit)->TaskExecutionResult) = object : TaskQueueHost {
        override suspend fun open(record: TaskRecord) = Outcome.Success(object : TaskRunEnvironment {
            override val store = store
            override val executor = object : TaskExecutor {
                override suspend fun execute(record: TaskRecord, checkpoint: suspend (TaskCheckpoint, TransferProgress)->Unit) = execute(record,checkpoint)
            }
            override suspend fun conditionsMet(record: TaskRecord) = true
            override val conditionChanges = emptyFlow<Unit>()
            override suspend fun changed(record: TaskRecord, progressOnly: Boolean) = Unit
            override suspend fun close() = Unit
        })
    }
    private fun taskCenter(store: Store, scan: BackupScanControl, scheduled: MutableList<String>) =
        DefaultTaskCenter(store, object : TaskScheduler {
            override suspend fun schedule(record: TaskRecord, userInitiated: Boolean): Outcome<Unit> {
                assertTrue(userInitiated)
                scheduled += record.ref.id
                return Outcome.Success(Unit)
            }
            override suspend fun cancel(ref: TaskRef) = Outcome.Success(Unit)
        }, object : TaskNotifications {
            override suspend fun publish(record: TaskRecord) = Unit
            override suspend fun remove(ref: TaskRef) = Unit
        }, scanControl = scan)

    @Test fun individualResumeSurvivesNewWindowsWhilePhotoScanningStaysPaused() = runTest {
        val first = row("first", TaskState.PAUSED).copy(checkpoint = TaskCheckpoint(17, transferId = "first-session"))
        val second = row("second", TaskState.PAUSED).copy(checkpoint = TaskCheckpoint(31, transferId = "second-session"))
        val other = row("other", TaskState.PAUSED)
        val failed = row("failed", TaskState.FAILED)
        val store = Store(listOf(first, second, other, failed))
        val scan = BackupScanControl { true }
        var applied = false
        // Older holds have no acknowledgement. Settle it before exposing the task list.
        suspend fun openWindow() {
            val hold = PhotoBackupHold(TaskState.PAUSED, applied)
            assertIs<Outcome.Success<Unit>>(hold.recover(store) {
                assertFalse(applied, "a later window must not repeat the stop")
                applied = true
                true
            })
        }
        openWindow()
        val scheduled = mutableListOf<String>()
        val center = taskCenter(store, scan, scheduled)
        val uploads = mutableListOf<String>()
        val executor = host(store) { record, _ ->
            assertEquals(TaskState.RUNNING, record.state)
            assertEquals(listOf(first, second, failed).single { it.ref == record.ref }.checkpoint, record.checkpoint)
            uploads += record.ref.id
            TaskExecutionResult.Completed
        }
        for (record in listOf(first, second, failed)) {
            val action = if (record == failed) center.retry(record.ref) else center.resume(record.ref)
            assertIs<Outcome.Success<Unit>>(action)
            assertEquals(TaskState.QUEUED, store.values.value.getValue(record.ref.id).state)
            openWindow()
            assertIs<Outcome.Success<Unit>>(TaskQueueRunner(store, executor) { testScheduler.currentTime }.drain())
            assertEquals(TaskState.SUCCEEDED, store.values.value.getValue(record.ref.id).state)
            assertEquals(other, store.values.value.getValue(other.ref.id))
            if (record == first) assertEquals(second, store.values.value.getValue(second.ref.id))
            assertFalse(scan.start(currentCoroutineContext().job))
            assertEquals(Outcome.Failure(ProtocolFailure.Cancelled), center.enqueue(row("new").request))
        }
        assertEquals(listOf("first", "second", "failed"), scheduled)
        assertEquals(scheduled, uploads)
    }

    @Test fun eachNewStopAppliesOnceAndNeverReopensCancelledWork() = runTest {
        val photo = row("photo").copy(checkpoint = TaskCheckpoint(11, transferId = "upload"))
        val manual = row("manual").let { it.copy(request = it.request.copy(
            payload = TaskPayload.Upload(ContentRef("manual"), RemotePath("/files"), "manual.jpg"))) }
        val done = row("done", TaskState.SUCCEEDED)
        val store = Store(listOf(photo, manual, done))
        val scheduled = mutableListOf<String>()
        val center = taskCenter(store, BackupScanControl { true }, scheduled)
        for (target in listOf(TaskState.PAUSED, TaskState.PAUSED, TaskState.CANCELLED)) {
            val hold = PhotoBackupHold(target, applied = false)
            assertIs<Outcome.Success<Unit>>(hold.recover(store) {
                assertEquals(target, store.values.value.getValue("photo").state)
                true
            })
            assertEquals(photo.checkpoint, store.values.value.getValue("photo").checkpoint)
            assertEquals(manual, store.values.value.getValue("manual"))
            assertEquals(done, store.values.value.getValue("done"))
            if (target == TaskState.PAUSED) assertIs<Outcome.Success<Unit>>(center.resume(photo.ref))
            else assertEquals(Outcome.Failure(ProtocolFailure.Conflict), center.resume(photo.ref))
            assertIs<Outcome.Success<Unit>>(hold.copy(applied = true).recover(store) { error("duplicate") })
        }
        assertEquals(listOf("photo", "photo"), scheduled)
        assertIs<Outcome.Success<Unit>>(center.resumePhotoBackup())
        assertEquals(TaskState.CANCELLED, store.values.value.getValue("photo").state)
    }

    @Test fun unfinishedStopIsRetriedOnlyAfterTheRowsAreDurable() = runTest {
        val store = Store(listOf(row("one")))
        val unavailable = Outcome.Failure(ProtocolFailure.Unavailable)
        val broken = object : TaskStore by store {
            override suspend fun stopPhotoBackup(target: TaskState) = unavailable
        }
        val hold = PhotoBackupHold(TaskState.PAUSED, applied = false)
        assertEquals(unavailable, hold.recover(broken) { error("must not acknowledge failed stop") })
        assertEquals(TaskState.QUEUED, store.values.value.getValue("one").state)
        assertEquals(unavailable, hold.recover(store) { false })
        val paused = store.values.value.getValue("one")
        assertEquals(TaskState.PAUSED, paused.state)
        assertIs<Outcome.Success<Unit>>(hold.recover(store) { true })
        assertEquals(paused, store.values.value.getValue("one"))
        assertIs<Outcome.Success<Unit>>(PhotoBackupHold(null, false).recover(broken) { error("no hold") })
    }

    @Test fun thousandRowsUseBoundedCandidatesAndRefillFourSlots() = runTest {
        val store=Store((1..1012).map { row("$it") })
        var active=0;var peak=0;val executions=mutableMapOf<String,Int>()
        val h=host(store) { record,checkpoint ->
            active++;peak=maxOf(peak,active);executions[record.ref.id]=(executions[record.ref.id]?:0)+1
            try { delay(10);checkpoint(TaskCheckpoint(10,transferId="session"),TransferProgress(10,10));TaskExecutionResult.Completed }
            finally { active-- }
        }
        assertIs<Outcome.Success<Unit>>(TaskQueueRunner(store,h) { testScheduler.currentTime }.drain())
        assertEquals(4,peak);assertEquals(1012,executions.size);assertTrue(executions.values.all { it==1 })
        assertTrue(store.values.value.values.all { it.state==TaskState.SUCCEEDED });assertEquals(4,store.maxCandidates)
    }
    @Test fun waitingQueueRereadsChangedBudgetAfterRunningOwnersExit() = runTest {
        val store=Store((1..9).map { row("$it").let { r -> r.copy(request=r.request.copy(limits=TransferLimits(maxConcurrentJobs=1))) } })
        val firstStarted=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        var active=0;var peak=0
        val h=host(store) { task,_ ->
            active++;peak=maxOf(peak,active)
            try {
                if(task.ref.id=="1") { firstStarted.complete(Unit);release.await() } else delay(20)
                TaskExecutionResult.Completed
            } finally { active-- }
        }
        val draining=launch { TaskQueueRunner(store,h) { testScheduler.currentTime }.drain() }
        firstStarted.await()
        store.values.value=store.values.value.mapValues { (_,r) ->
            if(r.state==TaskState.QUEUED) r.copy(request=r.request.copy(limits=TransferLimits(maxConcurrentJobs=4)),revision=r.revision+1) else r
        }
        runCurrent();assertEquals(1,active)
        release.complete(Unit);draining.join()
        assertEquals(4,peak);assertTrue(store.values.value.values.all { it.state==TaskState.SUCCEEDED })
    }
    @Test fun overlappingOldOwnersDoNotPermanentlyPinRaisedConcurrency() = runTest {
        val store = Store((1..20).map { row("$it") })
        val oldRelease = (1..4).associate { it.toString() to CompletableDeferred<Unit>() }
        val newRelease = CompletableDeferred<Unit>()
        val active = mutableSetOf<String>()
        val h = host(store) { task, _ ->
            active.add(task.ref.id)
            try { (oldRelease[task.ref.id] ?: newRelease).await(); TaskExecutionResult.Completed }
            finally { active.remove(task.ref.id) }
        }
        val draining = launch { TaskQueueRunner(store, h) { testScheduler.currentTime }.drain() }
        try {
            runCurrent(); assertEquals(4, active.size)
            store.values.value = store.values.value.mapValues { (_, r) ->
                if (r.state == TaskState.QUEUED) r.copy(request = r.request.copy(limits = TransferLimits(maxConcurrentJobs = 8)), revision = r.revision + 1) else r
            }
            // New owners overlap the remaining old owners. They must retain their own budget of 8.
            for (id in listOf("1", "2", "3")) {
                oldRelease.getValue(id).complete(Unit); runCurrent(); assertEquals(4, active.size)
            }
            oldRelease.getValue("4").complete(Unit); runCurrent()
            assertEquals(8, active.size, "After the last old owner exits the queue must reach the new budget")
        } finally {
            oldRelease.values.forEach { it.complete(Unit) }; newRelease.complete(Unit); draining.join()
        }
        assertTrue(store.values.value.values.all { it.state == TaskState.SUCCEEDED })
    }
    @Test fun failureBeforeClaimEndsWindowWithoutBusyLoop() = runTest {
        val store=Store(listOf(row("one")));var checks=0
        val h=object:TaskQueueHost {
            override suspend fun open(record:TaskRecord)=Outcome.Success(object:TaskRunEnvironment {
                override val store=store
                override val executor=object:TaskExecutor { override suspend fun execute(record:TaskRecord,checkpoint:suspend(TaskCheckpoint,TransferProgress)->Unit):TaskExecutionResult=error("must not execute") }
                override suspend fun conditionsMet(record:TaskRecord):Boolean { checks++;error("platform state unavailable") }
                override val conditionChanges=emptyFlow<Unit>()
                override suspend fun changed(record:TaskRecord,progressOnly:Boolean)=Unit
                override suspend fun close()=Unit
            })
        }
        assertIs<Outcome.Failure>(TaskQueueRunner(store,h) { 0 }.drain());assertEquals(1,checks)
    }
    @Test fun retryUsesDatabaseDeadlineAndKeepsTheSameTaskAndCheckpoint() = runTest {
        val store=Store(listOf(row("one")));var calls=0
        val h=host(store) { _,checkpoint ->
            calls++;checkpoint(TaskCheckpoint(7,transferId="session"),TransferProgress(7,10))
            if(calls==1) TaskExecutionResult.Failed("network",true) else TaskExecutionResult.Completed
        }
        suspend fun run()=TaskQueueRunner(store,h) { testScheduler.currentTime }.drain()
        run();val waiting=store.values.value.getValue("one")
        assertEquals(TaskState.RETRY_SCHEDULED,waiting.state);assertEquals(1000L,waiting.nextAttemptAtEpochMillis)
        run();assertEquals(1,calls)
        advanceTimeBy(1000);run();assertEquals(2,calls);assertEquals(TaskState.SUCCEEDED,store.values.value.getValue("one").state)
        assertEquals("session",store.values.value.getValue("one").checkpoint?.transferId)
    }
    @Test fun twoAttemptsCannotClaimTheSameTask() = runTest {
        val record=row("one");val store=Store(listOf(record));var calls=0
        val h=host(store) { _,_ -> calls++;delay(50);TaskExecutionResult.Completed }
        coroutineScope { repeat(2) { launch { TaskAttemptRunner(h) { testScheduler.currentTime }.run(record) } } }
        assertEquals(1,calls)
    }
    @Test fun externalWindowCancellationReleasesRunningWithoutSpendingRetry() = runTest {
        val record=row("one");val store=Store(listOf(record))
        val h=host(store) { _,checkpoint -> checkpoint(TaskCheckpoint(42),TransferProgress(42,100));awaitCancellation() }
        val job=launch { TaskQueueRunner(store,h) { testScheduler.currentTime }.drain() }
        runCurrent();assertEquals(TaskState.RUNNING,store.values.value.getValue("one").state)
        job.cancelAndJoin();val saved=store.values.value.getValue("one")
        assertEquals(TaskState.QUEUED,saved.state);assertEquals(0,saved.attempts);assertEquals(42,saved.checkpoint?.completedBytes)
    }
    @Test fun windowCancellationDuringCommittedWriteRequeuesOwnedRevision() = runTest {
        for (cancelClaim in listOf(true, false)) {
            val record = row("one")
            val store = Store(listOf(record))
            val committed = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            store.afterCommit = { saved ->
                if (saved.state == TaskState.RUNNING && (saved.checkpoint == null) == cancelClaim) {
                    committed.complete(Unit)
                    release.await()
                }
            }
            val attempt = TaskAttemptRunner(host(store) { _, checkpoint ->
                checkpoint(TaskCheckpoint(42), TransferProgress(42, 100))
                awaitCancellation()
            }) { testScheduler.currentTime }
            val window = launch { attempt.run(record) }
            committed.await()
            window.cancel()
            release.complete(Unit)
            window.join()
            val saved = store.values.value.getValue("one")
            assertEquals(TaskState.QUEUED, saved.state)
            assertEquals(0, saved.attempts)
            assertEquals(if (cancelClaim) null else 42L, saved.checkpoint?.completedBytes)
        }
    }

    @Test fun pauseImmediatelyResumeDoesNotOverlapOldExecutorOrAcceptLateCheckpoint() = runTest {
        val record=row("one");val store=Store(listOf(record));var active=0;var peak=0;var calls=0
        val started=CompletableDeferred<Unit>()
        val h=host(store) { _,checkpoint ->
            active++;peak=maxOf(peak,active);calls++
            try {
                if(calls==1) { started.complete(Unit);awaitCancellation() }
                TaskExecutionResult.Completed
            } finally {
                if(calls==1) withContext(NonCancellable) { delay(50);runCatching { checkpoint(TaskCheckpoint(999),TransferProgress(999,999)) } }
                active--
            }
        }
        val running=launch { TaskQueueRunner(store,h) { testScheduler.currentTime }.drain() }
        started.await()
        val old=store.values.value.getValue("one")
        store.update(old.copy(state=TaskState.PAUSED,revision=old.revision+1),old.revision)
        runCurrent()
        val paused=store.values.value.getValue("one")
        store.update(paused.copy(state=TaskState.QUEUED,revision=paused.revision+1),paused.revision)
        running.join()
        assertEquals(1,peak);assertEquals(2,calls);assertEquals(TaskState.SUCCEEDED,store.values.value.getValue("one").state)
        assertNull(store.values.value.getValue("one").checkpoint)
    }
    @Test fun unavailableEnvironmentStopsWindowInsteadOfSpinningForever() = runTest {
        val store=Store(listOf(row("one")));var opens=0
        val h=object:TaskQueueHost { override suspend fun open(record:TaskRecord):Outcome<TaskRunEnvironment> { opens++;return Outcome.Failure(ProtocolFailure.Unauthenticated) } }
        assertIs<Outcome.Failure>(TaskQueueRunner(store,h) { 0 }.drain());assertEquals(1,opens)
    }
    @Test fun scanPauseClosesRegistrationAndCancelsScanWithoutCreatingScanTask() = runTest {
        var held=false;val control=BackupScanControl { held };var inserted=0
        val scan=launch { awaitCancellation() };assertTrue(control.start(scan))
        assertIs<Outcome.Success<Unit>>(control.register { inserted++;Outcome.Success(Unit) })
        control.switch { held=true;true };scan.join()
        assertIs<Outcome.Failure>(control.register { inserted++;Outcome.Success(Unit) });assertEquals(1,inserted)
        control.switch { held=false;true }
        assertIs<Outcome.Success<Unit>>(control.register { inserted++;Outcome.Success(Unit) });assertEquals(2,inserted)
    }
    @Test fun orphanRecoveryDoesNotRevivePausedOrCompletedRows() = runTest {
        val store=Store(listOf(row("orphan",TaskState.RUNNING).copy(attempts=1,checkpoint=TaskCheckpoint(55)),
            row("paused",TaskState.PAUSED),row("done",TaskState.SUCCEEDED)))
        assertIs<Outcome.Success<Unit>>(store.releaseInterruptedExecutions())
        assertEquals(TaskState.QUEUED,store.values.value.getValue("orphan").state)
        assertEquals(55,store.values.value.getValue("orphan").checkpoint?.completedBytes)
        assertEquals(0,store.values.value.getValue("orphan").attempts)
        assertEquals(TaskState.PAUSED,store.values.value.getValue("paused").state)
        assertEquals(TaskState.SUCCEEDED,store.values.value.getValue("done").state)
    }
    @Test fun pauseSwitchWaitsOnlyForFinalRegistrationAndRejectsLateScanResults() = runTest {
        var held=false;val control=BackupScanControl { held }
        val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>();var registrations=0
        val registration=async { control.register { entered.complete(Unit);release.await();registrations++;Outcome.Success(Unit) } }
        entered.await()
        val pause=async { control.switch { held=true;true } }
        runCurrent();assertFalse(pause.isCompleted)
        release.complete(Unit);registration.await();pause.await()
        assertIs<Outcome.Failure>(control.register { registrations++;Outcome.Success(Unit) })
        assertEquals(1,registrations)
    }
    @Test fun changedConnectionOnRetryKeepsLogicalTaskAndUploadSession() = runTest {
        val record=row("one");val store=Store(listOf(record));var route="first";val seen=mutableListOf<String>()
        val h=host(store) { task,checkpoint ->
            seen+=route
            if(route=="first") {
                checkpoint(TaskCheckpoint(20,transferId="upload-session"),TransferProgress(20,40))
                TaskExecutionResult.Failed("connection_lost",true)
            } else {
                assertEquals(record.ref,task.ref);assertEquals("upload-session",task.checkpoint?.transferId)
                assertEquals(20,task.checkpoint?.completedBytes)
                TaskExecutionResult.Completed
            }
        }
        TaskQueueRunner(store,h) { testScheduler.currentTime }.drain()
        route="second";advanceTimeBy(1000)
        TaskQueueRunner(store,h) { testScheduler.currentTime }.drain()
        assertEquals(listOf("first","second"),seen)
        assertEquals(TaskState.SUCCEEDED,store.values.value.getValue("one").state)
    }
}
