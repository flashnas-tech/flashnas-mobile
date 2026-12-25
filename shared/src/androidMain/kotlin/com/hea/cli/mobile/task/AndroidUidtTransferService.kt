package com.hea.cli.mobile.task

import android.app.job.JobParameters
import android.app.job.JobService
import android.os.Build
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.common.logging.Logger
import com.hea.cli.common.scope.AccountScope
import kotlinx.coroutines.*
import java.util.concurrent.ConcurrentHashMap

/** User initiated execution window for the same database queue used by WorkManager. */
open class AndroidUidtTransferService : JobService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val running = ConcurrentHashMap<Int, Job>()
    override fun onStartJob(params: JobParameters): Boolean {
        if (Build.VERSION.SDK_INT < 34) return false
        val ref = try { AndroidTaskScheduler.reference(params.extras) } catch (_: IllegalArgumentException) { return false }
        val startedAt = android.os.SystemClock.elapsedRealtime()
        val runtime = (application as AndroidClientApplication).client
        val logger = Logger("mobile.uidt", runtime.logs)
        val notifications = AndroidTaskNotifications(this, logger, localizedContext = runtime.locale::context)
        // UIDT's deadline is independent of DB recovery, queue admission and whether any row is due.
        // Use the account's existing compact card; never create a second notification or fake task.
        val window = notifications.beginQueue(ref.scope)
        try {
            setNotification(params, AndroidTaskNotifications.NOTICE_ID, notifications.queueNotice(window), JOB_END_NOTIFICATION_POLICY_DETACH)
        } catch (error: RuntimeException) {
            notifications.endQueue(window)
            throw error
        }
        logger.info("task.uidt_notification_attached", mapOf("elapsedMs" to
            (android.os.SystemClock.elapsedRealtime() - startedAt).toString()))
        val work = serviceScope.launch(start = CoroutineStart.LAZY) {
            try {
                runQueue(ref.scope)
            } finally {
                running.remove(params.jobId)
                jobFinished(params, false)
                // Empty/rejected windows have no task callback to remove their initial card.
                notifications.endQueue(window)
                notifications.executionEnded(ref)
            }
        }
        running[params.jobId] = work
        work.start()
        return true
    }
    protected open suspend fun runQueue(scope: AccountScope) {
        runAndroidTaskQueue(applicationContext, scope, (application as AndroidClientApplication).client)
    }
    override fun onStopJob(params: JobParameters): Boolean {
        val job = running.remove(params.jobId)
        if (Build.VERSION.SDK_INT >= 31 && params.stopReason == JobParameters.STOP_REASON_USER) {
            val ref = AndroidTaskScheduler.reference(params.extras)
            val runtime = (application as AndroidClientApplication).client
            // The service may be destroyed immediately after returning. Runtime owns durable stop cleanup.
            runtime.stopTaskQueueFromSystem(ref.scope, job)
        } else job?.cancel()
        return false // A future database deadline is scheduled by the window's finally block.
    }
    override fun onDestroy() { serviceScope.cancel(); super.onDestroy() }
}
