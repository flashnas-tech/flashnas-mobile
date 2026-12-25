package com.hea.cli.mobile.miniapp

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.ServiceCompat
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.task.AndroidTaskNotifications
import com.hea.cli.common.logging.Logger
import com.hea.cli.common.session.AccountSession
import com.hea.cli.mobile.task.AndroidTaskScheduler
import com.hea.cli.mobile.shared.R
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

/** Account runtime owns the coordinator. This service owns only its OS execution window. */
class AndroidSyncService : Service() {
    private class WindowTimeout : CancellationException("sync_window_timeout")
    private val lifetime=CoroutineScope(SupervisorJob()+Dispatchers.Default)
    private var worker:Job?=null
    private var latestStartId=0
    private var generation: String? = null
    private val runtime get() = (application as AndroidClientApplication).client
    private val notices by lazy { AndroidTaskNotifications(this, Logger("mobile.sync", runtime.logs), localizedContext = runtime.locale::context) }
    private var window: AndroidTaskNotifications.SyncWindow? = null
    override fun onBind(intent:Intent?):IBinder?=null
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        latestStartId = startId
        val session = runtime.currentSyncSession()
        val scope = session?.account?.scope
        val requested = intent?.getStringExtra("scope")
        if (session == null || scope == null || requested != AndroidTaskScheduler.scopeTag(scope) ||
            intent?.getStringExtra("generation") != session.generation) {
            if (worker?.isActive != true) {
                // Even a stale first intent has a platform foreground-service deadline.
                ServiceCompat.startForeground(this, AndroidTaskNotifications.NOTICE_ID,
                    notices.startupNotice(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                stopSelf(startId)
            }
            return START_NOT_STICKY
        }
        if (worker?.isActive == true && generation == session.generation &&
            window?.let(notices::ownsWindow) == true) return START_NOT_STICKY
        val noticeWindow = notices.beginSync(scope, session.generation,
            isCurrent = { runtime.currentSyncSession() == session }, allowed = runtime::ownsSyncParticipant)
        window = noticeWindow
        ServiceCompat.startForeground(this, AndroidTaskNotifications.NOTICE_ID, notices.foregroundNotice(noticeWindow),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        generation = session.generation
        val previous=worker
        worker=lifetime.launch {
            previous?.cancelAndJoin()
            var stopReason = "cancelled"
            var phase = "acquire"
            var sync:SyncCoordinator?=null
            var executionGate:kotlinx.coroutines.sync.Mutex?=null
            try {
                val runtime=(application as? AndroidClientApplication)?.client ?: return@launch
                val account=runtime.currentAccount() ?: return@launch
                if (account.session != session || runtime.currentSyncSession() != session) return@launch
                val participant = account.syncParticipant ?: return@launch
                val gate=AndroidSyncWindows.window
                // A scheduled worker may already be finishing its bounded window.
                // Keep this accepted foreground service alive through the handoff.
                gate.lock()
                executionGate=gate
                if (runtime.currentSyncSession() != session) return@launch
                account.checkOpen()
                val current=account.syncCoordinator;sync=current
                phase = "resume"
                stopReason = current.runAndroidSyncWindow(
                    scheduled = false,
                    isCurrent = { runtime.isCurrentAccount(account) && runtime.currentSyncSession() == session },
                    foreground = { runtime.ownsForegroundSync(account) },
                ) { sample ->
                    phase = "monitor"
                    val status = sample.status
                    val actors = sample.participants(participant)
                    val state=status["state"]?.jsonPrimitive?.content
                    val pending=status["pendingFiles"]?.jsonPrimitive?.longOrNull?.takeIf { it > 0 }
                    val localized = runtime.locale.context()
                    val text=when(state){
                        "paused"->localized.getString(R.string.hea_sync_paused)
                        "syncing"->pending?.let{localized.getString(R.string.hea_sync_remaining,it)}?:localized.getString(R.string.hea_sync_running)
                        "scanning"->localized.getString(R.string.hea_sync_checking)
                        "upToDate"->localized.getString(R.string.hea_sync_complete)
                        else->localized.getString(R.string.hea_sync_waiting)
                    }
                    withContext(Dispatchers.Main.immediate) {
                        if (runtime.isCurrentAccount(account) && runtime.currentSyncSession() == session)
                            notices.updateSync(noticeWindow, text, actors)
                    }
                }
            } catch(cancel:CancellationException){
                if (cancel is WindowTimeout) stopReason = "timeout"
                throw cancel
            }
              catch(error:Exception){ stopReason = error.javaClass.simpleName }
            finally {
                withContext(NonCancellable) {
                    if (sync != null) {
                        val reason = if (stopReason == "timeout") stopReason
                            else runtime.syncWindowInterruption(session) ?: stopReason
                        Logger("mobile.sync", runtime.logs).info("sync.window_closed", mapOf("reason" to reason, "phase" to phase))
                    }
                    try { sync?.suspendEngine() } finally { executionGate?.unlock() }
                    withContext(Dispatchers.Main.immediate) {
                        if (window === noticeWindow) stopSelf(latestStartId)
                    }
                }
            }
        }
        return START_NOT_STICKY
    }
    override fun onTimeout(startId:Int,fgsType:Int){worker?.cancel(WindowTimeout());stopSelf(startId)}
    override fun onDestroy() {
        lifetime.cancel()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH)
        window?.let(notices::endSync) ?: notices.restoreAfterDetach()
        super.onDestroy()
    }
    companion object {
        fun start(context: Context, session: AccountSession) {
            val intent = Intent(context, AndroidSyncService::class.java)
                .putExtra("scope", AndroidTaskScheduler.scopeTag(session.account.scope))
                .putExtra("generation", session.generation)
            androidx.core.content.ContextCompat.startForegroundService(context, intent)
        }
    }
}
