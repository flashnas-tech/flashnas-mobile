package com.hea.cli.mobile

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.*
import com.hea.cli.common.scope.*
import com.hea.cli.mobile.backup.*
import com.hea.cli.mobile.task.AndroidTaskScheduler
import com.hea.cli.protocol.common.Outcome
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Isolated package/identity: a real deferred WorkManager scan must not swallow explicit Continue. */
@RunWith(AndroidJUnit4::class)
class BackupScanWakeupTest {
    @org.junit.Before fun initializeWorkManager() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        try { WorkManager.getInstance(context) } catch (_: IllegalStateException) {
            WorkManager.initialize(context, Configuration.Builder().setWorkerFactory(object: WorkerFactory() {
                override fun createWorker(appContext:android.content.Context, workerClassName:String, workerParameters:WorkerParameters): ListenableWorker? =
                    if(workerClassName==AndroidBackupWorker::class.java.name) AndroidBackupWorker(appContext,workerParameters,object:AndroidBackupHost {
                        override suspend fun runBackup(scope:AccountScope,trigger:BackupTrigger):Outcome<AndroidBackupSummary> =
                            ScanWakeupHost.run(scope)
                    }) else null
            }).build())
        }
    }
    @Test fun completedAutomaticScanAcceptsForegroundAgain(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = AccountScope(ServerIdentity("scan-completed-${UUID.randomUUID()}"), "fixture")
        val work = WorkManager.getInstance(context)
        val names = (0..1).map { AndroidTaskScheduler.scopeTag(scope) + "-backup-AUTO-$it" }
        try {
            val ids = mutableSetOf<UUID>()
            repeat(2) {
                assertTrue(AndroidBackupScheduling(context).trigger(scope, BackupTrigger.APP_FOREGROUND) is Outcome.Success)
                val next = names.flatMap { work.getWorkInfosForUniqueWork(it).get() }.single { it.id !in ids }.id
                ids += next
                withTimeout(30_000) { while (work.getWorkInfoById(next).get()?.state?.isFinished != true) delay(50) }
                assertEquals(WorkInfo.State.SUCCEEDED, work.getWorkInfoById(next).get()?.state)
            }
            assertEquals(2, ids.size)
        } finally { names.forEach { work.cancelUniqueWork(it).result.get() } }
    }

    @Test fun changesDuringRunningScanSurviveFailedPredecessor(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = AccountScope(ServerIdentity("scan-changed-${UUID.randomUUID()}"), "fixture")
        val work = WorkManager.getInstance(context)
        val names = (0..1).map { AndroidTaskScheduler.scopeTag(scope)+"-backup-AUTO-$it" }
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        ScanWakeupHost.gates[scope] = gate
        try {
            assertTrue(AndroidBackupScheduling(context).trigger(scope,BackupTrigger.SYSTEM_BACKGROUND) is Outcome.Success)
            withTimeout(30_000) { while (ScanWakeupHost.calls[scope] != 1) delay(50) }
            val first=work.getWorkInfosForUniqueWork(names[0]).get().single().id
            repeat(12) { assertTrue(AndroidBackupScheduling(context).trigger(scope,BackupTrigger.SYSTEM_BACKGROUND) is Outcome.Success) }
            val rows=names.flatMap {work.getWorkInfosForUniqueWork(it).get()}
            assertEquals(2,rows.size)
            assertEquals(WorkInfo.State.RUNNING,work.getWorkInfoById(first).get()?.state)
            assertEquals(1,ScanWakeupHost.calls[scope])
            gate.complete(Unit)
            val successor=rows.single {it.id!=first}.id
            withTimeout(30_000) { while (work.getWorkInfoById(successor).get()?.state?.isFinished != true) delay(50) }
            assertEquals(WorkInfo.State.FAILED,work.getWorkInfoById(first).get()?.state)
            assertEquals(WorkInfo.State.SUCCEEDED,work.getWorkInfoById(successor).get()?.state)
            assertEquals(2,ScanWakeupHost.calls[scope])
        } finally { names.forEach {work.cancelUniqueWork(it).result.get()};ScanWakeupHost.gates.remove(scope);ScanWakeupHost.calls.remove(scope) }
    }

    @Test fun automaticTriggerKeepsDeferredScan(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = AccountScope(ServerIdentity("scan-auto-${UUID.randomUUID()}"), "fixture")
        val work = WorkManager.getInstance(context)
        val name = AndroidTaskScheduler.scopeTag(scope)+"-backup-AUTO-0"
        val pending = OneTimeWorkRequestBuilder<AndroidBackupWorker>().setInitialDelay(1,TimeUnit.HOURS).build()
        try {
            work.enqueueUniqueWork(name,ExistingWorkPolicy.KEEP,pending).result.get()
            assertTrue(AndroidBackupScheduling(context).trigger(scope,BackupTrigger.APP_FOREGROUND) is Outcome.Success)
            assertEquals(listOf(pending.id),work.getWorkInfosForUniqueWork(name).get().map { it.id })
            assertEquals(WorkInfo.State.ENQUEUED,requireNotNull(work.getWorkInfoById(pending.id).get()).state)
        } finally { work.cancelUniqueWork(name).result.get() }
    }

    @Test fun repeatedManualStartPreservesRunningScan(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = AccountScope(ServerIdentity("scan-running-${UUID.randomUUID()}"), "fixture")
        val work = WorkManager.getInstance(context)
        val name = AndroidTaskScheduler.scopeTag(scope)+"-backup-MANUAL"
        val running = OneTimeWorkRequestBuilder<ScanWakeupBarrierWorker>().build()
        try {
            work.enqueueUniqueWork(name,ExistingWorkPolicy.KEEP,running).result.get()
            withTimeout(30_000) { while (work.getWorkInfoById(running.id).get()?.state != WorkInfo.State.RUNNING) delay(50) }
            repeat(2) { assertTrue(AndroidBackupScheduling(context).trigger(scope,BackupTrigger.MANUAL) is Outcome.Success) }
            assertEquals(listOf(running.id),work.getWorkInfosForUniqueWork(name).get().map { it.id })
            assertEquals(WorkInfo.State.RUNNING,requireNotNull(work.getWorkInfoById(running.id).get()).state)
        } finally { work.cancelUniqueWork(name).result.get() }
    }

    @Test fun explicitManualStartReplacesDeferredScanWithoutTouchingOtherWork(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = AccountScope(ServerIdentity("scan-wakeup-${UUID.randomUUID()}"), "fixture")
        val work = WorkManager.getInstance(context)
        val name = AndroidTaskScheduler.scopeTag(scope)+"-backup-MANUAL"
        val input = workDataOf("device" to scope.server.deviceId,"user" to scope.userId,"trigger" to "MANUAL")
        val pending = OneTimeWorkRequestBuilder<AndroidBackupWorker>().setInputData(input)
            .setInitialDelay(1,TimeUnit.HOURS).build()
        val unrelated = OneTimeWorkRequestBuilder<AndroidBackupWorker>().setInputData(input)
            .setInitialDelay(1,TimeUnit.HOURS).build()
        try {
            work.enqueueUniqueWork(name,ExistingWorkPolicy.KEEP,pending).result.get()
            work.enqueue(unrelated).result.get()
            assertTrue(AndroidBackupScheduling(context).trigger(scope,BackupTrigger.MANUAL) is Outcome.Success)
            val replacement = work.getWorkInfosForUniqueWork(name).get().filter { it.id != pending.id }
            assertEquals("Explicit Continue must not retain the old delayed scan",1,replacement.size)
            assertEquals(0L,replacement.single().initialDelayMillis)
            val old = work.getWorkInfoById(pending.id).get()
            assertTrue("REPLACE may prune the cancelled predecessor", old == null || old.state == WorkInfo.State.CANCELLED)
            assertEquals(WorkInfo.State.ENQUEUED,requireNotNull(work.getWorkInfoById(unrelated.id).get()).state)
        } finally { work.cancelUniqueWork(name).result.get();work.cancelWorkById(unrelated.id).result.get() }
    }
}

/** Real WorkManager RUNNING barrier; no product account or media is opened. */
class ScanWakeupBarrierWorker(context: android.content.Context, parameters: WorkerParameters) : CoroutineWorker(context,parameters) {
    override suspend fun doWork(): Result {
        val signal = signals.computeIfAbsent(id) { kotlinx.coroutines.CompletableDeferred() }
        try { signal.await(); return Result.success() } finally { signals.remove(id) }
    }
    companion object {
        private val signals = java.util.concurrent.ConcurrentHashMap<UUID,kotlinx.coroutines.CompletableDeferred<Unit>>()
        fun release(id: UUID) { signals.computeIfAbsent(id) { kotlinx.coroutines.CompletableDeferred() }.complete(Unit) }
    }
}

private object ScanWakeupHost {
    val gates = java.util.concurrent.ConcurrentHashMap<AccountScope,kotlinx.coroutines.CompletableDeferred<Unit>>()
    val calls = java.util.concurrent.ConcurrentHashMap<AccountScope,Int>()
    suspend fun run(scope:AccountScope):Outcome<AndroidBackupSummary> {
        if (gates.containsKey(scope)) {
            val count=calls.merge(scope,1,Int::plus)!!
            if(count==1) {gates.getValue(scope).await();return Outcome.Failure(com.hea.cli.protocol.common.ProtocolFailure.InvalidInput)}
        }
        return Outcome.Success(com.hea.cli.mobile.backup.BackupRunSummary(0,0,0))
    }
}
