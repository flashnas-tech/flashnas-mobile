package com.hea.cli.mobile.task

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.BatteryManager
import android.os.PowerManager
import androidx.work.*
import com.hea.cli.common.logging.Logger
import com.hea.cli.common.routing.RouteStatus
import com.hea.cli.mobile.network.AndroidNetworkMonitor
import com.hea.cli.mobile.backup.networkBlockReason
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Application supplies lazy account opening even when OS recreates a background process. */
interface AndroidTaskHost {
    suspend fun controlBackup(scope: com.hea.cli.common.scope.AccountScope, command: String,
        noticeWindow: String? = null): Outcome<Unit> = Outcome.Failure(ProtocolFailure.Unavailable)
    /** Read policy without retaining a database/network environment while capacity is unavailable. */
    suspend fun taskConcurrencyLimit(ref: TaskRef): Outcome<Int>
    suspend fun openTaskEnvironment(ref: TaskRef): Outcome<AndroidTaskEnvironment>
}
interface AndroidTaskEnvironment {
    val store: ObservableTaskStore
    val center: TaskCenter
    val executor: TaskExecutor
    /**
     * Opens sockets on the selected Android Network and records the route used
     * by this task. Wire adapters must use this instead of constructing their
     * own OkHttp/Ktor client, otherwise Wi-Fi-only and LAN/NAT reporting cannot
     * be enforced consistently.
     */
    val taskNetwork: AndroidTaskNetwork
    val notifications: AndroidTaskNotifications
    val networks: AndroidNetworkMonitor
    val routes: RouteStatus?
    val logger: Logger
    /** Releases the account lease, database handle and network/media resources. */
    suspend fun close()
}

class AndroidTaskWorkerFactory(private val host: AndroidTaskHost) : WorkerFactory() {
    override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker? = when (workerClassName) {
        AndroidTaskDispatchWorker::class.java.name -> AndroidTaskDispatchWorker(appContext, workerParameters, host)
        AndroidTransferWorker::class.java.name -> AndroidTransferWorker(appContext, workerParameters, host)
        AndroidTaskCommandWorker::class.java.name -> AndroidTaskCommandWorker(appContext, workerParameters, host)
        com.hea.cli.mobile.backup.AndroidBackupWorker::class.java.name -> (host as? com.hea.cli.mobile.backup.AndroidBackupHost)?.let {
            com.hea.cli.mobile.backup.AndroidBackupWorker(appContext, workerParameters, it)
        }
        else -> null
    }
}

class AndroidTransferWorker(context: Context, parameters: WorkerParameters, private val host: AndroidTaskHost) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val ref = try { AndroidTaskScheduler.reference(inputData) } catch (_: IllegalArgumentException) { return Result.failure() }
        runAndroidTaskQueue(applicationContext, ref.scope, host)
        return Result.success()
    }
}

internal suspend fun taskConditions(record: TaskRecord, environment: AndroidTaskEnvironment, context: Context,
    observed: (String, Map<String, String>) -> Unit): Boolean {
    val constraints = record.request.constraints
    val state = environment.networks.current()
    val network = environment.taskNetwork.requirement(record)
    val wifiOnly = network == NetworkRequirement.WIFI_ONLY
    val route = environment.routes?.active?.value?.route
    // A LAN-only Wi-Fi can have no validated/default Internet network. The
    // route is still usable, and is unmetered when Android reports a local
    // network. Do not turn that case into a false metered-network block.
    val localRoute = route?.endpoint?.entry?.kind == AccessKind.LOCAL_NETWORK ||
        wifiOnly ||
        (route == null && state.localNetworkAvailable && !state.internetAvailable)
    val metered = environment.networks.isMetered(localRoute)
    val wifiAllowed = !wifiOnly || (environment.networks.hasWifi() &&
        (!record.isPhotoBackupTask() || !environment.taskNetwork.hasUnrestrictedLease()))
    fun decision(code: String): Boolean {
        observed(code, mapOf("networkRequirement" to network.name, "transport" to state.transport.name,
            "internet" to state.internetAvailable.toString(), "lan" to state.localNetworkAvailable.toString(),
            "metered" to metered.toString(), "allowed" to (code == "allowed").toString()))
        return code == "allowed"
    }
    networkBlockReason(network, state.internetAvailable || state.localNetworkAvailable, wifiAllowed,
        metered, record.request.limits.allowMeteredNetwork)?.let { return decision(it) }
    val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    if (constraints.chargingOnly && (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) == 0) return decision("charging_required")
    val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
    val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
    if (constraints.minimumBatteryPercent != null && (level < 0 || scale <= 0 || level * 100 / scale < constraints.minimumBatteryPercent)) return decision("battery_required")
    if (constraints.onlyWhenIdle && !context.getSystemService(PowerManager::class.java).isDeviceIdleMode) return decision("idle_required")
    return decision("allowed")
}

class AndroidTaskCommandWorker(context: Context, parameters: WorkerParameters, private val host: AndroidTaskHost) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val trace = com.hea.cli.common.logging.BusinessDiagnostics(
            com.hea.cli.common.logging.Logger("mobile.notification", com.hea.cli.common.logging.AndroidDiagnosticLogs(applicationContext)),
            "notification.command", mapOf("action" to com.hea.cli.common.logging.businessCode(inputData.getString("command").orEmpty())))
        try {
            return executeCommand().also {
                if (it == Result.success()) trace.completed() else trace.failed("command_rejected")
            }
        } catch (error: Exception) { trace.exception(error); throw error }
    }
    private suspend fun executeCommand(): Result {
        val ref = try { AndroidTaskScheduler.reference(inputData) } catch (_: IllegalArgumentException) { return Result.failure() }
        val window = inputData.getString(AndroidTaskNotifications.EXTRA_WINDOW) ?: return Result.failure()
        if (!AndroidTaskNotifications.ownsTransfer(ref.scope, window)) return Result.failure()
        if (inputData.getBoolean("backup", false)) {
            return if (host.controlBackup(ref.scope, inputData.getString("command").orEmpty(), window) is Outcome.Success) Result.success() else Result.failure()
        }
        val environment = when (val opened = host.openTaskEnvironment(ref)) { is Outcome.Success -> opened.value; is Outcome.Failure -> return Result.failure() }
        try {
            if (!AndroidTaskNotifications.ownsTransfer(ref.scope, window)) return Result.failure()
            val result = when (inputData.getString("command")) {
                "pause" -> environment.center.pause(ref)
                "resume" -> environment.center.resume(ref)
                "retry" -> environment.center.retry(ref)
                "cancel" -> environment.center.cancel(ref)
                else -> return Result.failure()
            }
            return if (result is Outcome.Success) Result.success() else Result.failure()
        } finally { withContext(NonCancellable) { environment.close() } }
    }
}

/** Compatibility for already persisted dispatcher requests; no per-file OS scheduling. */
class AndroidTaskDispatchWorker(context: Context, parameters: WorkerParameters, private val host: AndroidTaskHost) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val ref = AndroidTaskScheduler.reference(inputData)
        runAndroidTaskQueue(applicationContext, ref.scope, host)
        return Result.success()
    }
}
