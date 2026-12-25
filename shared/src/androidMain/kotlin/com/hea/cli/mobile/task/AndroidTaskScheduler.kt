package com.hea.cli.mobile.task

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.os.Build
import androidx.work.*
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.mobile.storage.androidIo
import com.hea.cli.mobile.storage.storageKey
import com.hea.cli.protocol.common.Outcome
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Only account wakeups enter the OS. All file states and retry deadlines live in Room. */
class AndroidTaskScheduler(context: Context) : QueueTaskScheduler {
    private val appContext = context.applicationContext
    private val work = WorkManager.getInstance(appContext)
    private val logger = com.hea.cli.common.logging.Logger("mobile.scheduler", com.hea.cli.common.logging.AndroidDiagnosticLogs(appContext))
    override suspend fun schedule(record: TaskRecord, userInitiated: Boolean) = wake(record.ref.scope, userInitiated)
    override suspend fun scheduleBatch(records: List<TaskRecord>): Outcome<Unit> {
        if (records.isEmpty()) return Outcome.Success(Unit)
        val scope = records.first().ref.scope
        require(records.all { it.ref.scope == scope })
        return wake(scope, true)
    }
    override suspend fun wake(scope: AccountScope, userInitiated: Boolean) = androidIo {
        gate.withLock {
            if (scope in systemStopping) return@withLock
            stopped.remove(scope)
            removeLegacyFileJobs(scope)
            if (scope !in active) {
                if (userInitiated && Build.VERSION.SDK_INT >= 34) {
                    val ref = TaskRef(scope, TASK_QUEUE_REF)
                    val scheduler = appContext.getSystemService(JobScheduler::class.java)
                    val job = JobInfo.Builder(uidtJobId(ref), ComponentName(appContext, AndroidUidtTransferService::class.java))
                        .setUserInitiated(true).setRequiredNetwork(android.net.NetworkRequest.Builder()
                            // Local NAS connectivity does not imply validated public Internet access.
                            .addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
                            .removeCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED).build())
                        .setExtras(uidtExtras(ref).apply { putBoolean("queue", true) }).build()
                    val accepted = try { scheduler.schedule(job) == JobScheduler.RESULT_SUCCESS }
                    catch (error: IllegalStateException) { rejected(error); false }
                    catch (error: SecurityException) { rejected(error); false }
                    if (accepted) {
                        logger.info("task.window_scheduled", mapOf("decision" to "UIDT"))
                        return@withLock
                    }
                    logger.warn("task.window_fallback", mapOf("decision" to "WORK_MANAGER", "code" to "uidt_rejected"))
                }
                enqueueWindow(scope, System.currentTimeMillis())
            }
        }
        Unit
    }
    private fun rejected(error: Exception) {
        logger.warn("task.uidt_schedule_rejected", mapOf("type" to error.javaClass.simpleName))
    }
    internal suspend fun beginWindow(scope: AccountScope): Boolean = gate.withLock {
        pending.remove(scope)
        if (scope in stopped || !active.add(scope)) {
            logger.info("task.window_rejected", mapOf("code" to if (scope in stopped) "system_stopped" else "window_active"))
            return@withLock false
        }
        logger.info("task.window_started")
        true
    }
    internal suspend fun endWindow(scope: AccountScope, next: suspend () -> Long?) {
        gate.withLock {
            try {
                if (scope !in stopped) next()?.let { enqueueWindow(scope, it) }
            } finally { active.remove(scope); logger.info("task.window_finished") }
        }
    }
    private fun enqueueWindow(scope: AccountScope, at: Long) {
        pending[scope]?.let { cached ->
            val state = work.getWorkInfoById(cached.first).get()?.state
            if (state in setOf(WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED) && cached.second <= at) return
            pending.remove(scope)
        }
        // Includes wakeups surviving process recreation. Running work is never replaced.
        val waiting = work.getWorkInfosByTag(queueTag(scope)).get().filter {
            it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED
        }
        val earliest = waiting.minByOrNull { it.nextScheduleTimeMillis }
        if (earliest != null && earliest.nextScheduleTimeMillis <= at) {
            pending[scope] = earliest.id to earliest.nextScheduleTimeMillis
            return
        }
        waiting.forEach { work.cancelWorkById(it.id).result.get() }
        val request = OneTimeWorkRequestBuilder<AndroidTransferWorker>()
            .setInputData(data(TaskRef(scope, TASK_QUEUE_REF)))
            .setInitialDelay((at - System.currentTimeMillis()).coerceAtLeast(0), TimeUnit.MILLISECONDS)
            .addTag(scopeTag(scope)).addTag(queueTag(scope)).build()
        work.enqueue(request).result.get()
        pending[scope] = request.id to at
        logger.info("task.window_scheduled", mapOf("decision" to "WORK_MANAGER", "nextAttemptAt" to at.toString()))
    }
    private fun removeLegacyFileJobs(scope: AccountScope) {
        if (!migrated.add(scope)) return
        try {
            // Old backup/dispatcher work contains no unique business state; the Room queue is retained.
            work.cancelAllWorkByTag(backupTag(scope)).result.get()
            work.cancelUniqueWork(scopeTag(scope) + "-dispatch").result.get()
            if (Build.VERSION.SDK_INT >= 34) {
                val jobs = appContext.getSystemService(JobScheduler::class.java)
                jobs.allPendingJobs.filter { it.service.className == AndroidUidtTransferService::class.java.name &&
                    it.extras.getString("scope") == scopeTag(scope) && !it.extras.getBoolean("queue") }
                    .forEach { jobs.cancel(it.id) }
            }
        } catch (error: Exception) { migrated.remove(scope); throw error }
    }
    // Controls have already committed in Room; state observers interrupt active IO.
    override suspend fun cancel(ref: TaskRef) = Outcome.Success(Unit)
    override suspend fun cancelPhotoBackup(scope: AccountScope, refs: List<TaskRef>): Outcome<Unit> {
        require(refs.all { it.scope == scope }); return Outcome.Success(Unit)
    }
    /** Synchronous admission fence before a JobService can be destroyed. */
    fun blockAccount(scope: AccountScope) { systemStopping.add(scope); stopped.add(scope) }
    fun finishSystemStop(scope: AccountScope) { systemStopping.remove(scope) }
    suspend fun cancelAccount(scope: AccountScope) = androidIo {
        gate.withLock {
            stopped.add(scope); pending.remove(scope)
            work.cancelAllWorkByTag(scopeTag(scope)).result.get()
            if (Build.VERSION.SDK_INT >= 34) {
                val jobs = appContext.getSystemService(JobScheduler::class.java)
                jobs.allPendingJobs.filter { it.service.className == AndroidUidtTransferService::class.java.name &&
                    it.extras.getString("scope") == scopeTag(scope) }.forEach { jobs.cancel(it.id) }
            }
        }
        Unit
    }
    companion object {
        private val gate = Mutex()
        private val active = mutableSetOf<AccountScope>()
        private val stopped = java.util.concurrent.ConcurrentHashMap.newKeySet<AccountScope>()
        private val systemStopping = java.util.concurrent.ConcurrentHashMap.newKeySet<AccountScope>()
        private val migrated = mutableSetOf<AccountScope>()
        private val pending = mutableMapOf<AccountScope, Pair<UUID, Long>>()
        fun scopeTag(scope: AccountScope) = "hea-account-" + storageKey(scope.server.deviceId + "\u0000" + scope.userId)
        fun backupTag(scope: AccountScope) = scopeTag(scope) + "-photo-backup"
        fun queueTag(scope: AccountScope) = scopeTag(scope) + "-queue-window"
        fun taskName(ref: TaskRef) = scopeTag(ref.scope) + "-" + ref.id
        fun uidtJobId(ref: TaskRef) = (storageKey(taskName(ref)).take(7).toLong(16).toInt() and 0x7fffffff).coerceAtLeast(1)
        fun uidtExtras(ref: TaskRef) = android.os.PersistableBundle().apply {
            putString("device", ref.scope.server.deviceId); putString("user", ref.scope.userId)
            putString("task", ref.id); putString("scope", scopeTag(ref.scope))
        }
        fun data(ref: TaskRef, foreground: Boolean = false): Data = workDataOf("device" to ref.scope.server.deviceId, "user" to ref.scope.userId, "task" to ref.id, "foreground" to foreground)
        fun reference(data: Data): TaskRef = TaskRef(AccountScope(ServerIdentity(requireNotNull(data.getString("device"))), requireNotNull(data.getString("user"))), requireNotNull(data.getString("task")))
        fun reference(data: android.os.PersistableBundle): TaskRef = TaskRef(AccountScope(ServerIdentity(requireNotNull(data.getString("device"))), requireNotNull(data.getString("user"))), requireNotNull(data.getString("task")))
    }
}

/** Explicit, non-exported receiver. Actual account CAS happens in an injected command worker. */
class AndroidTaskActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val command = intent.action?.takeIf { it in setOf("pause", "resume", "retry", "cancel") } ?: return
        val device = intent.getStringExtra("device") ?: return
        val user = intent.getStringExtra("user") ?: return
        val task = intent.getStringExtra("task") ?: return
        val window = intent.getStringExtra(AndroidTaskNotifications.EXTRA_WINDOW) ?: return
        if (device.isBlank() || user.isBlank() ||
            !AndroidTaskNotifications.ownsTransfer(AccountScope(com.hea.cli.common.scope.ServerIdentity(device), user), window)) return
        val request = OneTimeWorkRequestBuilder<AndroidTaskCommandWorker>()
            .setInputData(workDataOf("device" to device, "user" to user, "task" to task, "command" to command,
                AndroidTaskNotifications.EXTRA_WINDOW to window, "backup" to intent.getBooleanExtra("backup", false))).build()
        WorkManager.getInstance(context).enqueue(request)
    }
}
