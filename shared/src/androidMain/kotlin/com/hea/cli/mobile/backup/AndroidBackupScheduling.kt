package com.hea.cli.mobile.backup

import android.content.Context
import androidx.work.*
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.mobile.storage.androidIo
import com.hea.cli.mobile.task.AndroidTaskScheduler
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.TimeUnit

interface AndroidBackupHost {
    suspend fun runBackup(scope: AccountScope, trigger: BackupTrigger): Outcome<AndroidBackupSummary>
}
/** Work input contains only stable account identifiers and trigger, never grants/tokens/URLs. */
class AndroidBackupScheduling(context: Context, private val logger: com.hea.cli.common.logging.Logger? = null) {
    private val work = WorkManager.getInstance(context.applicationContext)
    suspend fun synchronize(scope: AccountScope, policies: List<BackupPolicy>): Outcome<Unit> = androidIo {
        require(policies.all { it.scope == scope })
        val name = AndroidTaskScheduler.scopeTag(scope) + "-backup-periodic"
        if (policies.any { it.enabled && BackupTrigger.PERIODIC in it.conditions.triggers }) {
            val request = PeriodicWorkRequestBuilder<AndroidBackupWorker>(15, TimeUnit.MINUTES)
                .setInputData(data(scope, BackupTrigger.PERIODIC)).addTag(AndroidTaskScheduler.scopeTag(scope))
                .setConstraints(Constraints.Builder().setRequiresStorageNotLow(true).build()).build()
            work.enqueueUniquePeriodicWork(name, ExistingPeriodicWorkPolicy.UPDATE, request).result.get()
            logger?.info("backup.schedule.accepted", mapOf("trigger" to "PERIODIC", "decision" to "UPDATE"))
        } else {
            work.cancelUniqueWork(name).result.get()
            logger?.info("backup.schedule.removed", mapOf("trigger" to "PERIODIC"))
        }
        Unit
    }
    suspend fun trigger(scope: AccountScope, trigger: BackupTrigger): Outcome<Unit> = androidIo {
        require(trigger != BackupTrigger.PERIODIC)
        val request = OneTimeWorkRequestBuilder<AndroidBackupWorker>().setInputData(data(scope, trigger))
            .addTag(AndroidTaskScheduler.scopeTag(scope)).setConstraints(Constraints.Builder().setRequiresStorageNotLow(true).build())
            .apply { if (android.os.Build.VERSION.SDK_INT >= 31)
                setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST) }
            .build()
        BackupWorkerAdmission.lock.withLock {
            val base = AndroidTaskScheduler.scopeTag(scope) + "-backup-"
            // Two independent durable slots: one scan and at most one successor.
            // No WorkManager prerequisite: a failed/cancelled scan cannot cancel
            // an already accepted later change. The worker's account lock orders them.
            val active = BackupWorkerAdmission.active[scope]
            val automatic = listOf(base + "AUTO-0", base + "AUTO-1")
                .associateWith { work.getWorkInfosForUniqueWork(it).get() }
            val name = if (trigger == BackupTrigger.MANUAL) base + "MANUAL" else
                automatic.entries.firstOrNull { (_, rows) -> rows.none { it.id == active } && rows.any { it.state == WorkInfo.State.ENQUEUED } }?.key
                    ?: automatic.entries.first { (_, rows) -> rows.none { it.id == active } }.key
            val rows = work.getWorkInfosForUniqueWork(name).get()
            val policy = when {
                rows.any { it.id == active } -> ExistingWorkPolicy.KEEP
                trigger == BackupTrigger.MANUAL && rows.any { it.state == WorkInfo.State.RUNNING } -> ExistingWorkPolicy.KEEP
                trigger == BackupTrigger.MANUAL -> ExistingWorkPolicy.REPLACE
                // WorkManager may still report RUNNING after a scan has left, or
                // while its successor is waiting for the account lock. Replace
                // only a non-admitted worker; this closes the completion gap.
                rows.any { it.state == WorkInfo.State.RUNNING } -> ExistingWorkPolicy.REPLACE
                else -> ExistingWorkPolicy.KEEP
            }
            work.enqueueUniqueWork(name, policy, request).result.get()
            logger?.info("backup.schedule.accepted", mapOf("trigger" to trigger.name, "decision" to policy.name))
        }
        Unit
    }
    private fun data(scope: AccountScope, trigger: BackupTrigger) = workDataOf("device" to scope.server.deviceId, "user" to scope.userId, "trigger" to trigger.name)
}
class AndroidBackupWorker(context: Context, parameters: WorkerParameters, private val host: AndroidBackupHost) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val scope: AccountScope; val trigger: BackupTrigger
        try {
            scope = AccountScope(ServerIdentity(requireNotNull(inputData.getString("device"))), requireNotNull(inputData.getString("user")))
            trigger = BackupTrigger.valueOf(requireNotNull(inputData.getString("trigger")))
        } catch (_: RuntimeException) { return Result.failure() }
        // Serialize planning across foreground/event/periodic workers without holding file bytes.
        val lock = synchronized(locks) { locks.getOrPut(scope) { Mutex() } }
        return lock.withLock {
            BackupWorkerAdmission.lock.withLock { BackupWorkerAdmission.active[scope] = id }
            try {
                when (val result = host.runBackup(scope, trigger)) {
                    is Outcome.Success -> Result.success()
                    is Outcome.Failure -> if (result.reason == ProtocolFailure.Unavailable && runAttemptCount < 3) Result.retry() else Result.failure()
                }
            } finally { withContext(NonCancellable) {
                BackupWorkerAdmission.lock.withLock { if (BackupWorkerAdmission.active[scope] == id) BackupWorkerAdmission.active.remove(scope) }
            } }
        }
    }
    private companion object { val locks = mutableMapOf<AccountScope, Mutex>() }
}

/** Admission and scheduling share only this short lock; scans never hold it. */
private object BackupWorkerAdmission {
    val lock = Mutex()
    val active = mutableMapOf<AccountScope,java.util.UUID>()
}
