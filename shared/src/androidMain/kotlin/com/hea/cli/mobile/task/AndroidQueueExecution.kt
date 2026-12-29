package com.hea.cli.mobile.task

import android.content.Context
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow

internal const val TASK_QUEUE_WINDOW_MS = 8 * 60_000L
internal const val TASK_QUEUE_INFRASTRUCTURE_RETRY_MS = 30_000L
internal const val TASK_QUEUE_REF = "queue-window"

/** Both OS adapters enter the same KMP loop. No per-file retry/claim implementation here. */
internal suspend fun runAndroidTaskQueue(
    context: Context,
    scope: AccountScope,
    host: AndroidTaskHost,
) {
    val logger = com.hea.cli.common.logging.Logger("mobile.queue", com.hea.cli.common.logging.AndroidDiagnosticLogs(context))
    val scheduler = AndroidTaskScheduler(context)
    if (!scheduler.beginWindow(scope)) return
    var queue: AndroidTaskEnvironment? = null
    var nextWake: Long? = null
    try {
        queue = when (val opened = host.openTaskEnvironment(TaskRef(scope, TASK_QUEUE_REF))) {
            is Outcome.Failure -> {
                logger.warn("task.window_open_failed", mapOf("code" to com.hea.cli.common.logging.businessFailureCode(opened.reason)))
                if (opened.reason == ProtocolFailure.Unavailable) nextWake = System.currentTimeMillis() + TASK_QUEUE_INFRASTRUCTURE_RETRY_MS
                return
            }
            is Outcome.Success -> opened.value
        }
        val env = requireNotNull(queue)
        if (env.store.releaseInterruptedExecutions() is Outcome.Failure) {
            env.logger.warn("task.queue_window_deferred", mapOf("stage" to "recover"))
            nextWake = System.currentTimeMillis() + TASK_QUEUE_INFRASTRUCTURE_RETRY_MS
            return
        }
        val runner = TaskQueueRunner(env.store, object : TaskQueueHost {
            override suspend fun open(record: TaskRecord): Outcome<TaskRunEnvironment> {
                val opened = host.openTaskEnvironment(record.ref)
                if (opened is Outcome.Failure) return opened
                val task = (opened as Outcome.Success).value
                return Outcome.Success(object : TaskRunEnvironment {
                    override val store = task.store
                    override val executor = task.executor
                    private var lastCondition: String? = null
                    private var lastNetwork: Map<String, String>? = null
                    override val conditionBlockCode get() = lastCondition?.takeUnless { it == "allowed" }
                    override suspend fun conditionsMet(record: TaskRecord) = taskConditions(record, task, context) { reason, facts ->
                        if (lastCondition != reason || lastNetwork != facts) {
                            lastNetwork = facts
                            lastCondition = reason
                            task.logger.info(if (record.isPhotoBackupTask()) "backup.photo.conditions" else "task.conditions",
                                facts + mapOf("taskId" to record.ref.id, "code" to reason))
                        }
                    }
                    override val conditionChanges = callbackFlow<Unit> {
                        val observer = launch { task.networks.observe { trySend(Unit) } }
                        val policy = launch { task.taskNetwork.policyChanges(record).collect { trySend(Unit) } }
                        awaitClose { observer.cancel(); policy.cancel() }
                    }
                    private var lastLogAt = 0L
                    override suspend fun changed(record: TaskRecord, progressOnly: Boolean) {
                        if (!progressOnly) {
                            task.notifications.publish(record)
                        } else task.notifications.publishProgress(record)
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (!progressOnly || now - lastLogAt >= QUEUE_LOG_INTERVAL_MS) {
                            task.logger.info(if (progressOnly) "task.checkpoint" else "task.queue_state", mapOf(
                                "taskId" to record.ref.id, "state" to record.state.name,
                                "attempt" to record.attempts.toString(),
                                "completedBytes" to (record.checkpoint?.completedBytes ?: 0).toString(),
                                "entryKind" to (task.routes?.active?.value?.route?.endpoint?.entry?.kind?.name ?: "PENDING")))
                            lastLogAt = now
                        }
                    }
                    override suspend fun close() {
                        try { task.notifications.executionEnded(record.ref) } finally { task.close() }
                    }
                })
            }
        }, System::currentTimeMillis)
        try {
            val result = withTimeout(TASK_QUEUE_WINDOW_MS) {
                runner.drain(env.logger)
            }
            if (result is Outcome.Failure) {
                env.logger.warn("task.queue_window_deferred", mapOf("stage" to "drain", "reason" to result.reason::class.simpleName.orEmpty()))
                nextWake = System.currentTimeMillis() + TASK_QUEUE_INFRASTRUCTURE_RETRY_MS
            }
        } catch (_: TimeoutCancellationException) {
            logger.info("task.window_expired")
            nextWake = System.currentTimeMillis()
        }
    } finally {
        withContext(NonCancellable) {
            try {
                // Synchronize the final query with enqueue/wakeup: no lost enqueue-at-exit signal.
                scheduler.endWindow(scope) {
                    // All child attempts have drained. Recover a failed final checkpoint write too.
                    if (queue?.store?.releaseInterruptedExecutions() is Outcome.Failure)
                        return@endWindow System.currentTimeMillis() + TASK_QUEUE_INFRASTRUCTURE_RETRY_MS
                    when (val next = queue?.store?.nextReadyAt()) {
                        is Outcome.Success -> next.value?.let { maxOf(it, nextWake ?: 0) }
                        is Outcome.Failure -> System.currentTimeMillis() + TASK_QUEUE_INFRASTRUCTURE_RETRY_MS
                        null -> nextWake
                    }
                }
            } finally { queue?.close() }
        }
    }
}
private const val QUEUE_LOG_INTERVAL_MS = 5_000L
